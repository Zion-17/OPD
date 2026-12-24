package opd.domain.model;

import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 一次挂号就诊。
 *
 * <p>状态与时间戳由显式动作写入：{@code actualStartAt} 只在“开始接诊”时记录，
 * 叫号、过号、退回候诊、退号都不会产生或清除它。</p>
 */
public record Visit(
        String id,
        String patientId,
        long suffix,
        boolean autoPriority,
        Boolean manualPriorityOverride,
        boolean autoReturn,
        VisitStatus status,
        ZonedDateTime registeredAt,
        ZonedDateTime plannedAt,
        ZonedDateTime checkedInAt,
        ZonedDateTime heldAt,
        ZonedDateTime calledAt,
        ZonedDateTime actualStartAt,
        ZonedDateTime completedAt,
        ZonedDateTime cancelledAt
) {
    public Visit {
        id = requiredText(id, "id");
        patientId = requiredText(patientId, "patientId");
        if (suffix < 1) {
            throw new IllegalArgumentException("suffix 必须为正整数");
        }
        Objects.requireNonNull(status, "status");
        registeredAt = inShanghai(Objects.requireNonNull(registeredAt, "registeredAt"));
        plannedAt = inShanghai(plannedAt);
        checkedInAt = inShanghai(checkedInAt);
        heldAt = inShanghai(heldAt);
        calledAt = inShanghai(calledAt);
        actualStartAt = inShanghai(actualStartAt);
        completedAt = inShanghai(completedAt);
        cancelledAt = inShanghai(cancelledAt);
    }

    /** 旧版构造签名：新增的 calledAt / cancelledAt 默认空。 */
    public Visit(
            String id,
            String patientId,
            long suffix,
            boolean autoPriority,
            Boolean manualPriorityOverride,
            boolean autoReturn,
            VisitStatus status,
            ZonedDateTime registeredAt,
            ZonedDateTime plannedAt,
            ZonedDateTime checkedInAt,
            ZonedDateTime heldAt,
            ZonedDateTime actualStartAt,
            ZonedDateTime completedAt
    ) {
        this(id, patientId, suffix, autoPriority, manualPriorityOverride, autoReturn,
                status, registeredAt, plannedAt, checkedInAt, heldAt, null,
                actualStartAt, completedAt, null);
    }

    /** 旧数据迁移患者ID时同步更新引用，其余事实原样保留。 */
    public Visit withPatientId(String value) {
        return new Visit(id, value, suffix, autoPriority, manualPriorityOverride, autoReturn,
                status, registeredAt, plannedAt, checkedInAt, heldAt, calledAt, actualStartAt,
                completedAt, cancelledAt);
    }

    public boolean effectivePriority() {
        return manualPriorityOverride != null ? manualPriorityOverride : autoPriority;
    }

    public QueueCategory category() {
        return QueueCategory.of(effectivePriority(), autoReturn);
    }

    private static String requiredText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }

    private static ZonedDateTime inShanghai(ZonedDateTime time) {
        return time == null
                ? null
                : time.withZoneSameInstant(VirtualClock.ZONE).truncatedTo(ChronoUnit.SECONDS);
    }
}
