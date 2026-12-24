import { el, renderInto } from "../dom.js";
import { categoryLabel, screenState, statusLabel } from "../labels.js";
import { patientLink } from "./patient-profile.js";

function actionButtons(visit, patientName, actions, { lockIdentity = false } = {}) {
    const subject = `${visit.displayNumber} ${patientName}`.trim();
    const buttons = [];
    for (const action of visit.allowedActions) {
        // 已上屏者禁止升降级：即使服务端快照仍声明这些动作，电视屏上也不渲染按钮。
        if (lockIdentity && (action === "CHANGE_PRIORITY" || action === "RESTORE_AUTO")) {
            continue;
        }
        if (action === "CALL") {
            buttons.push(el("button", {
                class: "btn btn-primary btn-small",
                type: "button",
                "aria-label": `呼叫 ${subject}`,
                on: { click: () => actions.call(visit.id) },
            }, "呼叫"));
        } else if (action === "HOLD") {
            buttons.push(el("button", {
                class: "btn btn-secondary btn-small",
                type: "button",
                "aria-label": `挂起 ${subject}`,
                on: { click: () => actions.hold(visit.id) },
            }, "挂起"));
        } else if (action === "CHANGE_PRIORITY") {
            const lower = visit.effectivePriority;
            buttons.push(el("button", {
                class: "btn btn-secondary btn-small",
                type: "button",
                "aria-label": lower ? `将 ${subject} 改为普通标记` : `将 ${subject} 改为优先标记`,
                on: { click: () => actions.changePriority(visit) },
            }, lower ? "改为普通" : "改为优先"));
        } else if (action === "RESTORE_AUTO") {
            buttons.push(el("button", {
                class: "btn btn-secondary btn-small",
                type: "button",
                "aria-label": `恢复 ${subject} 的自动优先标记`,
                on: { click: () => actions.restoreAuto(visit) },
            }, "恢复自动"));
        } else if (action === "CANCEL") {
            buttons.push(el("button", {
                class: "btn btn-secondary btn-small",
                type: "button",
                "aria-label": `为 ${subject} 退号`,
                on: { click: () => actions.cancel(visit) },
            }, "退号"));
        }
    }
    return buttons.length === 0
        ? el("span", { class: "muted" }, "不可操作")
        : el("div", { class: "row-actions" }, buttons);
}

export function renderFinalQueue(container, state, actions) {
    const visits = new Map(state.visits.map((visit) => [visit.id, visit]));
    const patients = new Map(state.patients.map((patient) => [patient.id, patient]));
    const screen = screenState(state);
    const patientNameOf = (visit) => patients.get(visit?.patientId)?.name ?? visit?.patientId ?? "";

    const renderCard = (visit, slot) => {
        if (!visit) {
            return el("article", {
                class: "screen-card screen-card-empty",
                data: { slot: String(slot) },
            },
                el("div", { class: "screen-card-head" },
                    el("span", { class: "screen-slot" }, slot === 1 ? "第一位" : "第二位"),
                    el("span", { class: "screen-status screen-status-empty" }, "空")),
                el("p", { class: "screen-empty-text" },
                    slot === 1 ? "尚未呼叫，屏幕为空" : "等待屏幕补位"),
            );
        }
        const patient = patients.get(visit.patientId);
        const patientName = patientNameOf(visit);
        const preparing = visit.status === "WAITING";
        const displayStatus = preparing ? "准备" : statusLabel(visit.status);
        const actionsRow = preparing
            ? el("div", { class: "screen-actions" },
                actionButtons(visit, patientName, actions, { lockIdentity: true }))
            : null;
        return el("article", {
            class: `screen-card ${slot === 1 ? "screen-card-primary" : "screen-card-next"}`,
            data: {
                slot: String(slot),
                visitId: visit.id,
                status: visit.status,
                screenStatus: displayStatus,
            },
        },
            el("div", { class: "screen-card-head" },
                el("span", { class: "screen-slot" }, slot === 1 ? "第一位" : "第二位"),
                el("span", { class: "screen-status", data: { status: displayStatus } }, displayStatus)),
            el("div", { class: "screen-number" }, visit.displayNumber),
            el("div", { class: "screen-patient" },
                // 大屏只展示患者身份信息；优先/普通类别标签与“人工”覆盖标记不上屏。
                visit ? patientLink(visit, patient, actions) : patientName),
            preparing
                ? el("p", { class: "screen-note" }, "已上屏，等待呼叫进入呼叫中。")
                : el("p", { class: "screen-note" }, "操作按钮在工作台上方“当前接诊”区。"),
            actionsRow,
        );
    };

    const screenWaiting = new Set(screen.waitingIds);
    const restIds = state.finalOrder.filter((visitId) => !screenWaiting.has(visitId));
    const usedPositions = (screen.active ? 1 : 0) + screen.waitingIds.length;
    const rows = restIds.map((visitId, index) => {
        const visit = visits.get(visitId);
        const patient = patients.get(visit?.patientId);
        const patientName = patient?.name ?? visit?.patientId ?? "";
        const isNext = visit?.allowedActions.includes("CALL") ?? false;
        const displayStatus = visit?.status === "WAITING" ? "等候" : statusLabel(visit?.status);
        return el("tr", { data: {
            visitId,
            status: visit?.status ?? "",
            next: isNext ? "true" : "",
        } },
            el("td", { class: "rank" }, usedPositions + index + 1),
            el("td", {},
                el("strong", { class: "number" }, visit?.displayNumber ?? visitId),
                visit ? el("span", { class: "number-sub" }, `序号 ${visit.suffix}`) : null),
            el("td", {}, visit ? patientLink(visit, patient, actions) : patientName),
            el("td", {}, el("span", { class: "category-cell" },
                el("span", { class: "tag", data: { category: visit?.category } },
                    categoryLabel(visit?.category)),
                visit?.manualPriorityOverride != null
                    ? el("span", {
                        class: "manual-flag",
                        title: "人工优先覆盖，原因见审计",
                    }, "人工")
                    : null,
            )),
            el("td", {}, el("span", { class: "tag", data: { status: visit?.status } },
                displayStatus),
                isNext ? el("span", { class: "next-flag" }, "下一位") : null),
            el("td", {}, visit ? actionButtons(visit, patientName, actions) : null),
        );
    });
    const screenBlock = el("section", { class: "patient-screen", "aria-label": "患者大屏" },
        el("header", { class: "patient-screen-head" },
            el("h2", {}, "患者大屏"),
            el("span", {}, screen.started
                ? "屏幕只显示前两位：呼叫中/就诊中、准备"
                : "尚未呼叫 · 屏幕为空")),
        el("div", { class: "tv-stage" },
            el("div", { class: "tv-frame" },
                el("div", { class: "tv-bezel" },
                    el("span", { class: "tv-brand" },
                        el("span", { class: "tv-led", "aria-hidden": "true" }),
                        "OPD · 候诊显示"),
                    el("span", { class: "tv-caption" },
                        screen.started ? "实时 · 前两位" : "待机 · 等候呼叫")),
                el("div", { class: "screen-grid" },
                    renderCard(screen.first, 1),
                    renderCard(screen.second, 2))),
            el("div", { class: "tv-stand", "aria-hidden": "true" })),
    );
    const waitingSection = el("section", { class: "waiting-section", "aria-label": "等候队列" },
        el("header", { class: "waiting-section-head" },
            el("h2", {}, "等候队列"),
            el("span", {}, screen.started
                ? "屏幕下方等候者 · 后续按原队列顺序补位"
                : "全部等候者 · 首次呼叫后前两位进入大屏")),
        rows.length === 0
            ? el("p", { class: "empty-state" }, state.finalOrder.length === 0 && !screen.active
                ? "等候队列为空。"
                : "屏幕下方暂无等候患者。")
            : el("div", { class: "table-wrap" },
                el("table", { class: "queue-table" },
                    el("thead", {}, el("tr", {},
                        el("th", { scope: "col" }, "位次"),
                        el("th", { scope: "col" }, "号码"),
                        el("th", { scope: "col" }, "患者"),
                        el("th", { scope: "col" }, "类别"),
                        el("th", { scope: "col" }, "当前状态"),
                        el("th", { scope: "col" }, "可用操作"),
                    )),
                    el("tbody", {}, rows),
                )),
    );
    renderInto(container, el("div", { class: "queue-stage" }, screenBlock, waitingSection));
}
