package opd.domain.rules;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import opd.domain.model.Patient;

/**
 * 新患者的顺序编号：P0001、P0002……（至少 4 位，超过 9999 自然增位）。
 *
 * <p>编号由现有患者ID推导，不新增持久化计数器：已有患者的编号决定下一个最大值加一。
 * 固定示例与旧版 p-example-XX / p-UUID 数据在加载时由 {@code StateCodec} 按患者顺序统一重编为
 * P0001…；失败挂号不占用编号，显式重置后重新从 P0001 开始。</p>
 */
public final class PatientNumbering {
    public static final String PREFIX = "P";
    private static final int MIN_DIGITS = 4;

    private PatientNumbering() {
    }

    public static String format(long sequence) {
        if (sequence < 1) {
            throw new IllegalArgumentException("患者编号必须为正整数");
        }
        String digits = Long.toString(sequence);
        return PREFIX + (digits.length() >= MIN_DIGITS
                ? digits
                : "0".repeat(MIN_DIGITS - digits.length()) + digits);
    }

    /**
     * 返回当前患者列表之后的下一个可用患者ID，不修改任何状态。
     */
    public static String next(Collection<Patient> patients) {
        Objects.requireNonNull(patients, "patients");
        Set<String> ids = new HashSet<>();
        long max = 0;
        for (Patient patient : patients) {
            Objects.requireNonNull(patient, "patient");
            ids.add(patient.id());
            Long sequence = sequenceOf(patient.id());
            if (sequence != null && sequence > max) {
                max = sequence;
            }
        }
        if (max == Long.MAX_VALUE) {
            throw new IllegalStateException("患者编号已用尽");
        }
        long candidate = max + 1;
        while (ids.contains(format(candidate))) {
            candidate++;
        }
        return format(candidate);
    }

    /**
     * 是否所有患者ID都已经是 P + 至少 4 位数字的当前格式。
     * 加载旧数据时只要有一个不是，就按患者列表顺序把全部患者重编为 P0001…（就诊引用同步更新）。
     */
    public static boolean allCurrentFormat(Collection<Patient> patients) {
        Objects.requireNonNull(patients, "patients");
        for (Patient patient : patients) {
            Objects.requireNonNull(patient, "patient");
            if (!isCurrentFormat(patient.id())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isCurrentFormat(String id) {
        if (id == null || !id.startsWith(PREFIX) || id.length() < PREFIX.length() + MIN_DIGITS) {
            return false;
        }
        String digits = id.substring(PREFIX.length());
        for (int index = 0; index < digits.length(); index++) {
            char value = digits.charAt(index);
            if (value < '0' || value > '9') {
                return false;
            }
        }
        try {
            Long.parseLong(digits);
            return true;
        } catch (NumberFormatException outOfRange) {
            return false;
        }
    }

    private static Long sequenceOf(String id) {
        if (id == null || !id.startsWith(PREFIX) || id.length() <= PREFIX.length()) {
            return null;
        }
        String digits = id.substring(PREFIX.length());
        for (int index = 0; index < digits.length(); index++) {
            char value = digits.charAt(index);
            if (value < '0' || value > '9') {
                return null;
            }
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException outOfRange) {
            return null;
        }
    }
}
