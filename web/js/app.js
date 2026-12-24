import { api, ApiError } from "./api.js";
import { renderClockBar, renderControlLedger } from "./components/clock-bar.js";
import { createRegistrationPanel, renderIntakeOverview } from "./components/registration-panel.js";
import { renderPendingList } from "./components/pending-list.js";
import { renderSourceQueues } from "./components/source-queues.js";
import { renderFinalQueue } from "./components/final-queue.js";
import { renderConsultationPanel } from "./components/consultation-panel.js";
import { renderSuspendedPanel } from "./components/suspended-panel.js";
import { renderCompletedPanel } from "./components/completed-panel.js";
import { renderAuditLog } from "./components/audit-log.js";
import { renderDemoControls } from "./components/demo-controls.js";
import { createDialogs } from "./components/dialogs.js";
import { renderPatientProfile } from "./components/patient-profile.js";
import { registrationExplanation } from "./labels.js";

const VIEW_NAMES = ["workspace", "intake", "audit", "control"];
const dom = {
    revision: document.querySelector("#revision"),
    topClock: document.querySelector("#top-clock"),
    topOperator: document.querySelector("#top-operator"),
    notice: document.querySelector("#notice"),
    navLinks: [...document.querySelectorAll(".nav-tab")],
    views: [...document.querySelectorAll("[data-view-panel]")],
    navWorkspaceCount: document.querySelector("#nav-workspace-count"),
    navPendingCount: document.querySelector("#nav-pending-count"),
    navAuditCount: document.querySelector("#nav-audit-count"),
    finalSummary: document.querySelector("#final-summary"),
    pendingCount: document.querySelector("#pending-count"),
    completedCount: document.querySelector("#completed-count"),
    suspendedCount: document.querySelector("#suspended-count"),
    auditCountNote: document.querySelector("#audit-count-note"),
    clockBar: document.querySelector("#clock-bar"),
    registrationPanel: document.querySelector("#registration-panel"),
    pendingList: document.querySelector("#pending-list"),
    sourceQueues: document.querySelector("#source-queues"),
    consultationPanel: document.querySelector("#consultation-panel"),
    finalQueue: document.querySelector("#final-queue"),
    suspendedPanel: document.querySelector("#suspended-panel"),
    completedPanel: document.querySelector("#completed-panel"),
    intakeOverview: document.querySelector("#intake-overview"),
    auditLog: document.querySelector("#audit-log"),
    demoControls: document.querySelector("#demo-controls"),
    controlLedger: document.querySelector("#control-ledger"),
    dialog: document.querySelector("#dialog"),
};

function normalizeView(value) {
    return VIEW_NAMES.includes(value) ? value : "workspace";
}

let activeView = normalizeView(location.hash.slice(1));
if (!location.hash) {
    history.replaceState(null, "", "#workspace");
}
let state = null;
let busy = false;
let noticeTimer = null;
let returnFocusMemo = null;
let clockBase = { serverMs: null, clientMs: null };
const dialogs = createDialogs(dom.dialog);
dom.dialog.addEventListener("close", () => {
    const memo = returnFocusMemo;
    returnFocusMemo = null;
    if (memo) {
        restoreFocus(memo);
    }
});

function messageOf(error) {
    if (error instanceof ApiError) {
        return `${error.code}：${error.message}`
            + (error.field ? `（字段：${error.field}）` : "");
    }
    return error?.message ?? "未知错误";
}

function hideNotice() {
    window.clearTimeout(noticeTimer);
    dom.notice.hidden = true;
}

function showNotice(kind, message) {
    window.clearTimeout(noticeTimer);
    dom.notice.hidden = false;
    dom.notice.dataset.kind = kind;
    dom.notice.setAttribute("role", kind === "error" ? "alert" : "status");
    const prefix = kind === "error" ? "错误：" : kind === "success" ? "成功：" : "提示：";
    dom.notice.textContent = prefix + message;
    noticeTimer = window.setTimeout(hideNotice, kind === "error" ? 12000 : 6000);
}

function setBusy(value) {
    busy = value;
    document.body.classList.toggle("is-busy", value);
    for (const button of document.querySelectorAll("button")) {
        button.disabled = value;
    }
}

function captureFocus() {
    const active = document.activeElement;
    if (!(active instanceof HTMLElement)
            || active === document.body
            || active === document.documentElement) {
        return null;
    }
    const view = active.closest("[data-view-panel]");
    const visit = active.closest("[data-visit-id]");
    return {
        id: active.id || null,
        name: active.getAttribute("name"),
        ariaLabel: active.getAttribute("aria-label"),
        text: active.matches("button") ? active.textContent.trim() : null,
        view: view?.dataset.viewPanel ?? null,
        visitId: visit?.dataset.visitId ?? null,
        inDialog: Boolean(active.closest("#dialog")),
    };
}

function restoreFocus(memo) {
    if (!memo || memo.inDialog || memo.view !== activeView) {
        return;
    }
    const view = dom.views.find((item) => item.dataset.viewPanel === memo.view);
    if (!view || view.hidden) {
        return;
    }
    let target = memo.id ? document.getElementById(memo.id) : null;
    if (!target && memo.name) {
        target = view.querySelector(`[name="${CSS.escape(memo.name)}"]`);
    }
    if (!target && memo.ariaLabel) {
        target = [...view.querySelectorAll("[aria-label]")].find((item) =>
            item.getAttribute("aria-label") === memo.ariaLabel
            && !item.disabled
            && item.getClientRects().length > 0);
    }
    if (!target && memo.visitId) {
        const card = view.querySelector(`[data-visit-id="${CSS.escape(memo.visitId)}"]`);
        target = card?.querySelector(
            "button:not(:disabled), a[href], input:not(:disabled), select:not(:disabled), textarea:not(:disabled)");
    }
    if (!target && memo.text) {
        target = [...view.querySelectorAll("button")].find((item) =>
            item.textContent.trim() === memo.text
            && !item.disabled
            && item.getClientRects().length > 0);
    }
    if (!target) {
        target = view.querySelector("#final-queue tbody tr button:not(:disabled)")
            ?? view.querySelector("button:not(:disabled), a[href]");
    }
    if (!target) {
        const heading = view.querySelector("h1");
        if (heading) {
            heading.tabIndex = -1;
            target = heading;
        }
    }
    if (target && target !== document.activeElement) {
        target.focus({ preventScroll: true });
    }
}

async function perform(action, successMessage) {
    if (busy) {
        return { ok: false, message: "请求正在处理中，请稍候。" };
    }
    const focusMemo = captureFocus();
    busy = true;
    setBusy(true);
    try {
        const next = await action();
        const detail = typeof successMessage === "function"
            ? successMessage(next)
            : (successMessage ?? "操作成功。");
        state = next;
        syncClockBase(next);
        render();
        if (document.activeElement === document.body) {
            restoreFocus(focusMemo);
        }
        showNotice("success", detail);
        return { ok: true };
    } catch (error) {
        let message = messageOf(error);
        let resynced = false;
        if (error instanceof ApiError && error.code === "REVISION_CONFLICT") {
            try {
                state = await api.state();
                syncClockBase(state);
                render();
                if (document.activeElement === document.body) {
                    restoreFocus(focusMemo);
                }
                resynced = true;
                message = `${message}。已重新同步到最新快照（REV ${state.revision}），请确认后重试。`;
            } catch (refreshError) {
                message = `${message}；重新读取最新状态也失败了：${messageOf(refreshError)}`;
            }
        }
        showNotice("error", message);
        return { ok: false, message, resynced };
    } finally {
        setBusy(false);
    }
}

function performRegistration(payload) {
    const beforeIds = new Set(state?.visits.map((visit) => visit.id) ?? []);
    return perform(
        () => api.register(payload, state.revision),
        (next) => {
            const created = next.visits.find((visit) => !beforeIds.has(visit.id));
            return created ? registrationExplanation(created) : "挂号成功。";
        },
    );
}

const actions = {
    register: (payload) => {
        return performRegistration(payload);
    },
    checkIn: (id) => {
        void perform(() => api.checkIn(id, state.revision), "已签到；进入挂号类别的基础队等候，队内按序号后缀数值升序，不按签到先后。");
    },
    hold: (id) => {
        void perform(() => api.hold(id, state.revision), "已挂起；号码、资格、覆盖与类别保留，召回后按原有规则进入屏幕下方等候队列。");
    },
    recall: (id) => {
        void perform(() => api.recall(id, state.revision), "已召回；按原有排队规则进入屏幕下方等候队列，不重判资格，不直接恢复屏幕前两位。");
    },
    call: (id) => {
        void perform(() => api.call(id, state.revision), "已呼叫，屏幕第一位显示呼叫中；请开始接诊，或重呼／过号／退回候诊／挂起／退号。");
    },
    reCall: (id) => {
        void perform(() => api.reCall(id, state.revision), "已重呼并追加审计；状态仍是呼叫中。");
    },
    startConsultation: (id) => {
        void perform(() => api.startConsultation(id, state.revision), "已开始接诊，实际接诊开始时间已记录（只记一次）。");
    },
    noShow: (id) => {
        void perform(() => api.noShow(id, state.revision), "已记过号并释放接诊位；未写实际接诊开始时间，可在已过号中恢复候诊或退号。");
    },
    requeue: (id) => {
        void perform(() => api.requeue(id, state.revision), "已恢复候诊，回到所属类别基础队并按序号后缀落位，不重判资格。");
    },
    cancel: (visit) => {
        returnFocusMemo = captureFocus();
        dialogs.openReason({
            title: `为 ${visit.displayNumber} 退号？`,
            description: "退号后本条就诊进入已取消终态并释放活动挂号限制；后缀作废不复用，不产生实际接诊开始时间。该患者可重新挂号取新号。原因必填并进入审计。",
            confirmLabel: "确认退号",
            onConfirm: (reason) => perform(
                () => api.cancel(visit.id, reason, state.revision),
                "已退号并留痕；号不回收，患者可重新挂号取新号。",
            ),
        });
    },
    complete: (id) => {
        void perform(() => api.complete(id, state.revision), "已诊结，接诊位释放；原准备位留在屏幕第一位等待呼叫。");
    },
    setClock: (now) => {
        void perform(() => api.setClock(now, state.revision), "业务时间已设置为指定时刻，之后继续按系统时间速度走动；不回算资格或队列。");
    },
    advanceClock: (seconds) => {
        void perform(() => api.advanceClock(seconds, state.revision), `业务时间已快进 ${seconds} 秒；之后仍按系统时间速度继续走，不回算资格或队列。`);
    },
    restoreClock: () => {
        void perform(() => api.restoreClock(state.revision), "已还原系统时间：时间偏移清零，当前业务时间继续跟随系统时钟实时走动。");
    },
    setOperator: (name) => {
        void perform(() => api.setOperator(name, state.revision), "操作员标签已更新，仅用于之后的审计记录。");
    },
    changePriority: (visit) => {
        const raise = !visit.effectivePriority;
        returnFocusMemo = captureFocus();
        dialogs.openReason({
            title: raise ? `将 ${visit.displayNumber} 改为优先标记` : `将 ${visit.displayNumber} 改为普通标记`,
            description: "仅改变优先标记、类别归属与显示前缀：后缀不变；按新类别进入对应基础队并按后缀在队内落位，屏幕下方等候顺序按四类循环重新计算，名次可能提前或推后；写人工覆盖。只有屏幕下方等候者可改，原因必填并进入审计。",
            confirmLabel: raise ? "确认改为优先" : "确认改为普通",
            onConfirm: (reason) => perform(
                () => api.changePriority(
                    visit.id, !visit.effectivePriority, reason, state.revision),
                "人工优先标记已更新；类别与屏幕下方等候顺序已按规则重算，原因与类别变化已进入审计。",
            ),
        });
    },
    restoreAuto: (visit) => {
        returnFocusMemo = captureFocus();
        dialogs.openReason({
            title: `恢复 ${visit.displayNumber} 的自动优先标记`,
            description: "清除人工优先覆盖，并按挂号时冻结的自动优先／回诊标记推导类别；只改前缀与类别，后缀不变；回到自动类别的基础队并按后缀落位，屏幕下方等候顺序按四类循环重算，名次可能变化。原因必填并进入审计。",
            confirmLabel: "确认恢复自动",
            onConfirm: (reason) => perform(
                () => api.restoreAuto(visit.id, reason, state.revision),
                "已恢复自动标记并留痕；资格标记没有重算，类别与屏幕下方等候顺序已按规则重算。",
            ),
        });
    },
    openExampleDialog: () => {
        returnFocusMemo = captureFocus();
        dialogs.openConfirm({
            title: "载入固定示例？",
            description: "这会替换当前全部患者、就诊、四队、排队顺序和审计。示例为固定虚构快照：四类各 4 人全部等候；四类基础队内按序号后缀数值升序，再按“优先患者→普通患者→优先回诊→普通回诊”四类循环得到最终队列，1013 为下一位候选。载入后诊室空闲，需依次呼叫、开始接诊、诊结。版本号递增；取消不会发送任何请求。",
            confirmLabel: "确认载入示例",
            onConfirm: () => perform(
                () => api.loadExample(state.revision),
                "已载入示例：四类各 4 人全部等候，四类循环队列以下一位候选 1013 开始；接诊位空闲。",
            ),
        });
    },
    openResetDialog: () => {
        returnFocusMemo = captureFocus();
        dialogs.openConfirm({
            title: "重置演示数据？",
            description: "将清空当前全部业务数据，业务时间恢复跟随系统时间并重置操作员；revision 不回退。取消不会发送任何请求。",
            confirmLabel: "确认重置",
            danger: true,
            onConfirm: () => perform(
                () => api.reset(state.revision),
                "已重置为初态，版本号继续递增。",
            ),
        });
    },
    selectForRegistration: (patientId) => {
        registrationPanel.select(patientId);
        const patient = state.patients.find((item) => item.id === patientId);
        showNotice("info",
            `已在挂号表单预选 ${patient?.name ?? patientId}；确认资料并点击“挂号取号”才会提交。`);
        dom.registrationPanel.scrollIntoView({ block: "center" });
    },
    openPatient: (visitId) => {
        const visit = state?.visits.find((item) => item.id === visitId);
        const patient = state?.patients.find((item) => item.id === visit?.patientId);
        if (!visit || !patient || dom.dialog.open) {
            return;
        }
        returnFocusMemo = captureFocus();
        dialogs.openDetails({
            title: `患者资料 · ${visit.displayNumber} ${patient.name}`,
            content: renderPatientProfile(visit, patient),
        });
    },
};

const registrationPanel = createRegistrationPanel(dom.registrationPanel, actions);

function updateViewVisibility() {
    for (const view of dom.views) {
        view.hidden = view.dataset.viewPanel !== activeView;
    }
    for (const link of dom.navLinks) {
        const active = link.dataset.view === activeView;
        link.classList.toggle("is-active", active);
        if (active) {
            link.setAttribute("aria-current", "page");
        } else {
            link.removeAttribute("aria-current");
        }
    }
}

function syncClockBase(nextState) {
    const parsed = Date.parse(nextState?.clock?.now ?? "");
    if (Number.isFinite(parsed)) {
        clockBase = { serverMs: parsed, clientMs: Date.now() };
    }
}

function formatShanghai(ms) {
    return new Date(ms + 8 * 3600 * 1000).toISOString().slice(0, 19).replace("T", " ");
}

function updateLiveClock() {
    if (clockBase.serverMs === null) {
        return;
    }
    const businessMs = clockBase.serverMs + (Date.now() - clockBase.clientMs);
    const text = formatShanghai(businessMs);
    dom.topClock.textContent = text;
    dom.topClock.title = `${text} · Asia/Shanghai`;
    const controlClock = dom.clockBar?.querySelector(".clock-time");
    if (controlClock) {
        const datePart = text.slice(0, 10);
        const timePart = text.slice(11, 19);
        const dateNode = controlClock.querySelector(".clock-date");
        const timeNode = controlClock.querySelector(".clock-hms");
        const offsetNode = controlClock.querySelector(".clock-offset");
        if (dateNode) dateNode.textContent = datePart;
        if (timeNode) timeNode.textContent = timePart;
        if (offsetNode) offsetNode.textContent = "+08:00";
        controlClock.setAttribute("datetime", `${datePart}T${timePart}+08:00`);
    }
}

function updateChrome() {
    dom.revision.textContent = String(state.revision);
    updateLiveClock();
    dom.topOperator.textContent = state.operator;
    dom.topOperator.title = state.operator;

    const pending = state.visits.filter((visit) => visit.status === "PENDING_CHECK_IN");
    const completed = state.visits.filter((visit) => visit.status === "COMPLETED");
    const cancelled = state.visits.filter((visit) => visit.status === "CANCELLED");
    const suspended = state.visits.filter((visit) => visit.status === "SUSPENDED");
    const absent = state.visits.filter((visit) => visit.status === "ABSENT");
    const called = state.visits.filter((visit) => visit.status === "CALLED").length;
    const inConsultation = state.visits.filter((visit) => visit.status === "IN_CONSULTATION").length;
    const waiting = state.visits.filter((visit) => visit.status === "WAITING").length;

    dom.navWorkspaceCount.textContent = String(state.finalOrder.length);
    dom.navPendingCount.textContent = String(pending.length);
    dom.navAuditCount.textContent = String(state.audit.length);
    const slotText = inConsultation > 0 ? "就诊中" : called > 0 ? "呼叫中" : "接诊位空闲";
    dom.finalSummary.textContent = waiting === 0 && called === 0 && inConsultation === 0
        ? "等候队列为空"
        : `${waiting} 人等候 · ${slotText}`;
    dom.pendingCount.textContent = `${pending.length} 人`;
    dom.completedCount.textContent = `${completed.length} 完成 · ${cancelled.length} 取消`;
    dom.suspendedCount.textContent = `${suspended.length} 挂起 · ${absent.length} 过号`;
    dom.auditCountNote.textContent = `共 ${state.audit.length} 条 · 只追加 · 按发生顺序`;
}

function renderActiveView() {
    if (activeView === "workspace") {
        renderConsultationPanel(dom.consultationPanel, state, actions);
        renderFinalQueue(dom.finalQueue, state, actions);
        renderSourceQueues(dom.sourceQueues, state, actions);
        renderSuspendedPanel(dom.suspendedPanel, state, actions);
    } else if (activeView === "intake") {
        registrationPanel.render(state);
        renderPendingList(dom.pendingList, state, actions);
        renderCompletedPanel(dom.completedPanel, state, actions);
        renderIntakeOverview(dom.intakeOverview, state);
    } else if (activeView === "audit") {
        renderAuditLog(dom.auditLog, state);
    } else {
        renderClockBar(dom.clockBar, state, actions);
        renderDemoControls(dom.demoControls, state, actions);
        renderControlLedger(dom.controlLedger, state);
    }
}

function render() {
    if (state === null) {
        return;
    }
    updateChrome();
    updateViewVisibility();
    renderActiveView();
}

function navigateTo(view) {
    const next = normalizeView(view);
    if (location.hash === `#${next}`) {
        if (activeView !== next) {
            activeView = next;
            render();
        }
        return;
    }
    location.hash = next;
}

window.addEventListener("hashchange", () => {
    const next = normalizeView(location.hash.slice(1));
    if (next !== activeView) {
        activeView = next;
        render();
    } else if (state !== null) {
        updateViewVisibility();
        renderActiveView();
    }
});

document.addEventListener("keydown", (event) => {
    if (event.defaultPrevented || event.ctrlKey || event.metaKey || event.altKey) {
        return;
    }
    if (dom.dialog.open) {
        return;
    }
    const target = event.target;
    if (target instanceof HTMLElement
            && (target.isContentEditable
                || ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName))) {
        return;
    }
    const shortcuts = {
        1: "workspace",
        2: "intake",
        3: "audit",
        4: "control",
    };
    if (shortcuts[event.key]) {
        event.preventDefault();
        navigateTo(shortcuts[event.key]);
    }
});

async function init() {
    showNotice("info", "正在读取服务端状态…");
    try {
        state = await api.state();
        syncClockBase(state);
        render();
        hideNotice();
        window.setInterval(updateLiveClock, 1000);
    } catch (error) {
        showNotice("error", `无法读取状态：${messageOf(error)}`);
    }
}

void init();
