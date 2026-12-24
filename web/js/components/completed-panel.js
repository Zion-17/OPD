import { el, empty, renderInto } from "../dom.js";
import { categoryLabel, formatTime, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

export function renderCompletedPanel(container, state, actions) {
    const completed = state.visits.filter((visit) =>
        visit.status === "COMPLETED" || visit.status === "CANCELLED");
    if (completed.length === 0) {
        renderInto(container, empty(
            "暂无诊结或已取消记录。",
            "就诊中完成或退号后，本条就诊会在这里只读留存，并可在此预选患者再次挂号。",
        ));
        return;
    }
    const patients = new Map(state.patients.map((patient) => [patient.id, patient]));
    renderInto(container,
        el("p", { class: "hint" }, "诊结与已取消记录只读；再次挂号按钮只在挂号面板预选患者，不会提交新挂号。"),
        el("div", { class: "card-list arrival-list" }, completed.map((visit) =>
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
                    visit.status === "COMPLETED"
                        ? el("p", { class: "meta" }, `开始：${formatTime(visit.actualStartAt)}`)
                        : el("p", { class: "meta" }, visit.actualStartAt
                            ? `开始：${formatTime(visit.actualStartAt)}`
                            : "未开始接诊"),
                    visit.status === "COMPLETED"
                        ? el("p", { class: "meta" }, `完成：${formatTime(visit.completedAt)}`)
                        : el("p", { class: "meta" }, `退号：${formatTime(visit.cancelledAt)}`),
                ),
                el("button", {
                    class: "btn btn-secondary btn-small",
                    type: "button",
                    on: { click: () => actions.selectForRegistration(visit.patientId) },
                }, "再次挂号（仅预选）"),
            ))));
}
