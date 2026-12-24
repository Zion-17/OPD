import { el, empty, renderInto } from "../dom.js";
import { categoryLabel, formatTime, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

export function renderPendingList(container, state, actions) {
    const pending = state.visits.filter((visit) => visit.status === "PENDING_CHECK_IN");
    if (pending.length === 0) {
        renderInto(container, empty(
            "暂无待签到患者。",
            "在左侧填写资料并“挂号取号”。新号只进入待签到，不占用等候队列；到院后点“签到”，不到院可“退号”。",
        ));
        return;
    }
    const patients = new Map(state.patients.map((patient) => [patient.id, patient]));
    renderInto(container, el("div", { class: "card-list arrival-list" }, pending.map((visit) =>
        el("article", { class: "mini-card visit-row", data: { visitId: visit.id } },
            el("div", { class: "visit-row-main" },
                el("div", { class: "mini-card-head" },
                    el("strong", { class: "number" }, visit.displayNumber),
                    patientLink(visit, patients.get(visit.patientId), actions),
                ),
                el("div", { class: "tag-row" },
                    el("span", { class: "tag", data: { category: visit.category } },
                        categoryLabel(visit.category)),
                    el("span", { class: "tag", data: { status: visit.status } },
                        statusLabel(visit.status)),
                ),
                el("p", { class: "meta" }, `挂号：${formatTime(visit.registeredAt)}`),
                visit.plannedAt
                    ? el("p", { class: "meta" }, `门诊时间：${formatTime(visit.plannedAt)}（计划，仅展示）`)
                    : null,
            ),
            el("div", { class: "row-actions" },
                visit.allowedActions.includes("CHECK_IN")
                    ? el("button", {
                        class: "btn btn-primary btn-small",
                        type: "button",
                        "aria-label": `为 ${visit.displayNumber} 签到`,
                        on: { click: () => actions.checkIn(visit.id) },
                    }, "签到")
                    : null,
                visit.allowedActions.includes("CANCEL")
                    ? el("button", {
                        class: "btn btn-secondary btn-small",
                        type: "button",
                        "aria-label": `为 ${visit.displayNumber} ${patients.get(visit.patientId)?.name ?? ""} 退号`,
                        on: { click: () => actions.cancel(visit) },
                    }, "退号")
                    : null,
            ),
        ))));
}
