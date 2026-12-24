# P10 规则修正验证记录（2026-12-23）

## 改动前备份

`F:\Data\Documents\deepseek-harness\_backups\OPD\pre-suffix-ascending-20261223-082516`

备份含改动前的 `src/`、`web/`、`tools/`、`scripts/`、`docs/` 与当前根目录说明文档；原项目不在 Git 仓库中。

## 最终验证命令与结果

1. `powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/test.ps1`
   - `Build OK: 32 Java files -> build/classes`
   - `PASS FoundationTest: 94 checks`
   - `PASS QueueEngineTest: 66 checks`
   - `PASS OpdServiceTest: 459 checks`
   - `PASS PersistenceTest: 133 checks`
   - `PASS HttpApiTest: 362 checks`
   - 合计 **1114 checks，退出 0**
2. `node tools/qa-static.mjs --out docs/qa/evidence/state-machine-static.json`
   - **30/30 checks passed**
3. `node tools/qa-state-machine-browser.mjs`
   - **87/87 assertions，0 failures，0 console errors**
   - `docs/qa/evidence/state-machine-browser/report.json`
   - `docs/qa/evidence/state-machine-browser/screenshots/` 共 15 张截图
4. 真实工作台：`scripts/run.ps1 -Port 8080` 后台启动；`GET http://127.0.0.1:8080/api/health` 返回 `UP`。
   - 启动时实际旧数据触发 `loadNotice`：旧候诊顺序在内存中按 suffix 数值升序归一，号、状态、审计与 revision 未改，下一次成功保存才写回。
   - 只读核对当时运行快照：`finalOrder` 与全部 WAITING 按 suffix 升序一致；四个 `queues.*` 与类别 WAITING 集合及 suffix 排序一致；当前最小待叫号显示号为 4001（suffix 1）。

## 新增截图

- `screenshots/13-hold-removed-1440x900.png`：挂起 4003 后候诊表移除。
- `screenshots/14-recall-restored-original-position-1440x900.png`：召回 4003 后排回 4002 与 4004 之间，整表恢复 4001、4002、4003、4004…
- `screenshots/15-priority-label-does-not-reorder-1440x900.png`：3005 改为优先标记 1005，名次仍在 suffix 4 与 6 之间；优先初诊分类视图为 1005、1013、1014、1015、1016。

## 边界

- 自动测试中保留了原状态机、资格冻结、`actualStartAt`、接诊位唯一/粘性、退号终态、审计、事务与持久化回归。
- 没有重新跑性能基准；2026-12-22 的性能数字只作历史，不声称排序改动后的性能变化。
- 接受并记录纯规则后果：无额外迟到截止、过号次数惩罚、挂起到期、锁定窗口或优先例外。
