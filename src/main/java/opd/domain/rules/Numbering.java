package opd.domain.rules;

import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.Objects;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;

public final class Numbering {
    private static final int MIN_SUFFIX_DIGITS = 3;

    private Numbering() {
    }

    /**
     * The returned counter replaces the caller's value only after registration succeeds.
     */
    public record Issued(Visit visit, long nextSuffix) {
    }

    public static Issued register(
            String visitId,
            Patient patient,
            long nextSuffix,
            ZonedDateTime registeredAt,
            ZonedDateTime plannedAt,
            Collection<ZonedDateTime> priorActualStarts
    ) {
        Objects.requireNonNull(visitId, "visitId");
        Objects.requireNonNull(patient, "patient");
        Objects.requireNonNull(registeredAt, "registeredAt");
        Objects.requireNonNull(priorActualStarts, "priorActualStarts");
        if (nextSuffix < 1 || nextSuffix == Long.MAX_VALUE) {
            throw new IllegalArgumentException("nextSuffix 超出可分配范围");
        }

        ZonedDateTime at = registeredAt.withZoneSameInstant(VirtualClock.ZONE);
        boolean autoPriority = AgePriorityPolicy.isPriority(patient.birthDate(), at.toLocalDate());
        boolean autoReturn = ReturnVisitPolicy.isReturnVisit(priorActualStarts, at);
        Visit visit = new Visit(
                visitId,
                patient.id(),
                nextSuffix,
                autoPriority,
                null,
                autoReturn,
                VisitStatus.PENDING_CHECK_IN,
                at,
                plannedAt,
                null,
                null,
                null,
                null
        );
        return new Issued(visit, nextSuffix + 1);
    }

    public static String formatSuffix(long suffix) {
        if (suffix < 1) {
            throw new IllegalArgumentException("suffix 必须为正整数");
        }
        String digits = Long.toString(suffix);
        return digits.length() >= MIN_SUFFIX_DIGITS
                ? digits
                : "0".repeat(MIN_SUFFIX_DIGITS - digits.length()) + digits;
    }

    public static String displayNumber(long suffix, QueueCategory category) {
        Objects.requireNonNull(category, "category");
        return Integer.toString(category.prefix()) + formatSuffix(suffix);
    }
}
