package opd.infrastructure.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import opd.application.StateRepository;
import opd.domain.model.AppState;
import opd.domain.rules.InvariantChecker;
import opd.infrastructure.json.StateCodec;
import opd.infrastructure.json.UnsupportedSchemaVersionException;

public final class FileStateRepository implements StateRepository {
    public static final String MAIN_FILE = "app-state.json";
    public static final String BACKUP_FILE = "app-state.bak.json";
    public static final String TEMP_FILE = "app-state.json.tmp";

    private final Path directory;
    private final Path main;
    private final Path backup;
    private final Path temp;
    private final Path backupTemp;
    private boolean recovering;
    private boolean blocked;

    public FileStateRepository(Path directory) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.main = directory.resolve(MAIN_FILE);
        this.backup = directory.resolve(BACKUP_FILE);
        this.temp = directory.resolve(TEMP_FILE);
        this.backupTemp = directory.resolve(BACKUP_FILE + ".tmp");
    }

    @Override
    public synchronized LoadResult load() {
        blocked = false;
        int legacyVersion = 0;
        boolean mainExists = Files.exists(main);
        if (mainExists) {
            try {
                ReadResult restored = read(main);
                recovering = false;
                blocked = false;
                return new LoadResult(
                        restored.state(),
                        loadNotice(null, restored));
            } catch (UnsupportedSchemaVersionException legacy) {
                legacyVersion = legacy.version();
            } catch (IOException | RuntimeException ignored) {
                // Fall through to the last complete backup without touching the bad main file.
            }
        }

        boolean backupExists = Files.exists(backup);
        if (backupExists) {
            try {
                ReadResult restored = read(backup);
                recovering = true;
                blocked = false;
                String notice = mainExists
                        ? "主状态文件损坏，已从备份恢复；可能丢失最近一次保存"
                        : "主状态文件缺失，已从备份恢复；可能丢失最近一次保存";
                return new LoadResult(
                        restored.state(),
                        loadNotice(notice, restored));
            } catch (UnsupportedSchemaVersionException legacy) {
                legacyVersion = legacy.version();
            } catch (IOException | RuntimeException ignored) {
                // Both copies are unusable; report without overwriting either.
            }
        }

        if (legacyVersion > 0 && (mainExists || backupExists)) {
            return archiveLegacyAndStartFresh(legacyVersion);
        }

        if (!mainExists && !backupExists) {
            recovering = false;
            blocked = false;
            return new LoadResult(AppState.initial(), null);
        }
        blocked = true;
        throw new StateStoreException("主状态与备份均不可用，拒绝写入且不覆盖任何文件");
    }

    /**
     * schemaVersion 1 的位次驱动状态机已退役。旧演示数据不猜迁移：整目录改组归档，
     * 以当前 schema 的空初态启动；下一次成功写入只落盘新格式。
     */
    private LoadResult archiveLegacyAndStartFresh(int version) {
        try {
            Path archive = directory.resolve("legacy-v" + version);
            for (int suffix = 2; Files.exists(archive); suffix++) {
                archive = directory.resolve("legacy-v" + version + "-" + suffix);
            }
            Files.createDirectories(archive);
            if (Files.exists(main)) {
                Files.move(main, archive.resolve(MAIN_FILE),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.exists(backup)) {
                Files.move(backup, archive.resolve(BACKUP_FILE),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            recovering = false;
            blocked = false;
            return new LoadResult(AppState.initial(),
                    "检测到旧版 schemaVersion=" + version + " 数据，与当前显式接诊状态机不兼容："
                            + "旧文件已归档到 " + archive + "，已进入全新初态（旧号、审计不沿用）");
        } catch (IOException error) {
            blocked = true;
            throw new StateStoreException("旧版状态归档失败，拒绝写入且不覆盖任何文件", error);
        }
    }

    @Override
    public synchronized void save(AppState state) {
        if (blocked) {
            throw new StateStoreException("持久化主文件与备份均不可用，拒绝写入且不覆盖任何文件");
        }
        Objects.requireNonNull(state, "state");
        InvariantChecker.requireValid(state);
        byte[] newBytes = StateCodec.encode(state).getBytes(StandardCharsets.UTF_8);

        try {
            Files.createDirectories(directory);
        } catch (IOException error) {
            throw new StateStoreException("无法创建数据目录，原状态未改变", error);
        }

        boolean mainExisted = Files.exists(main);
        boolean oldBackupExisted = Files.exists(backup);
        byte[] oldBackup = null;
        boolean backupWasRewritten = false;
        try {
            if (!recovering && oldBackupExisted) {
                oldBackup = Files.readAllBytes(backup);
            }

            writeFully(temp, newBytes);

            if (!recovering) {
                if (mainExisted) {
                    // 备份 = 上一份完整主快照。直接复制已持久化的主文件，省掉
                    // “读主→写备份临时文件→第二次 fsync→改名”的高成本路径。
                    // 主文件仍是旧的完好版本，所以复制期间崩溃也不会丢已提交状态。
                    Files.copy(main, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    backupWasRewritten = true;
                } else if (!oldBackupExisted) {
                    // 首次保存：主、副同为新快照（沿用稳定的首次保存语义）。
                    writeAtomically(backup, backupTemp, newBytes);
                    backupWasRewritten = true;
                }
            }
            // 恢复模式只重建主文件，保留已知良好的备份。
            moveAtomically(temp, main);
            recovering = false;
        } catch (IOException failure) {
            cleanupTemp(temp, failure);
            if (backupWasRewritten) {
                rollbackBackup(oldBackupExisted, oldBackup, failure);
            }
            throw new StateStoreException("状态保存失败，原主文件、备份和内存保持不变", failure);
        }
    }

    private static ReadResult read(Path path) throws IOException {
        StateCodec.Decoded decoded = StateCodec.decodeDetailed(
                Files.readString(path, StandardCharsets.UTF_8));
        InvariantChecker.requireValid(decoded.state());
        return new ReadResult(
                decoded.state(),
                decoded.legacyOrderNormalized(),
                decoded.patientIdsRenumbered());
    }

    private static String loadNotice(String base, ReadResult restored) {
        String notice = base;
        if (restored.legacyOrderNormalized()) {
            notice = appendNotice(notice,
                    "检测到旧版候诊顺序（类别队内顺序），已按现行规则（各类 WAITING 按 suffix 数值升序）"
                            + "在内存中重算四类基础视图；最终队列沿用历史顺序"
                            + "（号、状态、审计与 revision 未改）；下次成功保存会写回类别队顺序");
        }
        if (restored.patientIdsRenumbered()) {
            notice = appendNotice(notice,
                    "检测到非 P 格式的患者ID，已按患者顺序在内存中重编为 P0001…"
                            + "（就诊引用同步更新，号、状态、队列、审计与 revision 未改）；"
                            + "下次成功保存会写入新编号");
        }
        return notice;
    }

    private static String appendNotice(String base, String item) {
        return base == null ? item : base + "；" + item;
    }

    private record ReadResult(
            AppState state,
            boolean legacyOrderNormalized,
            boolean patientIdsRenumbered
    ) {
    }

    private static void writeAtomically(Path target, Path temporary, byte[] bytes)
            throws IOException {
        try {
            writeFully(temporary, bytes);
            moveAtomically(temporary, target);
        } catch (IOException failure) {
            cleanupTemp(temporary, failure);
            throw failure;
        }
    }

    private static void writeFully(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(
                path,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                // 与 force(true) 同样承诺每次写入同步落盘；实测本机 Windows 上
                // SYNC 的整段写入成本明显低于“写完再显式 force(true)”。
                StandardOpenOption.SYNC)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        Files.move(
                source,
                target,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private void rollbackBackup(boolean existed, byte[] oldBytes, IOException failure) {
        try {
            if (existed) {
                writeAtomically(backup, backupTemp, oldBytes);
            } else {
                Files.deleteIfExists(backup);
            }
        } catch (IOException rollbackError) {
            failure.addSuppressed(rollbackError);
        }
    }

    private static void cleanupTemp(Path path, IOException failure) {
        try {
            if (Files.isRegularFile(path)) {
                Files.deleteIfExists(path);
            }
        } catch (IOException cleanupError) {
            failure.addSuppressed(cleanupError);
        }
    }
}
