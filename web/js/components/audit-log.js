import { el, empty, renderInto } from "../dom.js";
import {
    actionLabel,
    categoryLabel,
    formatTime,
    statusLabel,
} from "../labels.js";

function queueLabel(category) {
    return category == null ? "不在类别队" : categoryLabel(category);
}

export function renderAuditLog(container, state) {
    if (state.audit.length === 0) {
        renderInto(container, empty(
            "暂无操作流水。",
            "成功挂号、签到、呼叫、重呼、开始接诊、过号、恢复候诊、挂起、召回、改级、恢复自动、退号或诊结都会在此追加记录；失败的动作不写入。调钟、操作员、示例与重置不追加业务审计。",
        ));
        return;
    }
    const names = new Map(state.patients.map((patient) => [patient.id, patient.name]));
    const visits = new Map(state.visits.map((visit) => [visit.id, visit]));
    const entries = state.audit.map((entry) => {
        const visit = visits.get(entry.visitId);
        const name = visit ? (names.get(visit.patientId) ?? "") : "";
        return el("li", { class: "audit-entry" },
            el("div", { class: "audit-main" },
                el("span", { class: "audit-seq" }, String(entry.seq).padStart(2, "0")),
                el("time", { class: "audit-time", datetime: entry.at }, formatTime(entry.at)),
                el("span", { class: "audit-action" }, actionLabel(entry.action)),
                el("span", { class: "audit-object" },
                    el("strong", { class: "number" },
                        `${entry.displayNumberBefore} → ${entry.displayNumberAfter}`),
                    name ? ` · ${name}` : "",
                    ` · ${entry.operator}`),
            ),
            el("div", { class: "audit-detail" },
                el("span", {},
                    `类别 ${categoryLabel(entry.categoryBefore)} → ${categoryLabel(entry.categoryAfter)}`),
                el("span", {},
                    `状态 ${statusLabel(entry.statusBefore)} → ${statusLabel(entry.statusAfter)}`),
                el("span", {},
                    `队列 ${queueLabel(entry.queueBefore)} → ${queueLabel(entry.queueAfter)}`),
                entry.reason
                    ? el("span", { class: "audit-reason" }, `原因：${entry.reason}`)
                    : null,
            ),
        );
    });
    renderInto(container, el("ol", { class: "audit-list", "aria-label": "操作审计流水" }, entries));
    container.scrollTop = container.scrollHeight;
}
