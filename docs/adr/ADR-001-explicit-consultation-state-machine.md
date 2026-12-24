# ADR-001：显式接诊状态机（schemaVersion 2）

- 状态：已接受（2026-12-22，用户确认采纳设计建议）
- 决策人：项目用户（产品拍板）＋设计人（方案）
- 取代：`需求共识-v3.0.md` 中“位次即状态”的旧第 5 条及其相关验收
- 影响：`VisitStatus`、`QueueEngine`、`InvariantChecker`、`OpdService`、`ApiHandler`、
  `StateCodec`、`FileStateRepository`、`DemoFixture`、`web/` 工作台、测试与 README

> **排序部分已被 [ADR-006](ADR-006-two-level-alternating-suffix-queue.md) 取代（2026-12-23 用户确认）**：
> 现行排序是四类基础队内各自按 `suffix` 数值升序，再做两级插一隔一（先组内、再组间），详见 ADR-006
> （它完全取代 ADR-005，并恢复、修订了 ADR-002 的两级交替）。本文中“四类 FIFO”“入类别队尾”“四拍轮转”
> 等排序措辞仅作历史，不再适用；显式接诊状态机、唯一接诊位、`finalOrder` 只决定叫号顺序、
> `schemaVersion=2` 等其余决策不变。

## 背景（为什么要改）

v1 把候诊位次直接映射成状态：`finalOrder[0]` 就诊中、第 2 位准备、其余等候。
出现三个真实门诊里站不住的问题：

1. 在诊者会被新签到或召回直接降级。例：只有一位“优回”在诊，新来一位普通初诊签到，
   四拍重排后新来者成为第 1 位，原在诊者变“准备”。
2. “准备”没有任何可执行动作；没有过号、重呼、退号。第 2 位不在场时流程卡死；
   待签到者不能取消，且“同一患者至多一条未完成挂号”会让误挂号永久挡住再次挂号。
3. `actualStartAt` 在“第一次成为第 1 位”时写，而不是真正开始接诊时写，导致
   从未被接诊的人也可能获得 24 小时内自动回诊资格。

## 决策

### 1. 拆分“候诊排序”和“接诊状态”

- 四条 FIFO 只保存 `WAITING`（候诊）就诊；`finalOrder` 仍等于四类队列的
  四拍轮转（优→普→优回→回，缺类跳过），但它只决定“下一个叫谁”，不再反推任何状态。
- 全系统只有一个接诊位：同一时刻最多一人处于 `CALLED` 或 `IN_CONSULTATION`。
- 删除 `READY`（准备）。“下一位”只是接诊位空闲时对 `finalOrder[0]` 的界面提示。
- 状态只由显式动作推进，重排永不改状态。

### 2. 状态与动作

| 当前状态 | 动作 | 结果 |
|---|---|---|
| 待签到 `PENDING_CHECK_IN` | 签到 | 候诊，入所属类别队尾 |
| 待签到 | 退号（原因必填） | 已取消（终态） |
| 候诊 `WAITING` | 叫号（仅当接诊位空闲且是候诊顺序第 1 位） | 已叫号，离开候诊队，占接诊位 |
| 候诊 | 挂起 | 已挂起，出队，保留 heldAt |
| 候诊 | 人工改优先／恢复自动 | 同 v1 队尾规则，仅在候诊队内换队 |
| 候诊 | 退号 | 已取消 |
| 已叫号 `CALLED` | 重呼 | 状态不变，更新 calledAt，追加审计 |
| 已叫号 | 开始接诊 | 就诊中；`actualStartAt = 当前虚拟时刻`（只此一次） |
| 已叫号 | 过号 | 已过号，释放接诊位；**不写 actualStartAt** |
| 已叫号 | 退回候诊 | 候诊，回所属类别队尾 |
| 已叫号 | 退号 | 已取消，释放接诊位 |
| 已挂起 `SUSPENDED` | 召回 | 候诊，接所属类别队尾 |
| 已挂起 | 退号 | 已取消 |
| 已过号 `ABSENT` | 恢复候诊 | 候诊，接所属类别队尾；不保原队位 |
| 已过号 | 退号 | 已取消 |
| 就诊中 `IN_CONSULTATION` | 完成当前 | 已完成，释放接诊位 |
| 已完成 `COMPLETED`／已取消 `CANCELLED` | — | 只读；可另取新号再挂号 |

- 叫号只能叫候诊顺序第 1 位；接诊位繁忙、非首位一律 `409 ACTION_NOT_ALLOWED`。
- 过号后的去向采纳“恢复候诊 → 原类别队尾”，保留号、类别、人工覆盖与冻结资格。
- 退号允许“未开始接诊”的状态：待签到、候诊、已叫号、已挂起、已过号。
  原因必填。退号是终态，释放该患者的未完成挂号限制；后缀作废、不回收、不复用；
  `nextSuffix` 不后退；不产生 `actualStartAt`。
- “同一患者至多一条未完成挂号”改为：`!status.isTerminal()`，终态 = 已完成或已取消。
  已过号仍是活动就诊，必须先恢复候诊或退号。
- 保留“已叫号”一步，分开“叫号”和“开始接诊”：叫号/重呼/过号/退回都不写
  `actualStartAt`，只有开始接诊才写。自动回诊 24h 窗口继续以 `actualStartAt` 为准。

### 3. 数据与投影

- `VisitStatus`：`PENDING_CHECK_IN, WAITING, CALLED, IN_CONSULTATION, SUSPENDED,
  ABSENT, CANCELLED, COMPLETED`。
- `Visit` 末尾新增可空 `calledAt`、`cancelledAt`；`actualStartAt` 语义改为“开始接诊时刻”。
- `queues.*` 与 `finalOrder` 只包含 `WAITING` 的 visitId；`CALLED`/`IN_CONSULTATION`
  不挂在类别队里。`allowedActions` 必须由整份状态推导（`QueueEngine.allowedActions`），
  因为 `CALL` 还取决于“接诊位空闲 + 候诊首位”。
- 不变量：队列成员恰好等于 WAITING 集合且类别一致；`finalOrder == rotate(queues)`；
  `CALLED/IN_CONSULTATION` 合计至多一人；`actualStartAt` 只允许出现在
  `IN_CONSULTATION`/`COMPLETED`；`COMPLETED` 必须有 `calledAt`、`actualStartAt`、
  `completedAt`；`CANCELLED` 必须有 `cancelledAt` 且 `actualStartAt == null`。
- 新增 `AuditAction`/`AllowedAction`：`CALL, RE_CALL, START_CONSULTATION, NO_SHOW,
  REQUEUE, CANCEL`。对应的 HTTP 端点见 AGENTS.md §5.2。

### 4. 旧数据（v1）策略

采纳“直接升版本并要求重置”：`schemaVersion` 1 → 2。启动读取到 v1 快照时不猜测迁移；
把 `app-state.json`、`app-state.bak.json` 原样移动到 `data/legacy-v1/`（已存在则 `-2`…），
返回带提示的空初态，下一次成功写入生成 v2 文件。旧号、旧审计不沿用；归档文件不删除。
备份文件策略：只有主文件损坏/缺失而从备份恢复时才跳过备份轮换；
否则每次成功保存都把旧的完整主文件作为新备份。

## 备选方案与否决理由

1. **仅给 `finalOrder[0]` 加锁，保留位次推导**：能挡住在诊者被降级，但“准备”仍是
   无动作的死状态，实际开始时间仍在完成上一位时隐式产生；不采纳。
2. **叫号即开始接诊**：少一步，但患者未到或误叫时已写入 `actualStartAt`，
   不写又会把“叫号”和“实际开始”混为一谈；不采纳，保留 `CALLED` 中间态。
3. **过号后直接退号/重新取号**：会换后缀、重新判资格；不采纳，采纳“恢复候诊 → 队尾”。
4. **迁移 v1 快照**：旧 READY 审计与新状态机语义纠缠，演示数据价值低；不采纳，
   归档旧文件后以空初态启动（用户已授权）。

## 后果

- 既有“完成自动进位”“准备位无动作”“前两位冻结”等验收全部作废；测试重写为
  976 checks（Foundation 74、QueueEngine 45、OpdService 433、Persistence 103、
  HttpApi 321）全部通过；新增无头 Chrome 状态机 smoke 40/40 断言、0 控制台错误。
- 示例夹具改为“16 人全部候诊，诊室空闲，候诊顺序仍为 A”：1013 是下一位候选，
  必须显式叫号→开始接诊→完成。载入示例不再自动产生就诊中。
- 界面新增“当前接诊”区；工作台标题改为“候诊顺序”；右侧“已挂起 / 已过号”；
  取号页终态区合并“已完成 / 已取消”。
- 持久化写入性能：写接口（clock advance，150 次，隔离数据目录）基线重测
  mean 8.254ms / 121.1 ops/s；优化后三次 mean 3.498/3.537/3.400ms，
  ops/s 285.9/282.7/294.1（约 2.36×）。手段：临时文件用 `SYNC` 代替
  “写后 force(true)”、备份直接复制旧主而非重写并第二次同步、去掉一次冗余读取/写入路径。
  读写语义仍是“先持久化再发布”；不变量与 revision 语义未变。
- 文档同步：`AGENTS.md`（v2.0）、`README.md`、`PRODUCT.md`、`DESIGN.md`、
  `需求共识-v3.0.md` 顶部替代说明、本 ADR。`docs/qa/report.md` 等旧 QA 证据保留为
  v1 历史，不再作为当前验收依据。

## 未决（本轮不做）

多诊室/多医生、预约排班、分诊池、转队、权限与账号、真实 HIS、语音叫号、
2 月 29 日出生者满 80 岁的口径；均不在 schemaVersion 2 范围内。
