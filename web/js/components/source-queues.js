import { el, empty, renderInto } from "../dom.js";
import { categoryLabel, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

const CATEGORY_ORDER = [
    "PRIORITY_FIRST",
    "STANDARD_FIRST",
    "PRIORITY_RETURN",
    "STANDARD_RETURN",
];

export function renderSourceQueues(container, state, actions) {
    const visits = new Map(state.visits.map((visit) => [visit.id, visit]));
    const patients = new Map(state.patients.map((patient) => [patient.id, patient]));
    renderInto(container, el("div", { class: "queue-grid" }, CATEGORY_ORDER.map((category) => {
        const ids = state.queues[category] ?? [];
        return el("div", { class: "queue-card", data: { category } },
            el("div", { class: "queue-card-head" },
                el("h3", {}, categoryLabel(category)),
                el("span", { class: "count" }, `${ids.length} 人`),
            ),
            ids.length === 0
                ? empty("空队")
                : el("ol", { class: "queue-list" }, ids.map((visitId) => {
                    const visit = visits.get(visitId);
                    const patient = patients.get(visit?.patientId);
                    const name = patient?.name ?? visit?.patientId ?? "";
                    return el("li", {
                        title: `${visit?.displayNumber ?? visitId} ${name} · ${statusLabel(visit?.status)}`,
                    },
                        el("span", { class: "number" }, visit?.displayNumber ?? visitId),
                        visit
                            ? patientLink(visit, patient, actions, { inline: true, brief: false })
                            : el("span", { class: "patient-name" }, name),
                        el("span", { class: "tag", data: { status: visit?.status ?? "" } },
                            statusLabel(visit?.status)),
                    );
                })),
        );
    })));
}
