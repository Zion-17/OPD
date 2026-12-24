# OPD 界面设计系统（v2：显式接诊）

## 方向

**门诊候诊台是一张值班台账，不是卡片看板。** 深色命令栏承担定位、视图切换和持续状态；下面是浅色高密度工作纸面。v2 把“当前接诊”提成工作台顶部的一条明确操作带：空闲时它只提示下一位候选（不冒充状态），已叫号时给出开始接诊／重呼／过号／退回候诊／退号，就诊中只给完成当前。位次列只表示候诊顺序，不再用第 1/2 位推导“就诊中/准备”。

当前视觉证据：`docs/qa/evidence/two-level-queue-browser/screenshots/` 的 `02-example-idle-1440x900.png`（最终队列 `1013,3005,2009,4001,…` 与四条基础队）、`03-called-1440x900.png`、`04-in-consultation-1440x900.png`、`05-completed-next-candidate-1440x900.png`、`06-absent-1440x900.png`、`07-intake-cancelled-1440x900.png`、`08-audit-1440x900.png`、`10-patient-details-1440x900.png`、`11-intake-pending-patient-1440x900.png`、`12-patient-details-cancelled-1440x900.png`，以及 `13-hold-removed-1440x900.png`、`14-recall-restored-original-position-1440x900.png`、`15-priority-change-reorders-by-base-queue-suffix-1440x900.png`（无头 Chrome 159，1440×900）。旧 `docs/qa/evidence/state-machine-browser/`、`docs/qa/evidence/20261221-130152/` 与 `screenshots/p4-*` 是历史，不再代表当前界面。

## 视图与导航

- **工作台**（快捷键 `1`）：唯一主视图。左侧主面板依次是：面板标题“候诊顺序”＋摘要（`N 人候诊 · 接诊位空闲／已叫号／就诊中`）→ `#consultation-panel` 当前接诊区 → 候诊表（位次、号码、患者、类别、当前状态“候诊”+首位“下一位”小标、可用操作）。规则提示写明“四类基础队内后缀升序 · 两级插一隔一：优患↔优回、普患↔普回各自交替，再优先队↔普通队交替 · 位次不决定就诊状态”。右栏是四条基础候诊队（只计 WAITING，各类内按 suffix 升序）与“已挂起 / 已过号”。
- **取号与到场**（`2`）：三列在院台账。左列登记表单、下一流水后缀票根与四类号段/资格口径；中列待签到（签到、退号）与“已完成 / 已取消”只读区（再次挂号仅预选）；右列在院状态计数（含已叫号、已过号、已取消）与“接下来”。
- **审计**（`3`）：只追加流水，涵盖新动作：叫号、重呼、开始接诊、过号、恢复候诊、退号等；只显示有原因与换队信息的行内说明。
- **控制台**（`4`）：虚拟时钟／设时（可回拨）／快进／操作员；固定示例／重置；右侧当前台账“当前接诊”或“下一位候选 · 接诊位空闲”、候诊/叫号/在诊/挂起/过号/完成/取消计数与快捷键。

顶栏标签仍是真实链接 `#workspace/#intake/#audit/#control`；浏览器前进／后退可恢复视图；数字键 `1–4` 在非输入焦点且无弹窗时生效。视图内文字用 `textContent`。

## 版式

- `app-shell` 固定视口高度（`100vh/100dvh`）；页面本体不纵向滚动；只允许候诊表、审计或长表单在面板内部滚动。1440×900 实测新增当前接诊区后，示例从 16 行候诊变 15 行（4001 被叫出候诊队）时表格仍在一屏内（见 `03-called` 截图）；接诊区占用约 110px；必要时候诊表内部滚动。
- 顶栏 54px；工作台 `minmax(0,1fr) 376px` 两栏；`#consultation-panel` `flex: 0 0 auto`，`#final-queue` `flex: 1` 内 `.table-wrap` 滚动。窄屏（≤980px）单列、页面恢复滚动、导航可横向卷动；≤620px 进一步压缩。
- 状态用文字标签 + 颜色：`候诊` 灰绿；`已叫号` 金褐（`CALLED`）；`就诊中` 深 teal；`已挂起` 米黄；`已过号` 浅赤；`已取消` 中性灰；`已完成` 灰绿。`data-next="true"` 的候诊首行有浅米底提示“下一位”，但不改变状态。
- 当前接诊卡片左边 3px 竖线：空闲灰绿、已叫号金褐、就诊中 teal；卡片内为标题行、个人信息（大号等宽号码 + 姓名 + 类别标签 + 人工标记）、说明行（时间与规则提示）与动作行。

## 色彩

仍为 **Restrained + 深色命令栏**：白纸、灰绿中性背景、深墨绿顶栏、朱红信号色。保留原 token：`--surface #fff`、`--bg #eef0eb`、`--surface-soft #f6f7f3`、`--ink #172223`、`--teal #0d5f62`、`--teal-dark #0a494c`、`--accent #c9432d`、顶栏 `#13282b`。v2 新增状态标签（`CALLED`、`ABSENT`、`CANCELLED`、`IDLE`）沿用同一语义色系；状态绝不只靠颜色，标签文字同时存在。

## 字体与数字

- UI：`Segoe UI / Microsoft YaHei UI / PingFang SC` 系统 sans 栈；号码、时间、序号、计数用 `Bahnschrift / Cascadia Mono / Consolas` 数据栈。标题 19px、面板标题 14px、正文 12.5–13px、辅助 10.5–11.5px。当前接诊的主号码 18px。
- 不引第三方字体；无远程资源。

## 组件规则

- **当前接诊区**（新 `consultation-panel`）只根据快照里 `CALLED`/`IN_CONSULTATION` 的就诊或 `finalOrder[0]` 候选渲染；按钮出现与服务端 `allowedActions` 一致（前端不重算规则；`CALL` 只对 `allowedActions` 含 `CALL` 的首位出现）。空闲时文案明确“下一位候选”；叫号后“已叫号”；开始接诊后显示实际开始时间。
- **候诊表**（`final-queue`）只列 `finalOrder`（四条基础队经两级插一隔一得到的最终队列，全部 WAITING；不是全局 suffix 升序）。动作：`CALL` 主按钮（仅可叫的最终队首）→ 叫号；`HOLD` 挂起；`CHANGE_PRIORITY` 改为优先/普通标记（改类别与前缀、不改后缀；进入目标基础队按 suffix 落位并重算最终名次）；`RESTORE_AUTO` 恢复自动标记（同理）；`CANCEL` 退号。`COMPLETE` 只出现在当前接诊区（就诊中）。没有“准备”“不可操作”行。
- **右侧暂离区**（`suspended-panel`）：已挂起卡片（`heldAt`、召回、退号）；已过号卡片（`calledAt`、恢复候诊、退号）。召回/恢复候诊回到所属类别基础队并按 suffix 落位，最终队列按两级交替重算；空态文案说明二者都不在候诊顺序里。
- **待签到**：签到 + 退号；**终态区**：已完成（开始/完成时间）+ 已取消（退号时间或“未开始接诊”），只读、再次挂号仅预选。
- 弹窗只用于必须的原因与确认：人工改优先标记/恢复自动标记、**退号**（原因必填；确认按钮“确认退号”）；示例/重置确认。改优先弹窗明确“后缀不变；进入目标类别基础队按 suffix 落位，最终候诊顺序按两级插一隔一重算，名次可能提前或推后”，按钮为“改为优先/普通”“确认改为优先/普通”。取消不发请求，确认才发。空原因在弹窗内原地 `role=alert`；Tab/Shift+Tab 陷阱、Esc/取消/成功关闭后焦点回原触发或同就诊新控件。
- 成功/失败通知仍是顶部右侧 toast；成功后自动消失、失败保留更久。所有动态内容用 `textContent`，禁止 `innerHTML`；每次操作后重绘保留焦点：按 id/name/aria-label → 同 `data-visit-id` → 同文案 → 同视图顺序回退。行内动作按钮的可访问名含显示号与姓名。
- **患者字段分布（ADR-003）**：不新增主表列。候诊行显示号下加“序号 N”小字，姓名下加“性别 · 年龄”小字（两行紧贴内容，行高仍 32px，16 行保持一屏）；当前接诊、右栏四类队、待签到/暂离/终态卡片名称都可点击。`patient-profile` 用 `<dialog class="dialog-wide">`，标题“患者资料 · 显示号 姓名”，上方显示号+姓名+性别年龄+类别/状态标签，下面按“身份 / 优先与回诊 / 时间与到场”三组两列字段格（≤620px 单列），底部只有“关闭”。字段为只读事实；不出现可编辑控件，不照抄 Excel 配色或 HIS 多栏。
- **患者ID与出生日期上限（ADR-004）**：全部患者（含固定示例与旧数据）统一为 `P0001…` 顺序编号，旧 `p-example-XX`/`p-UUID` 加载时按患者顺序幂等重编并同步就诊引用，下次保存写回；患者资料与已有患者下拉显示新ID。挂号出生日期 `<input type="date">` 的 `max` 为当前虚拟日期，标签写明“不晚于 YYYY-MM-DD”，未来日期被浏览器约束校验拦下。
- 忙碌时全局按钮禁用、`is-busy` 防重入；过期 revision 409 时只重读最新状态并提示，不自动重放写命令。`prefers-reduced-motion` 下过渡降至 0.01ms。

## 证据与维护

- 当前浏览器证据：`docs/qa/evidence/two-level-queue-browser/report.json`（89/89、0 控制台错误）与 15 张 `screenshots/`。运行：`node tools/qa-state-machine-browser.mjs`。静态检查：`node tools/qa-static.mjs --out docs/qa/evidence/two-level-queue-static.json` → 30/30（含白名单精确、无危险模式、CSP）。旧 `docs/qa/evidence/state-machine-browser/` 与 `state-machine-static.json` 是 ADR-005 历史证据。
- 性能实测与口径在 README.md 与 AGENTS.md §6：写入 pipeline 基线 mean 8.254ms/121.1 ops/s → 优化后 3.400–3.537ms、282.7–294.1 ops/s（约 2.36×，3 次）；不是 UI 密度数据。旧 `benchmarks/ui-*.json`、`tools/ui-benchmark.mjs` 是 v1 历史，v2 未重跑 UI 密度基准，故不引用旧密度数字作为 v2 结论。
- 未做 NVDA/VoiceOver 真人测试、Firefox/Safari/Edge 复测、触摸设备复测、长时浸泡/并发压测；v1 的旧可访问性与 5 档视口证据不代表已复测 v2。仅本机 Windows + Chrome 159 无头、JDK 17、PowerShell 5.1。
