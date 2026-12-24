package opd;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import opd.application.IdGenerator;
import opd.application.OpdService;
import opd.application.StateRepository;
import opd.domain.model.AppState;
import opd.domain.model.AuditAction;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.Sex;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;
import opd.domain.rules.DemoFixture;
import opd.domain.rules.InvariantChecker;
import opd.domain.rules.QueueEngine;
import opd.infrastructure.json.Json;
import opd.infrastructure.json.StateCodec;
import opd.infrastructure.persistence.FileStateRepository;
import opd.infrastructure.persistence.StateStoreException;

final class PersistenceTest {
    private final TestKit t = new TestKit();

    public static void main(String[] args) {
        new PersistenceTest().run();
    }

    private void run() {
        Path root = null;
        try {
            Files.createDirectories(Path.of("build"));
            root = Files.createTempDirectory(Path.of("build"), "opd-p3-test-");
            jsonParserRoundTripsAndRejectsMalformed();
            missingCopiesStartFromInitialWithoutCreatingFiles(root.resolve("missing"));
            codecAndFileRepositoryRoundTripReopen(root.resolve("roundtrip"));
            legacyPatientIdsAreRenumberedOnLoad(root.resolve("legacy-patient-ids"));
            legacySnapshotIsResortedInMemoryAndPersistedOnNextWrite(root.resolve("legacy-order"));
            historicalFinalOrderIsKeptWhileBaseQueuesNormalize(
                    root.resolve("legacy-queue-order"));
            codecRoundTripsHistoricalAndBceClockOffsets(root.resolve("clock-offsets"));
            corruptMainFallsBackToBackupAndRecovers(root.resolve("fallback"));
            failedFileWriteKeepsMainBackupAndMemory(root.resolve("failure"));
            bothCopiesUnusableRefuseWrites(root.resolve("both-bad"));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        } finally {
            cleanup(root);
        }
        System.out.println("PASS PersistenceTest: " + t.checks() + " checks");
    }

    private void historicalFinalOrderIsKeptWhileBaseQueuesNormalize(Path directory)
            throws IOException {
        AppState fresh = DemoFixture.example();
        java.util.EnumMap<QueueCategory, List<String>> oldQueues =
                new java.util.EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            oldQueues.put(category, new ArrayList<>(fresh.queues().get(category)));
        }
        List<String> oldReturnQueue = oldQueues.get(QueueCategory.STANDARD_RETURN);
        oldReturnQueue.remove("v-example-01");
        oldReturnQueue.add("v-example-01");
        List<String> historicalOrder = new ArrayList<>(fresh.finalOrder());
        Collections.swap(historicalOrder, 0, 1);

        AppState legacy = fresh.withData(
                fresh.nextSuffix(), fresh.patients(), fresh.visits(),
                oldQueues, historicalOrder, fresh.audit());
        String legacyJson = StateCodec.encode(legacy);
        Files.createDirectories(directory);
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, legacyJson, StandardCharsets.UTF_8);
        Files.writeString(backup, legacyJson, StandardCharsets.UTF_8);

        StateRepository.LoadResult loaded = new FileStateRepository(directory).load();
        t.equal(historicalOrder, loaded.state().finalOrder(),
                "历史 finalOrder 只要成员完整且不重复就原样保留，由后续操作继续消费");
        t.equal(fresh.queues(), loaded.state().queues(),
                "四类基础队内顺序仍归一为各类 WAITING 按 suffix 升序");
        t.check(loaded.notice() != null
                        && loaded.notice().contains("旧版候诊顺序")
                        && loaded.notice().contains("suffix"),
                "仅基础类别队顺序归一时给出提示");
        t.check(legacyJson.equals(Files.readString(main, StandardCharsets.UTF_8))
                        && legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "仅加载旧类别队序不改写主文件与备份");
        t.check(Files.notExists(directory.resolve(FileStateRepository.TEMP_FILE)),
                "归一读取不产生临时文件");
    }

    private void oldFourBeatSavedOrderIsNormalizedWithoutTouchingOtherFactsUnused(Path directory)
            throws IOException {
        OpdService seed = new OpdService(new FileStateRepository(directory), new TestIds(), TestKit.FIXED_SYSTEM);
        seed.loadExample(seed.state().revision());
        for (String id : List.of(
                "v-example-13", "v-example-14", "v-example-15", "v-example-16")) {
            seed.hold(id, seed.state().revision());
        }
        AppState normalized = seed.state();
        List<String> legacyOrder = QueueEngine.legacyFourBeatOrder(normalized.queues());
        t.check(!legacyOrder.equals(normalized.finalOrder()),
                "旧四拍与现行两级交替在该队形下不同");
        t.equal("v-example-09", normalized.finalOrder().get(0),
                "优先患者全部挂起后，现行两级交替首位是优先回诊 2009");
        t.equal("v-example-05", legacyOrder.get(0),
                "同队形旧四拍首位是普通患者 3005");

        List<String> neitherOrder = new ArrayList<>(normalized.finalOrder());
        String first = neitherOrder.get(0);
        neitherOrder.set(0, neitherOrder.get(1));
        neitherOrder.set(1, first);
        AppState neither = normalized.withData(
                normalized.nextSuffix(),
                normalized.patients(),
                normalized.visits(),
                normalized.queues(),
                neitherOrder,
                normalized.audit());
        t.throwsType(IllegalArgumentException.class,
                () -> StateCodec.decode(StateCodec.encode(neither)),
                "既不符合现行两级交替也不符合任一旧算法的 finalOrder 仍被拒绝");

        AppState legacy = normalized.withData(
                normalized.nextSuffix(),
                normalized.patients(),
                normalized.visits(),
                normalized.queues(),
                legacyOrder,
                normalized.audit());
        t.check(!InvariantChecker.problems(legacy).isEmpty(),
                "旧排序快照不满足新不变量，需要在读取时定向兼容");
        String legacyJson = StateCodec.encode(legacy);
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, legacyJson, StandardCharsets.UTF_8);
        Files.writeString(backup, legacyJson, StandardCharsets.UTF_8);

        FileStateRepository compatibilityRepository = new FileStateRepository(directory);
        StateRepository.LoadResult loaded = compatibilityRepository.load();
        t.equal(normalized, loaded.state(),
                "旧四拍 v2 快照读取时归一为现行两级交替顺序");
        t.check(loaded.notice() != null
                        && loaded.notice().contains("旧版候诊顺序")
                        && loaded.notice().contains("suffix"),
                "旧排序归一给出明确提示");
        t.check(legacyJson.equals(Files.readString(main, StandardCharsets.UTF_8))
                        && legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "仅加载不改写旧主文件与旧备份");

        OpdService service = new OpdService(compatibilityRepository, new TestIds(), TestKit.FIXED_SYSTEM);
        t.equal(normalized, service.state(), "服务接受兼容归一后的旧快照");
        t.check(service.loadNotice() != null
                        && service.loadNotice().contains("旧版候诊顺序"),
                "服务保留旧排序归一提示");
        AppState advanced = service.advanceClock(1, service.state().revision());
        t.equal(StateCodec.encode(advanced),
                Files.readString(main, StandardCharsets.UTF_8),
                "下一次成功保存把现行两级交替快照写入主文件");
        t.check(legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "第一次成功保存后备份仍是重开前的旧排序完整快照，可回滚");
        StateRepository.LoadResult current = new FileStateRepository(directory).load();
        t.equal(advanced, current.state(), "归一后的主文件再次重开一致");
        t.check(current.notice() == null, "归一后的健康主文件重开不再提示旧排序");

        Files.delete(main);
        StateRepository.LoadResult fromLegacyBackup = new FileStateRepository(directory).load();
        t.equal(normalized, fromLegacyBackup.state(),
                "仅剩旧排序备份时也在内存中归一，业务事实不丢");
        t.check(fromLegacyBackup.notice() != null
                        && fromLegacyBackup.notice().contains("缺失")
                        && fromLegacyBackup.notice().contains("旧版候诊顺序"),
                "备份恢复提示与旧排序提示合并");
    }

    private void legacyTwoLevelSavedOrderAndQueuesAreNormalized(Path directory)
            throws IOException {
        AppState fresh = DemoFixture.example();
        java.util.EnumMap<QueueCategory, List<String>> oldQueues =
                new java.util.EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            oldQueues.put(category, new ArrayList<>(fresh.queues().get(category)));
        }
        List<String> oldPriorityReturn = oldQueues.get(QueueCategory.PRIORITY_RETURN);
        oldPriorityReturn.remove("v-example-09");
        oldPriorityReturn.add("v-example-09");
        List<String> legacyOrder = QueueEngine.legacyTwoLevelOrder(oldQueues);
        t.check(!legacyOrder.equals(fresh.finalOrder()),
                "旧两级交替与当前 suffix 升序在示例上确实不同");
        AppState legacy = fresh.withData(
                fresh.nextSuffix(), fresh.patients(), fresh.visits(),
                oldQueues, legacyOrder, fresh.audit());
        t.check(!InvariantChecker.problems(legacy).isEmpty(),
                "旧两级交替候选不满足当前 suffix 升序不变量");

        String legacyJson = StateCodec.encode(legacy);
        Files.createDirectories(directory);
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, legacyJson, StandardCharsets.UTF_8);
        Files.writeString(backup, legacyJson, StandardCharsets.UTF_8);

        StateRepository.LoadResult loaded = new FileStateRepository(directory).load();
        t.equal(fresh, loaded.state(),
                "旧两级交替总顺序与旧类别队内顺序在读取时均归一，业务事实不变");
        t.equal(List.of("v-example-09", "v-example-10", "v-example-11",
                        "v-example-12"),
                loaded.state().queues().get(QueueCategory.PRIORITY_RETURN),
                "旧快照中接到队尾的 9 号在归一后回到 suffix 顺序原位");
        t.check(loaded.notice() != null
                        && loaded.notice().contains("旧版候诊顺序")
                        && loaded.notice().contains("suffix"),
                "旧两级交替快照给出明确迁移提示");
        t.check(legacyJson.equals(Files.readString(main, StandardCharsets.UTF_8))
                        && legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "仅加载旧两级交替数据不改写原文件");
    }

    private void legacyWholePanelSuffixSavedOrderIsNormalized(Path directory)
            throws IOException {
        AppState fresh = DemoFixture.example();
        List<String> oldOrder = QueueEngine.legacyWholePanelSuffixOrder(fresh.visits());
        List<String> suffixOrder = new ArrayList<>();
        for (int suffix = 1; suffix <= 16; suffix++) {
            suffixOrder.add(String.format(Locale.ROOT, "v-example-%02d", suffix));
        }
        t.equal(suffixOrder, oldOrder,
                "ADR-005 落盘的 finalOrder 是全部 WAITING 按 suffix 1..16 升序");
        t.check(!oldOrder.equals(fresh.finalOrder()),
                "ADR-005 全局 suffix 升序与现行两级交替在固定示例上不同");
        AppState legacy = fresh.withData(
                fresh.nextSuffix(), fresh.patients(), fresh.visits(),
                fresh.queues(), oldOrder, fresh.audit());
        t.check(!InvariantChecker.problems(legacy).isEmpty(),
                "ADR-005 快照不满足现行两级交替不变量，需要读取时定向归一");
        java.util.EnumMap<QueueCategory, List<String>> oldQueues =
                new java.util.EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            oldQueues.put(category, new ArrayList<>(fresh.queues().get(category)));
        }
        List<String> tailMoved = oldQueues.get(QueueCategory.STANDARD_RETURN);
        tailMoved.remove("v-example-01");
        tailMoved.add("v-example-01");
        AppState mixed = fresh.withData(
                fresh.nextSuffix(), fresh.patients(), fresh.visits(),
                oldQueues, oldOrder, fresh.audit());
        t.check(!InvariantChecker.problems(mixed).isEmpty(),
                "ADR-005 末期的全表升序 + 旧类别队序混合快照也需归一");
        t.equal(fresh, StateCodec.decode(StateCodec.encode(mixed)),
                "全表 suffix 升序的 finalOrder 与旧队序混合时，加载在内存归一为现行基础队 suffix 升序与两级交替");

        String legacyJson = StateCodec.encode(legacy);
        Files.createDirectories(directory);
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, legacyJson, StandardCharsets.UTF_8);
        Files.writeString(backup, legacyJson, StandardCharsets.UTF_8);

        StateRepository.LoadResult loaded = new FileStateRepository(directory).load();
        t.equal(fresh, loaded.state(),
                "ADR-005 全表 suffix 升序快照读取时只在内存归一为现行两级交替；"
                        + "四类基础队列、号、患者、状态、审计与 revision 不变");
        t.check(loaded.notice() != null
                        && loaded.notice().contains("旧版候诊顺序")
                        && loaded.notice().contains("suffix"),
                "旧全表 suffix 升序快照给出明确的候诊顺序迁移提示");
        t.check(legacyJson.equals(Files.readString(main, StandardCharsets.UTF_8))
                        && legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "仅加载 ADR-005 快照不改写旧主文件与旧备份");

        OpdService service = new OpdService(new FileStateRepository(directory), new TestIds(), TestKit.FIXED_SYSTEM);
        t.equal(fresh, service.state(), "服务构造加载后内存已是现行两级交替顺序");
        t.check(service.loadNotice() != null
                        && service.loadNotice().contains("旧版候诊顺序"),
                "服务保留旧候诊顺序归一提示");
        AppState advanced = service.advanceClock(1, service.state().revision());
        t.equal(StateCodec.encode(advanced),
                Files.readString(main, StandardCharsets.UTF_8),
                "下一次成功保存把现行两级交替快照写入主文件");
        t.check(legacyJson.equals(Files.readString(backup, StandardCharsets.UTF_8)),
                "第一次成功保存后备份仍是重开前的 ADR-005 完整旧快照，可回滚");
        StateRepository.LoadResult current = new FileStateRepository(directory).load();
        t.equal(advanced, current.state(), "写回新的最终队列后再次重开一致");
        t.check(current.notice() == null, "归一后的健康主文件重开不再提示旧顺序");
    }

    private void jsonParserRoundTripsAndRejectsMalformed() {
        String complex = "中文 \"双引号\" \\ 路径\n下一行\t字符 😀";
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("text", complex);
        source.put("valid", true);
        source.put("empty", null);
        source.put("number", 42L);
        source.put("nested", new LinkedHashMap<>(Map.of("array", List.of(1L, false, "x"))));
        String encoded = Json.stringify(source);
        t.equal(source, Json.parse(encoded), "Json 对中文、引号、反斜杠、控制字符和代理对往返一致");
        t.check(encoded.contains("\\\"双引号\\\"") && encoded.contains("\\n下一行")
                        && encoded.contains("\\\\ 路径"),
                "Json 正确转义引号、反斜杠与换行");

        Object parsed = Json.parse(" { \"a\" : [ true, null, 12, \"\\u4e2d\" ] } ");
        Map<String, Object> object = castObject(parsed);
        t.equal(Arrays.asList(Boolean.TRUE, null, 12L, "中"), object.get("a"),
                "Json 解析对象、数组、布尔、null、整数和 Unicode 转义");
        t.equal(-7L, Json.parse("-7"), "Json 解析负整数");
        t.check(Json.parse("1.5") instanceof java.math.BigDecimal,
                "Json 用 BigDecimal 保留十进制精度");

        for (String invalid : List.of(
                "{", "[1,]", "{\"a\":1,}", "{\"a\":1,\"a\":2}",
                "{\"a\":01}", "{\"a\":\"x\ny\"}", "tru", "1 2")) {
            t.throwsType(IllegalArgumentException.class, () -> Json.parse(invalid),
                    "Json 拒绝非法输入: " + invalid.replace("\n", "\\n"));
        }
        String fullWidth = new String(new char[] {0xFF11, 0xFF12, 0xFF13, 0xFF14});
        String nonAsciiEscape = "\"\\u" + fullWidth + "\"";
        t.throwsType(IllegalArgumentException.class, () -> Json.parse(nonAsciiEscape),
                "Json 的 \\u 转义只接受 ASCII 十六进制，不接受全角数字");
    }

    private void missingCopiesStartFromInitialWithoutCreatingFiles(Path directory) {
        FileStateRepository repository = new FileStateRepository(directory);
        StateRepository.LoadResult loaded = repository.load();
        t.equal(AppState.initial(), loaded.state(), "主文件与备份均不存在才得到初态");
        t.check(loaded.notice() == null, "首次初态加载无恢复提示");
        t.check(Files.notExists(directory), "仅加载不创建数据目录或状态文件");
    }

    private void codecAndFileRepositoryRoundTripReopen(Path directory) throws IOException {
        TestIds ids = new TestIds();
        FileStateRepository repository = new FileStateRepository(directory);
        OpdService service = new OpdService(repository, ids, TestKit.FIXED_SYSTEM);
        Visit a = register(service, "持久甲");
        t.check(Files.isRegularFile(directory.resolve(FileStateRepository.MAIN_FILE)),
                "第一次成功写建立主文件");
        t.check(Files.isRegularFile(directory.resolve(FileStateRepository.BACKUP_FILE)),
                "第一次成功写也建立完整备份副本");
        t.check(Files.notExists(directory.resolve(FileStateRepository.TEMP_FILE)),
                "成功原子替换后不留下主临时文件");
        t.check(Files.notExists(directory.resolve(FileStateRepository.BACKUP_FILE + ".tmp")),
                "成功原子替换后不留下备份临时文件");

        Visit b = register(service, "持久乙");
        Visit c = register(service, "持久丙");
        Visit priorityHead = register(service, "持久优先甲", LocalDate.of(1946, 1, 1));
        Visit prioritySecond = register(service, "持久优先乙", LocalDate.of(1946, 1, 1));
        checkIn(service, a);
        checkIn(service, b);
        checkIn(service, c);
        checkIn(service, priorityHead);
        checkIn(service, prioritySecond);
        String reason = "人工升级 \"复测\"\\路径\n下一行";
        service.changePriority(c.id(), true, reason, service.state().revision());
        service.hold(c.id(), service.state().revision());
        Visit d = register(service, "持久丁");
        checkIn(service, d);
        service.recall(c.id(), service.state().revision());
        service.setOperator("持久操作员", service.state().revision());
        service.advanceClock(120, service.state().revision());
        AppState snapshot = service.state();

        t.equal(List.of(
                        c.id(), a.id(), priorityHead.id(),
                        b.id(), prioritySecond.id(), d.id()),
                snapshot.finalOrder(),
                "尚未第一次呼叫时屏幕为空，持久化场景按原四类循环与基础队 suffix 升序排列");
        t.equal("持久操作员", snapshot.operator(), "持久化场景已改操作员");
        t.equal(VirtualClock.INITIAL.plusSeconds(120), snapshot.clock().now(),
                "持久化场景已快进自定义虚拟时钟");
        t.equal(VisitStatus.WAITING, visit(snapshot, c.id()).status(),
                "召回者恢复等候并保留挂起历史");
        t.check(visit(snapshot, c.id()).heldAt() != null, "heldAt 序列化工具有非空值");

        String encoded = StateCodec.encode(snapshot);
        AppState decoded = StateCodec.decode(encoded);
        t.equal(snapshot, decoded, "完整快照 JSON 往返逐字段相等");
        t.equal(encoded, StateCodec.encode(decoded), "快照 JSON 编码稳定可复现");
        InvariantChecker.requireValid(decoded);
        t.check(encoded.contains(
                        "\"clock\":{\"now\":\"2026-12-21T08:32:00+08:00\","
                                + "\"zone\":\"Asia/Shanghai\",\"offsetSeconds\":120}"),
                "快照时钟带上海偏移、秒精度与已持久化偏移量");
        t.check(encoded.contains("\"displayNumber\":\"1003\""),
                "快照包含派生显示号 1003");
        t.check(encoded.contains("\"schemaVersion\":2"),
                "快照升级为 schemaVersion 2");
        t.check(encoded.contains("\"allowedActions\":[\"CALL\",\"HOLD\","
                        + "\"CHANGE_PRIORITY\",\"RESTORE_AUTO\",\"CANCEL\"]"),
                "快照包含派生可用动作投影：最终队首 c 具有 CALL");
        t.check(encoded.contains("\"calledAt\":null")
                        && encoded.contains("\"cancelledAt\":null"),
                "快照包含显式状态机新增时间字段");
        t.check(encoded.contains("\"displayNumberBefore\":\"3003\"")
                        && encoded.contains("\"displayNumberAfter\":\"1003\""),
                "审计快照含关键号前后值");
        t.check(encoded.contains("\"queueBefore\":\"STANDARD_FIRST\"")
                        && encoded.contains("\"queueAfter\":\"PRIORITY_FIRST\""),
                "审计快照含换队前后信息");
        t.check(encoded.contains("\"reason\":\"人工升级 \\\"复测\\\"\\\\路径\\n下一行\""),
                "审计原因按去空白原文转义持久化");

        FileStateRepository secondRepository = new FileStateRepository(directory);
        StateRepository.LoadResult loaded = secondRepository.load();
        t.equal(snapshot, loaded.state(), "重开从主文件恢复完整快照");
        t.check(loaded.notice() == null, "健康主文件重开无降级提示");
        t.check(Files.notExists(directory.resolve(FileStateRepository.TEMP_FILE)),
                "重开只读，不留临时文件");

        OpdService reopened = new OpdService(secondRepository, ids, TestKit.FIXED_SYSTEM);
        t.equal(snapshot, reopened.state(), "新服务实例重开恢复全部业务字段");
        t.check(reopened.loadNotice() == null, "健康重开无恢复通知");
        t.equal(snapshot.clock().now(), reopened.state().clock().now(), "重开保留虚拟时钟");
        t.equal(snapshot.nextSuffix(), reopened.state().nextSuffix(), "重开保留统一后缀计数");
        t.equal(snapshot.queues(), reopened.state().queues(), "重开保留四队完整顺序");
        t.equal(snapshot.finalOrder(), reopened.state().finalOrder(), "重开保留最终队列历史顺序");
        t.equal(snapshot.audit(), reopened.state().audit(), "重开保留全部审计与原因");
        t.equal(AuditAction.CHANGE_PRIORITY,
                reopened.state().audit().stream()
                        .filter(entry -> entry.action() == AuditAction.CHANGE_PRIORITY)
                        .findFirst().orElseThrow().action(),
                "重开保留人工改级审计动作");

        Visit head = visit(snapshot, snapshot.finalOrder().get(0));
        AppState afterCall = reopened.call(head.id(), snapshot.revision());
        t.equal(snapshot.revision() + 1, afterCall.revision(), "重开后叫号正常推进 revision");
        t.equal("持久操作员", lastAudit(afterCall).operator(),
                "重开后新审计使用已恢复的操作员标签");
        t.equal(VirtualClock.INITIAL.plusSeconds(120), lastAudit(afterCall).at(),
                "重开后新审计使用已恢复的虚拟时钟");
        t.equal(StateCodec.encode(snapshot),
                Files.readString(directory.resolve(FileStateRepository.BACKUP_FILE),
                        StandardCharsets.UTF_8),
                "重开后叫号成功保存，备份是重开前的完整主快照");
        AppState afterStart = reopened.startConsultation(head.id(), afterCall.revision());
        AppState afterReopen = reopened.complete(head.id(), afterStart.revision());
        t.equal(StateCodec.encode(afterStart),
                Files.readString(directory.resolve(FileStateRepository.BACKUP_FILE),
                        StandardCharsets.UTF_8),
                "连续成功保存时备份始终是上一份完整主快照");
        t.equal(afterReopen, StateCodec.decode(
                        Files.readString(directory.resolve(FileStateRepository.MAIN_FILE),
                                StandardCharsets.UTF_8)),
                "重开后新写主文件完整可解码");
        t.check(visit(afterReopen, head.id()).actualStartAt() != null,
                "重开后开始接诊写入的时间在完成时保留");
        t.equal(VisitStatus.COMPLETED, visit(afterReopen, head.id()).status(),
                "重开后叫号→开始→完成流程完整持久化");
        t.equal(afterReopen, new FileStateRepository(directory).load().state(),
                "再次重开恢复重开后的新状态");
    }

    private void legacyPatientIdsAreRenumberedOnLoad(Path directory) throws IOException {
        AppState current = DemoFixture.example();
        Map<String, String> legacyIds = new LinkedHashMap<>();
        List<Patient> legacyPatients = new ArrayList<>();
        for (int index = 0; index < current.patients().size(); index++) {
            Patient patient = current.patients().get(index);
            String legacyId = String.format(Locale.ROOT, "p-example-%02d", index + 1);
            legacyIds.put(patient.id(), legacyId);
            legacyPatients.add(new Patient(
                    legacyId, patient.name(), patient.sex(), patient.birthDate()));
        }
        List<Visit> legacyVisits = new ArrayList<>();
        for (Visit visit : current.visits()) {
            legacyVisits.add(visit.withPatientId(legacyIds.get(visit.patientId())));
        }
        AppState legacy = current.withData(
                current.nextSuffix(), legacyPatients, legacyVisits,
                current.queues(), current.finalOrder(), current.audit());
        InvariantChecker.requireValid(legacy);
        String legacyJson = StateCodec.encode(legacy);
        Files.createDirectories(directory);
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, legacyJson, StandardCharsets.UTF_8);
        Files.writeString(backup, legacyJson, StandardCharsets.UTF_8);

        StateRepository.LoadResult loaded = new FileStateRepository(directory).load();
        t.equal(current, loaded.state(),
                "旧 p-example 患者ID加载时按患者顺序统一重编为 P0001…，姓名/就诊/队列/审计不变");
        t.equal("P0013", loaded.state().visits().stream()
                        .filter(visit -> visit.id().equals("v-example-13"))
                        .findFirst().orElseThrow().patientId(),
                "重编患者ID同步更新就诊的 patientId 引用");
        t.check(loaded.notice() != null
                        && loaded.notice().contains("患者ID")
                        && loaded.notice().contains("P0001"),
                "旧患者ID加载归一给出提示");
        t.equal(legacyJson, Files.readString(main, StandardCharsets.UTF_8),
                "仅加载不改写磁盘上的旧患者ID");

        OpdService service = new OpdService(new FileStateRepository(directory), new TestIds(), TestKit.FIXED_SYSTEM);
        t.equal(current, service.state(), "服务构造加载后内存中已是重编后的患者ID");
        AppState saved = service.advanceClock(1, service.state().revision());
        String persisted = Files.readString(main, StandardCharsets.UTF_8);
        t.check(persisted.contains("\"P0013\"") && !persisted.contains("p-example-"),
                "下一次成功保存把新患者ID写回主文件");
        StateRepository.LoadResult reloaded = new FileStateRepository(directory).load();
        t.check(reloaded.notice() == null, "写回新患者ID后再次加载不再提示迁移");
        t.equal(saved, reloaded.state(), "写回重编患者ID后重开完整状态一致");
    }

    private void legacySnapshotIsResortedInMemoryAndPersistedOnNextWrite(Path directory) throws IOException {
        // 已批准的旧数据策略：v1 位次驱动快照不迁移，整组归档后以空初态启动。
        String legacyMain = "{\"schemaVersion\":1,\"marker\":\"legacy-main\"}";
        String legacyBackup = "{\"schemaVersion\":1,\"marker\":\"legacy-backup\"}";
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(FileStateRepository.MAIN_FILE), legacyMain,
                StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(FileStateRepository.BACKUP_FILE), legacyBackup,
                StandardCharsets.UTF_8);

        FileStateRepository repository = new FileStateRepository(directory);
        OpdService service = new OpdService(repository, new TestIds(), TestKit.FIXED_SYSTEM);
        t.equal(AppState.initial(), service.state(),
                "旧版 schemaVersion=1 数据不沿用，服务从当前 schema 的空初态启动");
        t.check(service.loadNotice() != null && service.loadNotice().contains("旧版"),
                "旧数据归档给出明确提示");
        Path archive = directory.resolve("legacy-v1");
        t.equal(legacyMain, Files.readString(archive.resolve(FileStateRepository.MAIN_FILE),
                StandardCharsets.UTF_8), "旧主文件完整移入归档目录，不删除");
        t.equal(legacyBackup, Files.readString(archive.resolve(FileStateRepository.BACKUP_FILE),
                StandardCharsets.UTF_8), "旧备份文件完整移入归档目录，不删除");
        t.check(Files.notExists(directory.resolve(FileStateRepository.MAIN_FILE))
                        && Files.notExists(directory.resolve(FileStateRepository.BACKUP_FILE)),
                "归档后原位置没有 v1 文件");

        AppState next = service.advanceClock(1, 0);
        t.equal(1, next.revision(), "归档后新初态可以继续写");
        t.equal(next, new FileStateRepository(directory).load().state(),
                "新写入的是当前 schema 快照，重开一致");
        t.equal(legacyMain, Files.readString(archive.resolve(FileStateRepository.MAIN_FILE),
                StandardCharsets.UTF_8), "新写入不会覆盖归档的旧主文件");
    }

    private void codecRoundTripsHistoricalAndBceClockOffsets(Path directory) throws IOException {
        TestIds ids = new TestIds();
        FileStateRepository repository = new FileStateRepository(directory);
        OpdService service = new OpdService(repository, ids, TestKit.FIXED_SYSTEM);
        ZonedDateTime historical = ZonedDateTime.of(
                1900, 1, 1, 8, 30, 0, 0, ZoneOffset.ofHours(8));
        AppState withHistorical = service.setClock(historical, service.state().revision());
        String historicalJson = StateCodec.encode(withHistorical);
        t.check(historicalJson.contains("1900-01-01T08:35:43+08:05:43"),
                "历史上海 LMT 偏移按秒完整编码: " + historicalJson);
        t.equal(withHistorical, StateCodec.decode(historicalJson),
                "1900 年历史偏移快照 JSON 往返逐字段一致");
        AppState loadedHistorical = new FileStateRepository(directory).load().state();
        t.equal(withHistorical, loadedHistorical,
                "1900 年历史偏移写入文件后重开仍与内存一致");

        ZonedDateTime bce = ZonedDateTime.of(
                -1, 1, 1, 8, 30, 0, 0, ZoneOffset.ofHours(8));
        AppState withBce = service.setClock(bce, service.state().revision());
        String bceJson = StateCodec.encode(withBce);
        t.check(bceJson.contains("\"now\":\"-0001-01-01T"),
                "公元前年份按真实纪元编码: " + bceJson);
        t.equal(withBce, StateCodec.decode(bceJson),
                "公元前虚拟时刻 JSON 往返保持年份与瞬时");
        t.equal(withBce, new FileStateRepository(directory).load().state(),
                "公元前虚拟时刻写入文件后重开仍与内存一致");
    }

    private void corruptMainFallsBackToBackupAndRecovers(Path directory) throws IOException {
        TestIds ids = new TestIds();
        FileStateRepository repository = new FileStateRepository(directory);
        OpdService service = new OpdService(repository, ids, TestKit.FIXED_SYSTEM);
        Visit a = register(service, "备份甲");
        register(service, "备份乙");
        AppState lastGood = service.state();
        checkIn(service, a);
        AppState latest = service.state();
        t.check(!lastGood.equals(latest), "备份场景最新状态与上一份不同");

        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        t.equal(StateCodec.encode(lastGood), Files.readString(backup, StandardCharsets.UTF_8),
                "最新保存前的上一份主文件成为备份");
        byte[] knownGoodBackup = Files.readAllBytes(backup);
        Files.writeString(main, "{\"broken\": ", StandardCharsets.UTF_8);
        byte[] corruptMain = Files.readAllBytes(main);

        FileStateRepository recoveringRepository = new FileStateRepository(directory);
        StateRepository.LoadResult recovered = recoveringRepository.load();
        t.equal(lastGood, recovered.state(), "主文件损坏时从备份恢复上一份完整快照");
        t.check(recovered.notice() != null && recovered.notice().contains("备份"),
                "备份恢复返回明确提示");
        t.check(Arrays.equals(corruptMain, Files.readAllBytes(main)),
                "只读降级不改写损坏的主文件");
        t.equal(StateCodec.encode(lastGood), Files.readString(backup, StandardCharsets.UTF_8),
                "备份恢复不改写备份");

        OpdService recoveredService = new OpdService(
                recoveringRepository, ids, TestKit.FIXED_SYSTEM);
        t.equal(recovered.notice(), recoveredService.loadNotice(), "服务保留恢复提示");
        Visit c = register(recoveredService, "恢复后新增");
        AppState afterRecovery = recoveredService.state();
        t.equal(lastGood.revision() + 1, afterRecovery.revision(),
                "恢复后可在备份版本上继续提交一次");
        t.equal(lastGood.visits().size() + 1, afterRecovery.visits().size(),
                "恢复后的新登记基于备份快照而非损坏主文件");
        t.check(afterRecovery.visits().stream().anyMatch(v -> v.id().equals(c.id())),
                "恢复后新增就诊存在");
        t.check(Arrays.equals(knownGoodBackup, Files.readAllBytes(backup)),
                "从备份恢复后的成功保存不以损坏主文件覆盖已知良好备份");
        t.equal(afterRecovery, StateCodec.decode(Files.readString(main, StandardCharsets.UTF_8)),
                "恢复后的成功保存原子替换出新的健康主文件");
        StateRepository.LoadResult healthy = new FileStateRepository(directory).load();
        t.equal(afterRecovery, healthy.state(), "恢复后重开读取健康主文件的新状态");
        t.check(healthy.notice() == null, "恢复成功后再次重开无降级提示");

        Files.delete(main);
        StateRepository.LoadResult mainMissing = new FileStateRepository(directory).load();
        t.equal(lastGood, mainMissing.state(), "主文件缺失但备份良好时读取备份");
        t.check(mainMissing.notice() != null && mainMissing.notice().contains("缺失"),
                "主文件缺失也给出恢复提示");
    }

    private void failedFileWriteKeepsMainBackupAndMemory(Path directory) throws IOException {
        TestIds ids = new TestIds();
        FileStateRepository repository = new FileStateRepository(directory);
        OpdService service = new OpdService(repository, ids, TestKit.FIXED_SYSTEM);
        register(service, "失败注入甲");
        AppState before = service.state();
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        byte[] mainBefore = Files.readAllBytes(main);
        byte[] backupBefore = Files.readAllBytes(backup);

        Path blockedTemp = directory.resolve(FileStateRepository.TEMP_FILE);
        Files.createDirectory(blockedTemp);
        t.throwsType(StateStoreException.class,
                () -> service.advanceClock(1, before.revision()),
                "写临时文件失败向上报告保存失败");
        t.equal(before, service.state(), "文件保存失败不发布内存状态");
        t.equal(before.revision(), service.state().revision(), "文件保存失败不推进 revision");
        t.check(Arrays.equals(mainBefore, Files.readAllBytes(main)),
                "写失败保留旧主文件字节不变");
        t.check(Arrays.equals(backupBefore, Files.readAllBytes(backup)),
                "写失败保留旧备份字节不变");
        t.check(Files.isDirectory(blockedTemp), "失败清理不删除非本仓储创建的同名目录");

        Files.delete(blockedTemp);
        AppState after = service.advanceClock(1, before.revision());
        t.equal(before.revision() + 1, after.revision(),
                "故障排除后以相同 expectedRevision 重试成功");
        t.equal(before.clock().now().plusSeconds(1), after.clock().now(),
                "重试只应用一次命令");
        t.equal(after, StateCodec.decode(Files.readString(main, StandardCharsets.UTF_8)),
                "重试成功的主文件为最新完整快照");
        t.equal(StateCodec.encode(before), Files.readString(backup, StandardCharsets.UTF_8),
                "重试成功后备份为上一份完整快照");
        t.check(Files.notExists(directory.resolve(FileStateRepository.TEMP_FILE)),
                "重试成功后不残留主临时文件");
    }

    private void bothCopiesUnusableRefuseWrites(Path directory) throws IOException {
        TestIds ids = new TestIds();
        FileStateRepository seedRepository = new FileStateRepository(directory);
        OpdService seedService = new OpdService(seedRepository, ids, TestKit.FIXED_SYSTEM);
        register(seedService, "双坏甲");
        Path main = directory.resolve(FileStateRepository.MAIN_FILE);
        Path backup = directory.resolve(FileStateRepository.BACKUP_FILE);
        Files.writeString(main, "broken main", StandardCharsets.UTF_8);
        Files.writeString(backup, "broken backup", StandardCharsets.UTF_8);
        byte[] mainBefore = Files.readAllBytes(main);
        byte[] backupBefore = Files.readAllBytes(backup);

        FileStateRepository broken = new FileStateRepository(directory);
        t.throwsType(StateStoreException.class, broken::load, "主文件与备份均坏时拒绝加载");
        t.check(Arrays.equals(mainBefore, Files.readAllBytes(main))
                        && Arrays.equals(backupBefore, Files.readAllBytes(backup)),
                "双坏加载失败不覆盖任何文件");
        t.throwsType(StateStoreException.class,
                () -> broken.save(AppState.initial()),
                "双坏仓储拒绝写入，即使调用者直接要求保存初态");
        t.check(Arrays.equals(mainBefore, Files.readAllBytes(main))
                        && Arrays.equals(backupBefore, Files.readAllBytes(backup)),
                "双坏拒绝写入后主文件和备份字节仍不变");
        t.throwsType(StateStoreException.class,
        () -> new OpdService(new FileStateRepository(directory), ids, TestKit.FIXED_SYSTEM),
                "主备均坏时服务拒绝带病启动");
        t.check(Arrays.equals(mainBefore, Files.readAllBytes(main))
                        && Arrays.equals(backupBefore, Files.readAllBytes(backup)),
                "服务启动失败也不覆盖坏文件");
    }

    private static Visit register(OpdService service, String name) {
        return register(service, name, LocalDate.of(1990, 1, 1));
    }

    private static Visit register(OpdService service, String name, LocalDate birthDate) {
        AppState before = service.state();
        AppState after = service.register(
                null,
                new OpdService.NewPatient(name, Sex.UNSPECIFIED, birthDate),
                null,
                before.revision());
        return after.visits().get(after.visits().size() - 1);
    }

    private static void checkIn(OpdService service, Visit visit) {
        service.checkIn(visit.id(), service.state().revision());
    }

    private static Visit visit(AppState state, String visitId) {
        return state.visits().stream()
                .filter(item -> item.id().equals(visitId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到测试就诊: " + visitId));
    }

    private static opd.domain.model.AuditEntry lastAudit(AppState state) {
        return state.audit().get(state.audit().size() - 1);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castObject(Object value) {
        return (Map<String, Object>) value;
    }

    private static void cleanup(Path root) {
        if (root == null || Files.notExists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static final class TestIds implements IdGenerator {
        private int next = 1;

        @Override
        public String next(String prefix) {
            return String.format(Locale.ROOT, "%s-persist-%03d", prefix, next++);
        }
    }
}
