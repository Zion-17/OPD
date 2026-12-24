import { el, empty, renderInto } from "../dom.js";
import { categoryLabel, formatTime, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

function card(visit, patient, actions, buttons) {
    return el("article", { class: "mini-card", data: { visitId: visit.id } },
        el("div", { class: "mini-card-head" },
            el("strong", { class: "number" }, visit.displayNumber),
            patientLink(visit, patient, actions),
        ),
        el("div", { class: "tag-row" },
            el("span", { class: "tag", data: { category: visit.category } },
                categoryLabel(visit.category)),
            el("span", { class: "tag", data: { status: visit.status } },
                statusLabel(visit.status)),
        ),
        buttons,
    );
}

export function renderSuspendedPanel(container, state, actions) {
    const suspended = state.visits.filter((visit) => visit.status === "SUSPENDED");
    const absent = state.visits.filter((visit) => visit.status === "ABSENT");
    if (suspended.length === 0 && absent.length === 0) {
        renderInto(container, empty(
            "暂无已挂起或已过号患者。",
            "挂起适用于屏幕上的前两位和屏幕下方等候者；保留号、资格、类别与已记录时间，召回后按原有规则进入屏幕下方等候队列；过号来自呼叫中未到。二者都不在屏幕前两位里。",
        ));
        return;
    }
    const patients = new Map(state.patients.map((patient) => [patient.id, patient]));
    const parts = [];
    if (suspended.length > 0) {
        parts.push(el("p", { class: "hint" },
            "已挂起：号、资格、人工覆盖与类别保留；召回后按原有排队规则进入屏幕下方等候队列，不直接回到屏幕前两位。"));
        parts.push(el("div", { class: "card-list" }, suspended.map((visit) => {
            const patient = patients.get(visit.patientId);
            const name = patient?.name ?? visit.patientId;
            const buttons = [];
            if (visit.allowedActions.includes("RECALL")) {
                buttons.push(el("button", {
                    class: "btn btn-primary btn-small",
                    type: "button",
                    "aria-label": `召回 ${visit.displayNumber} ${name}`,
                    on: { click: () => actions.recall(visit.id) },
                }, "召回"));
            }
            if (visit.allowedActions.includes("CANCEL")) {
                buttons.push(el("button", {
                    class: "btn btn-secondary btn-small",
                    type: "button",
                    "aria-label": `为 ${visit.displayNumber} ${name} 退号`,
                    on: { click: () => actions.cancel(visit) },
                }, "退号"));
            }
            return card(visit, patient, actions, el("div", { class: "rail-card-foot" },
                el("p", { class: "meta" }, `挂起：${formatTime(visit.heldAt)}`),
                el("div", { class: "row-actions" }, buttons),
            ));
        })));
    }
    if (absent.length > 0) {
        parts.push(el("p", { class: "hint rail-subhead" },
            `已过号 ${absent.length} 人：不写实际接诊开始时间；恢复候诊后回到所属类别基础队并按序号后缀落位，退号后名额释放。`));
        parts.push(el("div", { class: "card-list" }, absent.map((visit) => {
            const patient = patients.get(visit.patientId);
            const name = patient?.name ?? visit.patientId;
            const buttons = [];
            if (visit.allowedActions.includes("REQUEUE")) {
                buttons.push(el("button", {
                    class: "btn btn-primary btn-small",
                    type: "button",
                    "aria-label": `恢复 ${visit.displayNumber} ${name} 候诊`,
                    on: { click: () => actions.requeue(visit.id) },
                }, "恢复候诊"));
            }
            if (visit.allowedActions.includes("CANCEL")) {
                buttons.push(el("button", {
                    class: "btn btn-secondary btn-small",
                    type: "button",
                    "aria-label": `为 ${visit.displayNumber} ${name} 退号`,
                    on: { click: () => actions.cancel(visit) },
                }, "退号"));
            }
            return card(visit, patient, actions, el("div", { class: "rail-card-foot" },
                el("p", { class: "meta" }, `呼叫：${formatTime(visit.calledAt)}`),
                el("div", { class: "row-actions" }, buttons),
            ));
        })));
    }
    renderInto(container, parts);
}
