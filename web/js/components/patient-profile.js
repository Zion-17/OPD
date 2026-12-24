import { el } from "../dom.js";
import { categoryLabel, formatTime, statusLabel } from "../labels.js";

const SEX_LABELS = Object.freeze({
    MALE: "男",
    FEMALE: "女",
    OTHER: "其他",
    UNSPECIFIED: "未说明",
});

export function sexLabel(code) {
    return SEX_LABELS[code] ?? "—";
}

function ageLabel(patient) {
    return Number.isInteger(patient?.age) ? `${patient.age} 岁` : "—";
}

export function patientBrief(patient) {
    if (!patient) {
        return "";
    }
    return `${sexLabel(patient.sex)} · ${ageLabel(patient)}`;
}

/**
 * 姓名本身就是患者资料的入口；性别与年龄作为第二行小字紧邻姓名，不占独立列。
 */
export function patientLink(visit, patient, actions, { inline = false, brief = true } = {}) {
    const name = patient?.name ?? visit?.patientId ?? "";
    return el("button", {
        class: inline ? "patient-link patient-link--inline" : "patient-link",
        type: "button",
        "aria-haspopup": "dialog",
        "aria-label": `查看 ${visit?.displayNumber ?? ""} ${name} 的患者资料`,
        title: "查看患者资料",
        on: { click: () => actions.openPatient(visit.id) },
    },
        el("span", { class: "patient-link-name" }, name),
        brief && patient ? el("span", { class: "patient-brief" }, patientBrief(patient)) : null,
    );
}

function yesNo(value) {
    return value ? "是" : "否";
}

function fact(label, value, note = null) {
    return el("div", { class: "profile-fact" },
        el("dt", {}, label),
        el("dd", {},
            el("span", { class: "profile-value" }, value),
            note ? el("span", { class: "profile-note" }, note) : null,
        ),
    );
}

function group(title, facts) {
    return el("section", { class: "profile-group" },
        el("h3", {}, title),
        el("dl", { class: "profile-grid" }, facts),
    );
}

/**
 * 患者资料按“身份 / 优先与回诊 / 时间与到场”分组，避免把字段排成一条长带。
 */
export function renderPatientProfile(visit, patient) {
    const checkedIn = typeof visit.checkedIn === "boolean"
        ? visit.checkedIn
        : visit.checkedInAt != null;
    const priorityNote = visit.manualPriorityOverride != null
        ? `人工覆盖；挂号时自动判定为${visit.autoPriority ? "优先" : "普通"}`
        : "自动判定，挂号时冻结";
    const ageNote = Number.isInteger(patient.age)
        ? `出生日期 ${patient.birthDate}`
        : `出生日期 ${patient.birthDate}；当前虚拟日期下口径未定`;
    return el("div", { class: "patient-profile", data: { patientId: patient.id } },
        el("header", { class: "profile-head" },
            el("div", { class: "profile-person" },
                el("strong", { class: "number profile-number" }, visit.displayNumber),
                el("div", {},
                    el("p", { class: "profile-name" }, patient.name),
                    el("p", { class: "profile-brief" }, patientBrief(patient)),
                ),
            ),
            el("div", { class: "tag-row profile-tags" },
                el("span", { class: "tag", data: { category: visit.category } },
                    categoryLabel(visit.category)),
                el("span", { class: "tag", data: { status: visit.status } },
                    statusLabel(visit.status)),
            ),
        ),
        group("身份", [
            fact("患者ID", patient.id),
            fact("患者序号", String(visit.suffix)),
            fact("患者姓名", patient.name),
            fact("性别", sexLabel(patient.sex)),
            fact("年龄", ageLabel(patient), ageNote),
        ]),
        group("优先与回诊", [
            fact("是否优先", yesNo(visit.effectivePriority), priorityNote),
            fact("是否回诊", yesNo(visit.autoReturn), "挂号时冻结"),
        ]),
        group("时间与到场", [
            fact("挂号时间", formatTime(visit.registeredAt)),
            fact("门诊时间", visit.plannedAt ? formatTime(visit.plannedAt) : "—",
                visit.plannedAt ? "计划就诊，仅展示" : "未填写计划就诊时间"),
            fact("是否签到", yesNo(checkedIn)),
            fact("签到时间", formatTime(visit.checkedInAt)),
            fact("等候状态", statusLabel(visit.status)),
        ]),
    );
}
