package opd.application;

/**
 * 就诊等内部主键的可注入生成器；新患者ID改由 {@code PatientNumbering} 按顺序生成。
 */
@FunctionalInterface
public interface IdGenerator {
    String next(String prefix);
}
