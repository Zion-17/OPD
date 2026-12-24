# ADR-004：患者顺序ID（新患者与存量迁移）与挂号出生日期上限

- 状态：已接受（2026-12-22，用户提出“新增患者的id太乱…出生日期不能选未来的时间”，随后补充“把所有实例患者也改了，同样的格式”）
- 决策人：项目用户
- 影响：新增 `PatientNumbering`；`OpdService`、`DemoFixture`、`StateCodec`、`FileStateRepository`、`Visit.withPatientId`、`AgePriorityPolicy` 提示文案、`registration-panel`、测试与文档
- 不改变：`schemaVersion=2`、持久化字段与结构、`nextSuffix` 统一流水、资格判定、状态机、排序、`allowedActions`、错误码集合

## 背景

新增患者的自动ID原为 `p-<UUID>`（默认 `IdGenerator`），在患者资料与“已有患者”下拉里都难以辨认。
挂号页的出生日期 `<input type="date">` 没有上限，浏览器允许点选未来日期；虽然服务端
`AgePriorityPolicy` 会在“挂号日期早于出生日期”时拒绝，但错误要到提交后才出现。

## 决策

1. **所有患者ID统一为人类可读的顺序编号**：`P` + 至少 4 位十进制左补零序号，`P0001、P0002…`；
   超过 9999 自然增位（`P10000`）。由 `PatientNumbering.next(patients)` 从现有患者ID推导：
   取符合 `P<数字>` 格式的最大序号加一，不填补空洞；不新增持久化计数器，不改 schema。
   - 固定示例也使用同格式：`DemoFixture.example()` 的患者ID为 `P0001…P0016`（`PatientNumbering.format(suffix)`），
     与未迁移旧数据重编后的示范顺序一致。
   - **存量迁移**：`StateCodec.decodeDetailed` 发现现有患者中只要有一个ID不是当前 `P` 格式
     （如 `p-example-XX`、旧 `p-UUID` 或混合状态），就按患者列表顺序把**全部患者**重编为
     `P0001…Pnnnn`，并同步改写 `visits[].patientId`；姓名、性别、生日、号、状态、四队、
     `finalOrder`、审计、`revision` 均不变。仅加载在内存中归一、不改磁盘；下一次成功保存写回，
     加载提示说明已重编。重开旧快照会得到同一映射（幂等）。
   - 失败挂号（包括未来出生日期被拒）不占用编号；显式重置清空患者后从 `P0001` 重新开始。
   - `visitId` 仍由可注入的 `IdGenerator` 生成（默认 `v-<UUID>`），不在界面显示，保持不变。
   - 迁移前的旧主/旧备份不删除；成功保存后按既有备份轮换保留旧主（旧ID）为 `.bak`。
2. **出生日期上限与挂号虚拟日期同源**：`registration-panel` 把 `<input type="date">` 的
   `max` 设为当前快照 `state.clock.now` 的日期（`Asia/Shanghai`，`YYYY-MM-DD`），并在标签上
   写明“不晚于 YYYY-MM-DD”。这是浏览器约束校验，不是业务规则的新来源。
3. **服务端仍为最终权威**：`AgePriorityPolicy.isPriority(birthDate, registrationDate)` 在
   `birthDate > registrationDate` 时拒绝；`OpdService.register` 转成 400 `VALIDATION_ERROR`，
   `field=birthDate`，提示改为“出生日期不能晚于挂号日期（YYYY-MM-DD）”。拒绝不改任何状态，
   不消耗 `nextSuffix`，不占用患者编号。`birthDate == 挂号当天` 合法。
4. 不新增依赖、HTTP 字段或错误码；`schemaVersion` 仍为 2。

## 备选方案与否决理由

- **继续用 UUID，仅缩短显示**：仍然不可读、不可口述，不能满足“太乱”，否决。
- **直接用 `nextSuffix` 作患者ID**：患者终身标识会与某一次就诊的后缀耦合，复诊时只剩旧后缀，
  与“患者序号（就诊 suffix）”概念混淆，否决。
- **新增持久化计数器字段**：需扩展 schema/迁移；现有患者列表已足以确定下一个编号，否决。
- **用浏览器系统日期（`new Date()`）作上限**：业务日期是服务端虚拟时钟，可能允许服务端会拒绝的
  日期，或误禁服务端允许的日期，否决。
- **只迁移旧 `p-UUID`，保留示例 `p-example-XX` 或已有 `P` 编号**：会出现两套ID格式且示例新载入
  与旧数据重编结果不一致；用户明确要求所有实例患者同格式，否决。
- **只在当前磁盘文件上手工改一次**：备份或其它数据目录仍会在加载时回到旧ID；改为加载时幂等归一，
  下一次成功保存写回，否决“只改一个文件”。
- **只改号、不改就诊引用**：会破坏 `InvariantChecker` 的患者引用；迁移同步更新 `visits[].patientId`。

## 后果

- 全部患者（含示例与存量）在患者资料、已有患者下拉中显示 `P0001…` 同格式；当前实时数据为
  20 位患者 `P0001…P0020`，下一个新患者为 `P0021`。旧 `p-example-XX`/`p-UUID` 不再出现在
  内存/API 状态中；旧主文件在首次成功保存前仍保留在磁盘，`.bak` 保留为迁移前完整快照。
- 出生日期选择器在超前虚拟日期时标为无效，表单无法提交；即使绕过浏览器，服务端也返回
  `400 VALIDATION_ERROR`。
- 自动测试 1092 checks、静态 30/30、无头 Chrome 77/77、0 console error；
  浏览器回归覆盖 `max`、`rangeOverflow`、表单无效、示例患者资料显示 `P0013`、界面新增患者得到
  `P0019` 与资料弹窗显示该ID。
