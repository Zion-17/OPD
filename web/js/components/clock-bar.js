import { el, localInputToIso, renderInto } from "../dom.js";
import { categoryLabel, statusLabel } from "../labels.js";

const WEEKDAYS = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];
const QUICK_SECONDS = [
    [60, "1 分钟"],
    [600, "10 分钟"],
    [3600, "1 小时"],
    [86400, "24 小时"],
];

function splitClock(iso) {
    const separator = iso.indexOf("T");
    if (separator < 0) {
        return { date: iso, time: "", offset: "" };
    }
    const date = iso.slice(0, separator);
    const tail = iso.slice(separator + 1);
    const match = /^(\d{2}:\d{2}(?::\d{2})?(?:\.\d+)?)(Z|[+-]\d{2}:\d{2})?$/.exec(tail);
    return match
        ? { date, time: match[1], offset: match[2] ?? "" }
        : { date, time: tail, offset: "" };
}

function weekdayOf(date) {
    const parsed = new Date(`${date}T00:00:00Z`);
    return Number.isNaN(parsed.getTime()) ? "—" : WEEKDAYS[parsed.getUTCDay()];
}

function formHead(title, note) {
    return el("div", { class: "form-head" },
        el("h3", {}, title),
        el("span", {}, note),
    );
}

function fact(label, value) {
    return el("div", {}, el("dt", {}, label), el("dd", {}, value));
}

function formatOffset(seconds) {
    if (seconds === 0) {
        return "跟随系统";
    }
    const sign = seconds > 0 ? "+" : "-";
    let rest = Math.abs(seconds);
    const days = Math.floor(rest / 86400);
    rest %= 86400;
    const hours = Math.floor(rest / 3600);
    rest %= 3600;
    const minutes = Math.floor(rest / 60);
    const secs = rest % 60;
    const parts = [];
    if (days) parts.push(`${days}天`);
    if (hours) parts.push(`${hours}小时`);
    if (minutes) parts.push(`${minutes}分钟`);
    if (secs || parts.length === 0) parts.push(`${secs}秒`);
    return `偏移 ${sign}${parts.join("")}`;
}

function controlNextAction(state) {
    const names = new Map(state.patients.map((patient) => [patient.id, patient.name]));
    const slot = state.visits.find((visit) =>
        visit.status === "CALLED" || visit.status === "IN_CONSULTATION");
    if (slot) {
        const name = names.get(slot.patientId) ?? slot.patientId;
        if (slot.status === "IN_CONSULTATION") {
            return `${slot.displayNumber} ${name} 就诊中：诊结后原准备者留在屏幕第一位等待呼叫。`;
        }
        return `呼叫中 ${slot.displayNumber} ${name}：可开始接诊、重呼、过号、退回候诊或挂起。`;
    }
    const firstId = state.finalOrder[0];
    const first = state.visits.find((visit) => visit.id === firstId);
    if (first) {
        const name = names.get(first.patientId) ?? first.patientId;
        return `接诊位空闲，下一位候选 ${first.displayNumber} ${name}：在工作台点“呼叫”，再开始接诊或过号。`;
    }
    const pending = state.visits.filter((visit) => visit.status === "PENDING_CHECK_IN").length;
    if (pending > 0) {
        return `有 ${pending} 位待签到：到“取号与到场”办理签到后，才进入所属类别基础队并按序号后缀升序等候。`;
    }
    const suspended = state.visits.filter((visit) => visit.status === "SUSPENDED").length;
    if (suspended > 0) {
        return `有 ${suspended} 位已挂起：到工作台召回，按原有规则进入屏幕下方等候队列，不重判资格。`;
    }
    if (state.visits.length > 0) {
        return "当前没有活动队列；可重置演示回到初态，或到取号页登记新的虚构患者。";
    }
    return "队列为空。可载入固定示例体验四类循环与屏幕前两位保护，或到取号页从一位虚构患者开始。";
}

export function renderControlLedger(container, state) {
    const visits = new Map(state.visits.map((visit) => [visit.id, visit]));
    const names = new Map(state.patients.map((patient) => [patient.id, patient.name]));
    const first = visits.get(state.finalOrder[0]);
    const slot = state.visits.find((visit) =>
        visit.status === "CALLED" || visit.status === "IN_CONSULTATION");
    const counts = {
        waiting: 0, called: 0, inConsultation: 0, suspended: 0,
        absent: 0, cancelled: 0, completed: 0,
    };
    for (const visit of state.visits) {
        if (visit.status === "WAITING") counts.waiting += 1;
        else if (visit.status === "CALLED") counts.called += 1;
        else if (visit.status === "IN_CONSULTATION") counts.inConsultation += 1;
        else if (visit.status === "SUSPENDED") counts.suspended += 1;
        else if (visit.status === "ABSENT") counts.absent += 1;
        else if (visit.status === "CANCELLED") counts.cancelled += 1;
        else if (visit.status === "COMPLETED") counts.completed += 1;
    }

    let current;
    if (slot) {
        current = el("div", { class: "ledger-current" },
            el("div", { class: "ledger-current-head" },
                el("span", { class: "ledger-label" }, "当前接诊"),
                el("span", { class: "tag", data: { status: slot.status } }, statusLabel(slot.status)),
            ),
            el("p", { class: "ledger-current-person" },
                el("strong", { class: "number" }, slot.displayNumber),
                el("span", {}, names.get(slot.patientId) ?? slot.patientId),
            ),
            el("p", { class: "meta" },
                slot.status === "IN_CONSULTATION"
                    ? `实际开始：${slot.actualStartAt?.replace("T", " ").slice(0, 19) ?? "—"} · 等候 ${counts.waiting} 人`
                    : `呼叫：${slot.calledAt?.replace("T", " ").slice(0, 19) ?? "—"} · 等候 ${counts.waiting} 人`),
        );
    } else if (first) {
        current = el("div", { class: "ledger-current" },
            el("div", { class: "ledger-current-head" },
                el("span", { class: "ledger-label" }, "下一位候选 · 接诊位空闲"),
                el("span", { class: "tag", data: { status: first.status } }, statusLabel(first.status)),
            ),
            el("p", { class: "ledger-current-person" },
                el("strong", { class: "number" }, first.displayNumber),
                el("span", {}, names.get(first.patientId) ?? first.patientId),
            ),
            el("p", { class: "meta" },
                `等候 ${state.finalOrder.length} 人 · 来源 ${categoryLabel(first.category)} · 呼叫后才占接诊位`),
        );
    } else {
        current = el("div", { class: "ledger-current ledger-current-empty" },
            el("div", { class: "ledger-current-head" },
                el("span", { class: "ledger-label" }, "当前接诊"),
                el("span", { class: "meta" }, "暂无"),
            ),
            el("p", { class: "ledger-empty-copy" }, "诊室空闲，等候队列也为空。"),
        );
    }

    const facts = [
        ["下一后缀", String(state.nextSuffix).padStart(3, "0")],
        ["等候 / 呼叫中 / 就诊中", `${counts.waiting} / ${counts.called} / ${counts.inConsultation}`],
        ["已挂起 / 已过号", `${counts.suspended} / ${counts.absent}`],
        ["诊结 / 已取消", `${counts.completed} / ${counts.cancelled}`],
        ["患者档案", String(state.patients.length)],
        ["审计记录", String(state.audit.length)],
    ];
    renderInto(container,
        el("div", { class: "ledger-current-wrap" }, current),
        el("dl", { class: "ledger-facts" },
            facts.map(([label, value]) => el("div", { class: "ledger-fact" },
                el("dt", {}, label),
                el("dd", { class: "number" }, value),
            ))),
        el("div", { class: "next-action" },
            el("span", { class: "ledger-label" }, "接下来"),
            el("p", {}, controlNextAction(state)),
        ),
    );
}

export function renderClockBar(container, state, actions) {
    const clockForm = el("form", { class: "inline-form", on: { submit: (event) => {
        event.preventDefault();
        const input = clockForm.elements.now;
        if (!input.value) {
            input.setCustomValidity("请选择虚拟日期时间");
            input.reportValidity();
            return;
        }
        input.setCustomValidity("");
        actions.setClock(localInputToIso(input.value));
    } } },
    formHead("设为指定业务时刻", "设置后继续走"),
    el("label", { class: "field" },
        el("span", {}, "上海日期时间"),
        el("input", {
            type: "datetime-local",
            name: "now",
            step: "1",
            required: true,
            value: state.clock.now.slice(0, 19),
            on: { input: (event) => event.target.setCustomValidity("") },
        }),
    ),
    el("button", { class: "btn btn-primary", type: "submit" }, "设为指定业务时间"),
    );

    const advanceForm = el("form", { class: "inline-form", on: { submit: (event) => {
        event.preventDefault();
        const input = advanceForm.elements.seconds;
        const seconds = Number(input.value);
        if (!Number.isInteger(seconds) || seconds <= 0) {
            input.setCustomValidity("请输入正整数秒");
            input.reportValidity();
            return;
        }
        input.setCustomValidity("");
        actions.advanceClock(seconds);
    } } },
    formHead("快进", "在当前偏移上累加"),
    el("label", { class: "field" },
        el("span", {}, "快进秒数（正整数）"),
        el("input", {
            type: "number",
            name: "seconds",
            min: "1",
            step: "1",
            required: true,
            value: "60",
            on: { input: (event) => event.target.setCustomValidity("") },
        }),
    ),
    el("div", { class: "quick-steps", role: "group", "aria-label": "快捷快进" },
        QUICK_SECONDS.map(([seconds, label]) => el("button", {
            class: "btn btn-secondary btn-small quick-step",
            type: "button",
            "aria-label": `快进 ${label}（${seconds} 秒）`,
            on: { click: () => actions.advanceClock(seconds) },
        }, `+${label}`)),
    ),
    el("button", { class: "btn btn-secondary", type: "submit" }, "快进业务时间"),
    );

    const restoreForm = el("div", { class: "inline-form" },
        formHead("还原系统时间", "清零偏移，立即生效"),
        el("p", { class: "hint" },
            state.clock.offsetSeconds === 0
                ? "当前已跟随服务端系统时间实时走动。"
                : "还原只改当前业务时间，不修改历史开始就诊时间，也不删除演示记录。"),
        el("button", {
            class: "btn btn-secondary",
            type: "button",
            disabled: state.clock.offsetSeconds === 0,
            on: { click: () => actions.restoreClock() },
        }, "还原系统时间"),
    );

    const operatorForm = el("form", { class: "inline-form", on: { submit: (event) => {
        event.preventDefault();
        const input = operatorForm.elements.operatorName;
        if (!input.value.trim()) {
            input.setCustomValidity("操作员姓名不能为空");
            input.reportValidity();
            return;
        }
        input.setCustomValidity("");
        actions.setOperator(input.value);
    } } },
    formHead("操作员", "仅写入之后的审计"),
    el("label", { class: "field" },
        el("span", {}, "操作员（仅审计标签）"),
        el("input", {
            type: "text",
            name: "operatorName",
            required: true,
            maxlength: "80",
            value: state.operator,
            on: { input: (event) => event.target.setCustomValidity("") },
        }),
    ),
    el("button", { class: "btn btn-secondary", type: "submit" }, "更新操作员"),
    );

    const parts = splitClock(state.clock.now);
    const display = el("div", { class: "clock-readout" },
        el("div", { class: "clock-primary" },
            el("p", { class: "clock-label" }, "当前虚拟时刻"),
            el("time", { class: "clock-time", datetime: state.clock.now },
                el("span", { class: "clock-date" }, parts.date),
                el("span", { class: "clock-hms" }, parts.time),
                el("span", { class: "clock-offset" }, parts.offset),
            ),
            el("p", { class: "hint" },
                `时区 ${state.clock.zone}。业务时间＝系统时间＋偏移量，会实时走动；调时只影响之后的记录，不回算资格或队列。`),
        ),
        el("dl", { class: "clock-facts" },
            fact("时区", state.clock.zone),
            fact("星期", weekdayOf(parts.date)),
            fact("时钟模式", formatOffset(state.clock.offsetSeconds)),
            fact("时间偏移", `${state.clock.offsetSeconds} 秒`),
        ),
    );

    renderInto(container, display, el("div", { class: "clock-forms" },
        clockForm, advanceForm, restoreForm, operatorForm));
}
