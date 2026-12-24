package opd.domain.model;

/**
 * 就诊过程状态。状态只由显式动作推进，候诊位次不再反推状态。
 * 队列里只可能有 WAITING；CALLED/IN_CONSULTATION 占用唯一的接诊位。
 */
public enum VisitStatus {
    PENDING_CHECK_IN,
    WAITING,
    CALLED,
    IN_CONSULTATION,
    SUSPENDED,
    ABSENT,
    CANCELLED,
    COMPLETED;

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELLED;
    }

    public boolean inConsultationSlot() {
        return this == CALLED || this == IN_CONSULTATION;
    }
}
