# 门诊排队演示系统 · 项目规范与 Agent 约束（v2.3 四类基础队内 suffix 升序 + 屏幕前两位保护）

> **2026-12-24 挂起整队刷新（[ADR-010](docs/adr/ADR-010-hold-refreshes-waiting-queue.md)）**：点击“挂起”成功后（`WAITING`、`CALLED`、`IN_CONSULTATION` 均可），整条候诊队列按现行固定四类循环（优患→普患→优回→普回）与屏幕前两位保护重新派生，不再只是删除被挂起者并保留其余既有顺序；排序算法、递补与在屏身份锁定规则本身不变。示例：首次呼叫前挂起 1013，队列刷新为 `1014,3005,2009,4001,1015,3006,2010,4002,1016,3007,2011,4003,3008,2012,4004`；呼叫 1013 后挂起准备位 3005，则 1014 补屏幕第二位准备，屏幕下方为 `3006,2009,4001,1015,…`；挂起第一位 1013 仍由 3005 升第一位、2009 升第二位，二者保持准备。现行验证：Java 1205 checks PASS、静态 QA 30/30、浏览器 QA `tools/qa-screen-browser.mjs` 41/41、0 console error。下文及 ADR-007/008 中“挂起只移除本人并保持其余顺序”的冲突表述以本段为准。

> **2026-12-24 最新现行覆盖（[ADR-008](docs/adr/ADR-008-screen-top-two-and-waiting-recall.md)＋[ADR-009](docs/adr/ADR-009-tv-style-screen-and-on-screen-identity-lock.md)）**：整体候诊顺序沿用 ADR-007 的固定四类循环与各类基础队内 suffix 升序；但“前两位”改为屏幕上的动态前两位：未呼叫前屏幕为空，呼叫后第一位为 CALLED（呼叫中）或 IN_CONSULTATION（就诊中），第二位为等候队首“准备”；接诊位暂时无人但已呼叫过时，等候队首两位占据屏幕（均准备）。屏幕前两位不能被后来者（新签到、召回、过号恢复、退回候诊、他人改优先等）挤占；第一位挂起/诊结/其他离场后原第二位升第一位仍保持准备、原第三位升第二位准备，医生重新“呼叫”后才成为呼叫中；第二位离场由等候队首补准备。已上屏的候诊者优先状态冻结（不可人工改优先/恢复自动）：ADR-009 进一步约定大屏卡片对在屏者不渲染“改为优先/改为普通/恢复自动”（即使快照仍返回该动作），服务端提交时按最新状态拒绝并 409，首次呼叫前不锁、离屏后解锁、在屏者已有优先标记不被改写；大屏卡片同时不显示优/普/优回/回类别标签与“人工”覆盖标记（屏下等候表、当前接诊区、四类基础队仍照常显示）。挂起允许 WAITING、CALLED、IN_CONSULTATION；IN_CONSULTATION 挂起保留首次 actualStartAt，重新开始接诊不覆盖。显示状态链为 等候→准备→呼叫中→就诊中→诊结（准备仍为 WAITING 显示态，不新增 VisitStatus）；按钮“呼叫/诊结”文案已同步。工作台内嵌患者大屏改为居中电视式窗口（不超过 760px、纸白底墨绿字），前两位上下两行堆叠，下方为屏幕下方完整等候列表。ADR-007 中与上述冲突的“锁定 finalOrder 前两位”“准备仅在无已呼叫时显示”“挂起仅限 WAITING”“就诊中仅可完成”条款被 ADR-008 取代；ADR-007 的固定四类循环、实时时钟、24 小时回诊及 ADR-001/003/004 其余条款继续有效。最新验证：Java 1205 checks PASS、静态 QA 30/30、浏览器 QA `tools/qa-screen-browser.mjs` 40/40、0 console error。

> **2026-12-24 现行覆盖（[ADR-007](docs/adr/ADR-007-realtime-clock-and-locked-rotating-queue.md)）**：候诊顺序改为固定四类循环（优患→普患→优回→普回）+ 前两位锁定；叫号/挂起/退号只移除本人并保持其余顺序，新签到/召回/退回候诊不得挤掉锁定前两位；“准备”仅为无已叫号时最终队首的显示状态，不新增底层状态。业务时钟默认跟随服务端系统时间实时走动，持久化 `offsetSeconds`，保留快进，新增 `POST /api/clock/restore` 还原系统时间；自动回诊仍按挂号业务时刻 `T` 与历史 `actualStartAt` 的 `[T-24h, T)` 判定并在挂号时冻结。下文与 ADR-006 中与上述冲突的两级交替排序、每次动作全量重排、固定虚拟时钟/只能手动推进等条款均被 ADR-007 取代；患者ID、日期上限、显式状态机、单接诊位、审计、事务与持久化等其余条款继续有效。

> 生效：2026-12-23｜`schemaVersion = 2`｜当前 **P11 四类基础队内 suffix 数值升序 + 两级插一隔一（已完成）**，保留 P6 显式接诊状态机＋性能优化、P8 患者字段展示、P9 患者顺序ID＋出生日期上限；[ADR-006](docs/adr/ADR-006-two-level-alternating-suffix-queue.md) 完全取代 ADR-005，恢复并修订 ADR-002 的两级交替（四类基础队改按 suffix 数值升序，不再 FIFO/接队尾），并取代 ADR-001 的排序条款。ADR-005 的全局 suffix 升序只作历史与旧快照识别。显式状态机、单接诊位、资格冻结、`actualStartAt` 只在开始接诊写、审计、串行事务与持久化继续有效。
> 权威顺序：用户最新指令 ＞ [ADR-006](docs/adr/ADR-006-two-level-alternating-suffix-queue.md)（完全取代 ADR-005；恢复并修订 [ADR-002](docs/adr/ADR-002-two-level-alternating-queue.md)；取代 [ADR-001](docs/adr/ADR-001-explicit-consultation-state-machine.md) 的排序部分，其余状态机条款沿用）／[ADR-003](docs/adr/ADR-003-patient-info-display.md)／[ADR-004](docs/adr/ADR-004-patient-id-and-birth-date-limit.md)／本文件 ＞ [v3.0 实施文档](docs/门诊排队系统-项目实施文档-v3.0.docx)／[v3.0 需求共识](需求共识-v3.0.md)；这两份旧文档的排序/队尾条款已被 ADR-006 取代；[原始 Excel](副本门诊排队视图实习待完善版.xls) 是现行排队方法的依据（两级“插一隔一”），但只采用其排队方法，不采用其每类独立计数与“就诊中/准备”规则。v1/v1.1/v2.0 旧稿、`archive/`、`docs/qa/report.md`、`docs/qa/evidence/20261221-130152/` 等为 v1 历史，不再是当前验收依据。
> **[规范补充]**＝本文为落地固定的工程选择，不是新增业务。

## 1. 目标与边界

- 做一个**本机可启动、浏览器可操作、结果可解释的 Java 17 教学演示台**，用虚构数据验证排队规则；凭自动化测试和可复现演示验收。
- 做：单诊室、一个接诊位、一套候诊顺序；挂号取号、签到、**叫号、重呼、开始接诊、过号、恢复候诊、退号**、挂起／召回、人工改优先、恢复自动、完成当前、虚拟时钟、一键示例、本机自动保存、操作审计、重置。
- 不做：多诊室、未分诊池、预约排班、拖拽、转队、真实 HIS、真实账号权限、语音叫号；不得用于真实医疗场景或写入真实患者信息。
- 只监听回环地址 `127.0.0.1`；产品离线可用。只跑事实和实测，不凭猜测宣称完成或“优化”。

## 2. 核心业务规则（必须保真）

### 2.1 一条流水，只换前缀

- 唯一计数器 `nextSuffix`：全新／重置为 `1`，挂号取当前值后自增；后缀十进制左补零**至少 3 位**，`>999` 自然增位、不截断。显示号＝一位类别前缀＋后缀字符串。首位普通患者：`3+"001"="3001"`。
- 只有一条取号流水：无独立四类发号、无占用检查／撞号／顺延／重发号／追加区。后缀属于该次就诊，状态与人工改级只换前缀，绝不换后缀、绝不重用，跨日不清零。**退号也不回收、不复用后缀**，`nextSuffix` 不后退。仅显式重置把 `nextSuffix` 归 1；示例夹具自行设置其后继值。
- 四类仍是彼此独立的类别与视图，不能把“优先回诊”叫作“优先患者”或当作其子类：`PRIORITY_FIRST` 优先患者（优先初诊，前缀 1）、`PRIORITY_RETURN` 优先回诊（2）、`STANDARD_FIRST` 普通患者（普通初诊，3）、`STANDARD_RETURN` 普通回诊（4）。前缀由 `QueueCategory.of(effectivePriority, autoReturn)` 推导。类别决定进入哪条基础队列，并经两级交替真实影响最终名次；优先与回诊标记都不是纯展示。

### 2.2 资格只在挂号时判一次

- `T`＝挂号虚拟时刻，时区固定 `Asia/Shanghai`。**自动优先标记**：挂号当天按出生日期已满 80 周岁，生日当天算。**自动回诊**：同一患者存在历史 `actualStartAt` ∈ `[T−24h, T)`；整 24h 算、早 1 秒不算，多条任一满足即可。空值、仅挂号／签到／叫号／过号／取消、计划时间均不算回诊。两项标记只影响类别、显示前缀与展示；挂号成功时冻结，之后共同决定所属基础队列，并由两级交替影响最终名次。
- **`actualStartAt` 只在“开始接诊”动作时写当前虚拟时刻，只记一次、永久保留。** 叫号、重呼、过号、恢复候诊、退号、挂起、召回、改级、恢复自动、完成都不写它、不清它、不覆盖它。旧版“首次成为第 1 位就记”已废止。
- 实际优先＝人工优先覆盖（若有），否则自动优先。人工只改“是否优先”，不能改自动回诊。两项自动标记挂号成功后冻结；岁数变化、签到、叫号、接诊、挂起、召回、改级、恢复自动、调钟均不重算。
- 同一 `patientId` 至多一条**未完成挂号**：`status` 不是终态即占用；“终态”仅 `COMPLETED` 与 `CANCELLED`。`ABSENT`、`SUSPENDED`、`CALLED`、`IN_CONSULTATION`、`PENDING_CHECK_IN`、`WAITING` 均占用。退号后才释放并可重新挂号取新后缀。

### 2.3 显式状态机、队列与接诊位

- **候诊顺序派生**：`queuesByCategory(visits)` 把全部 `WAITING` 按四个独立类别分组，每组内部按 `suffix` 整数升序（999 在 1000 前），形成四条**基础队列**；`waitingOrder(visits) = interleavedOrder(queuesByCategory(visits))` 做两级“插一隔一”：优先队 = 优先患者与优先回诊轮流各取 1（优先患者先手）；普通队 = 普通患者与普通回诊轮流各取 1（普通患者先手）；最终队列 = 优先队与普通队轮流各取 1（优先队先手）。任一子队取空就跳过、不占空位，另一子队余下者按原顺序接上。挂号不入队，`PENDING_CHECK_IN` 不占位；`CALLED`／`IN_CONSULTATION` 不在候诊表。四类 `queues.*` 是四条基础队列（只存 WAITING，各自 suffix 升序），`finalOrder` 是两级交替后的最终队列，**不是全局 suffix 升序**，也不再是旧四类平铺四拍。`finalOrder` 只决定“下一个叫谁”，不反推状态。`READY` 已删除；接诊位空闲时界面把 `finalOrder[0]` 显示为“下一位候选”，它不是状态。
- **全系统只有一个接诊位**：同一时刻至多一人处于 `CALLED`（已叫号）或 `IN_CONSULTATION`（就诊中）。处在接诊位的人已离开候诊队列，不在 `finalOrder` 里；别人签到、召回、改级、恢复自动、挂起只影响候诊队/候诊顺序，**碰不到接诊位上的人**。
- 状态只由显式动作推进；任何重排都不改状态。

| 状态 | 可用动作（服务端强制，`allowedActions` 同源） |
|---|---|
| `PENDING_CHECK_IN` 待签到 | 签到 → 候诊，进入挂号类别的基础队并按 suffix 数值升序落位；退号（原因必填）→ 已取消 |
| `WAITING` 候诊 | **叫号**（仅当接诊位空闲且是 `finalOrder[0]`）→ 已叫号出队；挂起→已挂起；人工改优先标记／恢复自动标记（原因必填；改类别/前缀，后缀不变；进入目标类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化）；退号→已取消 |
| `CALLED` 已叫号 | 重呼（状态不变，更新 `calledAt` 并追加审计）；开始接诊→就诊中并写 `actualStartAt`；过号→已过号并释放接诊位、不写 `actualStartAt`；退回候诊→WAITING 后回所属类别基础队按 suffix 落位；退号→已取消并释放接诊位 |
| `IN_CONSULTATION` 就诊中 | 仅完成当前 → 已完成并释放接诊位 |
| `SUSPENDED` 已挂起 | 召回→WAITING，回所属类别基础队并按原 suffix 在当前同类别候诊者中落位；退号→已取消 |
| `ABSENT` 已过号 | 恢复候诊→WAITING，回所属类别基础队并按 suffix 落位；退号→已取消 |
| `COMPLETED` 已完成／`CANCELLED` 已取消 | 只读；可另取新号再挂号 |

- 挂起只限候诊；召回回到所属类别基础队并按原 suffix 在当前同类别候诊者中落位（不保存原数组下标）、不重判资格、不顶替在诊者。已叫号若要离开，用退回候诊（同样回所属类别基础队按 suffix 落位）、过号或退号，**不能用挂起**。
- 退号允许范围：待签到、候诊、已叫号、已挂起、已过号（都是未开始接诊）；就诊中只能完成当前，已完成／已取消终态不可再退。退号原因去首尾空白后必须非空并写入审计；退号保留后缀作废事实，不产生 `actualStartAt`。
- 完成当前只允许 `IN_CONSULTATION`；完成后接诊位空闲，**不自动把任何候诊者变成就诊中或已叫号**；下一个必须显式叫号。叫号只能叫候诊顺序第 1 位；不满足“接诊位空闲＋首位”一律 `409 ACTION_NOT_ALLOWED`，失败无副作用。
- 挂起／召回／过号恢复候诊／退回候诊／退号都不改变号、自动优先、人工覆盖、自动回诊、类别。人工改优先／恢复自动会改类别与前缀，但后缀不变；它们同时改变基础队列成员，最终两级交替名次会真实变化（升级可能提前、降级可能推后）。

### 2.4 排序、时间与审计

- 唯一权威派生：`queuesByCategory(visits)` 生成四条基础类别队列，各类内按 `suffix` 整数升序（999 在 1000 前）；`waitingOrder(visits)`（=`interleavedOrder(queues)`）再按两级“插一隔一”生成最终 `finalOrder`。`finish` 每次从更新后的 visits 重建 `queues` 与 `finalOrder`，不保留上次位置指针。
- 较小的已发后缀可以在较大后缀已候诊后才进入 WAITING：待签到者晚签到、`ABSENT` 恢复、`CALLED` 退回、`SUSPENDED` 召回都可能如此；这是旧号重新入队，不是重发/复用较小号。任何时刻都先在所属类别基础队内按 suffix 升序落位（优先于挂起前的数字名次/旧 FIFO 位置），再重算两级交替，因此召回不保存原数组下标，也不保证绝对位次数值不变。固定示例（16 人）`1013,3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004`（suffix 13,5,9,1,14,6,10,2,15,7,11,3,16,8,12,4），下一位候选是 1013（suffix 13，优先患者）；整表不是 suffix 升序。
- 叫号会把该就诊从候诊表移除，剩余 WAITING 仍先保持四条基础队内 suffix 升序、再重算两级交替；完成不自动叫下一位，候诊顺序不变。人工改优先/恢复自动只改类别与显示前缀（如 3005→1005），不改 suffix，但会改变基础队列成员，`finalOrder` 按两级交替重算：3005 升级为 1005 后按 suffix 5 排在优先患者 1013 之前，最终名次真实提前；目标基础队列按 suffix 插入而非接队尾。
- **没有隐含例外**：本轮不新增迟到签到截止、过号降位/次数上限、挂起到期、锁定窗口或额外优先插队。`plannedAt` 仍仅展示。小号可能晚签到在所属基础队内前插、反复过号后回位、长期挂起后回来，这是用户确认的纯规则后果；不得在代码中暗加惩罚。界面须公示“四类基础队内后缀升序 + 两级插一隔一（优患↔优回、普患↔普回，再优先队↔普通队）”，不得再写“优先标记不改名次”。
- 每个**成功**业务动作追加一条只追加审计：`seq, at, operator, action, visitId, displayNumberBefore/After, categoryBefore/After, statusBefore/After, reason?, queueBefore/After`。动作集合：`REGISTER, CHECK_IN, CALL, RE_CALL, START_CONSULTATION, NO_SHOW, REQUEUE, HOLD, RECALL, CHANGE_PRIORITY, RESTORE_AUTO, CANCEL, COMPLETE`。人工改优先、恢复自动、退号必须有原因；其余自动动作可为空。
- 失败（非法状态、空原因、接诊位占用时叫号、非首位叫号、重复活动挂号、无覆盖恢复、无变化改级、版本过期等）不得改变患者、就诊、`nextSuffix`、四类队列、`finalOrder`、状态、时钟、操作员、`revision` 或审计。
- 操作员默认“演示操作员”，可编辑，仅为标签不是登录。业务时间与审计时间只取虚拟时钟；可设时（允许回拨）或正整数秒快进，只影响之后记录，不回算资格、不改状态、不重排候选顺序。调钟、操作员、示例、重置不追加业务审计。

### 2.5 新患者ID与出生日期上限

- 所有患者ID统一由 `PatientNumbering` 生成：`P` + 至少 4 位左补零十进制顺序号（`P0001、P0002…`，`>9999` 自然增位）。新患者的编号＝现有患者中符合 `P<数字>` 格式的最大序号 + 1，不填补空洞；不新增持久化计数器。固定示例 `DemoFixture.example()` 也使用同格式 `P0001…P0016`（`format(suffix)`）。**存量迁移**：`StateCodec.decodeDetailed` 发现任一患者ID不是当前 `P` 格式（旧 `p-example-XX`、`p-UUID` 或混合状态）时，按患者列表顺序把全部患者重编为 `P0001…Pnnnn` 并同步改写 `visits[].patientId`；姓名、性别、生日、号、状态、四队、`finalOrder`、审计与 `revision` 不变。仅加载在内存中归一、不改磁盘，提示已重编；下一次成功保存写回，备份轮换保留迁移前旧主。映射幂等（重开同一旧快照得到相同编号）。失败挂号不占号；显式重置清空患者后从 `P0001` 重新开始。`visitId` 仍由可注入 `IdGenerator` 生成，显示号仍只由 `nextSuffix` 决定。
- 挂号页出生日期 `<input type="date">` 的 `max`＝当前虚拟时钟的上海日期（`state.clock.now` 的 `YYYY-MM-DD` 部分），标签写明“不晚于 YYYY-MM-DD”；选择更晚日期会被浏览器约束校验拦下。服务端 `AgePriorityPolicy` 仍以挂号虚拟日期校验：`birthDate > 挂号日期` → 400 `VALIDATION_ERROR`、`field=birthDate`，提示“出生日期不能晚于挂号日期（YYYY-MM-DD）”，不改状态、不耗号、不耗后缀；`birthDate == 挂号当天` 合法。

## 3. 阶段与出口（当前）

| 阶段 | 状态 | 证据 |
|---|---|---|
| P1 编号／年龄／回诊／钟 | 已完成 | `FoundationTest` 74 checks |
| P2 四类队列／排序（历史） | 已完成（两级交替取法经 ADR-006 修订后为现行；FIFO 已被取代） | 当前证据看下方 P11 |
| P3 动作／审计／事务／保存（原版） | 已完成 | 后续按 P6 升级 |
| P4 HTTP／工作台 | 已完成 | 后续按 P6 更新 |
| P5 A–J QA（v1 历史） | 已完成（历史） | `docs/qa/report.md`、旧 evidence 属 v1，不再作为当前验收 |
| P6 显式接诊状态机＋性能优化（原交付） | 已完成 | 当时自动测试 976 checks、静态 29/29、无头 Chrome smoke 40/40、0 控制台错误；写入基线 8.254ms/121.1 ops/s → 优化后三次 mean 3.498/3.537/3.400ms、285.9/282.7/294.1 ops/s（约 2.36×）；证据 `benchmarks/perf-*.json`、ADR-001 |
| P7 两级交替排序调整（历史） | 两级交替取法已被 ADR-006 恢复并修订（基础队内改按 suffix 升序） | 原记录保留；见 ADR-002、ADR-006 |
| **P8 患者字段展示** | **已完成** | 自动测试 **1039 checks**（Foundation 80、QueueEngine 58、OpdService 433、Persistence 119、HttpApi 349）全 PASS；静态 30/30；无头 Chrome 69/69、0 控制台错误；见 ADR-003 |
| **P9 患者顺序ID（新患者＋存量迁移）＋出生日期上限** | **已完成** | 自动测试 **1092 checks**（Foundation 94、QueueEngine 58、OpdService 451、Persistence 127、HttpApi 362）全 PASS；静态 30/30；无头 Chrome 77/77、0 控制台错误；见 ADR-004 |
| P10 全部候诊按 suffix 数值升序（历史） | 已被 ADR-006 完全取代（2026-12-23） | 当时自动测试 1114 checks、静态 30/30、无头 Chrome 87/87；证据保留历史，不再作为当前验收 |
| **P11 四类基础队内 suffix 数值升序 + 两级插一隔一（现行）** | **已完成** | 自动测试 **1168 checks**（Foundation 94、QueueEngine 97、OpdService 468、Persistence 147、HttpApi 362）全 PASS；静态 30/30；无头 Chrome smoke **89/89**、0 控制台错误；15 张截图；证据 `docs/qa/evidence/two-level-queue-browser/`、`docs/qa/evidence/two-level-queue-static.json`；见 ADR-006 |

## 4. 技术栈、架构与目录

- **技术栈固定**：Java 17（`javac 17.0.10`，`--release 17`）＋ JDK `com.sun.net.httpserver.HttpServer`（`jdk.httpserver`）＋ 原生 HTML/CSS/ES module。不用 Spring、Servlet、数据库、前端框架、npm、打包器、远程字体／CDN；运行期不需要 Python、Node 或第三方库。Node 仅用于开发期 QA/性能脚本。
- 只用纯 JDK `javac/java`＋项目 PowerShell 脚本，不用 Maven/Gradle/JUnit；编译输出 `build/classes`，测试入口 `opd.AllTests`。新增工具／依赖先说明并获同意，工具只放项目内。`opd.App` 是组装根；默认端口 `8080`、数据目录 `data/`；`--port/--data-dir/--web-dir` 可覆盖；测试用临时端口／目录。脚本兼容 Windows PowerShell 5.1 与 7。
- **分层与依赖**：`web → http → application → domain`，`infrastructure` 实现仓储与 JSON 并由 `App` 注入。`domain` 纯 Java、确定性、无 I/O、无墙钟／随机、无全局可变状态。HTTP 只做协议；应用层统一串行事务；浏览器不发业务规则，只用服务端快照的 `allowedActions` 与发命令。
- **目录／组件**：
  - `src/main/java/opd/domain/model/`：`Patient`、`Visit`、`VisitStatus`、`QueueCategory`、`AllowedAction`、`AuditAction`、`AuditEntry`、`VirtualClock`、`AppState`
  - `domain/rules/`：`Numbering`、`PatientNumbering`、`AgePriorityPolicy`、`PatientAge`、`ReturnVisitPolicy`、`QueueEngine`、`InvariantChecker`、`DemoFixture`、`OpdError`、`OpdException`
  - `application/`：`OpdService`、`StateRepository`、`IdGenerator`
  - `infrastructure/json/`：`Json`、`StateCodec`（`toMap`/`encode` 为持久化；`toSnapshot` 追加 API 只读派生字段）、`UnsupportedSchemaVersionException`
  - `infrastructure/persistence/`：`FileStateRepository`、`StateStoreException`
  - `http/`：`ApiHandler`、`StaticFiles`、`HttpApp`；`App.java`
  - `web/index.html`、`styles.css`、`favicon.svg`、`js/{app,api,dom,labels}.js`、`js/components/` 12 个模块：`clock-bar,registration-panel,pending-list,source-queues,final-queue,patient-profile,consultation-panel,suspended-panel,completed-panel,audit-log,dialogs,demo-controls`
  - `src/test/java/opd/`：`FoundationTest,QueueEngineTest,OpdServiceTest,PersistenceTest,HttpApiTest,TestKit,AllTests`
  - `tools/`：`perf-bench.mjs`、`qa-state-machine-browser.mjs`（当前）；`qa-browser.mjs`、`qa-http.mjs`、`qa-density.mjs`、`ui-benchmark.mjs`（v1 历史，可能不再通过当前规则）；`scripts/{build,test,run}.ps1`
  - `docs/adr/ADR-001-*.md`、`docs/adr/ADR-002-*.md`（历史取法，经 ADR-006 修订后恢复）、`docs/adr/ADR-003-*.md`、`docs/adr/ADR-004-patient-id-and-birth-date-limit.md`、`docs/adr/ADR-005-suffix-ascending-queue.md`（历史）、`docs/adr/ADR-006-two-level-alternating-suffix-queue.md`（**现行排序**）、`docs/qa/evidence/state-machine-browser/` 与 `state-machine-static.json`（历史证据，不再作为当前验收）、`docs/qa/evidence/two-level-queue-browser/` 与 `two-level-queue-static.json`（当前证据）、`benchmarks/perf-before*.json`、`benchmarks/perf-after-*.json`
- `data/`、`build/` 不提交、不当源码；原始 Excel、`archive/`、旧 QA 证据只保留原职责，不得被产品依赖或改写。

## 5. 接口、状态与组件契约

### 5.1 HTTP／JSON

- `/api/*` UTF-8 JSON；写请求上限 256 KiB；仅回环、同源、不启 CORS；静态只读白名单（含 `js/components/consultation-panel.js`、`js/components/patient-profile.js`），禁穿越／符号链接逃逸；无内联脚本、`eval`、`innerHTML`、CDN。用户输入用 `textContent`。
- 每个写请求必带整数 `expectedRevision`＝当前 `revision`，否则 `409 REVISION_CONFLICT` 不改状态。成功 HTTP 200 `{ok:true,state:<完整最新快照>}`；失败 `{ok:false,error:{code,message,field?}}` 无堆栈。成功先持久化后发布，`revision++`；失败不变。
- 时刻带偏移 ISO-8601（`Asia/Shanghai`，秒精度）；出生日期 `YYYY-MM-DD`；业务时间只取服务端虚拟钟。`GET /api/health` → `{ok:true,data:{status:"UP"}}`。

### 5.2 接口清单（除 GET 外均为写命令，带 `expectedRevision`；`{id}` 是 visitId）

| 方法与路径 | 请求体／语义 |
|---|---|
| `GET /api/state`、`GET /api/health` | 完整快照／探活 |
| `POST /api/registrations` | `{patientId}` 或 `{newPatient:{name,sex,birthDate}}` 二选一，可附 `plannedAt`；建患者（新患者自动ID `P0001…`）、取后缀、冻结资格；`birthDate` 不得晚于挂号虚拟日期，否则 400 `VALIDATION_ERROR`（`field=birthDate`）；失败不耗号；同患者已有非终态就诊则 409 `DUPLICATE_ACTIVE_VISIT` |
| `POST /api/visits/{id}/check-in` | `{}`；仅待签到 → WAITING，进入挂号类别的基础候诊队并按 suffix 数值升序落位 |
| `POST /api/visits/{id}/call` | `{}`；仅 WAITING 且是 `finalOrder[0]` 且接诊位空闲 → CALLED；否则 409 `ACTION_NOT_ALLOWED` |
| `POST /api/visits/{id}/call-again` | `{}`；仅 CALLED → 保持 CALLED、更新 `calledAt`、追加 `RE_CALL` 审计 |
| `POST /api/visits/{id}/start` | `{}`；仅 CALLED → IN_CONSULTATION，写 `actualStartAt`（只此一次） |
| `POST /api/visits/{id}/no-show` | `{}`；仅 CALLED → ABSENT，释放接诊位，不写 `actualStartAt` |
| `POST /api/visits/{id}/requeue` | `{}`；仅 CALLED 或 ABSENT → WAITING，回所属类别基础候诊队并按 suffix 数值升序落位（不接队尾）；不重判资格、不写 `actualStartAt` |
| `POST /api/visits/{id}/cancel` | `{reason:"去空白后非空"}`；PENDING/WAITING/CALLED/SUSPENDED/ABSENT → CANCELLED；POST 会释放接诊位；原因进审计 |
| `POST /api/visits/{id}/hold` | `{}`；仅 WAITING → SUSPENDED（保留号、资格、覆盖、类别；离队，不保存位置字段） |
| `POST /api/visits/{id}/recall` | `{}`；仅 SUSPENDED → WAITING，回所属类别基础候诊队并按原 suffix 在当前同类别候诊者中落位（升序优先于原数组下标） |
| `POST /api/visits/{id}/priority` | `{priority:true\|false,reason}`；仅 WAITING 且实际优先改变 → 写人工覆盖、改类别与前缀；不改后缀；进入目标类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化 |
| `POST /api/visits/{id}/priority/restore-auto` | `{reason}`；仅 WAITING 且有覆盖；清覆盖、按冻结自动标记推导类别与前缀；不改后缀；回自动类别基础队按 suffix 落位，最终队列按两级交替重算，名次可能变化 |
| `POST /api/visits/{id}/complete` | `{}`；仅 IN_CONSULTATION → COMPLETED，释放接诊位；不自动叫下一位 |
| `PUT /api/clock`、`POST /api/clock/advance`、`PUT /api/operator` | 设时（可回拨）／正整数秒快进／非空操作员标签；只影响之后记录 |
| `POST /api/demo/example`、`POST /api/demo/reset` | 载入固定示例（16 人全部候诊、空闲、两级交替最终队列 `1013,3005,2009,4001,…`、1013 候选）／ `{confirm:true}` 才清空，否则 400 `RESET_CONFIRM_REQUIRED` |

`sex ∈ MALE|FEMALE|OTHER|UNSPECIFIED`；`plannedAt` 可空只展示。

### 5.3 快照、派生值与错误

- 初态：`schemaVersion=2`、`revision=0`、clock `2026-12-21T08:30:00+08:00`、operator “演示操作员”、`nextSuffix=1`、其余空。
- `patients[]` 字段：`id,name,sex,birthDate,age`。`age` 是由 `birthDate` 与当前 `clock.now` 的上海日期计算的周年展示值，不是持久化字段；虚拟日期早于出生日期，或 2 月 29 日出生者遇到非闰年 2 月 28 日口径未定时为 `null`，页面显示“—”。展示年龄不重算资格。
- `visits[]` 字段：`id,patientId,suffix,displayNumber,category,status,autoPriority,manualPriorityOverride,effectivePriority,autoReturn,registeredAt,plannedAt,checkedInAt,checkedIn,heldAt,calledAt,actualStartAt,completedAt,cancelledAt,allowedActions`。`displayNumber/category/effectivePriority/allowedActions/checkedIn` 是投影；`checkedIn` 严格等于 `checkedInAt != null`（签到后退号仍为 true），不能用状态是否为待签到代替。`age`、`checkedIn` 只进 API 快照（`StateCodec.toSnapshot`），不进 `toMap`/encode 的磁盘格式；schemaVersion 仍为 2。
- `queues.*` 与 `finalOrder`：有序 visitId 数组，**只含 WAITING**；四个 `queues.*` 是四条基础候诊队，各自必须等于该类别 WAITING 按 suffix 数值升序；`finalOrder` 必须等于 `QueueEngine.waitingOrder(visits)`（=`interleavedOrder(queuesByCategory(visits))`：先组内交替、再组间交替，优先队先手；**不是**全部 WAITING 的全局 suffix 升序）。`CALLED`／`IN_CONSULTATION` 不在这两个结构里（只在 `visits` 里以状态看到）。`allowedActions ∈ CHECK_IN,CALL,RE_CALL,START_CONSULTATION,NO_SHOW,REQUEUE,HOLD,RECALL,CHANGE_PRIORITY,RESTORE_AUTO,CANCEL,COMPLETE`，由 `QueueEngine.allowedActions(state, visit)` 按整份状态计算；解码时核对与 JSON 中声明的一致。
- 不变量（`InvariantChecker`）：患者/就诊 ID 唯一；后缀唯一且 `< nextSuffix`；每患者非终态就诊 ≤1；槽内（CALLED／IN_CONSULTATION）合计 ≤1；四类队列仅 WAITING 且等于 WAITING 集合（类别匹配）、各自按 suffix 数值升序；`finalOrder == waitingOrder(visits)`（两级交替结果）；`actualStartAt` 仅 IN_CONSULTATION/COMPLETED，且这两个必须有；COMPLETED 有 calledAt、actualStartAt、completedAt；CANCELLED 有 cancelledAt 且 actualStartAt 为空；CALLED/ABSENT 有 calledAt；PENDING 无签到/叫号/开始时间；审计 seq 连续且引用存在。
- `audit[]` 动作见 §2.4；`revision` 每次成功写（含示例、重置、调钟、操作员）加一；重置清空业务到初态但不回退版本。错误码集合同 v1：400 `INVALID_JSON|VALIDATION_ERROR|REASON_REQUIRED|RESET_CONFIRM_REQUIRED`；404 `VISIT_NOT_FOUND|NOT_FOUND`；405；409 `REVISION_CONFLICT|DUPLICATE_ACTIVE_VISIT|ACTION_NOT_ALLOWED|PRIORITY_UNCHANGED|NO_MANUAL_OVERRIDE`；413；415；500。

### 5.4 前端组件（`web/js/components/`，无框架）

- `consultation-panel`（新）：**当前接诊区**。空闲显示“下一位候选 + 叫号”；已叫号显示 开始接诊／重呼／过号／退回候诊／退号；就诊中显示 完成当前 与实际开始时间。
- `final-queue`：仅最终候诊顺序（位次、号及序号小字、姓名及“性别 · 年龄”小字、类别、候诊标签、下一位标记、可用操作：叫号/挂起/改优先/恢复自动/退号）；仅最终队首 `finalOrder[0]` 可有“叫号”；不再出现“准备”或“就诊中”行。`source-queues` 显示四条基础候诊队（各类内 suffix 升序），不是最终顺序。
- `patient-profile`：患者姓名改为可点击的资料入口（当前接诊、候诊、右栏四类队、待签到、已挂起/已过号、已完成/已取消）；`<dialog>` 按“身份 / 优先与回诊 / 时间与到场”分组显示患者ID、患者序号、患者姓名、性别、年龄、是否优先、是否回诊、挂号时间、门诊时间、等候状态、是否签到（另附出生日期、签到时间）。字段口径：是否优先=`effectivePriority`，是否回诊=`autoReturn`，门诊时间=`plannedAt`（仅计划展示），等候状态=`status`。关闭后焦点回原入口。
- `suspended-panel`：已挂起 + 已过号两类卡片；挂起有召回／退号，过号有恢复候诊／退号。
- `pending-list`：签到 + 退号；`completed-panel`：已完成 + 已取消（只读、再次挂号仅预选）；`source-queues`：四类候诊队；`registration-panel`：在院台账新状态计数；`audit-log`：新动作标签；`dialogs`：原因必填弹窗；`clock-bar`、`demo-controls` 文案同步。
- 交互：`state` 只来自服务端；每次事件调 `api.js`（新 `call/reCall/startConsultation/noShow/requeue/cancel`）；成功用返回快照整体重绘，失败保留旧快照；`退号` 通过必填原因弹窗；页面 hash 四视图与数字键不变。

## 6. 持久化、并发、性能与验收

- **持久化**：`data/app-state.json` 主、`app-state.bak.json` 备份、`app-state.json.tmp` 临时；`STATE_SCHEMA=2`。
  - 成功路径：校验不变量 → `StateCodec.encode` → 写 `.tmp`（`FileChannel` 以 `StandardOpenOption.SYNC` 打开并写完，等价持久化承诺，替代写后 `force(true)`）→ 若主存在则 `Files.copy(main, backup, REPLACE_EXISTING)`（备份＝上一份完整主快照）→ `Files.move(tmp, main, ATOMIC_MOVE, REPLACE_EXISTING)` → 发布内存/`revision`。首次保存也写出与主相同的备份；从备份恢复（`recovering`）时只重建主，不覆盖已知良好的备份。失败清理临时文件并回滚已改备份，旧主/旧备份/内存不变。
  - 启动：主可读用主；主坏/缺失读备份并给提示；均坏 `StateStoreException` 且拒绝写入、不覆盖。**旧版 `schemaVersion=1` 数据不迁移**：将存在的旧主/旧备原样 `move` 到 `data/legacy-v1/`（若已存在用 `-2`、`-3`…），以 v2 空初态启动并给出 `loadNotice`，旧号/旧审计不沿用；v2 解码遇到不支持版本抛 `UnsupportedSchemaVersionException`。**不再有 v1 的 `resort` 加载归一化**。
  - 旧排序 v2 快照兼容（P11／ADR-006）：`StateCodec.decodeDetailed` 先核对类别成员与 `WAITING` 类别归属一致，再按 visits 重算当前四条基础队列 `queuesByCategory(visits)`（类别内 suffix 升序）与当前 `waitingOrder(visits)`（=两级交替）。若存的 `queues`/`finalOrder` 已是当前结果则直接接受；否则当 `finalOrder` 等于以下任一可识别旧顺序时，仅在内存中把 `queues` 与 `finalOrder` 归一为当前结果，并允许按旧 `finalOrder[0]` 推导的旧 `allowedActions`：① ADR-005 的全局 suffix 升序 `legacyWholePanelSuffixOrder`（类别视图可能已是 suffix 升序或仍旧队序）；② ADR-002 的两级交替 `legacyTwoLevelOrder`（按存盘时队列顺序，可能仍是 FIFO）；③ 更早的四类平铺四拍 `legacyFourBeatOrder`；④ `finalOrder` 已是现行两级交替结果但类别视图仍是旧队序。号、患者、状态、时间戳、`nextSuffix`、审计原文、`revision` 均不改，加载提示旧候诊顺序已按现行两级交替规则在内存重算；仅加载不改写，下一次成功保存才写回，旧主按既有备份轮换保留可回滚。成员不一致、或顺序不符合当前/任一已知旧算法的快照仍拒绝。`legacyWholePanelSuffixOrder`、`legacyTwoLevelOrder`、`legacyFourBeatOrder` 只用于识别迁移，不能用于当前排序、示例或不变量。
  - 旧患者ID v2 快照兼容（P9）：`StateCodec.decodeDetailed` 若发现任一患者ID不是 `P`+至少4位数字，则按患者列表顺序把全部患者重编为 `P0001…Pnnnn`，同步更新 `visits[].patientId`，其余事实、号、四队、`finalOrder`、审计与 `revision` 不变；`Decoded.patientIdsRenumbered` 与加载提示报告该情况。仅加载不改写文件；下一次成功保存写回，旧主按正常备份轮换保留。所有患者均为当前格式（含空患者）时不触发迁移。固定示例、旧 `p-example-XX` 与旧 `p-UUID` 都统一为同格式。
  - 重开恢复时钟、操作员、`nextSuffix`、全部状态与时间字段（含 `calledAt`/`cancelledAt`）、四队、`finalOrder`、审计。重开校验 `allowedActions` 与整状态推导一致。
- **并发**：全部写命令经 `OpdService` 同一 `synchronized` 临界区；锁内校验 `expectedRevision`、复制、计算、不变量、保存；读不能见半写状态。失败不改任何状态。深/不可变值，ID 稳定可注入，不以显示号做键。`GET /api/state` 返回当前内存快照（不可变）。
- **性能（2026-12-22 实测，同机 JDK 17 + Node 26 本机 HTTP，1440×900 无头 Chrome 不参与）**：
  - 基线旧代码（独立编译 `build/baseline-classes`）`node tools/perf-bench.mjs --classes build/baseline-classes --writes 150 --reads 30 --out benchmarks/perf-before-rerun.json`：write pipeline mean **8.254 ms**，p50 8.147，p95 9.495，**121.147 ops/s**；原始基线 `benchmarks/perf-before.json`（120 writes，mean 8.342ms，119.879 ops/s）。
  - 优化后 3 次 `--writes 150 --reads 30`：mean **3.498 / 3.537 / 3.400 ms**，p95 5.027/4.799/4.358，**285.861 / 282.732 / 294.148 ops/s**（对重测基线约 **2.36×** 吞吐、约 2.36× 延迟改善）。优化＝SYNC 临时文件写 + 备份直接复制旧主 + 去掉一次全量读/写；`InvariantChecker` 语义、`expectedRevision`、保存成功后才发布均未变。`tools/perf-bench.mjs` 每次起临时端口/临时数据目录并 taskkill 清理；别把压测数据写进 `data/`。结果文件 `benchmarks/perf-after-run{1,2,3}.json`、`benchmarks/perf-after-3.json`、`perf-after-1/2.json` 为中间记录；以三次为准。
  - 注意：`force(true)`→`SYNC` 是针对本机的实测选择；跨平台/断电一致性未做硬件级验证，若换平台必须复测并不降低持久化承诺。
- **自动测试（当前）**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test.ps1` → `FoundationTest 94 + QueueEngineTest 97 + OpdServiceTest 468 + PersistenceTest 147 + HttpApiTest 362 = 1168 checks`，全部 PASS。重点覆盖：固定示例两级交替与 Excel 一致（`1013,3005,2009,4001,…`）；四类基础队内整数 suffix 升序（999 在 1000 前）与 5/999/1000 乱序输入；组内/组间取空、优先/普通队不均衡时仍按两级交替而非平铺四拍；更小老后缀晚签到、挂起召回、CALLED／ABSENT 退回候诊后在所属基础队按 suffix 插入（不接队尾）并重算最终队列；升级（3005→1005、3006→1006）确实把名次提前、降级（2010→4010）改变基础队并重算、恢复自动回到自动顺序；仅最终 `finalOrder[0]` 可叫号、接诊位粘性；不变量拒绝全局 suffix 升序、旧四拍、错位；旧 ADR-005 全局升序、ADR-002 FIFO 两级交替、旧四拍、旧队序/混合快照在加载时内存归一、提示、不改盘、下次保存写回/备份可回滚，未知顺序拒绝。原有显式状态机、资格冻结、`actualStartAt`、退号终态、审计、事务、备份/回滚、患者ID重编、生日上限回归保持。
- **浏览器与静态**：`node tools/qa-state-machine-browser.mjs`（隔离临时端口/数据 + 无头 Chrome 1440×900）**89/89 断言，0 console error**；截图 15 张在 `docs/qa/evidence/two-level-queue-browser/screenshots/`；报告 `docs/qa/evidence/two-level-queue-browser/report.json`。UI 证据：示例初始最终队列/四类基础队；挂起 4003 后普通回诊 4004 提前补位、召回恢复初始两级交替；3005 改优先为 1005 后按 suffix 5 排在 1013 前并成为最终队首；叫号 1013 后 1014 补位；在诊时新增普通患者 3017 按 suffix 17 入基础队末尾并重算最终队列；过号 1014 恢复后回到优先患者基础队首位并恢复最终顺序；页面公示两级插一隔一规则。原状态机全流程、患者字段、资料弹窗、生日上限、退号后重开继续覆盖。`node tools/qa-static.mjs --out docs/qa/evidence/two-level-queue-static.json` → **30/30**（语法、无危险模式、白名单精确、CSP）。
- **验收（当前版）**：

| 项 | 最低验收 |
|---|---|
| A 示例 | 固定示例 16 人全部 WAITING、诊室空闲；`finalOrder` = `1013,3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004`（Excel 两级交替：优患先手、普患先手、优先队先手）；1013（suffix 13）显示“下一位候选”；无 actualStartAt；四类基础队各自 suffix 升序 |
| B 统一取号 | 连续挂号后缀唯一；80→1、回诊→4、两者→2、普通→3；未签到不入队；退号后缀不复用 |
| C 两级插一隔一 + 基础队内 suffix 升序 | 四类 `queues.*` 各自只含该类 WAITING 并按 suffix 整数升序（999 在 1000 前）；`finalOrder` = 优先队（优患↔优回，优患先）↔ 普通队（普患↔普回，普患先），优先队先；任一子队取空跳过、不占位、余下者顺延；不均衡时与平铺四拍不同；整表不是 suffix 升序；每次增删改/改级后都从当前基础队重算。较小老号晚签到在所属基础队内前插；叫号/完成不改变剩余基础队内的升序 |
| D 改优先标记 | 仅 WAITING；改类别/前缀与人工覆盖，后缀不变；进入目标类别基础队并按 suffix 插入（不接队尾），最终两级交替名次真实重算（升级可提前、降级可推后、恢复自动回到自动类别顺序）；原因必填进审计；在诊/已叫号/已挂起/已过号不可改 |
| E 自动优先 | 79/80 生日当天/差一天；人工覆盖与恢复；回诊不受影响 |
| F 24h 回诊 | 整 24h 算、早 1 秒不算；仅挂号/签到/叫号/过号/退号不算；actualStartAt 只在开始接诊写；挂号时冻结 |
| G 接诊粘性 | 叫号仅首位且接诊位空闲；在诊时新签到（含新优先者）/召回/改级/挂起只改候诊顺序，在诊者状态与 actualStartAt 不变；完成不自动产生下一个就诊中；删除 READY |
| H 挂起召回 | 挂起从所属基础队移除、保留号/资格/类别；召回回所属类别基础队并按原 suffix 在当前同类别 WAITING 中落位（升序优先于旧下标），最终队列按两级交替重算；在诊时召回不能顶替在诊者；不能直接成为接诊位 |
| I 非法与无副作用 | 接诊位占用叫号、非首位叫号、越状态动作、空原因、重复挂号、无覆盖恢复、无变化改级、过期 revision：全拒绝且完整状态/仓储/审计/revision 不变 |
| J 保存/重置/归档 | 签到、改级、挂起、过号、退号后重开恢复全部字段；主坏读备、双坏拒写、写失败保留旧主旧副；ADR-005 全局 suffix 升序、ADR-002 FIFO 两级交替、旧四拍、旧队序/混合快照在加载时内存归一、提示、不改盘、下次保存写回/备份可回滚，未知顺序拒绝；v1 文件原样归档后空初态；重置确认；示例得两级交替最终队列 |
| K 过号/退号 | CALLED→ABSENT 释放接诊位且没有 actualStartAt；ABSENT／CALLED→WAITING 回所属类别基础队按 suffix 落位不接队尾并重算最终队列；退号只在未开始接诊状态允许、原因必填、终态释放挂号限制、可重新挂新号；旧号不复用 |
| L 患者ID/生日上限 | 全部患者（含固定示例与存量）ID 为 `P0001、P0002…` 顺序、唯一；新患者续最大号+1、失败不占号、重置从 P0001；示例固定 `P0001–P0016`；旧 `p-example-XX`/`p-UUID` 加载时按患者顺序全量重编、`visits[].patientId` 同步、其它事实/revision 不变、仅加载不改盘、下次成功保存写回；重开映射幂等。挂号出生日期 `max` 为当前虚拟日期，未来日期浏览器不能提交；服务端仍拒绝 400 VALIDATION_ERROR（field=birthDate）且状态不变、不耗号、不耗后缀；等于挂号当天可用 |

## 7. Agent 工作约束

- 先读 ADR-001、ADR-006（**现行排序权威**；ADR-005/ADR-002 仅历史与旧快照识别）、ADR-003、ADR-004、本文件、README、相关代码；按第 6 节验收找边界、失败不变量、持久化与 UI。未获确认只做设计文档，不越权改需求；本 ADR 已获用户确认。没跑测试就写“未运行”。
- 最小改动，不顺手重构或格式化。业务规则只在 `domain`；HTTP／UI 不复制规则；重排不改状态；只有 `开始接诊` 写 `actualStartAt`；只有 `接诊位空闲 + finalOrder[0]` 可叫号；接诊位最多一人；`完成当前` 只限 `IN_CONSULTATION`；重置须确认。不得删改原始 Excel、归档、旧 QA 证据；不得为过测试弱化验收。
- 新增依赖、改公共接口/字段/目录契约：先列必要性、替代、许可安全成本并获同意。协议、枚举、状态、错误码、schemaVersion 变更必须同步本文件、ADR、README、测试。不自行加登录/真实身份。
- 编码：Java 4 空格、UTF-8、显式 import、不可变记录、小函数、不用 Lombok/反射；区分 `suffix/displayNumber/calledAt/actualStartAt/completedAt/cancelledAt`；枚举业务顺序用显式常量。JS ES module、`const/let`、严格相等、不污染全局、不动态执行；JSON 小驼峰；注释说明原因/不变量；异常不静默吞，不向浏览器返回堆栈。
- 交付闭环：实现→编译→测试→必要接口/浏览器验证→同步文档→汇报。汇报含改动、规则、实际命令结果、未跑原因、风险/待定。重点查：`nextSuffix`、四条基础 `queues.*` 各自按 suffix 升序、`finalOrder == waitingOrder(visits) == interleavedOrder(queues)`（两级交替、不是全局 suffix 升序、不是平铺四拍）、改优先/恢复自动真实重排且基础队内按 suffix 落位、召回/退回按 suffix 回所属基础队且不顶替在诊、仅最终队首可叫号、接诊位唯一与粘性、`actualStartAt` 只在开始接诊、`allowedActions` 整状态投影、退号终态、旧 ADR-005 全局升序/ADR-002 FIFO 两级/四拍/旧队序迁移与坏序拒绝、v1 归档、备份轮换与失败回滚、HTML 文本安全。
- 未决边界：2 月 29 日出生者满 80 岁口径、特殊性别、多诊室/预约/权限/真实上线等：不在本轮；遇到先列有限选项问用户，不自行套常识。
