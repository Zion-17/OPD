package opd.domain.rules;

import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.Objects;

public final class ReturnVisitPolicy {
    private static final long LOOKBACK_HOURS = 24;

    private ReturnVisitPolicy() {
    }

    /**
     * @param priorActualStarts the same patient's recorded actual consultation start times
     * @param registeredAt      the new visit's registration time T
     */
    public static boolean isReturnVisit(
            Collection<ZonedDateTime> priorActualStarts,
            ZonedDateTime registeredAt
    ) {
        Objects.requireNonNull(priorActualStarts, "priorActualStarts");
        Objects.requireNonNull(registeredAt, "registeredAt");

        ZonedDateTime windowStart = registeredAt.minusHours(LOOKBACK_HOURS);
        for (ZonedDateTime actualStart : priorActualStarts) {
            Objects.requireNonNull(actualStart, "priorActualStarts 不能包含 null");
            if (!actualStart.isBefore(windowStart) && actualStart.isBefore(registeredAt)) {
                return true;
            }
        }
        return false;
    }
}
