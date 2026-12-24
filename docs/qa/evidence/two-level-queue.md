# P11 四类基础队内 suffix 升序 + 两级插一隔一 · 证据摘要

- 日期：2026-12-23
- 规则：[ADR-006](../../adr/ADR-006-two-level-alternating-suffix-queue.md)（完全取代 ADR-005，恢复并修订 ADR-002）
- 范围：排序规则、迁移、示例夹具、UI 规则文案与测试；状态机/单流水/单接诊位/资格冻结/HTTP 与持久化契约不变

## 自动测试

命令：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test.ps1`

```
Build OK: 32 Java files -> build/classes
PASS FoundationTest: 94 checks
PASS QueueEngineTest: 97 checks
PASS OpdServiceTest: 468 checks
PASS PersistenceTest: 147 checks
PASS HttpApiTest: 362 checks
```

合计 1168 checks，退出码 0。固定示例最终队列断言：

```
1013,3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004
```

四条基础队（`queues.*`）各按 suffix 整数升序：普通回诊 `4001..4004`、普通患者 `3005..3008`、优先回诊 `2009..2012`、优先患者 `1013..1016`。

## 静态检查

命令：`node tools/qa-static.mjs --out docs/qa/evidence/two-level-queue-static.json`

结果：30/30 checks passed（ES module 语法、无危险模式、静态白名单与 `web/` 一致、CSP）。

## 无头 Chrome 1440×900 冒烟

命令：`node tools/qa-state-machine-browser.mjs`

结果：`89/89 assertions, 0 failures, 0 console errors`；15 张截图与 `report.json` 位于
`docs/qa/evidence/two-level-queue-browser/`。覆盖的关键 UI 证据：

1. 示例初始最终队列 `1013,3005,2009,4001,…`，下一位候选 `1013`；右栏四条基础队各自 suffix 升序。
2. 挂起 `4003`：普通回诊基础队变为 `4001,4002,4004`；最终队列中 `4004` 提前补位（`…2011,4004,1016…`）；召回 `4003` 后最终顺序恢复初始两级交替。
3. `3005` 改为优先标记 `1005`：进入优先患者基础队 `1005,1013,1014,1015,1016`，最终队列首位变为 `1005`，与 `3006,2009,4001,1013,…` 重新两级交替。
4. 重载示例后叫号 `1013`：最终队列由 `1014` 补位；在诊时新增普通患者 `3017` 按 suffix 17 进入普通患者基础队末尾，最终队列重算为 `1014,3005,2009,4001,1015,3006,2010,4002,1016,3007,2011,4003,2012,3008,4004,3017`，在诊者 `1013` 状态与开始时间不受影响。
5. 完成当前后下一位候选 `1014`；过号 `1014` 再恢复候诊后，`1014` 回到优先患者基础队首位，最终队列恢复为含 `3017` 的两级交替顺序。
6. 页面规则提示公示“四类基础队内后缀升序 + 两级插一隔一”；改优先弹窗说明“名次可能提前或推后”。

截图索引见 `docs/qa/evidence/two-level-queue-browser/report.json` 的 `screenshots`；旧 `docs/qa/evidence/state-machine-browser/` 与 `state-machine-static.json` 是 ADR-005 时期的历史证据，不用于本轮验收。

## 旧快照加载兼容验证

- ADR-005 全局 suffix 升序 v2 快照：仅内存归一为现行两级交替并提示；号、状态、审计、`revision` 不变；不改盘，下次成功保存写回；旧主保留为备份。
- ADR-005 全表升序 + 旧类别队列顺序混合快照：按 visits 重算四条基础队（各类 suffix 升序）与最终队列，归一一致。
- ADR-002 FIFO 基础队两级交替 v2 快照：按现行规则重算类别队（改为 suffix 升序）与最终队列后归一。
- 更早平铺四拍 v2 快照：归一为现行两级交替。
- 既不符合现行两级交替、也不属于任一已知旧顺序的 `finalOrder` 仍被拒绝；类别成员与 WAITING 类别归属不一致仍拒绝。
