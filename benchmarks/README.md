# 前端效率基线（P4 界面重构）

## 结论口径

在同一台机器、同一 Chrome／Chromium 版本、同一 **1440×900** 视口、同一份 A 示例状态下，对旧单页与四视图版本运行 `tools/ui-benchmark.mjs`。结构指标显示：

| 指标 | 重构前 | 重构后 | 变化 |
|---|---:|---:|---:|
| 页面总高 | 2456 px | 900 px | **-63.4%** |
| 看完整个页面所需屏数 | 2.729 | 1 | **-63.4%** |
| 首屏可见最终队列行 | 5 / 16 | 16 / 16 | **+220%** |
| 首屏可见来源队列组 | 0 / 4 | 4 / 4 | 4 组 |
| 首屏核心工作项（最终行 + 来源队） | 5 | 20 | **+300%** |
| 首屏可见交互控件 | 17 | 34 | +100% |

“核心工作项首屏覆盖”与“页面总高／屏数”是本次界面重构的直接目标，均超过 50% 的改善；不是人体实验的思考时间结论。四个视图在每个视口内页面总高都等于 900 px（`ui-after.json` 的 `layoutByView`），没有页面级纵向滚动。

## 自动化任务时间不冒充效率证明

同一脚本还测了 7 轮（丢弃 1 轮预热）的 DOM 驱动任务，报告在 `ui-comparison.json` 的 `automationTimingMs`：

- “把 4001 升为优先并核对审计”：31.4 ms → 33.5 ms（+6.7%）
- “新患者挂号、签到并在最终队列看到”：52.3 ms → 68.1 ms（+30.2%）

这些几十毫秒的数值主要是脚本往返与点击耗时，不是人的完整操作时间；新导航还增加了一次视图切换，所以时间代理**没有变快**。因此本报告只声明结构效率指标超过 50%，不宣称端到端任务时间已提升 50%。若要以时间作为硬验收，需要真实用户计时或更完整的交互研究，不能拿这份短脚本冒充。

## 方法与复现

- 浏览器：Chrome/159.0.8154.112 headless（`--remote-debugging-port=0`、独立临时 profile），设备指标 `1440×900`；服务端为本机 `run.ps1` 启动的同一个服务。
- 状态：每次测量前用 HTTP `reset` + `example` 或 `reset` 得到同一初始状态；页面重新加载本身不计时。
- DOM 操作：目标不在视口内时使用浏览器原生平滑滚动直到可见；已在视口内直接点击；表达输入用 DOM setter 后点击提交。完整计时包含 CDP 往返。
- 原文件：`benchmarks/ui-before.json`（旧单页）、`benchmarks/ui-after.json`（四视图重构），汇总为 `benchmarks/ui-comparison.json`。
- 复现：先启动服务，再执行

```powershell
node tools/ui-benchmark.mjs --url http://127.0.0.1:18084 --out benchmarks/ui-after.json --runs 7
```

历史基准使用当时的 Node 24 与 Chrome；2026-12-21 最终 QA 使用本机 Node v26.14.0 与 Chrome 159.0.8154.112。开发工具只调用 Node 内置模块，不进入产品运行期，产品运行仍只依赖 Java 17／JDK 与浏览器。

## 第 2、4 页充实度终版对照（2026-12-21）

P4 重构后的 `ui-after.json` 只记录了页面总高（四页都已 900px），不能解释“第 2、4 页内容稀疏”。为此新增 `tools/qa-density.mjs`，用同一 Chrome 159、同一 1440×900、同一固定示例（两服务分别经 HTTP `reset+example` 准备），将改版前完整备份页与当前页对照。原始结果在 `benchmarks/ui-density-final.json`：

| 指标 | 取号与到场（前→后） | 控制台（前→后） |
|---|---:|---:|
| 可见文本/控件底部到视口底部的空隙 | 532.3 → 30.8 px | 597.6 → 29.2 px |
| 内容纵向到达视口高度 | 40.9% → 96.6% | 33.6% → 96.8% |
| 可见说明文字（去空白字符） | 216 → 563 | 278 → 736 |
| 可见交互控件 | 7 → 7 | 8 → 16 |

该对照验证的是“同样一屏真实内容/操作而不堆假数据”；两页面板底距均为 14px，四视图无页面级纵向滚动。取号页保留 7 个原有交互控件，增加的 4 条号段口径、3 步流转、6 项状态计数与后缀票根只做解释/反馈；控制台新增的 4 个快捷快进仍可在改正/重试时继续使用，其余为新台账与帮助信息。最终回归见 `docs/qa/report.md`。

## 视觉证据

- `screenshots/p4-redesign-workspace.png`：1440×900、A 示例完整队列首屏
- `screenshots/p4-redesign-intake.png`：取号与到场视图
- `screenshots/p4-redesign-control.png`：时间／操作员／演示控制视图
- 旧版 `screenshots/p4-example-final-queue.webp` 与 `p4-workbench-empty.webp` 保留用于对照
- 2026-12-21 终版：`docs/qa/evidence/20261221-130152/final-round2-browser/screenshots/`（四视图空/示例、`p5-intake-filled-1440x900.png`、`p5-workspace-override-1440x900.png`、`p5-control-after-actions-1440x900.png`、1024/390 窄版）

配套产品事实见 `PRODUCT.md`，最终视觉决定见 `DESIGN.md`。
