# OPD HTTP / 静态 / JSON / 启动 只读审查报告

日期：2026-12-21（Asia/Shanghai）。范围：`src/main/java/opd/http`、`infrastructure/json`、`App.java`、`scripts`；契约：`AGENTS.md` §5（101–103、135、149–150）、`需求共识-v3.0.md`、`README.md`（37、62–65）。
未编辑项目、未 commit；编译产物、探针和一次性数据目录都在 `F:\Data\Documents\deepseek-harness\_qa_audit\http`。所有探针服务只绑定 127.0.0.1、使用一次性端口/数据目录，结束时已确认无监听进程。
方法：逐行读码；把 29 个 main 源文件编译到审计目录；直接启动 `opd.App` 与 `curl`/JDK HttpClient/原始套接字黑盒验证；静态目录用审计目录内的 web 副本和 junction 验证。

## 结论

未发现 P0/P1。确认 2 个 P2、3 组 P3（后两组是若干低危合规边界）。无认证是项目明确设计（AGENTS §1、§5.2/README），不是缺陷；本地任意进程可无 Origin 调用 API，同源限制只是浏览器侧防线。

| ID | 级别 | 标题 |
|---|---|---|
| F1 | P2 | 单一处理线程 + 无请求体读取期限：一个未完成请求冻结全部 HTTP（含 413 已写出的情况） |
| F2 | P2 | 历史时刻序列化丢失偏移秒/纪元：PUT 成功返回的时刻不等于请求瞬间，保存重开后漂移 |
| F3 | P3 | `--port 80` 时，允许源只写 `:80`，真实浏览器同源 Origin 省略默认端口 → 全部写请求 400 |
| F4 | P3 | 错误边界：JDK 解析层 400 是 text/html、API 405 无 Allow、极端快进泄露 JDK 异常文本 |
| F5 | P3 | JSON/日期解析过宽：非法 UTF-8 被替换后接受、全角数字当作 \u 十六进制、出生日期接受带符号扩展年 |

## F1（P2）单一处理线程 + 无读取期限，整个 HTTP 被单个未完成请求阻塞

证据：
- `src/main/java/opd/http/HttpApp.java:18-26`：`HttpServer.create(...)` 后从未 `setExecutor(...)`；JDK 默认实现由 `start()` 创建的单线程依次执行 handler。
- `src/main/java/opd/http/ApiHandler.java:277-281`：在唯一 handler 线程里 `input.readNBytes(MAX_BODY_BYTES + 1)`，无超时、无异步、无大小之外的中止条件。
- 关闭 exchange 时 JDK 对未读完的请求体做排空（见下面 B 的实测），排空仍占用唯一线程。

最小复现（探针 `SlowProbe.java`，启动全新临时数据）：
1. 客户端 S 向 `/api/registrations` 发送合法头（含合法同源 Origin、`Content-Type: application/json`、`Content-Length: 64`）和仅 20 字节的 JSON 前缀，不再发送剩余 body、不关闭。
2. 另起连接发 `GET /api/health` 与 `GET /js/app.js`：均超时（实测 health 2000ms 超时，static 1000ms 超时）。
3. 关闭 S 后，健康检查立即 200（revision 仍为 0，说明请求从未成功）。
4. 另一种触发：`PUT /api/operator`，`Content-Length: 300000`，实际只发 `{}` 并保持连接。此时 413 JSON（294 字节）其实已可读，但 `GET /api/health` 仍 2000ms 超时；直到关闭该连接才恢复 200。即即使快路径写完了 413，handler 线程仍卡在 JDK 排空剩余 299,998 字节上。

预期：一个未完成/畸形请求不能无限占用整个 HTTP 服务（其它客户端/静态页仍可用，或请求有读取期限）。
实际：所有路由与静态资源都被串行阻塞，直到慢连接关闭或服务重启；无 408、无读超时。
影响：本地可用性缺陷；浏览器侧有 Origin 限制、正常客户端会写完 body，所以不是远程未认证 P1。修复方向：设置受控 executor（并有界）＋为请求读/连接设置期限（JDK 的 `sun.net.httpserver.maxReqTime` 之类需先确认），仅加线程池不能消除未读完请求长期占线程。

## F2（P2）历史时刻的持久化/响应文本丢偏移秒与纪元，成功请求后时间漂移

证据：
- `src/main/java/opd/infrastructure/json/StateCodec.java:28-29`：`DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)`。`yyyy` 是 year-of-era（无 `uuuu` 的 proleptic year）；`XXX` 输出不保留历史时区偏移的秒。
- 同一 formatter 用于 `toMap` 的 clock（105）、registeredAt/plannedAt/checkedInAt/heldAt/actualStartAt/completedAt（136–141）、audit.at（159）、解码 plannedAt 等（204–207、241、264）、`time()` 归一化（271–278），并因 `FileStateRepository.save`→`StateCodec.encode` 进入落盘文件。
- 接受路径：`ApiHandler.java:357-372` 仅用 `ZonedDateTime.parse(ISO_OFFSET_DATE_TIME)`（不限制年份范围）；`VirtualClock.java:13-16` 仅 `withZoneSameInstant(Asia/Shanghai).truncatedTo(SECONDS)`；`OpdService.java:193-203` 直接保存。Asia/Shanghai 在 1899/1900 年初使用 LMT +08:05:43，某些年份还有夏令时但整小时无影响；标准时区在 1900-12-31 之后才是 +08:00。

最小复现（真实 HTTP，`PUT /api/clock`，`rev=0`）：
- 请求 `{"expectedRevision":0,"now":"1899-12-31T23:59:59+08:00"}` → HTTP 200，但响应 `clock.now` 为 `"1900-01-01T00:05:42+08:05"`。请求瞬间为 1899-12-31T15:59:59Z；响应文本按 ISO 重新解析是 1899-12-31T16:00:42Z，已比请求晚 **43 秒**。
- 杀进程重开同一数据目录，`GET /api/state` 的 `clock.now` 变成 `"1900-01-01T00:06:25+08:05"`（读取旧盘文本进一步漂移）。再成功 `advance 1` 后盘上是 `"1900-01-01T00:06:26+08:05"`；重开显示 `"1900-01-01T00:07:09+08:05"`。即每经历“重开→成功写→重开”的落盘/解码周期再丢 43 秒，clock 与后续 audit/registeredAt 都不等于用户设置/此前保存的瞬间。
- 再测 `now:"0000-01-01T00:00:00+08:00"` → 200 响应 `"0001-01-01T00:05:43+08:05"`（year 0 被格式化成 year-of-era 1，且偏移秒丢失）；重开后 `"0001-01-01T00:06:26+08:05"`。
- `TimeProbe2` 直接验证 `1899-12-31T23:59:59+08:00` 以及 `1900-01-01T00:00:00+08:00` 的 format→parse 均为 43s；`1900-12-31` 及以后为 0s。`+10000-01-01T00:00:00+08:00` 反向可正常 round-trip（`yyyy` 会输出 `+10000` 前导加号），问题集中在偏移秒与 BCE/0 年的 year-of-era。
预期（AGENTS 103/149）：带偏移 ISO-8601 时刻原样表达同一瞬间；重开恢复此时钟，不重算不漂移。
实际：PUT 返回 200 却给出另一瞬间；重开/再保存后 clock（以及用同一 formatter 的注册、审计等时刻）继续漂移。
修复方向：formatter 改 `uuuu` 且输出/解析完整偏移秒（如 `xxx`/`XXX` 的保留秒语义要验证），或显式限制虚拟钟/时间字段到 formatter 可无损的范围并对越界 400；不要把 `yyyy` 用在可能为 0/负的年份。

## F3（P3）端口 80 时同源 Origin 校验误拒真实浏览器

证据：`ApiHandler.java:42-45` `allowedOrigins` 固定为 `"http://127.0.0.1:"+port`、`"http://localhost:"+port`；`ApiHandler.java:253-258` 精确 `Set.contains(origin)`；`App.java:61-70` 与 `scripts/run.ps1:2` 接受 `1..65535`（含 80）。
最小复现：`java -cp <classes> opd.App --port 80 --data-dir <临时目录> --web-dir <项目web>`（已验证可绑定）；`curl -H 'Origin: http://127.0.0.1' http://127.0.0.1/api/state` → `400 VALIDATION_ERROR "仅允许同源本机请求"`；`--data ... reset` POST 同样 400。改用 `Origin: http://127.0.0.1:80` → 200。浏览器按 Origin 序列化规则省略默认端口（http 的 80），所以从 `http://127.0.0.1/` 打开的同源工作台其 POST/PUT 会被自己拒绝。
预期：由本服务在 `http://127.0.0.1/`（或 `http://localhost/`）提供的页面是允许源，写可用。
实际：页面可读，全部写请求 400。P3（仅非默认端口选择；可用其他端口绕过）。修复：把默认端口形式（不带 `:80`）也加入 allowedOrigins，或基于 request Host/scheme 规范化比较 Origin。

## F4（P3）错误响应/状态行的规范偏差

1. JDK 解析层 400 返回 HTML，不是 JSON 错误信封。证据：`ApiHandler.java:48-72` 的 catch 只在 JDK 已生成并交付 HttpExchange 后生效；`AGENTS.md:101` 要求 `/api/*` 响应（含错误）为 UTF-8 JSON、不返 HTML。
   最小复现：向 `/api/operator` 发 `PUT`、`Content-Type: application/json`、`Content-Length: -1`、body `{}` → `HTTP/1.1 400 Bad Request`，`Content-Type: text/html`，body `<h1>400 Bad Request</h1>Illegal Content-Length value`。同时发两个冲突的 `Content-Length: 2` 与 `Content-Length: 999999` → 400 HTML `Conflicting or malformed headers detected`。同类畸形 request-line/header 均由 JDK 直接回 HTML，应用无拦截钩子。预期：JSON 错误信封；实际：HTML 400（无堆栈、无敏感路径）。不是项目代码直接抛 HTML，但实测违反“错误也 JSON”的契约边界，至少应记录为已知平台限制/前置校验缺口。
2. 405 缺 `Allow`。证据：`ApiHandler.java:378-382` 抛 `HttpProblem(405…)`；`write`（401-414）只设 Content-Type/Cache-Control/nosniff，未设 Allow。实测 `POST /api/state`、`GET /api/registrations`、`OPTIONS /api/registrations` 均 405 且响应头无 `Allow`（静态 405 则在 `StaticFiles.java:47-50` 正确带 `Allow: GET`）。RFC 9110 §15.5.6：405 必须生成 Allow。预期：带 Allow；实际：缺。P3。
3. 极端时钟快进的 400 message 是 JDK 异常原文而非可读提示。证据：`OpdService.java:205-214` 的 catch 用 `error.getMessage()` 作为 field 消息；实测 `POST /api/clock/advance {"expectedRevision":0,"seconds":9223372036854775807}` → 400 `VALIDATION_ERROR`，message=`Invalid value for EpochDay (valid values -365243219162 - 365241780471): 106751991188109`。状态/revision 正确不变，无堆栈；但 AGENTS §2.5 要求可读提示，不应把英文 JDK 内部边界直接呈给用户。P3。

## F5（P3）JSON/日期输入校验过宽（接受非法/非约定输入并持久化）

1. 非法 UTF-8 被静默替换后接受。证据：`ApiHandler.java:289` `new String(raw, StandardCharsets.UTF_8)` 的默认行为把 malformed 输入替换为 U+FFFD，不抛异常；随后 Json.parse 成功。复现：原始 `POST /api/registrations`（合法 JSON 模板）在 name 的 UTF-8 字符串中放单字节 `FF` → HTTP 200、revision 0→1；响应/落盘 name 为 `A\uFFFDB`，新患者和就诊已创建。预期：请求/响应为 UTF-8 JSON（AGENTS 101），非法 UTF-8 至少应 400 `INVALID_JSON` 且无状态变化；实际：接受并持久化替换字符。P3。
2. `\u` 只接受 ASCII hex digit 的 RFC 8259 语法被放宽。证据：`Json.java:223-236` 用 `Character.digit(digit, 16)`；该 API 对全角数字返回数值。复现：`{"expectedRevision":1,"newPatient":{"name":"\uFF11\uFF12",...}}` 中的转义反斜杠-u 使用全角 `１`/`２` → 200，落盘 name 为 `１２`（revision 再 +1）。预期：JSON 语法错误 400 `INVALID_JSON`；实际：接受。P3。
3. 出生日期接受带符号/扩展年，不遵守 `YYYY-MM-DD`。证据：`ApiHandler.java:141-147` 直接 `LocalDate.parse`（ISO_LOCAL_DATE 接受前导 `-`/`+` 的扩展年）；`StateCodec` 用 `LocalDate.toString` 回写同一扩展形式。复现：`POST /api/registrations` 新患者 `birthDate:"-0001-01-01"` → 200、revision 再 +1，落盘 `birthDate` 即 `-0001-01-01`。`TimeProbe` 还确认 `LocalDate.parse("+10000-01-01")` 可解析（该值在正常 2026 虚钟下被“未来出生日期”领域校验拒绝，未作为成功请求复现）。预期（AGENTS 103）：`YYYY-MM-DD` 四位年；实际：接受并保存非四位带符号年份。P3（格式边界，非崩溃）。

本组不包含：`expectedRevision` 缺失/字符串/1.0/1e0/越 int 范围均为 409 `REVISION_CONFLICT` 且不变；`seconds` 0/负数/小数/指数/字符串/越 long 均为 400；超过 256 KiB 的 `Content-Length` 或 chunked body 均 413；缺失/非 `application/json` 的 Content-Type 415；越界/错误类型请求不改 revision/状态；`BirthDate` 的未来日期 400。这些均正确。

## 核查过且未发现缺陷的面

已实测（均在全新临时目录）：
- **路由/方法**：13 类端点路径匹配符合 §5.2；6 个 visit 动作与 `/priority/restore-auto` 的长后缀优先匹配正确；未知 `/api/*` 404 `NOT_FOUND` JSON、未知 visit 404 `VISIT_NOT_FOUND` JSON；支持方法错误 405；错误与成功均为 `application/json; charset=utf-8`（除 F4.1 的 JDK 解析层 400）；未知静态 404 text/plain。`POST /api/state`、`GET /api/registrations`、`OPTIONS` 等 405；visit 动作无 revision 时 409 优先于 visit 查找。路径中 query 被忽略属正常。
- **写请求 Content-Type**：缺失、`text/plain`、`application/jsonx` → 415；`application/json; charset=…`（大小写/参数）→ 正常；415 在读取/解析 body 前决定，无状态变化。
- **大小**：262144 字节（恰好 256 KiB）有效 `PUT /api/operator` → 200、持久化，回包含大 operator；262145/262200/263000/300000/1 MiB 用 JDK HttpClient 与 curl 8.14.1 实测均 413 `PAYLOAD_TOO_LARGE` JSON、revision 不变；chunked 270000 字节 curl 与 raw 都 413；声明超大 CL 配短 body 时 413 已写出但服务被排空阻塞（归 F1）。
- **JSON**：空体/数组/null/截断/尾随内容/重复键/原始控制字符 → 400 `INVALID_JSON`；嵌套 257 层 → 400（MAX_DEPTH=256，未 StackOverflow）；数字 1.0/1e0 不当整数（合理严格）；错误无堆栈（RuntimeException 仅服务器 stderr 打摘要，HTTP 为通用中文 500）。
- **expectedRevision**：缺失/字符串/`1.0`/`1e0`/超 int 范围/过期 → 409 `REVISION_CONFLICT`；合法当前值进入业务；无副作用（操作前后完整状态探测：矩阵中 27+ 次失败/异常后 revision 仍 0、clock/operator/nextSuffix 不变）。所有写路径的 `service.assertRevision` 是锁前快检，真正业务方法内再次 `requireRevision`（OpdService 的 synchronized 方法），未发现竞态绕过。
- **Origin/CORS**：无 ACAO 头（全部 API/静态响应）；`Origin: http://evil.example`、`Origin: null` → 400 `VALIDATION_ERROR`；允许的 `http://127.0.0.1:<实际端口>` 与 `http://localhost:<实际端口>`（GET/POST）放行；不带 Origin 的本地客户端放行是产品对非浏览器客户端的既定行为（README 64）。CORS 预检 OPTIONS 不获放行；浏览器跨源表单/无 CORS 写不能成功。未发现跨源读写绕过（端口 80 是反方向误拒）。
- **静态**：响应头实测 `Content-Type: text/html; charset=utf-8` / `application/javascript; charset=utf-8`，`Cache-Control: no-store`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、完整 CSP（default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'）；`POST` 静态 405 + `Allow: GET`；`GET /js/app.js?v=1` 正常；直接/编码/多重 `../`、`/..%2fREADME.md`、`/%2e%2e/README.md`、`//etc/passwd`、`/index.html/..` 全 404；**junction 实测**：把审计目录中 web 副本的 `js/components` 换成指向 web 根外 `outside-components` 的 junction 后，`GET /js/components/clock-bar.js` → 404（`StaticFiles.java:61-70` 的 `toRealPath`+`startsWith(realRoot)` 生效），原允许文件仍 200；白名单外文件即使存在于 web 根内也 404。未见大小写/反斜杠/编码绕过。
- **响应头/空值**：API 200/4xx 全为 UTF-8 JSON、`Content-Length` 正确；无 CORS、无 Server 版本泄露；静态无内容时无 I/O 泄漏；404 文本是固定中文。HEAD /api/health 405（JDK 对 HEAD 带 Content-Length 会向 stderr 打 warning，非缺陷）；HTTP 方法严格等于 `GET`/`POST`/`PUT`。
- **启动**：`HttpApp.java:18` 明确绑定 `127.0.0.1`，`Get-NetTCPConnection` 确认 LocalAddress=127.0.0.1；默认端口 8080/数据目录/静态目录与 `--port/--data-dir/--web-dir` 解析符合 README；非法端口（非数字、0、>65535、缺值、未知参数）抛 usage；`--data-dir` 不存在时加载初态且首个成功写才创建目录（首次 200 后有 app-state.json/.bak.json）；被占端口启动失败不会先写数据（构造 OpdService 只读 load）。`run.ps1` 用参数数组调用 java、校验端口，默认 WebDir 为脚本根绝对路径；`build.ps1`/`test.ps1` 检查 `$LASTEXITCODE`、只编译 src/main 或 src/test；未发现命令注入/拼接用户参数。
- **无认证边界（设计）**：无 Cookie/Token/账号/RBAC 是 v3.0 §1/§6 的明确范围（操作员只是标签）；因此本地进程可直连写 API、可伪造任何无 Origin 头，这是既定信任模型，不报缺陷。也没有将“仅回环”误述为网络认证。

## 未运行/限制

- 没有运行项目自带 `scripts/test.ps1`（会写项目 build/，属实施/修改非只读；且其他审查者可能运行）；没有做完整 A–J 浏览器验收或前端（不在本分工）。
- 没有逐端点做成功业务流（那是领域/集成审查分工）；本报告成功写主要用 operator、注册（含 UTF-8/日期/时钟）探针及大 body；`/api/demo/reset` 成功仅走通非确认/畸形边界。路由方法、协议层已逐项覆盖。
- 时间/跨平台：只在 Windows 本机 JDK 17.0.10 实测；历史时区数据依赖 JDK tzdb；逻辑缺陷（formatter）确定。端口 80 在本机可绑定并实测。
- 我自制的“同时写完 head+body 再读”的 raw 探针在首次 262145 字节测试中遇到一次 connection reset，而 curl 8.14.1 与 JDK HttpClient 对 262145–1 MiB（含 chunked）稳定拿到 413 JSON，故未把该 raw 时序现象列为缺陷；F1 的阻塞现象在 curl/HttpClient 正常完成写时不会出现。

## 复现资产（全部在审计目录）

- `REPORT.md`（本文件）；源码探针：`Probe.java`（矩阵/大 body/时钟/utf8）、`BigTest.java`（HttpClient 超限）、`Big2.java`（chunked/冲突 CL）、`SlowProbe.java`（F1）、`MoreProbe.java`（参数边界）、`TimeProbe*.java`；`probe-classes/` 是探针 .class。
- `classes/`：29 个 main 源文件编译产物（非项目 build）；`webtest`：审计内 web 副本（junction 已删；`outside-components` 仍在）；`data/{matrix,big,clock-bug,clock-year0,slow,utf8,more,origin80,static}` 是一次性数据。
- 启动方式示例：`java -cp <审计>\http\classes opd.App --port 18402 --data-dir <审计>\http\data\... --web-dir <项目>\web`；探针：`java -cp <审计>\http\probe-classes Probe 18402 matrix`（Probe 的 port 参数为整数）。注意本次未把 PowerShell 启动封装保存为单独脚本；以上命令按 F 各节改动参数即可。
- 清理状态：最后一次检查 18391–18402 无 Listen、无 `CommandLine` 含 `_qa_audit\http` 的 java 进程；审计以外项目文件未写。
