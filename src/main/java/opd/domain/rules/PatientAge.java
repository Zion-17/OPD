package opd.domain.rules;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 页面展示用的周岁。年龄不是持久化字段：它随当前虚拟日期变化，不参与资格判定。
 */
public final class PatientAge {
    private PatientAge() {
    }

    /**
     * 返回 asOfDate 当天的周岁；日期早于出生日期或遇到尚未规定的 2 月 29 日口径时返回 null，
     * 让页面显示“—”，不替业务猜测。
     */
    public static Integer completedYears(LocalDate birthDate, LocalDate asOfDate) {
        Objects.requireNonNull(birthDate, "birthDate");
        Objects.requireNonNull(asOfDate, "asOfDate");
        if (asOfDate.isBefore(birthDate)) {
            return null;
        }
        boolean leapDayBirth = birthDate.getMonthValue() == 2 && birthDate.getDayOfMonth() == 29;
        if (leapDayBirth && !asOfDate.isLeapYear()
                && asOfDate.getMonthValue() == 2 && asOfDate.getDayOfMonth() == 28) {
            return null;
        }
        int years = asOfDate.getYear() - birthDate.getYear();
        if (asOfDate.isBefore(birthDate.plusYears(years))) {
            years--;
        }
        return years;
    }
}
