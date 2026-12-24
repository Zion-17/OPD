import { el, empty, localInputToIso, renderInto } from "../dom.js";
import { statusLabel } from "../labels.js";

const SEX_OPTIONS = [
    ["UNSPECIFIED", "未说明"],
    ["MALE", "男"],
    ["FEMALE", "女"],
    ["OTHER", "其他"],
];

const PREFIX_RULES = [
    ["PRIORITY_FIRST", "1", "优 · 优先初诊", "已满 80 周岁 · 无 24h 内接诊开始记录"],
    ["STANDARD_FIRST", "3", "普 · 普通初诊", "未满 80 周岁 · 无 24h 内接诊开始记录"],
    ["PRIORITY_RETURN", "2", "优回 · 优先回诊", "已满 80 周岁 · 有 24h 内接诊开始记录"],
    ["STANDARD_RETURN", "4", "回 · 普通回诊", "未满 80 周岁 · 有 24h 内接诊开始记录"],
];

const INTAKE_STATUSES = [
    "PENDING_CHECK_IN",
    "WAITING",
    "CALLED",
    "IN_CONSULTATION",
    "SUSPENDED",
    "ABSENT",
    "CANCELLED",
    "COMPLETED",
];

function intakeNextAction(state, counts) {
    if (counts.PENDING_CHECK_IN > 0) {
        return `有 ${counts.PENDING_CHECK_IN} 位待签到：到院后点“签到”，进入挂号类别的基础队等候，队内按序号后缀数值升序。`;
    }
    const slot = state.visits.find((visit) =>
        visit.status === "CALLED" || visit.status === "IN_CONSULTATION");
    if (slot) {
        return `当前接诊 ${slot.displayNumber} · ${statusLabel(slot.status)}；请回工作台继续。`;
    }
    if (counts.SUSPENDED > 0) {
        return `有 ${counts.SUSPENDED} 位已挂起：可到工作台召回，回到所属类别基础队并按序号后缀落位，不重判资格。`;
    }
    if (counts.ABSENT > 0) {
        return `有 ${counts.ABSENT} 位已过号：可恢复候诊，回到所属类别基础队并按序号后缀落位，或退号。`;
    }
    if (state.finalOrder.length > 0) {
        return `暂无待签到；等候队列还有 ${state.finalOrder.length} 人，可回工作台呼叫、开始接诊或过号。`;
    }
    if (counts.COMPLETED > 0 || counts.CANCELLED > 0) {
        return `本轮已诊结 ${counts.COMPLETED} 人、已取消 ${counts.CANCELLED} 人；可从诊结／已取消记录预选患者，再次挂号取新后缀。`;
    }
    return "从左侧登记一位虚构患者开始；挂号后只进入待签到，不占类别队位。";
}

export function renderIntakeOverview(container, state) {
    const counts = Object.fromEntries(INTAKE_STATUSES.map((status) => [status, 0]));
    for (const visit of state.visits) {
        if (visit.status in counts) {
            counts[visit.status] += 1;
        }
    }
    const rows = INTAKE_STATUSES.map((status) => el("div", { class: "status-tally-row" },
        el("dt", {}, el("span", { class: "tag", data: { status } }, statusLabel(status))),
        el("dd", { class: "number" }, String(counts[status])),
    ));
    renderInto(container,
        el("dl", { class: "status-tally", "aria-label": "在院状态计数" }, rows),
        el("div", { class: "next-action" },
            el("span", { class: "ledger-label" }, "接下来"),
            el("p", {}, intakeNextAction(state, counts)),
        ));
}

export function createRegistrationPanel(container, actions) {
    let mode = "new";
    let lastState = null;
    let draft = newDrafts();

    function newDrafts() {
        return {
            new: { name: "", sex: "UNSPECIFIED", birthDate: "", plannedAt: "" },
            existing: { patientId: "", plannedAt: "" },
        };
    }

    function modeButton(label, value) {
        return el("button", {
            type: "button",
            class: mode === value ? "segment is-active" : "segment",
            "aria-pressed": String(mode === value),
            on: { click: () => {
                mode = value;
                render(lastState);
                container.querySelector(".segment.is-active")?.focus();
            } },
        }, label);
    }

    async function submit(state, form) {
        const plannedInput = form.elements.plannedAt;
        const plannedAt = plannedInput.value ? localInputToIso(plannedInput.value) : null;
        let result;
        if (mode === "existing") {
            const patientId = form.elements.patientId.value;
            if (!patientId) {
                return;
            }
            result = await actions.register({ patientId, plannedAt });
        } else {
            result = await actions.register({
                newPatient: {
                    name: form.elements.name.value,
                    sex: form.elements.sex.value,
                    birthDate: form.elements.birthDate.value,
                },
                plannedAt,
            });
        }
        if (result?.ok) {
            draft = newDrafts();
            render(lastState);
            container.querySelector(".stack-form input, .stack-form select")?.focus();
        }
    }

    function field(labelText, input) {
        return el("label", { class: "field" }, el("span", {}, labelText), input);
    }

    function render(state) {
        lastState = state;
        const patients = state.patients;
        if (mode === "existing"
                && !patients.some((patient) => patient.id === draft.existing.patientId)) {
            draft.existing.patientId = patients.length > 0 ? patients[0].id : "";
        }

        // 出生日期以服务端虚拟时钟的当天为上限，与服务端“出生日期不能晚于挂号日期”同源。
        const virtualToday = state.clock.now.slice(0, 10);
        const form = el("form", {
            class: "stack-form",
            on: { submit: (event) => {
                event.preventDefault();
                void submit(state, form);
            } },
        });
        form.append(el("div", { class: "segmented", role: "group", "aria-label": "挂号对象" },
            modeButton("新患者", "new"),
            modeButton("已有患者", "existing")));

        if (mode === "existing") {
            if (patients.length === 0) {
                form.append(empty("暂无既有患者。", "请先切到“新患者”，建立一份虚构档案。"));
            } else {
                const select = el("select", {
                    name: "patientId",
                    required: true,
                    on: { change: (event) => { draft.existing.patientId = event.target.value; } },
                }, patients.map((patient) => {
                    const option = el("option", { value: patient.id }, `${patient.name} · ${patient.id}`);
                    option.selected = patient.id === draft.existing.patientId;
                    return option;
                }));
                form.append(field("选择既有患者", select));
            }
        } else {
            form.append(
                field("姓名", el("input", {
                    type: "text",
                    name: "name",
                    required: true,
                    maxlength: "80",
                    autocomplete: "off",
                    placeholder: "请输入虚构姓名",
                    value: draft.new.name,
                    on: { input: (event) => { draft.new.name = event.target.value; } },
                })),
                field("性别", el("select", {
                    name: "sex",
                    required: true,
                    on: { change: (event) => { draft.new.sex = event.target.value; } },
                },
                    SEX_OPTIONS.map(([value, label]) => {
                        const option = el("option", { value }, label);
                        option.selected = value === draft.new.sex;
                        return option;
                    }))),
                field(`出生日期（不晚于 ${virtualToday}）`, el("input", {
                    type: "date",
                    name: "birthDate",
                    required: true,
                    max: virtualToday,
                    title: `不能晚于当前虚拟日期 ${virtualToday}`,
                    value: draft.new.birthDate,
                    on: { input: (event) => { draft.new.birthDate = event.target.value; } },
                })),
            );
        }

        form.append(
            field("门诊时间（计划，可选）", el("input", {
                type: "datetime-local",
                name: "plannedAt",
                step: "1",
                value: draft[mode].plannedAt,
                on: { input: (event) => { draft[mode].plannedAt = event.target.value; } },
            })),
            el("button", {
                class: "btn btn-primary",
                type: "submit",
                disabled: mode === "existing" && patients.length === 0,
            }, "挂号取号"),
        );

        const suffix = String(state.nextSuffix).padStart(3, "0");
        const ticket = el("div", { class: "next-ticket" },
            el("div", { class: "ticket-copy" },
                el("span", { class: "ticket-label" }, "下一流水后缀"),
                el("span", { class: "ticket-note" }, "挂号成功才自增 · 四类共用"),
            ),
            el("strong", { class: "ticket-number number" }, suffix),
        );

        const rulebook = el("section", {
            class: "intake-rulebook",
            "aria-labelledby": "intake-rulebook-heading",
        },
            el("div", { class: "section-head" },
                el("h3", { id: "intake-rulebook-heading" }, "显示号怎么读"),
                el("span", {}, "同一后缀，只换前缀"),
            ),
            el("ol", { class: "prefix-rules" }, PREFIX_RULES.map(([category, prefix, label, condition]) =>
                el("li", {},
                    el("span", { class: "prefix-badge", data: { category } }, prefix),
                    el("div", {},
                        el("strong", {}, label),
                        el("p", {}, condition),
                    ),
                ))),
            el("p", { class: "rule-foot" },
                "24 小时窗口按挂号时刻向前回看，以实际接诊开始记录为准；资格在挂号时冻结。人工改优先、恢复自动或调钟都不会重算它。"),
        );

        renderInto(container,
            el("p", { class: "hint registration-lead" },
                "一号只取一个后缀；显示前缀按挂号时冻结的资格判定。提交后进入待签到，不占队位。"),
            ticket,
            form,
            rulebook);
    }

    function select(patientId) {
        mode = "existing";
        draft.existing.patientId = patientId;
        render(lastState);
        container.querySelector("select[name='patientId']")?.focus();
    }

    return { render, select };
}
