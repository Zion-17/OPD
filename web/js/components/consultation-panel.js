import { el, renderInto } from "../dom.js";
import { categoryLabel, formatTime, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

function patientOf(state, visit) {
    return state.patients.find((patient) => patient.id === visit.patientId);
}

function patientName(state, visit) {
    return patientOf(state, visit)?.name ?? visit.patientId;
}

/**
 * 当前接诊区：全系统只有一个接诊位（已呼叫 / 就诊中）。
 * 空闲时只提示下一位候选；是否可呼叫完全由服务端 allowedActions 决定。
 */
export function renderConsultationPanel(container, state, actions) {
    const current = state.visits.find((visit) =>
        visit.status === "CALLED" || visit.status === "IN_CONSULTATION");
    if (!current) {
        const nextId = state.finalOrder[0];
        const next = state.visits.find((visit) => visit.id === nextId);
        if (!next) {
            renderInto(container, el("section", { class: "consult-card", data: { state: "idle" } },
                el("div", { class: "consult-head" },
                    el("span", { class: "ledger-label" }, "当前接诊"),
                    el("span", { class: "tag", data: { status: "IDLE" } }, "接诊位空闲"),
                ),
                el("p", { class: "consult-note" }, "等候队列为空。签到后才会产生排队顺序。"),
            ));
            return;
        }
        const name = patientName(state, next);
        const patient = patientOf(state, next);
        const canCall = next.allowedActions.includes("CALL");
        renderInto(container, el("section", { class: "consult-card", data: { state: "idle", visitId: next.id } },
            el("div", { class: "consult-head" },
                el("span", { class: "ledger-label" }, "当前接诊"),
                el("span", { class: "tag", data: { status: "IDLE" } }, "接诊位空闲"),
            ),
            el("div", { class: "consult-body" },
                el("div", { class: "consult-person" },
                    el("span", { class: "consult-caption" }, "下一位候选"),
                    el("strong", { class: "number" }, next.displayNumber),
                    patientLink(next, patient, actions, { inline: true }),
                    el("span", { class: "tag", data: { category: next.category } },
                        categoryLabel(next.category)),
                ),
                el("p", { class: "consult-note" },
                    "最终队列按优先患者→普通患者→优先回诊→普通回诊四类循环生成；屏幕前两位受保护，后来加入者不能挤掉。点“呼叫”后进入呼叫中，点“开始接诊”才记录实际开始时间。"),
                canCall
                    ? el("div", { class: "consult-actions" },
                        el("button", {
                            class: "btn btn-primary",
                            type: "button",
                            "aria-label": `呼叫 ${next.displayNumber} ${name}`,
                            on: { click: () => actions.call(next.id) },
                        }, "呼叫"),
                    )
                    : el("p", { class: "consult-note consult-warn" }, "当前不满足呼叫条件（接诊位被占用或不在排队顺序首位）。"),
            ),
        ));
        return;
    }

    const name = patientName(state, current);
    const patient = patientOf(state, current);
    const inConsultation = current.status === "IN_CONSULTATION";
    const buttons = [];
    if (current.allowedActions.includes("START_CONSULTATION")) {
        buttons.push(el("button", {
            class: "btn btn-primary",
            type: "button",
            "aria-label": `为 ${current.displayNumber} ${name} 开始接诊`,
            on: { click: () => actions.startConsultation(current.id) },
        }, "开始接诊"));
    }
    if (current.allowedActions.includes("RE_CALL")) {
        buttons.push(el("button", {
            class: "btn btn-secondary",
            type: "button",
            "aria-label": `重呼 ${current.displayNumber} ${name}`,
            on: { click: () => actions.reCall(current.id) },
        }, "重呼"));
    }
    if (current.allowedActions.includes("NO_SHOW")) {
        buttons.push(el("button", {
            class: "btn btn-secondary",
            type: "button",
            "aria-label": `将 ${current.displayNumber} ${name} 记为过号`,
            on: { click: () => actions.noShow(current.id) },
        }, "过号"));
    }
    if (current.allowedActions.includes("REQUEUE")) {
        buttons.push(el("button", {
            class: "btn btn-secondary",
            type: "button",
            "aria-label": `让 ${current.displayNumber} ${name} 退回候诊`,
            on: { click: () => actions.requeue(current.id) },
        }, "退回候诊"));
    }
    if (current.allowedActions.includes("HOLD")) {
        buttons.push(el("button", {
            class: "btn btn-secondary",
            type: "button",
            "aria-label": `挂起 ${current.displayNumber} ${name}`,
            on: { click: () => actions.hold(current.id) },
        }, "挂起"));
    }
    if (current.allowedActions.includes("COMPLETE")) {
        buttons.push(el("button", {
            class: "btn btn-primary",
            type: "button",
            "aria-label": `完成 ${current.displayNumber} ${name} 的就诊`,
            on: { click: () => actions.complete(current.id) },
        }, "诊结"));
    }
    if (current.allowedActions.includes("CANCEL")) {
        buttons.push(el("button", {
            class: "btn btn-secondary",
            type: "button",
            "aria-label": `为 ${current.displayNumber} ${name} 退号`,
            on: { click: () => actions.cancel(current) },
        }, "退号"));
    }

    const meta = inConsultation
        ? `开始接诊：${formatTime(current.actualStartAt)} · 完成后释放接诊位，下一位仍需显式呼叫。`
        : `呼叫时间：${formatTime(current.calledAt)} · 未开始接诊；过号、退回候诊或退号都会释放接诊位。`;

    renderInto(container, el("section", {
        class: "consult-card",
        data: { state: inConsultation ? "in-consultation" : "called", visitId: current.id },
    },
        el("div", { class: "consult-head" },
            el("span", { class: "ledger-label" }, "当前接诊"),
            el("span", { class: "tag", data: { status: current.status } }, statusLabel(current.status)),
        ),
        el("div", { class: "consult-body" },
            el("div", { class: "consult-person" },
                el("strong", { class: "number" }, current.displayNumber),
                patientLink(current, patient, actions, { inline: true }),
                el("span", { class: "tag", data: { category: current.category } },
                    categoryLabel(current.category)),
                current.manualPriorityOverride != null
                    ? el("span", { class: "manual-flag", title: "人工优先覆盖，原因见审计" }, "人工")
                    : null,
            ),
            el("p", { class: "consult-note" }, meta),
            el("div", { class: "consult-actions" }, buttons),
        ),
    ));
}
