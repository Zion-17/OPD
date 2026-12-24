# 门诊排队演示系统

本机 Java 17 教学演示台。**2026-12-24 起按 [ADR-008](docs/adr/ADR-008-screen-top-two-and-waiting-recall.md) 与 [ADR-009](docs/adr/ADR-009-tv-style-screen-and-on-screen-identity-lock.md) 执行：排序仍沿用固定四类循环“优先患者→普通患者→优先回诊→普通回诊”和各类基础队内 suffix 升序；第一次呼叫前屏幕为空、全员显示等候，呼叫后屏幕前两位才是受保护的两个特殊位次：第一位呼叫中/就诊中，第二位等候队首显示准备；接诊位暂时无人时，等候队首两位占据屏幕均显示准备。第一位挂起/诊结等离场后，原第二位升到第一位仍保持准备、原第三位升到第二位准备，医生再次“呼叫”后才进入呼叫中；新签到、召回、过号恢复、退回候诊、他人改优先不得挤占屏幕前两位，已上屏候诊者优先状态冻结；大屏卡片对在屏者不渲染“改为优先/改为普通/恢复自动”（服务端提交时同样 409 拒绝），首次呼叫前不锁、离屏后解锁；大屏卡片同时不显示优/普/优回/回类别标签与“人工”覆盖标记（屏下等候表、当前接诊区、四类基础队照常显示）。挂起允许候诊、呼叫中、就诊中；就诊中挂起保留第一次实际开始时间，重新开始接诊不覆盖。显示状态链为等候→准备→呼叫中→就诊中→诊结（准备仍为 WAITING 显示态，不新增底层状态）；工作台内嵌患者大屏改为居中电视式窗口（不超过 760px、纸白底墨绿字、窄墨绿边框与底座），前两位上下两行堆叠，下方接屏幕下方完整等候列表。**业务时钟默认跟随服务端系统时间实时走动（`业务时间＝系统时间＋偏移量`），保留快进与“还原系统时间”；自动回诊在挂号时按业务时间 `T` 与同一患者历史 `actualStartAt ∈ [T−24h, T)` 判定并冻结。此前 [ADR-007](docs/adr/ADR-007-realtime-clock-and-locked-rotating-queue.md) 中“锁定纯候诊队列前两位/准备仅在无已叫号时显示/挂起仅限候诊/就诊中仅可完成”的口径已被 ADR-008 取代，其余时钟与排序基础沿用；[ADR-001](docs/adr/ADR-001-explicit-consultation-state-machine.md) 的显式状态机、单接诊位，[ADR-003](docs/adr/ADR-003-patient-info-display.md) 患者资料，[ADR-004](docs/adr/ADR-004-patient-id-and-birth-date-limit.md) 患者顺序ID与出生日期上限继续有效。

> 旧的 v3.0 规则（位次即状态、完成自动补位为新就诊中）与 `docs/qa/report.md`、`docs/qa/evidence/20261221-130152/` 是 v1 历史；ADR-005、ADR-006 的旧排序条款只留作历史。当前规则、接口与验收以 [AGENTS.md](AGENTS.md) 顶部 ADR-007 覆盖说明、[ADR-007](docs/adr/ADR-007-realtime-clock-and-locked-rotating-queue.md)、ADR-003、ADR-004 与 ADR-001 中未被取代的状态机条款为准；`需求共识-v3.0.md` 顶部有取代说明。编号、年龄／24h 资格、单接诊位、审计、事务、持久化与 HTTP 语义沿用。

> 数据怎么从浏览器页面流到内存、磁盘再回来，见 [项目数据流图（大白话版）](docs/项目数据流图.md)：Mermaid 图、逐条数据线解释、每个源码文件的职责，以及挂号/开始接诊/保存/恢复的完整路径。

## 运行与验证

在本目录执行（Windows PowerShell 5.1 实测，无 `pwsh`）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/run.ps1 -Port 8080
```

启动后打开 `http://127.0.0.1:8080/`。`run.ps1` 默认数据目录 `data/`，`scripts/run.ps1 -Port 8080 -DataDir <目录>` 可隔离；`java -cp build/classes opd.App --port 1..65535 --data-dir <目录> --web-dir web` 等价。测试与压测使用临时端口／临时目录，不写 `data/`。服务只监听回环，离线可用；仅虚构数据，不能用于真实医疗。

当前自动测试（`scripts/test.ps1`）：**1205 checks 全 PASS** —— `FoundationTest 101`、`QueueEngineTest 122`、`OpdServiceTest 499`、`PersistenceTest 116`、`HttpApiTest 367`。

当前浏览器与静态证据：

```powershell
node tools/qa-screen-browser.mjs           # 当前患者大屏/电视窗口排版/前两位递补/挂起整队刷新/在屏身份锁定/去类别与人工标记验证：41/41 断言，0 控制台错误
node tools/qa-static.mjs --out docs/qa/evidence/two-level-queue-static.json   # 30/30
node tools/perf-bench.mjs --writes 150 --reads 30 --out benchmarks/perf-after-run1.json
node tools/perf-bench.mjs --classes build/baseline-classes --writes 150 --reads 30 --out benchmarks/perf-before-rerun.json
```

`tools/qa-screen-browser.mjs` 起一个隔离服务（临时端口、临时数据目录）与无头 Chrome 1440×900，验证：电视窗口不超过 760px、在主列内水平居中、两张卡片单列上下堆叠、纸白底墨色文字；首次呼叫前大屏为空、16 人全部在下方等候表，且队首 1013 仍可经 API 人工降级并恢复自动；呼叫 1013 后大屏第一位呼叫中、第二位 3005 准备，3005 卡片不显示改为优先/改为普通/恢复自动（挂起、退号保留），呼叫中与准备位的升级、降级、恢复自动直连 POST 均 409 且版本、审计不变；大屏卡片不显示优/普等类别标签与“人工”覆盖标记；挂起准备者 3005 后整条候诊队列按现行规则重新派生（屏幕下方为 `3006,2009,4001,1015,…`），新队首 1014 补到第二位且同样无身份按钮；召回 3005 回到屏幕下方队首（`3005,2009,4001,…`）不挤掉 1014；开始接诊后 1013 就诊中、1014 准备且就诊中不可降级；挂起就诊中 1013 后整条队列再次刷新，1014 升第一位、3005 升第二位且两者仍为准备、均无身份按钮，3005 升级被拒；再次呼叫 1014 后进入呼叫中、3005 保持准备；追加场景：人工覆盖并升为优先的 1005 上屏后，当前接诊区仍带“优/人工”，电视屏卡片不显示类别标签与“人工”标记。报告 `docs/qa/evidence/screen-workbench-browser/report.json`，截图在其 `screenshots/`。`tools/qa-state-machine-browser.mjs` 与 `docs/qa/evidence/state-machine-browser/`、`docs/qa/evidence/two-level-queue-browser/` 为 ADR-007 之前的历史 QA，不再作为当前验收依据。

`tools/qa-browser.mjs`、`qa-http.mjs`、`qa-density.mjs`、`ui-benchmark.mjs` 是 v1 历史 QA 工具，未按 schemaVersion 2 重写，当前可能不再通过；`docs/qa/report.md` 等旧报告保留为 v1 历史，不是当前验收依据。

## 现行规则摘要（ADR-008，2026-12-24；挂起整队刷新见 ADR-010）

- **四类基础队**仍各自只装 WAITING 并按 suffix 数值升序；显示号/统一后缀流水和人工升降级不变（后缀不变，只换前缀）。
- **最终顺序**仍按固定循环“优患→普患→优回→普回”取各类队首，基础队内 suffix 升序，空类跳过；叫号/退号只移除本人，其余顺序保持；**挂起成功后整条候诊队列按现行规则重新派生**（[ADR-010](docs/adr/ADR-010-hold-refreshes-waiting-queue.md)），屏幕前两位仍受保护。
- **屏幕前两位保护**：第一次呼叫前屏幕为空；呼叫后屏幕第一位为呼叫中/就诊中、第二位为等候队首准备。接诊位暂时无人但已呼叫过时，等候队首两位占屏（均准备）。新签到、召回、退回/恢复候诊、屏幕下方改优先都不得挤掉屏幕前两位；已上屏候诊者的优先状态冻结。
- **递补与“准备”**：第一位挂起/诊结/其他离场后，原第二位升第一位仍保持“准备”，原第三位升第二位准备；必须再次呼叫，第一位才进入呼叫中/就诊中。第二位挂起时先刷新整队，再由刷新后的等候队首补准备（示例：挂起 3005 后 1014 补位）。底层仍不新增 READY 状态。
- **业务时钟**：`业务时间＝系统时间＋偏移量`，默认偏移 0，跟随服务端系统时间（Asia/Shanghai）每秒走动；保留快进，新增“还原系统时间”清偏移；自然走时不写盘、不推进 revision；调时只影响之后记录，不改历史时间与已冻结资格。
- **自动回诊**：挂号时取业务时间 `T`，同一 `patientId` 历史 `actualStartAt` 存在 `T−24h ≤ actualStartAt < T` 即回诊；正好 24h 算，超过不算；只在点“开始接诊”写 `actualStartAt`，挂号时冻结，之后不重算。

## 旧 ADR-006 规则摘要（历史，冲突处以 ADR-007 为准）

- **一个后缀流水**：`nextSuffix` 从 1 开始；后缀至少 3 位左补零、>999 自然增位；显示号 = 类别前缀（优 1 / 普 3 / 优回 2 / 回 4）+ 后缀。改优先只换前缀；**退号也不回收、不复用后缀**；只有重置或示例夹具各自设定 `nextSuffix`。
- **全部患者统一顺序ID**：新患者自动ID为 `P0001、P0002…`（`P` + 至少 4 位左补零序号，>9999 自然增位），由现有 `P<数字>` 患者ID的最大序号 + 1 推导，不新增持久化计数器。固定示例 `DemoFixture` 的患者为 `P0001–P0016`。加载旧 v2 数据时，只要任一患者ID不是当前 `P` 格式（旧 `p-example-XX`、`p-UUID` 或混合状态），`StateCodec.decodeDetailed` 按患者列表顺序把全部患者重编为 `P0001…Pnnnn`，并同步更新 `visits[].patientId`；姓名、生日、号、状态、队列、`finalOrder`、审计与 `revision` 不变。仅加载不改写磁盘，下次成功保存写回（旧主按备份轮换保留），重开映射幂等。失败挂号不占号；显式重置清空患者后从 `P0001` 重新开始。`visitId` 仍由可注入 `IdGenerator` 生成，不在界面显示。
- **出生日期不能晚于挂号虚拟日期**：挂号页 `<input type="date">` 的 `max`＝当前 `state.clock.now` 的上海日期，标签写明“不晚于 YYYY-MM-DD”；未来日期被浏览器约束校验拦下。服务端仍由 `AgePriorityPolicy` 拒绝 `birthDate > 挂号日期`（400 `VALIDATION_ERROR`、`field=birthDate`，不耗号/不耗后缀/不改状态）；等于挂号当天合法。
- **资格挂号时判一次并冻结**：满 80 周岁（生日当天算）→ 自动优先标记；同一患者历史 `actualStartAt` ∈ `[T−24h, T)` → 自动回诊（整 24h 算、早 1 秒不算）。两项标记仍然冻结、影响类别与显示前缀；类别决定进入哪条基础候诊队并按两级交替影响最终名次。`actualStartAt` 只在“开始接诊”时写一次、不覆盖、不删除；叫号、重呼、过号、恢复候诊、退回候诊、退号、挂起、召回、改级、恢复自动、完成都不写它。
- **四类基础候诊队，队内按 suffix 整数升序**：四个 `queues.*` 各自只装该类 `WAITING`，各类内部按 suffix 数值升序（999 在 1000 前），不看签到先后、计划时间、改级/挂起/召回时间；`CALLED`/`IN_CONSULTATION` 不在候诊表。`finalOrder` 是四条基础队经两级“插一隔一”得到的最终队列，**不是 suffix 全局升序**。它只决定叫号顺序，不反推状态；`READY` 已删除；接诊位空闲时 `finalOrder[0]` 在 UI 显示为“下一位候选”。
- **两级插一隔一**：优先队＝优先患者与优先回诊轮流各取 1（优先患者先手）；普通队＝普通患者与普通回诊轮流各取 1（普通患者先手）；最终队列＝优先队与普通队轮流各取 1（优先队先手）。任一子队取空就跳过、不占空位，另一子队余下者按原顺序接在后面。与四类平铺四拍不同（不均衡示例见 [ADR-006](docs/adr/ADR-006-two-level-alternating-suffix-queue.md) §5）。
- **较小老后缀可以晚进入候诊**：新发号只会更大，但先取号仍待签到、`CALLED`/`ABSENT` 退回恢复、`SUSPENDED` 召回、改级等都会让已发小后缀重新成为 `WAITING`；进入所属类别基础队时按 suffix 数值落位（不是在类别队尾，也不保存原数组下标），再重算两级交替。例如同属普通患者基础队中 suffix 3 已候诊、suffix 1 晚签到，基础队变为 1、3，最终队列随之重算。召回同理回到原类别基础队的 suffix 位置；若期间有更小老后缀进入同类别，较小号在前。
- **优先/回诊真实影响名次**：自动优先（满 80 岁）、人工优先覆盖、恢复自动、回诊标记仍决定类别与前缀（如 3005→1005），并进入对应基础队按 suffix 落位；改优先/恢复自动只改类别与前缀、不改 suffix，但会改变基础队列成员，最终队列按两级交替重算，名次可能提前或推后（3005 升级为 1005 后按 suffix 5 排在 1013 前，成为最终队首；2010 降级为 4010 后退出优先回诊、进入普通回诊基础队末尾并重算）。本轮不加迟到截止、过号惩罚/次数、挂起到期或额外优先例外；小号晚到在所属基础队内前插、反复过号可回位属于已确认的纯规则后果。
- **唯一接诊位**：同一时刻至多一人处于 `CALLED` 或 `IN_CONSULTATION`。在接诊位者已离开候诊队列，不在 `finalOrder` 里；别人签到／召回／改级／挂起只改候诊顺序，**不能把在诊者降级**。
- **状态机**（`allowedActions` 由整份状态推导，服务端强制）：

  | 状态 | 可执行动作 |
  |---|---|
  | 待签到 | 签到 → 候诊（进入挂号类别的基础队并按 suffix 数值升序落位）；退号（原因必填）→ 已取消 |
  | 候诊 | 叫号（仅当接诊位空闲且是 `finalOrder[0]`）→ 已叫号出队；挂起 → 已挂起；改优先标记／恢复自动标记（原因必填，改类别/前缀、不改后缀；进入目标类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化）；退号 → 已取消 |
  | 已叫号 | 重呼（状态不变，更新 `calledAt`）；开始接诊 → 就诊中并写 `actualStartAt`；过号 → 已过号并释放接诊位；退回候诊 → 回所属类别基础队按 suffix 落位；退号 → 已取消 |
  | 就诊中 | 仅 完成当前 → 已完成并释放接诊位；**不自动叫下一位** |
  | 已挂起 | 召回 → 候诊（回所属类别基础队并按原 suffix 在当前同类别候诊中落位）；退号 → 已取消 |
  | 已过号 | 恢复候诊 → 候诊（回所属类别基础队按 suffix 落位）；退号 → 已取消 |
  | 已完成／已取消 | 只读，可另取新号再挂号 |

- **退号**：仅未开始接诊的状态（待签到、候诊、已叫号、已挂起、已过号）可退号，原因去空白后非空；终态 `CANCELLED` 释放活动挂号限制、后缀作废不复用、不写 `actualStartAt`。“同一患者至多一条未完成挂号”中的终态 = `COMPLETED` 或 `CANCELLED`；`ABSENT` 仍占用，须恢复候诊或退号。
- **完成当前**只允许 `IN_CONSULTATION`。叫号后该人移出候诊表，剩余候诊者先保持四条基础队内 suffix 升序、再重算两级交替；完成后只释放接诊位，不自动叫下一位。固定示例最终队首是 1013；叫号 1013 后由优先患者 1014 补位为下一位候选。
- **审计**：每次成功业务动作追加一条只追加记录（序号、虚拟时间、操作员、动作、对象、前后号／类别／状态、原因、换队信息）。动作：`REGISTER, CHECK_IN, CALL, RE_CALL, START_CONSULTATION, NO_SHOW, REQUEUE, HOLD, RECALL, CHANGE_PRIORITY, RESTORE_AUTO, CANCEL, COMPLETE`。人工改优先、恢复自动、退号必须原因。失败不改号、队列、状态、审计、`revision`。调钟、操作员、示例、重置不追加业务审计。
- **固定示例**：16 人的患者、后缀与类别保持不变，全部已签到候诊、诊室空闲；四条基础队各自按 suffix 升序（普通回诊 4001..4004、普通患者 3005..3008、优先回诊 2009..2012、优先患者 1013..1016）；两级交替后的最终队列与原始 Excel 一致：`1013、3005、2009、4001、1014、3006、2010、4002、1015、3007、2011、4003、1016、3008、2012、4004`（suffix 13,5,9,1,14,6,10,2,15,7,11,3,16,8,12,4）。`1013` 是“下一位候选”；整表不是 suffix 升序。规则与迁移见 [ADR-006](docs/adr/ADR-006-two-level-alternating-suffix-queue.md)。

## 患者资料展示（P8）

- 在原有四视图、单诊室的操作路径上改，不改主表列数、不搬 HIS 多诊室或拖拽，也不把 Excel 穿插图做成页面图表（[ADR-003](docs/adr/ADR-003-patient-info-display.md)）。
- 候诊行的显示号下显示“序号 N”（`suffix`），姓名下显示“性别 · 年龄”；当前接诊、候诊、右栏四类队、待签到、已挂起/已过号、已完成/已取消里的患者姓名都是资料入口。
- 点击姓名打开 `<dialog>` 患者资料，按“身份 / 优先与回诊 / 时间与到场”分组显示：患者ID、患者序号、患者姓名、性别、年龄、是否优先、是否回诊、挂号时间、门诊时间、等候状态、是否签到（另附出生日期、签到时间）。关闭后聚焦回原入口。
- 口径：是否优先=`effectivePriority`（附自动/人工来源），是否回诊=`autoReturn`，门诊时间=`plannedAt`（计划就诊，仅展示），等候状态=`status`，是否签到=`checkedIn`。`patients[].age`、`visits[].checkedIn` 是 `StateCodec.toSnapshot` 生成的 API 只读派生字段，不写盘、不改 schemaVersion；年龄按当前虚拟日期算周岁，不重算挂号时冻结的资格，2 月 29 日口径未定的当天返回 `null`（页面“—”）。

## 目录与组件

- `src/main/java/opd/domain/model/`：`Patient`、`Visit`（新增 `calledAt`、`cancelledAt`）、`VisitStatus`（`PENDING_CHECK_IN, WAITING, CALLED, IN_CONSULTATION, SUSPENDED, ABSENT, CANCELLED, COMPLETED`）、`QueueCategory`、`AllowedAction`、`AuditAction`、`AuditEntry`、`VirtualClock`、`AppState`（`SCHEMA_VERSION=2`）。
- `domain/rules/`：`Numbering`、`PatientNumbering`（患者顺序ID `P0001…`：新患者取号、当前格式判定）、`AgePriorityPolicy`、`PatientAge`（只用于展示年龄）、`ReturnVisitPolicy`、`QueueEngine`（`allowedActions(state, visit)`、`call/reCall/startConsultation/noShow/requeue/cancel` 等；`resort` 已删除）、`InvariantChecker`、`DemoFixture`、`OpdError`、`OpdException`。
- `application/`：`OpdService` 统一串行事务，新增 `call/reCall/startConsultation/noShow/requeue/cancel`；`StateRepository`、`IdGenerator`（现只生成 visitId）。
- `infrastructure/json/`：`Json`、`StateCodec`（`toMap`/`encode` 为持久化格式；`toSnapshot` 追加 `age`、`checkedIn` 两个 API 只读派生字段；`allowedActions` 由整状态核对；`UnsupportedSchemaVersionException`）、`infrastructure/persistence/`：`FileStateRepository`、`StateStoreException`。
- `http/`：`ApiHandler`（新增 `/call`、`/call-again`、`/start`、`/no-show`、`/requeue`、`/cancel`）、`StaticFiles` 白名单新增 `js/components/consultation-panel.js`、`HttpApp`；`App.java`。
- `web/`：`index.html`、`styles.css`、`favicon.svg`、`js/{app,api,dom,labels}.js` 与 12 个组件：`clock-bar`、`registration-panel`、`pending-list`、`source-queues`、`final-queue`、**`patient-profile`（患者资料入口与分组弹窗）**、**`consultation-panel`（当前接诊区）**、`suspended-panel`（已挂起 + 已过号）、`completed-panel`（已完成 + 已取消）、`audit-log`、`dialogs`、`demo-controls`。
- `src/test/java/opd/`：`FoundationTest`、`QueueEngineTest`、`OpdServiceTest`、`PersistenceTest`、`HttpApiTest`、`TestKit`、`AllTests`。
- `tools/perf-bench.mjs`（隔离端口/数据，写 `clock/advance` 往返测量；`--classes` 可对比旧类）、`tools/qa-state-machine-browser.mjs`；`docs/adr/ADR-001-*.md`、`docs/adr/ADR-006-two-level-alternating-suffix-queue.md`；当前证据 `docs/qa/evidence/two-level-queue-browser/`、`docs/qa/evidence/two-level-queue-static.json`（旧 `state-machine-*` 是历史）；`benchmarks/perf-*.json`。
- 技术栈保持：Java 17 + JDK `HttpServer` + 原生 HTML/CSS/ES module；无 Spring／数据库／前端框架／npm 构建／远程资源；运行期仅 Java。Node 只用于开发期 QA/性能脚本。`data/`、`build/` 不提交。

## HTTP 接口

除两个 GET 外均为写命令，必须带整数 `expectedRevision`；`{id}` 是 visitId。成功统一 HTTP 200 `{ok:true,state:<完整最新快照>}`；失败 `{ok:false,error:{code,message,field?}}` 无堆栈。成功先持久化后发布、`revision++`。

| 方法与路径 | 请求体／语义 |
|---|---|
| `GET /api/state`、`GET /api/health` | 完整快照／探活 |
| `POST /api/registrations` | `{patientId}` 或 `{newPatient:{name,sex,birthDate}}` 二选一，可附 `plannedAt`；新患者自动ID `P0001…`；`birthDate` 晚于挂号虚拟日期 → 400 `VALIDATION_ERROR`（`field=birthDate`）；失败不耗号；同患者已有非终态就诊 → 409 `DUPLICATE_ACTIVE_VISIT` |
| `POST /api/visits/{id}/check-in` | `{}`；仅待签到 → WAITING，进入挂号类别的基础候诊队并按 suffix 数值升序落位 |
| `POST /api/visits/{id}/call` | `{}`；仅 WAITING 且 `finalOrder[0]` 且接诊位空闲 → CALLED；否则 409 `ACTION_NOT_ALLOWED` |
| `POST /api/visits/{id}/call-again` | `{}`；仅 CALLED → 保持 CALLED、更新 `calledAt`、追加 `RE_CALL` 审计 |
| `POST /api/visits/{id}/start` | `{}`；仅 CALLED → IN_CONSULTATION，写 `actualStartAt`（一次） |
| `POST /api/visits/{id}/no-show` | `{}`；仅 CALLED → ABSENT，释放接诊位，不写 `actualStartAt` |
| `POST /api/visits/{id}/requeue` | `{}`；仅 CALLED 或 ABSENT → WAITING，回所属类别基础候诊队并按 suffix 数值升序落位（不接队尾）；不重判资格 |
| `POST /api/visits/{id}/cancel` | `{reason:"去空白后非空"}`；待签到／候诊／已叫号／已挂起／已过号 → CANCELLED；原因进审计 |
| `POST /api/visits/{id}/hold` | `{}`；仅 WAITING → SUSPENDED（保留号、资格、覆盖、类别；离队，不保存位置字段） |
| `POST /api/visits/{id}/recall` | `{}`；仅 SUSPENDED → WAITING，回所属类别基础候诊队并按原 suffix 在当前同类别候诊者中落位（升序优先于原下标） |
| `POST /api/visits/{id}/priority` | `{priority:true\|false,reason}`；仅 WAITING 且实际优先改变 → 写人工覆盖、改类别与前缀、不改后缀；进入目标类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化 |
| `POST /api/visits/{id}/priority/restore-auto` | `{reason}`；仅 WAITING 且有覆盖；清覆盖、按冻结自动标记推导类别与前缀、不改后缀；回自动类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化 |
| `POST /api/visits/{id}/complete` | `{}`；仅 IN_CONSULTATION → COMPLETED，释放接诊位；不自动叫下一位 |
| `PUT /api/clock`、`POST /api/clock/advance`、`PUT /api/operator` | 设时（可回拨）／正整数秒快进／非空标签；只影响之后记录 |
| `POST /api/demo/example`、`POST /api/demo/reset` | 载入固定示例（16 人全候诊、空闲、两级交替最终队列 `1013,3005,2009,4001,…`、1013 候选）／ `{confirm:true}` 才清空 |

快照初态：`schemaVersion=2`、`revision=0`、clock `2026-12-21T08:30:00+08:00`、operator “演示操作员”、`nextSuffix=1`、其余空。`patients[]` 的 API 字段为 `id,name,sex,birthDate,age`；`age` 由 `birthDate` 与当前虚拟日期算周岁（2 月 29 日口径未定的当天为 `null`）。`visits[]` 字段含 `calledAt`、`actualStartAt`、`completedAt`、`cancelledAt`、`checkedIn`、`allowedActions`（`CHECK_IN,CALL,RE_CALL,START_CONSULTATION,NO_SHOW,REQUEUE,HOLD,RECALL,CHANGE_PRIORITY,RESTORE_AUTO,CANCEL,COMPLETE`）；`checkedIn` 严格等于 `checkedInAt != null`。`age`、`checkedIn` 只出现在 `StateCodec.toSnapshot` 的 API 响应，不进 `toMap`/encode 的磁盘格式（schemaVersion 仍为 2）。`queues.*` 是四条基础候诊队（只含 WAITING，各类内按 suffix 数值升序），`finalOrder` 是经两级插一隔一得到的最终队列（也只含 WAITING）；`allowedActions` 不能只手算 Visit 状态（`CALL` 还取决于整状态）。错误码：400 `INVALID_JSON|VALIDATION_ERROR|REASON_REQUIRED|RESET_CONFIRM_REQUIRED`；404 `VISIT_NOT_FOUND|NOT_FOUND`；405 `METHOD_NOT_ALLOWED`；409 `REVISION_CONFLICT|DUPLICATE_ACTIVE_VISIT|ACTION_NOT_ALLOWED|PRIORITY_UNCHANGED|NO_MANUAL_OVERRIDE`；413 `PAYLOAD_TOO_LARGE`；415 `UNSUPPORTED_MEDIA_TYPE`；500 `INTERNAL_ERROR`。静态响应带 CSP、nosniff、no-store；只有回环同源（拒绝跨源 Origin）。

## 持久化、恢复与旧数据

- 文件：`data/app-state.json` 主、`app-state.bak.json` 备份、`app-state.json.tmp` 临时。
- 写入成功路径：`OpdService.commit` 先校验不变量 → `FileStateRepository.save` 再校验并编码 → 写 `.tmp`（`FileChannel` 以 `StandardOpenOption.SYNC` 打开，写完整字节）；若主存在则 `Files.copy(main, backup, REPLACE_EXISTING)`（备份＝上一份完整主快照；主仍是旧的完好版本，复制期崩溃不丢已提交状态）→ `Files.move(tmp, main, ATOMIC_MOVE, REPLACE_EXISTING)` → 发布内存与 `revision`。首次保存也创建与主内容相同的备份；从备份恢复时（`recovering`）只重建主，不覆盖已知良好的备份。失败清理临时文件并回滚已改备份，旧主/旧备份/内存不变（测试覆盖 `tmp` 路径被目录占用时的失败注入与重试）。
- 加载：主可读用主；主坏/缺失读备份并返回提示；均坏抛 `StateStoreException`，仓储 `blocked` 拒绝写入且不覆盖。旧 **v1 不迁移**：若读到 `schemaVersion=1`（主或备，且没有可用 v2 副本），把存在的旧主/旧备原样 move 到 `data/legacy-v1/`（若已存在用 `-2`、`-3`…），以 v2 空初态启动并给出 `loadNotice`；旧号、旧审计不沿用。旧 v1 的 `QueueEngine.resort` 加载归一化已删除。
- 旧排序 v2 快照兼容（ADR-006）：`StateCodec.decodeDetailed` 先核对类别成员与 WAITING 类别归属一致，再按 visits 重算四条基础队 `queuesByCategory(visits)`（类别内 suffix 升序）与当前最终队列 `waitingOrder(visits)`（两级交替）。若存的 `finalOrder` 等于以下任一可识别旧顺序，则只在内存中把 `queues` 与 `finalOrder` 归一为当前结果，并允许按旧 `finalOrder[0]` 推导的 `allowedActions`：ADR-005 的全局 suffix 升序（类别视图可能已是或不是 suffix 升序）、ADR-002 按当时 FIFO 队列的两级交替、更早的旧四类平铺四拍、或 `finalOrder` 已是现行两级交替但类别视图仍是旧队序。号、患者、状态、时间戳、`nextSuffix`、审计原文、`revision` 均不改，提示旧版候诊顺序已归一。仅加载不改写文件；下一次成功保存才写入新顺序，按正常备份轮换把旧主保留为 `.bak` 可回滚。成员不一致或顺序不符合当前/任一已知旧算法的快照仍被拒绝；旧算法（`legacyWholePanelSuffixOrder`、`legacyTwoLevelOrder`、`legacyFourBeatOrder`）只用于识别迁移，不能用于当前排序、示例或不变量。
- 旧患者ID v2 快照兼容：`StateCodec.decodeDetailed` 发现任一患者ID不是当前 `P`+至少4位数字格式时，按患者列表顺序把全部患者重编为 `P0001…Pnnnn` 并同步 `visits[].patientId`；其余字段、号、状态、队列、`finalOrder`、审计与 `revision` 不变，`loadNotice` 提示已重编。仅加载不改写文件；下一次成功保存才把新编号写回主文件，旧主按备份轮换保留。全部患者已是当前格式（含空患者）时不触发迁移。
- 重开恢复：时钟、操作员、`nextSuffix`、患者、全部 Visit 字段（含 `calledAt`/`cancelledAt`/`actualStartAt`）、四类队列、`finalOrder`、审计；解码时核对 `allowedActions` 与整状态推导一致。`revision` 每次成功写（含示例、重置、调钟、操作员）加一；重置清空业务但版本不回退、`nextSuffix=1`。
- 并发：所有写经 `OpdService` 同一 `synchronized` 临界区；锁内检查 `expectedRevision`、计算、校验、保存；读不到半写状态。`expectedRevision` 只防过期标签/重复点击，不替代串行锁。

## 性能实测（两倍目标）

测量对象：本机 HTTP `POST /api/clock/advance` 顺序写入往返（固定 16 人示例；同一台机、JDK 17.0.10、Node 26，隔离临时数据目录；`writePipeline` 含 HTTP、领域校验、编码、落盘、发布与响应）。`perf-bench.mjs` 先 15 次预热，再 `--writes 150`。

| 版本 | mean | p50 | p95 | ops/s |
|---|---:|---:|---:|---:|
| v1 基线重测（旧类，`benchmarks/perf-before-rerun.json`） | 8.254 ms | 8.147 ms | 9.495 ms | 121.147 |
| 优化后 run1（`benchmarks/perf-after-run1.json`） | 3.498 ms | 3.260 ms | 5.027 ms | 285.861 |
| 优化后 run2 | 3.537 ms | 3.399 ms | 4.799 ms | 282.732 |
| 优化后 run3 | 3.400 ms | 3.267 ms | 4.358 ms | 294.148 |

→ 相对基线重测约 **2.36× 吞吐 / 2.36× 延迟改善**。原始基线 `benchmarks/perf-before.json`（120 writes）为 mean 8.342 ms、119.879 ops/s。读接口 `GET /api/state` 仍 ~0.42 ms/次（未作为优化目标）。中间优化记录：`perf-after-1.json`（备份改名轮换，仅 1.55×）、`perf-after-2.json`（备份复制旧主，1.56×）、`perf-after-3.json` 与三次 `perf-after-run*.json`（SYNC 写 + 复制备份，2.3×）。**做法**：① 临时文件用 `FileChannel` 的 `StandardOpenOption.SYNC`（JDK 承诺每次写入同步到存储设备）代替“写完后 `force(true)`”，本机 2.6ms→0.7ms/次；② 备份直接 `Files.copy(main, backup)`，不再“读主→写备份 tmp→第二次同步→改名”；③ 不再每次读入旧备份或主文件。未关闭持久化承诺、未改 `expectedRevision`／不变量／失败语义。**边界**：仅 Windows 本机实测；SYNC 与 force 的硬件级断电一致性没做断电注入；换平台或存储设备需复测，不能把 2.36× 外推。

`scripts/test.ps1` 全套当前约 4–5 秒（基线 4.59 秒）；完整 `scripts/test.ps1` 输出为 5 个测试入口全 PASS。开发过程中 `build/PerfProbe*.java` 是临时微基准源，已不属于交付；`build/baseline-classes` 是旧版独立编译产物，仅用于 `--classes build/baseline-classes` 的性能复测（可由备份 `_backups/OPD/pre-state-machine-20261222-084932/src` 重新编译）。

## 验证记录（本轮）

- `scripts/test.ps1`：`Build OK: 32 Java files -> build/classes`；`PASS FoundationTest: 94 checks`、`PASS QueueEngineTest: 97 checks`、`PASS OpdServiceTest: 468 checks`、`PASS PersistenceTest: 147 checks`、`PASS HttpApiTest: 362 checks`，合 **1168 checks**，退出 0。本轮覆盖：固定示例与 Excel 一致的两级交替；四类基础队内整数 suffix 升序（999 在 1000 前）；组内/组间取空与不均衡队形仍按两级交替而非平铺四拍；较小老后缀晚签到/挂起召回/CALLED 或 ABSENT 恢复在所属基础队内按 suffix 插入并重算最终队列；改优先/恢复自动真实改变名次（升级 3005→1005 成最终队首、3006→1006 提前、2010→4010 后移）；仅最终 `finalOrder[0]` 可叫号；不变量拒绝全局 suffix 升序、旧四拍与错位；旧 ADR-005 全局升序、ADR-002 FIFO 两级交替、旧四拍、旧队序/混合快照在加载时内存归一、提示、不改盘、下次保存写回/备份可回滚，未知顺序拒绝；原有状态机、资格冻结、`actualStartAt`、退号终态、审计、备份/回滚、患者ID重编、生日上限与持久化回归保持通过。
- `node tools/qa-static.mjs --out docs/qa/evidence/two-level-queue-static.json`：30/30。
- `node tools/qa-state-machine-browser.mjs`：**89/89 断言**，0 failures，0 console errors；15 张截图 + `report.json`（`docs/qa/evidence/two-level-queue-browser/`）。新截图证据：示例初始最终队列 `1013,3005,2009,4001,…`；挂起 4003 后 4004 提前补位、召回恢复初始两级交替；3005 改优先为 1005 进入优先患者基础队（1005、1013、1014、1015、1016）并成为最终队首；页面公示“四类基础队内后缀升序 + 两级插一隔一”。原全流程（空态 → 示例 → 叫号 1013 → 重呼 → 开始接诊 → 在诊时新患者 3017 签到仍不降级、按 suffix 17 入普通患者基础队末尾并重算最终队列 → 完成 → 下一候选 1014 → 过号 → 恢复候诊后 1014 回到优先患者基础队首位且最终顺序恢复 → 待签到退号 → 审计）、患者字段/资料弹窗、生日上限与新增患者 P0019 覆盖保持通过。
- 性能：见上表（3 次 run + 旧基线重测）。
- 旧的 1296 项 QA、`docs/qa/report.md`、`docs/qa/defects.json` 等为 v1 历史，**没有**重跑或声称通过 v2 规则；当前验收见 AGENTS.md §6 的 A–L。

## 外部参考（2026-12-23 核实）

- [OpenMRS Queue 模块](https://github.com/openmrs/openmrs-module-queue) 与 [Service Queues Technical Reference](https://openmrs.atlassian.net/wiki/spaces/docs/pages/1388380185/Service+Queues+Technical+Reference)：成熟、在维护的开源门诊队列模块（MPL 2.0 + Healthcare Disclaimer；最新发布 3.1.1，2026-10-19）。其队列条目把 `sortWeight`、入队时间等排序依据显式保存/配置，默认近似 FIFO，启用优先级生成器才先看 priority；借鉴其“排序策略显式、可解释、迁移留痕”，**不复制代码、不引入依赖，也不照搬优先级算法**。
- [舟山医院《门诊叫号就诊规则》](http://wsjkw.zhoushan.gov.cn/col/col1552844/art/2025/art_1b30473d2be1462d8565e75276d7334d.html)（2025-10-20）：已签到者中按挂号序号从小到大，并解释“早签到不一定早看、小号晚签到会前插”；同时列出迟到>60 分钟、过号、复诊、80 岁绿色通道等例外。本台采用老师确认并落在 ADR-006 的“四类基础队内 suffix 升序 + 两级插一隔一”，**没有**加入这些例外。
- [北大第一医院密云医院](https://www.pkufh.com/Html/News/Articles/68238.html)（2026-04-13）：过号恢复原序；迟到/预约超时顺延；复诊另排。说明“恢复原位”和“迟到/过号另定”在现实中常分开处理。
- [北京市政府转载：预约优先还是报到优先](https://www.beijing.gov.cn/fuwu/bmfw/sy/jrts/202608/t20260813_4821432.html)（2026-08-13）：预约优先与报到优先各有争议，有的医院锁定前几名已报到者；共同经验是规则必须公示。我们在工作台明确写“四类基础队内后缀升序 + 两级插一隔一”，但不新增锁定窗口。

## 未决边界与残余风险

- 2 月 29 日出生者满 80 岁的口径仍未决定（v1 既有边界；`AgePriorityPolicy` 在歧义日拒绝，未擅自选 2/28 或 3/1）。
- 仅在本机 Windows + Chrome 159（无头）+ PowerShell 5.1 + JDK 17.0.10 实跑；未在 Firefox/Safari/Edge、真实触摸、NVDA/VoiceOver、PowerShell 7 上复测，也没有长期浸泡/高并发压测。
- `docs/qa/report.md` 的 QA-020（JDK HttpServer 对畸形请求仍可能返回 text/html 400）等 v1 已知残余传输层限制未变；8 线程池未做 ≥8 慢连接 DoS 压测。
- 升级时运行中的旧进程仍是内存里的旧规则，需要重新构建并重启；旧 v1 数据仍按原策略归档重置。旧 v2 快照（ADR-005 全局 suffix 升序、ADR-002 FIFO 基础队两级交替、旧四拍、旧队序/混合）只在读取时识别并在内存归一为现行“基础队内 suffix 升序 + 两级交替”，首次成功保存后才写回；加载本身不改写磁盘，健康旧数据不会被归档或丢弃。
- **明确接受的简化规则风险**：每条基础队内按挂号序号后缀升序，而不是按签到先后；先取号后迟到者在同类别基础队内可前插，小号可反复过号恢复或在长期挂起后回到同类别前位；优先/回诊通过类别和两级交替真实影响名次（因此改优先会改变最终名次）。本轮未加任何时限/次数/锁定例外，不能把本演示台当作真实医院运营政策或医疗决策系统。
- 性能数据只适用本机此磁盘/杀软环境；`SYNC` 与 `force(true)` 的等价性依赖 JDK/OS 实现，未做硬件断电验证。只承诺实测写往返提速与既有测试语义；未做生产级压测。
- 未实现范围（多诊室、预约、权限、真实 HIS、语音叫号等）仍不在本轮；不把本演示台用于真实医疗。
