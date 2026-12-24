package opd.domain.model;

import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

public record AuditEntry(
        long seq,
        ZonedDateTime at,
        String operator,
        AuditAction action,
        String visitId,
        String displayNumberBefore,
        String displayNumberAfter,
        QueueCategory categoryBefore,
        QueueCategory categoryAfter,
        VisitStatus statusBefore,
        VisitStatus statusAfter,
        String reason,
        QueueCategory queueBefore,
        QueueCategory queueAfter
) {
    public AuditEntry {
        if (seq < 1) {
            throw new IllegalArgumentException("seq 必须为正整数");
        }
        at = Objects.requireNonNull(at, "at")
                .withZoneSameInstant(VirtualClock.ZONE)
                .truncatedTo(ChronoUnit.SECONDS);
        if (operator == null || operator.isBlank()) {
            throw new IllegalArgumentException("operator 不能为空");
        }
        Objects.requireNonNull(action, "action");
        if (visitId == null || visitId.isBlank()) {
            throw new IllegalArgumentException("visitId 不能为空");
        }
        if (displayNumberBefore == null || displayNumberBefore.isBlank()
                || displayNumberAfter == null || displayNumberAfter.isBlank()) {
            throw new IllegalArgumentException("显示号前后值不能为空");
        }
        Objects.requireNonNull(categoryBefore, "categoryBefore");
        Objects.requireNonNull(categoryAfter, "categoryAfter");
        Objects.requireNonNull(statusAfter, "statusAfter");
        if (action != AuditAction.REGISTER) {
            Objects.requireNonNull(statusBefore, "statusBefore");
        } else if (statusBefore != null) {
            throw new IllegalArgumentException("REGISTER 的 statusBefore 必须为空");
        }
        if (reason != null) {
            reason = stripWhitespace(reason);
            if (reason.isEmpty()) {
                reason = null;
            }
        }
        if ((action == AuditAction.CHANGE_PRIORITY || action == AuditAction.RESTORE_AUTO)
                && reason == null) {
            throw new IllegalArgumentException("人工改级与恢复自动必须留原因");
        }
    }

    private static String stripWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end) {
            int codePoint = value.codePointAt(start);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = value.codePointBefore(end);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        return value.substring(start, end);
    }
}
