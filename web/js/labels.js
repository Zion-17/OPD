export const CATEGORY_LABELS = Object.freeze({
    PRIORITY_FIRST: "优（优先初诊）",
    STANDARD_FIRST: "普（普通初诊）",
    PRIORITY_RETURN: "优回（优先回诊）",
    STANDARD_RETURN: "回（普通回诊）",
});

export const STATUS_LABELS = Object.freeze({
    PENDING_CHECK_IN: "待签到",
    WAITING: "等候",
    CALLED: "呼叫中",
    IN_CONSULTATION: "就诊中",
    SUSPENDED: "已挂起",
    ABSENT: "已过号",
    CANCELLED: "已取消",
    COMPLETED: "诊结",
});

export const ACTION_LABELS = Object.freeze({
    REGISTER: "挂号",
    CHECK_IN: "签到",
    CALL: "呼叫",
    RE_CALL: "重呼",
    START_CONSULTATION: "开始接诊",
    NO_SHOW: "过号",
    REQUEUE: "恢复候诊",
    HOLD: "挂起",
    RECALL: "召回",
    CHANGE_PRIORITY: "人工改优先标记",
    RESTORE_AUTO: "恢复自动标记",
    CANCEL: "退号",
    COMPLETE: "诊结",
});

export function categoryLabel(code) {
    return CATEGORY_LABELS[code] ?? code ?? "—";
}

export function statusLabel(code) {
    return code == null ? "—" : (STATUS_LABELS[code] ?? code);
}

export function actionLabel(code) {
    return ACTION_LABELS[code] ?? code ?? "—";
}

export function formatTime(iso) {
    return iso == null ? "—" : iso.replace("T", " ");
}

/**
 * 屏幕前两位的业务投影（仅用于显示，不替代服务端 allowedActions）：
 * - 第一次呼叫前屏幕为空；
 * - 接诊位有人时：第一位为 CALLED/IN_CONSULTATION，第二位为等候队首（准备）；
 * - 接诊位暂时无人但已呼叫过：等候队首两位占据屏幕（均显示准备）。
 */
export function screenState(state) {
    const active = state.visits.find((visit) =>
        visit.status === "CALLED" || visit.status === "IN_CONSULTATION") ?? null;
    const started = state.visits.some((visit) =>
        visit.calledAt != null || visit.status === "CALLED" || visit.status === "IN_CONSULTATION");
    const visitsById = new Map(state.visits.map((visit) => [visit.id, visit]));
    const order = state.finalOrder;
    let waitingIds = [];
    if (started && order.length > 0) {
        waitingIds = order.slice(0, active ? 1 : 2);
    }
    const first = active ?? (started && order.length > 0 ? visitsById.get(order[0]) : null);
    const second = active
        ? (order.length > 0 ? visitsById.get(order[0]) : null)
        : (started && order.length > 1 ? visitsById.get(order[1]) : null);
    return {
        active,
        started,
        waitingIds,
        first,
        second,
        firstIsWaiting: !active && first != null,
    };
}

export function registrationExplanation(visit) {
    const reasons = [];
    if (visit.autoPriority) {
        reasons.push("挂号当天已满 80 周岁，自动优先标记");
    }
    if (visit.autoReturn) {
        reasons.push("24 小时内存在实际开始接诊记录，自动回诊");
    }
    if (reasons.length === 0) {
        reasons.push("未触发自动优先标记或自动回诊，按普通初诊取号");
    }
    return `${visit.displayNumber} ${statusLabel(visit.status)}：${reasons.join("；")}。`;
}
