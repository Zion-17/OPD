# 门诊排队演示系统 · 全项目 QA 最终测试报告

- 日期：2026-12-21（Asia/Shanghai）
- 范围：Java 17 领域/应用/持久化/HTTP，原生浏览器工作台全部四视图，本地启动脚本与交付文档
- 结论：**通过**。连续 2 轮全量回归 0 失败；共修复 19 个缺陷，仍有 1 个已披露的 JDK 传输层低风险限制（P3），未发现未解决的 P0/P1。
- 详细覆盖：[coverage.md](coverage.md)（52 行全部通过） · 缺陷登记：[defects.json](defects.json)（20 条：1×P1、10×P2、9×P3；19 fixed、1 open-limitation）

## 1. 交付摘要

### 前端改版（主要目标）

**取号与到场（第 2 页）** 从“上面一小排，下面大半屏空白”改为三列在院工作区：

- 左列：取号登记 + **下一流水后缀票根**（例 `nextSuffix=17 → 017`，明确“挂号成功才自增，四类共用”）+ 四类号段/资格口径速查（1 优、3 普、2 优回、4 回，24h 资格说明）。
- 中列：待签到、已完成各自占满剩余高度；记录用紧凑横向台账行（号码/姓名/标签/时间在左，动作在右），空态有明确的下一步与来源规则说明，不再是空框。
- 右列：“在院台账”：6 个状态计数 + 随快照变化的“接下来”操作提示 + 3 步到场流转（挂号取号 → 到场签到 → 工作台调度）。
- 表单增加**按模式草稿保留、成功后清空并聚焦下一输入、切换模式焦点不丢**；原先切换新/已有患者会清掉已填写资料。

**控制台（第 4 页）** 从稀疏设置表改为完整控制台：

- 上部主区：大号虚拟时钟（日期/秒/偏移）、时区/星期/手动模式读法；设置时刻（可回拨）、快进（4 个快捷步长 `+1 分钟/+10 分钟/+1 小时/+24 小时` + 自定义秒数）、操作员三个表单；失败的校验值改正后可重新提交。
- 中部主区：固定示例与重置并排；“何时替换/清除什么、版本怎么走、默认钟与 nextSuffix”均可直接读；示例规格摘要与重置影响清单实时反映当前快照。
- 右侧：**当前台账**（当前最终第 1 位、下一后缀、活动/挂起/完成、患者/审计计数、接下来提示）＋**快捷键与口径**（1–4 映射、演示边界、调钟/操作员不回算规则）。
- 全站统一：操作后焦点回退、弹窗 Tab 焦点陷阱、对话关闭回触发器、行按钮可访问名称、人工覆盖“人工”标记、409 自动重读同步、移动端页签紧凑且可横向滚动、favicon 与控制台清洁。空间仍保持“值班台账”风格，没有引入外部字体/库/CDN 或假数据。

**密度实测**（`benchmarks/ui-density-final.json`，同 Chrome 159、1440×900、同固定示例、改版前备份页 vs 当前页）：

| 指标 | 取号与到场 | 控制台 |
|---|---:|---:|
| 内容底部到视口底部空隙 | 532.3 → **30.8 px** | 597.6 → **29.2 px** |
| 内容纵向到达视口高度 | 40.9% → **96.6%** | 33.6% → **96.8%** |
| 面板底距视口（最终布局） | 14 px | 14 px |
| 可见说明文字（去空白字符） | 216 → **563** | 278 → **736** |
| 可见交互控件 | 7 → 7（不加多余动作） | 8 → **16**（新增快捷快进） |

四视图 1440×900 均 `scrollHeight=900`；内容底部空隙均 14px。改版前后截图见 [before/](evidence/20261221-130152/before/) 与 [final-round2-browser/screenshots/](evidence/20261221-130152/final-round2-browser/screenshots/)。

### 同时发现并修复的后端/交互缺陷

除界面外，QA 发现并修复了真实缺陷，均有失败复现或只读审查证据，再经回归确认。完整复现/根因见 [defects.json](defects.json)。

| ID | 级别 | 问题 | 处理 |
|---|---|---|---|
| QA-001 | P1 | ≤980px 顶栏固定 54px 裁掉换行后的导航 | 修复窄屏 flex/overflow 并压缩页签；5 个视口回归通过 |
| QA-002 | P2 | 原因只做 ASCII trim，Unicode 空白可绕过必填/未清除边缘 | 统一 Unicode 空白裁剪；正反例测试 |
| QA-003 | P2 | 历史/BCE 时刻编码丢偏移秒与纪元，重开持续漂移 | `uuuu...+XXXXX`；1900 LMT/公元前往返与文件重开测试 |
| QA-004 | P2 | 非法 UTF-8 被替换后接受并持久化 | 严格 UTF-8 解码，400 INVALID_JSON；原始字节/真实 HTTP 测试 |
| QA-005 | P2 | 单线程 HttpServer 被一个未完成请求冻结全站 | 8 线程守护执行器；慢客户端下 health/静态可用、无半写 |
| QA-006 | P2 | 409 后页面永久停留旧 revision，重试永远冲突 | 只读重取最新快照并提示，不自动重放写；浏览器双写者回归 |
| QA-007 | P2 | 取号切模式清空草稿、焦点丢到 body | 模式草稿 + 焦点归还 + 成功后清空并聚焦 |
| QA-008 | P2 | 重绘丢键盘焦点；行按钮读屏名称无对象区分 | 焦点记忆回退 + 按钮含号码/姓名的 aria-label |
| QA-009 | P2 | 人工覆盖只在审计/toast 可见，工作台无法持续区分 | 类别旁文字型“人工”标记（非仅颜色） |
| QA-010 | P2 | 自定义校验失效后改正输入仍不能提交 | input 时清 customValidity；0 秒/空白操作员改正可成功 |
| QA-011 | P2 | 弹窗无 Tab 循环、关闭后不回触发按钮 | 焦点陷阱 + 打开前焦点记忆 + 关闭恢复 |
| QA-012 | P3 | `--port 80` 时默认端口同源 Origin 被拒 | 允许无端口回环源；端口 80 实跑两源均 200 |
| QA-013 | P3 | API 405 缺 Allow | 按路径补 `Allow: GET/PUT/POST` |
| QA-014 | P3 | 极端快进暴露 JDK EpochDay 英文原文 | 映射为中文范围提示；Java/HTTP 断言 |
| QA-015 | P3 | JSON `\u` 接受全角数字 | 显式 ASCII hex；单测+HTTP |
| QA-016 | P3 | 出生日期接受 `-0001-01-01` 等扩展年 | 严格 `[0-9]{4}-[0-9]{2}-[0-9]{2}` 后解析；API/解码双处 |
| QA-017 | P3 | 活动导航计数对比度 4.43:1；键位“审计”链接宽 23px | 纯白文字 4.86:1；min-width 24px；自动对比/尺寸检查通过 |
| QA-018 | P3 | 浏览器请求 favicon.ico 404 污染控制台 | 新增本地 SVG 图标并精确加入白名单/MIME/测试 |
| QA-019 | P3 | 既有超限原始套接字测试在 Windows TCP RST 下偶发截断 | 修测试竞态，不再无意义灌被丢弃正文；产品路径保持实测 |
| QA-020 | P3 | JDK 传输层畸形/冲突 Content-Length 直接 HTML 400 | **未修**：JDK HttpServer 无前置 hook；列为残余限制 |

补充：领域只读审查还做了 60 个种子 × 600 步的独立模型 fuzz（覆盖 29,948 次成功、2,995 次拒绝），未见四队、finalOrder、状态、覆盖、时间戳偏差；该补充不计入下方标准断言数。2 月 29 日生日在非闰年的口径仍按原规范“未决并显式拒绝”，未擅自选 2 月 28 或 3 月 1 日。

## 2. 环境与方法

| 项 | 值 |
|---|---|
| OS | Windows（本机，PowerShell 5.1.26100.4768） |
| Java | `javac 17.0.10`，`--release 17`；JDK 内置 HttpServer |
| 浏览器 | 本机 `Chrome 159.0.8154.112`，headless=new，CDP 真实渲染，`Emulation.setDeviceMetricsOverride` 精确视口 |
| 前端栈 | 原生 HTML/CSS/ES module，无 npm/运行时第三方依赖 |
| 数据隔离 | 仅 `build/qa-*` 临时目录；每次从 API 重置/示例开始；**未创建、未触碰 `data/`** |
| 进程管理 | 临时 QA 端口 18184/18186/18188/80 已停止并确认 free；启动脚本用 `scripts/run.ps1` 实际起服 |
| VCS | 项目无独立 commit，无法创建 worktree；改动前完整备份在 `F:\Data\Documents\deepseek-harness\_backups\OPD\pre-ui-qa-20261221-130143`，未 commit/push |

标准测试入口（每轮实际执行）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test.ps1
node tools\qa-static.mjs --out <evidence>/static.json
node tools\qa-http.mjs --port 18186 --out <evidence>/http
# 另一个受管进程：powershell -NoProfile -ExecutionPolicy Bypass -File scripts/run.ps1 -Port 18184 -DataDir build/qa-live-data
node tools\qa-browser.mjs --url http://127.0.0.1:18184 --out <evidence>/browser
```

`tools/qa-http.mjs` 自行用 JDK 启动独立 18186 服务、跑完停服并用同一目录重启；`tools/qa-browser.mjs` 用已启动的真实 18184 服务，全部用真实 HTTP/CDP，无 mock 后端。`tools/qa-density.mjs` 用于新旧页面密度对照；Impeccable 机械探测器只对修改后的 `web/` 执行一次，结果 `[]`。

## 3. 最终两轮结果（收敛证据）

| 测试层 | 第 1 轮 | 第 2 轮 | 细分 |
|---|---:|---:|---|
| Build + Java 自动测试 | **906 / 906** | **906 / 906** | Foundation 74、QueueEngine 26、OpdService 448、Persistence 90、HttpApi 268 |
| 静态安全/语法 | **28 / 28** | **28 / 28** | 14 JS 语法；禁 innerHTML/eval/Function/内联事件/远程引用；CSS 括号；白名单与实际 web 文件逐项一致；CSP 等 |
| 真实 HTTP/并发/慢客户端/重启 | **134 / 134** | **134 / 134** | 5 组；边界含实际 262144 字节体→200、声明 262145 字节→413、非法 UTF-8、极端时间、4 并发 1×200+3×409、实际停服重启逐字段一致后再写 |
| 真实 Chrome 浏览器 | **228 / 228** | **228 / 228** | 14 组；四视图、A–J 主流程、空/有数据/409/错误/焦点/响应式/a11y/console |
| 每轮合计 | **1296 / 1296** | **1296 / 1296** | 两轮均 0 failures，无新增 P0/P1 |

原始：
- [final-round1.log](evidence/20261221-130152/final-round1.log)、[final-round2.log](evidence/20261221-130152/final-round2.log)
- HTTP：[round1 result.json](evidence/20261221-130152/final-round1-http/result.json)、[round2 result.json](evidence/20261221-130152/final-round2-http/result.json)
- Browser：[round1 result.json](evidence/20261221-130152/final-round1-browser/result.json)、[round2 result.json](evidence/20261221-130152/final-round2-browser/result.json)（各 14 张截图）
- [round1 static](evidence/20261221-130152/final-round1-static.json)、[round2 static](evidence/20261221-130152/final-round2-static.json)、[Impeccable detector](evidence/20261221-130152/impeccable-detect.json)
- 端口 80 真实验证：[port80-origin.json](evidence/20261221-130152/port80-origin.json)（`Origin: http://127.0.0.1` 与 `http://localhost` 均 200，revision 0→1→2）
- 过程修复：先红后绿日志 [red-regressions](evidence/20261221-130152/red-regressions.log) / [red-clock](evidence/20261221-130152/red-clock-serialization.log) / [red-invalid-utf8](evidence/20261221-130152/red-invalid-utf8.log) / [green](evidence/20261221-130152/green-backend-regressions.log)；两轮中间仍失败/改进的浏览器原始记录 [first-pass](evidence/20261221-130152/history/browser-first-pass.json)、[second-pass](evidence/20261221-130152/history/browser-second-pass.json)

## 4. P5 A–J 验收对照

| 项 | 判定要点 | 实证（本轮） |
|---|---|---|
| A 图中示例 | 四类各 4 人，16 个显示号严格为 `1013,3005,2009,4001,...,4004`，首两位就诊中/准备 | 浏览器 `P5-A-EXAMPLE`（确认/取消/16 行/四队 4 人/首两位），`P5-LAYOUT-EXAMPLE`；Java `exampleFixtureMatchesAcceptanceA` |
| B 统一取号 | 共享后缀 001… 无重复；80 岁→1、普通→3、两者→2、普通回诊→4；未签到不占位 | 浏览器 `P5-B-REGISTRATION` 实取 `1001(001)→1001 完成→2002(002)→3003(003)→4004(004)→3005(005)`，nextSuffix=6；Java/Http 边界补足 |
| C 四拍缺类 | 普 X,Y + 优回 A,B → X→A→Y→B；仅一类 FIFO | 浏览器 `P5-C-FOUR-BEAT` 真实签到顺序构造，DOM/状态顺序均为 `普通甲→回诊甲→普通乙→回诊乙`；`QueueEngineTest` 全组合 |
| D 改级换队 | 等候者升级/降级：只换前缀、接目标队尾、后来者排后、原因可查 | 浏览器 `P5-D-G-H-ACTIONS`：4001→2001、2009→4009、恢复自动回 4001/2009，审计含前后号/队列/原因，DOM“人工”持续可见 |
| E 自动优先 | 79/80/差一天；人工降级后实际变才换，恢复不重算；回诊不变 | 浏览器 B 80 岁当天 1001、E 人工降级 2009→4009/恢复自动 2009；Java `FoundationTest`/`OpdServiceTest` 全边界 |
| F 24h 回诊 | 整 24h 算、早 1 秒不算；仅挂号不算；本次自身不算；快进后不重算 | 浏览器 `P5-B-REGISTRATION`：完成 08:30、快进 60s 后 08:31 再挂取得 2002（优先回诊）与 4004（普通回诊）；Java `returnEligibilityUsesActualStartAndFreezesAtRegistration` 与回诊边界 |
| G 冻结完成 | 新签到高优先不改前两位；完成后旧 2、3 位→就诊中/准备；其余四拍 | 浏览器 `P5-G-COMPLETE-FREEZE`：1013 完成后 3005 IC/2009 READY；自定义 3001,3002 冻结后 1003 只能第 3，完成 3001 后 3002→IC、1003→READY |
| H 挂起召回 | 保留号/资格/类别不保队位；接队尾不重判；活动不足可前移 | 浏览器 `P5-D-G-H-ACTIONS`：4001 挂起→移出两队列→召回回原类别队尾；`recallCanEnterFrontWhenFewerThanTwoActive` |
| I 非法重复 | 错状态/空原因/重复活动挂号/无覆盖等全拒且号/队列/审计/revision 不变 | `OpdServiceTest.invalidOperations...` 448 checks；HTTP `INPUT-BOUNDARIES` 全量前后快照等；浏览器空原因/409/非法输入；QA-002 后 Unicode 空白也拒 |
| J 保存重置 | 写后重开全恢复；取消/确认重置、示例替换；取消不改 | HTTP `QA-HTTP-ACTIONS-PERSIST` 实际停服重启 state 逐字段相等并继续写；浏览器 `P5-CONTROL-J` 取消/确认、`P5-A-EXAMPLE`、`J.preselect` 仅预选，`PersistenceTest` 主备恢复/故障注入 |

> 说明：A–J 的规则边界由 Java/HTTP 规则断言覆盖，浏览器工作台负责验证这些规则在真实 UI 上的投影、操作和可核实反馈；不是每一条单测边界都重复点一遍 UI。两者合起来构成最终验收证据。

## 5. 界面与可访问性结果

- **布局**：1440×900 四视图 `scrollWidth=1440`、`scrollHeight=900`、panel 底距=14；示例 16 行最终队列全部在视口内；待签到 3 条 + 已完成 2 条的有数据状态截图见 [p5-intake-filled-1440x900.png](evidence/20261221-130152/final-round2-browser/screenshots/p5-intake-filled-1440x900.png)；人工覆盖示例 [p5-workspace-override-1440x900.png](evidence/20261221-130152/final-round2-browser/screenshots/p5-workspace-override-1440x900.png)；空态/示例四视图在 [screenshots/](evidence/20261221-130152/final-round2-browser/screenshots/)。
- **响应式**：1366×768、1024×768、390×844、720×450（等效 200% 缩放）四视图 0 横向溢出；≤980 窄屏 topbar 导航 4 个标签全部可达（390px 下同时可见），页面恢复纵向滚动；无功能被隐藏。见 `p5-intake-390x844.png`、`p5-control-390x844.png`、`p5-intake-1024x768.png`。
- **自动化 a11y**：四视图 + 原因弹窗计算对比度 0 失败；可见交互目标全部 ≥24×24；无无名称控件（DOM 与 Chrome AX 树双重断言）；无重复 ID；活动视图恰好 1 个 h1；main/nav/skip-link/aria-current/live-region 均通过；`prefers-reduced-motion` 下过渡≤0.05ms。
- **键盘/焦点**：第一次 Tab 落在跳过链接且可见有 3px outline，顺序 Tab 均有 2px 以上焦点轮廓；确认弹窗 Tab 在内部循环、Esc 关闭焦点回触发按钮；原因弹窗 Esc 不写入回“升为优先”；工作台挂起后焦点自动到同就诊的召回按钮，恢复自动后留在同就诊行；输入中数字键不切视图。
- **控制台清洁**：四视图关键流程无未捕获 exception、无 console.error、无加载失败；唯一浏览器网络 error 日志是主动构造 409 冲突的预期响应，已从“非预期错误”断言中精确排除并单列。

## 6. 残余风险、未覆盖与范围限制

1. **QA-020（未修、P3）**：JDK HttpServer 在进入应用 handler 之前，对 `Content-Length: -1` / 冲突 CL 等传输层畸形请求直接返回 `text/html` 400。应用层所有可达错误的 JSON 契约已全测通过。修复需换 HTTP 引擎或加前置代理，超出本项目“JDK HttpServer + 零依赖”的固定技术栈，故明确披露而非隐藏。
2. **线程池边界（QA-005 修复后的残余）**：8 个工作线程防止单个慢连接全站冻结，但极端本机攻击者同时保持 ≥8 个未完成请求仍可能耗尽线程池。服务仅绑定 `127.0.0.1`、定位教学演示，属本地低风险；未做 DoS 压测。
3. **无认证是设计边界**：操作员只是审计标签；本机进程可无 Origin 直连写 API，浏览器跨源被拒只是浏览器侧防线。不将其当越权缺陷，也不声称可用于不可信网络。
4. **未决业务口径**：2 月 29 日出生者在非闰年是否满 80 岁仍按规范不擅自决定，代码显式拒绝并 400；这是既有未决边界，不是本轮新缺陷。
5. **未实跑范围**：只在本机 Windows + Chrome 159 CDP 实测；未在 Firefox/Safari/Edge 独立跑，未用真实触摸设备，未用 NVDA/VoiceOver 真人读屏，未跑大规模并发/长时间浸泡/压力或磁盘满等故障注入（除已有模拟保存失败）；PowerShell 7 未装，脚本只以 PowerShell 5.1 实跑（README 仍声称设计兼容 7，未实跑验证）。可用 `scripts/run.ps1` 手动打开 Chrome `http://127.0.0.1:18184/` 做最终目视，但自动截图已经由同一真实 Chrome 渲染并保存。
6. **过程限制**：仓库没有 Git commit，不能建 worktree；修复在项目目录直接进行，已有完整备份可回滚。没有提交代码/推远端。

## 7. 变更文件（主要）

- 前端：`web/index.html`、`web/styles.css`、`web/favicon.svg`、`web/js/app.js`、`web/js/dom.js`、`web/js/components/{clock-bar,registration-panel,pending-list,completed-panel,demo-controls,final-queue,dialogs}.js`
- 后端：`src/main/java/opd/domain/rules/QueueEngine.java`、`src/main/java/opd/domain/model/AuditEntry.java`、`src/main/java/opd/infrastructure/json/{StateCodec,Json}.java`、`src/main/java/opd/http/{ApiHandler,HttpApp,StaticFiles}.java`、`src/main/java/opd/application/OpdService.java`
- 测试：`OpdServiceTest`、`PersistenceTest`、`HttpApiTest` 增补回归；新增 `tools/qa-{browser,http,static,density}.mjs`；`.qa/project.yaml`；`docs/qa/{coverage,cases,report}.md`、`defects.json`、证据目录
- 文档：`README.md`、`DESIGN.md`、`PRODUCT.md`、`AGENTS.md`、`benchmarks/README.md` 与本报告同步现状
- 未改：原始 Excel、`archive/`、`docs/` 旧权威文档、`analysis/`、`tools/docs/` 及既有截图

回滚点：`F:\Data\Documents\deepseek-harness\_backups\OPD\pre-ui-qa-20261221-130143`（改版前完整源码/文档，不含 `build/`、`data/`）。若要恢复，先停服务，逐目录对照该备份还原（不要覆盖新的 QA 证据目录）。
