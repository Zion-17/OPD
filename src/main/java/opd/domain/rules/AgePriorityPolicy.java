package opd.domain.rules;

import java.time.LocalDate;
import java.util.Objects;

public final class AgePriorityPolicy {
    private static final int PRIORITY_AGE_YEARS = 80;

    private AgePriorityPolicy() {
    }

    public static boolean isPriority(LocalDate birthDate, LocalDate registrationDate) {
        Objects.requireNonNull(birthDate, "birthDate");
        Objects.requireNonNull(registrationDate, "registrationDate");
        if (registrationDate.isBefore(birthDate)) {
            throw new IllegalArgumentException(
                    "出生日期不能晚于挂号日期（" + registrationDate + "）");
        }

        LocalDate threshold = birthDate.plusYears(PRIORITY_AGE_YEARS);
        boolean leapDayBirth = birthDate.getMonthValue() == 2 && birthDate.getDayOfMonth() == 29;
        boolean foldedThreshold = threshold.getMonthValue() == 2 && threshold.getDayOfMonth() == 28;
        // The project has not chosen Feb 28 or Mar 1 for this one ambiguous day.
        if (leapDayBirth && foldedThreshold && registrationDate.equals(threshold)) {
            throw new IllegalArgumentException("2月29日出生者在非闰年的满80周岁认定尚未规定");
        }
        return !registrationDate.isBefore(threshold);
    }
}
