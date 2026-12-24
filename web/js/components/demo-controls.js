import { el, renderInto } from "../dom.js";

export function renderDemoControls(container, state, actions) {
    const hasBusinessData = state.patients.length + state.visits.length + state.audit.length > 0;
    const resetImpact = hasBusinessData
        ? `将清除患者 ${state.patients.length} 条、就诊 ${state.visits.length} 条、审计 ${state.audit.length} 条；业务时间恢复跟随系统时间并重置操作员，nextSuffix 回到 1。`
        : "当前没有业务记录；重置仍会让业务时间恢复跟随系统时间、重置操作员与 nextSuffix，版本号继续递增。";

    const example = el("section", {
        class: "demo-option demo-option-example",
        "aria-labelledby": "demo-example-title",
    },
        el("div", { class: "demo-option-head" },
            el("h3", { id: "demo-example-title" }, "固定示例"),
            el("span", { class: "count" }, "需确认"),
        ),
        el("p", { class: "hint" },
            "四类各 4 人全部已签到等候；四类基础队内按序号后缀数值升序，再按四类循环得到最终队列，屏幕前两位受保护。载入后诊室空闲，需显式呼叫→开始接诊→诊结。载入会替换当前患者、就诊、四队、排队顺序与审计，版本号 +1。"),
        el("dl", { class: "demo-brief" },
            el("div", {}, el("dt", {}, "夹具规模"), el("dd", {}, "4 类 × 4 人")),
            el("div", {}, el("dt", {}, "排队顺序"), el("dd", {}, "四类循环 · 1013 起 · 接诊位空闲")),
            el("div", {}, el("dt", {}, "排序依据"), el("dd", {}, "基础队内序号后缀升序 · 四类循环 · 前两位锁定")),
            el("div", {}, el("dt", {}, "下一后缀"), el("dd", { class: "number" }, "017")),
        ),
        el("div", { class: "demo-action-row" },
            el("button", {
                class: "btn btn-primary",
                type: "button",
                on: { click: () => actions.openExampleDialog() },
            }, "载入示例"),
            el("span", { class: "demo-action-note" }, "先确认，再替换"),
        ),
    );

    const reset = el("section", {
        class: "demo-option demo-option-reset",
        "aria-labelledby": "demo-reset-title",
    },
        el("div", { class: "demo-option-head" },
            el("h3", { id: "demo-reset-title" }, "重置演示"),
            el("span", { class: "count count-danger" }, "不可撤销"),
        ),
        el("p", { class: "hint" }, resetImpact),
        el("div", { class: "reset-docket" },
            el("span", {}, "回到初态"),
            el("strong", {}, "2026-12-21 08:30:00"),
            el("span", {}, "演示操作员 · nextSuffix=1"),
            el("span", {}, "revision 只增不退"),
        ),
        el("div", { class: "demo-action-row" },
            el("button", {
                class: "btn btn-danger",
                type: "button",
                on: { click: () => actions.openResetDialog() },
            }, "重置演示"),
            el("span", { class: "demo-action-note" }, "二次确认后清空"),
        ),
    );

    renderInto(container, el("div", { class: "demo-ledger" }, example, reset));
}
