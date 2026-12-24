# 覆盖清单

> 环境仅是本机可重置环境。项目目录没有独立 Git 提交历史（父目录仓库没有 commit，OPD 全部未跟踪），无法按 QA 技能的 worktree 流程隔离；改动前已完整备份源码与文档到 `F:\Data\Documents\deepseek-harness\_backups\OPD\pre-ui-qa-20261221-130143`，修复直接在项目目录进行，不 commit、不 push。`P0` 在本文表示最高风险，不表示权限角色；本项目没有登录与角色，所有业务写入口按设计对本机回环同源开放。

| ID | 入口 | 维度 | 优先级 | 判定标准 | 状态 | 证据 |
|---|---|---|---|---|---|---|
| C-001 | 构建 `scripts/build.ps1` | 正常 | P0 | `javac --release 17` 退出码 0，生成 29 个主类源并输出 `Build OK` | 通过 | `final-round1.log`、`final-round2.log`：Build OK |
| C-002 | A 示例夹具 + 浏览器工作台 | 正常 | P0 | 四类各 4 人；最终顺序严格等于 A 的 16 个号；首两位为就诊中/准备 | 通过 | 浏览器 `P5-LAYOUT-EXAMPLE`、`P5-A-EXAMPLE`；`example-workspace-1440x900.png` |
| C-003 | 挂号 `POST /api/registrations` | 边界 | P0 | 连续挂号共享唯一后缀 `001、002…`，前缀只按资格取 1/3/2/4，不重复不截断 | 通过 | 浏览器 `P5-B-REGISTRATION` 取到 1001/2002/3003/4004/3005；Java `OpdServiceTest`/`HttpApiTest` |
| C-004 | 年龄自动优先 | 边界 | P0 | 79 岁不优先；生日当天满 80 自动优先；2/29 在非闰年歧义日显式拒绝且不耗号 | 通过 | `FoundationTest`、`OpdServiceTest`、`Final round1/2.log`（74+26+448 checks） |
| C-005 | 回诊自动资格 | 边界 | P0 | 同一患者 `actualStartAt` 在 `[T−24h,T)`，整 24h 算、早 1 秒不算；仅挂号/未来计划不算；本次自身不算 | 通过 | `OpdServiceTest` 返回资格边界；浏览器 `F.actual-start-at`、`F.return-within-window` |
| C-006 | 队列轮转 `QueueEngine` | 正常 | P0 | 四类齐全严格四拍；缺类跳过；仅普 X,Y + 优回 A,B 得到 `X→A→Y→B` | 通过 | 浏览器 `P5-C-FOUR-BEAT`；`QueueEngineTest`（26 checks）、`OpdServiceTest` |
| C-007 | 人工改优先 | 正常 | P0 | 仅等候可改；实际优先必须改变；后缀不变并接目标类别队尾；后来签到排其后；原因必填入审计 | 通过 | 浏览器 `P5-D-G-H-ACTIONS`、`P5-B-REGISTRATION`；Java `OpdServiceTest` 434→448 checks |
| C-008 | 恢复自动 | 正常 | P0 | 仅等候且有覆盖可恢复；清覆盖留原因；实际优先变化才换目标队尾，不变则队形不动；不重算资格 | 通过 | 浏览器 `D.restore.moves-back`、`E.restore-natural-priority`；`OpdServiceTest` |
| C-009 | 冻结窗口与完成当前 | 正常 | P0 | 新签到/改级/挂起/召回不改操作前前两位相对顺序；仅第 1 位可完成；旧 2/3 前移；尾部再从优四拍 | 通过 | 浏览器 `P5-G-COMPLETE-FREEZE`、`P5-D-G-H-ACTIONS`；`QueueEngineTest` |
| C-010 | 完成人数边界 | 边界 | P0 | 3 人、2 人、1 人、空队列完成分别得到稳定结果；空队列完成被拒且无副作用 | 通过 | `QueueEngineTest`、`OpdServiceTest`（空队列/错状态拒绝）；浏览器 16→15、3→2 人完成 |
| C-011 | 挂起与召回 | 正常 | P0 | 仅等候可挂起；保留号/资格/覆盖/类别、不保队位；仅已挂起可召回并接类别队尾，不重算；不足两人可立即进入最终队列 | 通过 | 浏览器 `H.hold.moves-out`、`H.recall.tail`；`OpdServiceTest.recallCanEnterFrontWhenFewerThanTwoActive` |
| C-012 | `actualStartAt` | 边界 | P1 | 就诊首次成为最终第 1 位的成功事务记一次当前虚拟时刻，之后不覆盖；完成时间不充当开始时间 | 通过 | 浏览器 `B.first.check-in`、`F.actual-start-at`；`OpdServiceTest` |
| C-013 | 非法动作全集 | 异常 | P0 | 错状态、空/纯空格原因、无覆盖恢复、实际不变改级、重复活动挂号、未知就诊、过期版本全拒绝；前后完整快照相等 | 通过 | `OpdServiceTest` 448 checks、`HttpApiTest`；浏览器 `D.reason.required.no-write`；`QA-002` Unicode 空白新增回归 |
| C-014 | 审计流水与操作员 | 正常 | P1 | 每个成功业务动作只追加一条，字段含序号/虚拟时间/操作员/动作/对象/前后值/原因/换队；操作员仅为标签 | 通过 | 浏览器 `D.raise.audit`、`a11y.*`；`OpdServiceTest`、`PersistenceTest` |
| C-015 | 虚拟时钟 | 正常/边界 | P1 | 设置可回拨、快进仅正整数；只影响之后记录，不回算资格/不重排；写成功 revision+1、不追加业务审计 | 通过 | 浏览器 `P5-CONTROL-J`（设钟→回拨→快进 60→操作员）；`F.clock.advance`；`OpdServiceTest` |
| C-016 | 示例与重置 | 异常 | P0 | 示例确认后替换为固定夹具；重置 `confirm:true` 清业务到初态且版本不回退；缺/假 confirm 被拒且快照不变 | 通过 | 浏览器 `P5-A-EXAMPLE`、`P5-CONTROL-J`；`OpdServiceTest`、`HttpApiTest` |
| C-017 | 事务与并发 | 并发 | P0 | 同一 revision 并发写只允许一个成功；多请求串行不丢更新、不产生非法状态；失败者状态不变 | 通过 | `OpdServiceTest.concurrentWritersSerializeOnRevision`；HTTP `QA-HTTP-CONCURRENCY` 四并发 1×200+3×409 |
| C-018 | 文件持久化/重开 | 正常 | P0 | 主/备/临时文件策略；写成功后重开恢复全部业务与顺序，不重算 | 通过 | `PersistenceTest` 90 checks；HTTP `QA-HTTP-ACTIONS-PERSIST` 实际停服重启逐字段相等；`QA-003` 时钟往返回归 |
| C-019 | 备份恢复 | 异常 | P0 | 主坏/缺失读备并提示；首次成功保存不污染好备份、能恢复健康主；主副均坏拒写且字节不变；均不存在只读初态不落盘 | 通过 | `PersistenceTest`（corruptMainFallsBackToBackupAndRecovers、bothCopiesUnusableRefuseWrites 等） |
| C-020 | 原子写故障注入 | 异常 | P0 | 写临时文件失败时旧主/旧备/内存/版本保持且可重试；不得留半写快照 | 通过 | `PersistenceTest.failedFileWriteKeepsMainBackupAndMemory`；`final-round1/2.log` |
| C-021 | 解码校验 | 异常 | P1 | JSON/StateCodec 拒非法结构、非整数/溢出、派生字段与原始事实不一致；无堆栈泄漏 | 通过 | `PersistenceTest`、`Json` 回归；`HttpApiTest` 畸形/非法输入矩阵 |
| C-022 | `GET /api/health`、`GET /api/state` | 正常/异常 | P0 | 200 JSON 正确信封；读不写状态、不改 revision；错方法 405 JSON；未知 `/api/*` 404 JSON | 通过 | HTTP `QA-HTTP-BASIC`；Java `HttpApiTest`；`final-round2-http/result.json` |
| C-023 | 全部写路由 | 正常 | P0 | 挂号、签到、挂起、召回、改优先、恢复自动、完成、调钟、快进、操作员、示例、重置均 200 `{ok:true,state:新快照}`，revision+1 | 通过 | 浏览器全流程 + HTTP `QA-HTTP-ACTIONS-PERSIST` + Java `HttpApiTest`；最终 revision 随每步更新 |
| C-024 | `expectedRevision` | 边界/异常 | P0 | 缺失/非整数/过期一律 409 `REVISION_CONFLICT` 且不变；整数 0/负数按过期处理；不因布尔/字符串强转通过 | 通过 | HTTP `QA-HTTP-INPUT-BOUNDARIES` 5 类错误 + 并发 3×409；Java `HttpApiTest` |
| C-025 | Content-Type 与请求体 | 异常 | P0 | 非 `application/json` 415；UTF-8 可接受；256 KiB 边界内可处理、越界 413；空/畸形/非对象 JSON 400 错误码且无栈 | 通过 | HTTP `QA-HTTP-INPUT-BOUNDARIES`：415/空/截断/数组/非法UTF-8/全角\\u/262144→200/262145→413；Java `HttpApiTest` |
| C-026 | 字段验证 | 边界/异常 | P0 | 缺字段、错类型、空名/空操作员/非法日期/超大整数/非法枚举/多余字段均按契约 400/409 可读报错；不耗号不建患者 | 通过 | HTTP `QA-HTTP-INPUT-BOUNDARIES`（极端快进、负年生日）；Java `HttpApiTest`、`OpdServiceTest`；`QA-002/014/015/016` |
| C-027 | 路径与就诊 ID | 异常 | P0 | 未知 `/api`、未知 visitId、错误子路径/方法 → 404/405 JSON；不读任意文件 | 通过 | HTTP `QA-HTTP-BASIC`、`QA-HTTP-INPUT-BOUNDARIES`；Java `HttpApiTest` |
| C-028 | 同源边界 | 越权 | P0 | 跨源 `Origin` 请求被拒且无 CORS 放行；同源/无 Origin 本机请求正常；仅监听 `127.0.0.1` | 通过 | HTTP `QA-HTTP-BASIC` 跨源 400 + 同源 200、无 ACAO；`port80-origin.json`；`FoundationTest.healthEndpointStartsOnLoopback` |
| C-029 | 静态资源安全 | 越权/异常 | P0 | 固定白名单 GET；穿越/编码穿越/反斜杠/符号链接逃逸/不存在→404；非 GET→405；只读；CSP/nosniff/no-store | 通过 | Java `HttpApiTest`（含 junction 审计报告）；HTTP `QA-HTTP-BASIC`；`qa-static.mjs` 白名单逐项一致 |
| C-030 | 响应头与错误信封 | 正常/异常 | P1 | 所有应用层 API 响应 UTF-8 JSON；错误信封含 code/message/field? 无 HTML/堆栈；静态不缓存安全头存在 | 通过 | HTTP `QA-HTTP-BASIC`/`INPUT-BOUNDARIES`；仅应用层可达路径；传输层畸形 Content-Length 的 JDK 限制另记 `QA-020` |
| C-031 | HTTP 重启恢复 | 正常 | P0 | 经真实 HTTP 写后停服重启同目录，GET 快照逐字段恢复（含队列与审计），不重排 | 通过 | `final-round2-http/result.json` `QA-HTTP-ACTIONS-PERSIST`（11 条审计、钟/操作员/nextSuffix 均一致；重启后继续写） |
| C-032 | 启动参数/坏目录 | 异常 | P1 | 端口/目录参数校验；坏数据目录启动失败且不覆盖原文件；健康探活 UP | 通过 | `FoundationTest` 启动环回/参数；`PersistenceTest` 双坏拒绝启动不改字节；`run.ps1` 实际起服；HTTP `health` |
| C-033 | 工作台视觉与四视图（1440×900） | 正常 | P1 | 四视图均无页面级纵向滚动；示例态最终队列 16 行完整可见、四类来源队/挂起可见；控制/审计不溢出 | 通过 | 浏览器 `P5-LAYOUT-EMPTY/EXAMPLE`：全部 scrollHeight=900、bottomGap=14；`example-workspace-1440x900.png` |
| C-034 | 第 2 页 `#intake` 充实度与关系 | 正常 | P1 | 空态/示例态/有记录时登记—待签到—已完成层级清晰；主体占满可用高度且为真实任务/规则参考，无大面积无意义空白；不伪造业务状态 | 通过 | 浏览器 `empty-intake`/`example-intake`/`p5-intake-filled`；密度对比 `benchmarks/ui-density-final.json`：内容底隙 532.3→30.8px，纵达 40.9%→96.6%，可见说明文字 216→563 字符 |
| C-035 | 第 4 页 `#control` 充实度与关系 | 正常 | P1 | 时间、操作员、示例/重置、当前状态/规则参考形成完整控制台；空态/示例态无大片残留空白，主操作仍一眼可辨 | 通过 | 浏览器布局与 `P5-CONTROL-J`；密度对比：内容底隙 597.6→29.2px，纵达 33.6%→96.8%，可见交互 8→16、说明文字 278→736 字符 |
| C-036 | 视图导航 | 正常/异常 | P1 | 四 hash 直链/切换/前进后退/数字键 1–4 正确；输入焦点与弹窗内数字键不切视图；非 hash 回落工作台 | 通过 | 浏览器 `P5-NAV-AND-DIALOG`（11+ 断言）、`empty-*` hash 导航 |
| C-037 | 挂号 UI：新/已有患者 | 正常/异常 | P0 | 必填校验、新/已有切换、计划时间仅展示、成功显示号与资格解释；空患者下拉禁用；失败保旧快照示错 | 通过 | 浏览器 `P5-INTAKE-DRAFT`、`P5-B-REGISTRATION`；Java `HttpApiTest` |
| C-038 | 到场/待签到/已完成 UI | 正常 | P1 | 待签到只可签到且只取号不占队位；完成后只读保留，再次挂号仅预选不提交，焦点/属性可读 | 通过 | 浏览器 `B.first.pending-ui-focus`、`B.intake-cards`、`J.preselect.no-write/form`；`p5-intake-filled-1440x900.png` |
| C-039 | 工作台操作 UI | 正常 | P0 | 每行按钮只按服务端 allowedActions；完成/挂起/召回/改级/恢复自动成功重绘；原因必填弹窗；改级/恢复文案与结果一致 | 通过 | 浏览器 `P5-A-EXAMPLE`、`P5-D-G-H-ACTIONS`、`P5-G-COMPLETE-FREEZE`、`P5-RESYNC-CONFLICT`；见 `QA-008/009` 回归 |
| C-040 | 审计 UI | 正常 | P1 | 空态说明；有记录时按发生序展示时间、操作员、动作、对象、前后号/类别/状态/队列/原因；长流水容器内滚动不撑高页面 | 通过 | `P5-LAYOUT` 审计页、`D.raise.audit`、`a11y` 四视图；Java `PersistenceTest` 审计字段；`example-audit`截图 |
| C-041 | 控制台 UI | 正常/异常 | P0 | 设钟/回拨、快进正整数、操作员非空均可提交并反馈；示例/重置先确认，取消零请求，确认替换/清空；按钮防重复提交 | 通过 | 浏览器 `P5-CONTROL-J`（15/15）、`P5-A-EXAMPLE`、`P5-B-REGISTRATION`；见 `QA-010` 修复 |
| C-042 | 弹窗行为 | 正常/异常 | P1 | `<dialog>` 可访问名称/描述；打开聚焦；空原因原地 alert 且不发请求；Esc/取消不发；成功关闭；失败保弹窗并可重试 | 通过 | 浏览器 `D.reason.required`、`dialog.confirm.focus-trap`、`dialog.focus-return`、`a11y.reason-dialog.escape-focus`；见 `QA-011` |
| C-043 | 错误与反馈 | 异常 | P1 | API 失败/网络断开/畸形响应显示可读错误且不清空旧画面；toast 状态语义正确；过期标签不双写并能重同步 | 通过 | 浏览器 `P5-RESYNC-CONFLICT`、`dialog.escape.no-write`、`control.*validation`；HTTP `INPUT-BOUNDARIES`；Java `HttpApiTest` |
| C-044 | 可访问性语义 | 正常 | P1 | lang/标题层级/landmark/skip-link/表单标签/按钮名/aria-current/live region/状态不只靠色；无重复 ID/嵌套交互 | 通过 | 浏览器 `P5-A11Y` 四视图 `basics`/`ax`：nameless=0、duplicates=0、h1=1、landmark/live/lang 全过 |
| C-045 | 键盘与焦点 | 正常/异常 | P1 | Tab 可达全部控件且顺序合理，焦点可见；弹窗内循环、Esc 可关、关闭后回触发控件；无键盘陷阱 | 通过 | 浏览器 `P5-A11Y` Tab 路径与弹窗焦点、`P5-NAV-AND-DIALOG` 数字键守卫、`H.hold.focus`、`E.restore.focus`；见 `QA-007/008/011` |
| C-046 | 对比度与目标尺寸 | 边界 | P1 | 常规文字 ≥4.5:1、大字 ≥3:1；交互目标 ≥24×24 CSS px | 通过 | 浏览器 `P5-A11Y` 四视图+弹窗计算对比度与 targets：修复 `QA-017` 后 0 失败 |
| C-047 | 响应式/缩放 | 边界 | P1 | 1440×900、1366×768、1024×768、390×844 无横向溢出；≤980 单列可滚动全部功能可达；720×450 等效 200% 仍可操作 | 通过 | 浏览器 `P5-RESPONSIVE`（49/49），截图 `p5-*-390x844.png`、`p5-intake-1024x768.png`；见 `QA-001` |
| C-048 | 减少动态效果 | 边界 | P2 | `prefers-reduced-motion: reduce` 下过渡/动画接近禁用，无自动播放媒体/闪烁 | 通过 | 浏览器 `a11y.reduced-motion`：matchMedia=true，max transition ≤0.05ms；CSS 已加 reduce 规则 |
| C-049 | 前端静态安全/语法 | 越权/异常 | P0 | 所有 ES module `node --check`；无 innerHTML/eval/new Function/内联脚本/内联事件/第三方资源；动态内容 textContent/节点；用户输入不拼 HTML | 通过 | `tools/qa-static.mjs` 28/28；`final-round1/2-static.json`；Impeccable `impeccable-detect.json` 为 `[]` |
| C-050 | 控制台/网络清洁 | 正常 | P1 | 四视图与全部关键流程 console 无错误、无未捕获异常、无失败资源请求（预期被拒的负向请求除外） | 通过 | 浏览器 `P5-CONSOLE`：仅保留预期 409 的网络日志；无其他 console/exception/networkErrors；favicon 修复 `QA-018` |
| C-051 | 视觉/布局回归基线 | 正常 | P2 | 同视口同夹具保存四视图改版前后截图与可复核几何指标；第 2/4 页内容覆盖率显著提高且无重叠/裁切 | 通过 | `benchmarks/ui-density-final.json`：第2页底隙 532.3→30.8px、纵达 40.9→96.6%；第4页 597.6→29.2px、33.6→96.8%；14 张最终截图 |
| C-052 | 文档与架构同步 | 正常 | P2 | README/DESIGN/QA 报告如实描述当前状态、命令、证据、限制；不把未测项写成已完成 | 通过 | 已同步 `README.md`、`DESIGN.md`、`PRODUCT.md`、`AGENTS.md`、`docs/qa/report.md`、`benchmarks/README.md` |

状态取值：`未测` / `通过` / `失败` / `跳过(原因)`。原始输出、可复核截图、修复前后日志与探针结果存放于 `docs/qa/evidence/20261221-130152/`；第 1、2 轮均 0 失败（Java/build 906 checks、HTTP 134、Browser 228、Static 28）；残余风险与未覆盖项集中见 [report.md](report.md) 与 [defects.json](defects.json)。
