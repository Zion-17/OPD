package opd;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import opd.application.IdGenerator;
import opd.application.OpdService;
import opd.domain.model.AllowedAction;
import opd.domain.model.AppState;
import opd.domain.model.AuditAction;
import opd.domain.model.QueueCategory;
import opd.domain.model.Sex;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;
import opd.domain.rules.InvariantChecker;
import opd.domain.rules.Numbering;
import opd.domain.rules.QueueEngine;
import opd.http.HttpApp;
import opd.infrastructure.json.Json;
import opd.infrastructure.json.StateCodec;
import opd.infrastructure.persistence.FileStateRepository;

final class HttpApiTest {
    private static final String JSON = "application/json; charset=utf-8";
    private final TestKit t = new TestKit();
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    public static void main(String[] args) throws Exception {
        new HttpApiTest().run();
    }

    private void run() throws Exception {
        Path root = null;
        try {
            Files.createDirectories(Path.of("build"));
            root = Files.createTempDirectory(Path.of("build"), "opd-http-test-");
            healthStateAndStaticWhitelist(root.resolve("static"));
            snapshotExposesDerivedPatientFields(root.resolve("derived"));
            writeApiDrivesActionsAndPersists(root.resolve("actions"));
            clockOperatorExampleResetAndErrors(root.resolve("errors"));
        } catch (IOException error) {
            throw new java.io.UncheckedIOException(error);
        } finally {
            cleanup(root);
        }
        System.out.println("PASS HttpApiTest: " + t.checks() + " checks");
    }

    private void healthStateAndStaticWhitelist(Path directory) throws Exception {
        try (TestServer server = new TestServer(directory)) {
            HttpResponse<String> health = send(server, "GET", "/api/health", null, null, null);
            t.equal(200, health.statusCode(), "GET /api/health 返回 200");
            t.equal("{\"ok\":true,\"data\":{\"status\":\"UP\"}}", health.body(),
                    "健康探针保持 P1 约定 JSON");
            t.check(health.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                    "健康响应不启 CORS");

            HttpResponse<String> stateResponse = send(
                    server, "GET", "/api/state", null, null, null);
            t.equal(200, stateResponse.statusCode(), "GET /api/state 返回 200");
            Map<String, Object> parsed = object(stateResponse.body());
            t.equal(Boolean.TRUE, parsed.get("ok"), "state 响应 ok=true");
            t.equal(StateCodec.encode(AppState.initial()),
                    Json.stringify(parsed.get("state")), "state 响应为完整初态快照");
            t.check(stateResponse.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                    "状态响应不启 CORS");

            HttpResponse<String> index = send(server, "GET", "/", null, null, null);
            t.equal(200, index.statusCode(), "根路径返回工作台页面");
            t.check(index.headers().firstValue("Content-Type").orElse("")
                            .startsWith("text/html"),
                    "页面 Content-Type 为 HTML");
            t.check(index.headers().firstValue("Content-Security-Policy").orElse("")
                            .contains("script-src 'self'"),
                    "工作台响应带禁止内联脚本的 CSP");
            t.check(index.body().contains("<script type=\"module\" src=\"/js/app.js\"></script>"),
                    "页面以 ES module 加载外链脚本");
            t.check(index.body().contains("id=\"final-queue\"")
                            && index.body().contains("id=\"audit-log\""),
                    "页面包含最终队列与审计区域");
            t.check(!index.body().contains("innerHTML"), "页面不包含 innerHTML 拼接");

            HttpResponse<String> script = send(server, "GET", "/js/app.js", null, null, null);
            t.equal(200, script.statusCode(), "白名单脚本可读取");
            t.check(script.headers().firstValue("Content-Type").orElse("")
                            .startsWith("application/javascript"),
                    "脚本 Content-Type 为 JavaScript");
            t.check(script.body().contains("api.state()"), "脚本从服务端读取完整快照");
            t.check(!script.body().contains("innerHTML"), "前端脚本不含 innerHTML");
            for (String component : List.of(
                    "clock-bar.js", "registration-panel.js", "pending-list.js",
                    "source-queues.js", "final-queue.js", "suspended-panel.js",
                    "completed-panel.js", "audit-log.js", "dialogs.js", "demo-controls.js")) {
                HttpResponse<String> module = send(server, "GET",
                        "/js/components/" + component, null, null, null);
                t.equal(200, module.statusCode(), "白名单组件可读取: " + component);
            }

            t.equal(404, send(server, "GET", "/missing.js", null, null, null).statusCode(),
                    "非白名单静态路径返回 404");
            t.equal(405, send(server, "POST", "/", "{}", JSON, null).statusCode(),
                    "静态资源只读，POST 被拒绝");
            t.equal(404, send(server, "GET", "/../README.md", null, null, null).statusCode(),
                    "路径穿越不能读取 web 根外文件");
            t.equal(404, send(server, "GET", "/%2e%2e/README.md", null, null, null).statusCode(),
                    "编码点段穿越同样被拒");
            t.equal(404, send(server, "GET", "/js/../../README.md", null, null, null).statusCode(),
                    "嵌套穿越不能读取源码说明");
            t.equal(404, send(server, "GET", "/README.md", null, null, null).statusCode(),
                    "web 根外文件不在静态白名单");
            HttpResponse<String> favicon = send(server, "GET", "/favicon.svg", null, null, null);
            t.equal(200, favicon.statusCode(), "favicon.svg 在白名单内，避免浏览器默认请求 404");
            t.check(favicon.headers().firstValue("Content-Type").orElse("").startsWith("image/svg+xml"),
                    "favicon 响应使用 image/svg+xml");
            t.check(favicon.headers().firstValue("Content-Security-Policy").isPresent(),
                    "favicon 静态响应同样带 CSP");
            incompleteRequestDoesNotFreezeOtherClients(server);

            HttpResponse<String> wrongMethod = send(
                    server, "POST", "/api/state", "{}", JSON, null);
            assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED");
            t.equal("GET", wrongMethod.headers().firstValue("Allow").orElse(""),
                    "API 405 响应带 Allow 头");
            HttpResponse<String> wrongWriteMethod = send(
                    server, "GET", "/api/registrations", null, null, null);
            assertError(wrongWriteMethod, 405, "METHOD_NOT_ALLOWED");
            t.equal("POST", wrongWriteMethod.headers().firstValue("Allow").orElse(""),
                    "写接口 405 的 Allow 头指向正确方法");
            HttpResponse<String> missingApi = send(
                    server, "GET", "/api/missing", null, null, null);
            assertError(missingApi, 404, "NOT_FOUND");
            t.check(missingApi.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                    "错误响应也不启 CORS");

            HttpResponse<String> crossOrigin = send(
                    server, "POST", "/api/demo/reset",
                    "{\"expectedRevision\":0,\"confirm\":true}", JSON,
                    Map.of("Origin", "http://evil.example"));
            assertError(crossOrigin, 400, "VALIDATION_ERROR");
            t.equal(0, server.service.state().revision(), "跨源请求不改变服务端状态");
        }
    }

    private void incompleteRequestDoesNotFreezeOtherClients(TestServer server) throws Exception {
        try (Socket slow = new Socket()) {
            slow.connect(new InetSocketAddress("127.0.0.1", server.app.port()), 2000);
            slow.setSoTimeout(4000);
            String headers = "POST /api/registrations HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "Origin: http://127.0.0.1:" + server.app.port() + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: 64\r\n"
                    + "Connection: keep-alive\r\n\r\n";
            OutputStream output = slow.getOutputStream();
            output.write((headers + "{\"expectedRevision\":0,").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            LockSupport.parkNanos(Duration.ofMillis(150).toNanos());
            long started = System.nanoTime();
            HttpResponse<String> health = send(server, "GET", "/api/health", null, null, null);
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            t.equal(200, health.statusCode(),
                    "一个只发部分请求体的慢连接不能冻结健康检查");
            t.check(elapsedMs < 1500, "慢连接挂起时健康检查仍需快速返回，实际=" + elapsedMs + "ms");
            t.equal(0, server.service.state().revision(),
                    "不完整写请求不能推进 revision 或发布半写状态");
        }
    }

    private void writeApiDrivesActionsAndPersists(Path directory) throws Exception {
        try (TestServer server = new TestServer(directory)) {
            HttpResponse<String> registered = sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", 0,
                            "newPatient", map("name", "接口高龄", "sex", "UNSPECIFIED",
                                    "birthDate", "1946-12-21")));
            AppState afterRegister = successState(registered, 200);
            t.equal(1, afterRegister.revision(), "挂号成功响应推进 revision");
            Visit first = afterRegister.visits().get(0);
            t.equal("P0001", first.patientId(), "接口新增患者获得可读顺序ID P0001");
            t.equal("1001", displayOf(first), "高龄新患者显示 1001");
            t.check(first.autoPriority() && first.status() == VisitStatus.PENDING_CHECK_IN,
                    "挂号冻结自动优先且只待签到");

            HttpResponse<String> futureBirth = sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", 1,
                            "newPatient", map("name", "未来出生", "sex", "FEMALE",
                                    "birthDate", "2026-12-22")));
            assertError(futureBirth, 400, "VALIDATION_ERROR");
            Map<String, Object> futureError = objectValue(object(futureBirth.body()).get("error"));
            t.equal("birthDate", futureError.get("field"), "未来出生日期错误字段为 birthDate");
            t.check(String.valueOf(futureError.get("message")).contains("2026-12-21"),
                    "未来出生日期错误提示包含当前虚拟日期");
            t.equal(1, server.service.state().revision(), "未来出生日期拒绝后版本不变");
            t.equal(1, server.service.state().patients().size(), "未来出生日期拒绝后不新增患者");
            t.equal(2L, server.service.state().nextSuffix(), "未来出生日期拒绝不消耗统一后缀");
            t.check(afterRegister.finalOrder().isEmpty(), "挂号不进入最终队列");
            t.equal(afterRegister, server.service.state(), "响应状态等于服务内存当前快照");
            t.equal(afterRegister, stateById(server), "GET state 等于挂号响应状态");

            byte[] beforeConflict = Files.readAllBytes(
                    directory.resolve(FileStateRepository.MAIN_FILE));
            HttpResponse<String> duplicate = sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", 1, "patientId", first.patientId()));
            assertError(duplicate, 409, "DUPLICATE_ACTIVE_VISIT");
            t.equal(1, server.service.state().revision(), "重复活动挂号不推进版本");
            t.check(java.util.Arrays.equals(beforeConflict, Files.readAllBytes(
                            directory.resolve(FileStateRepository.MAIN_FILE))),
                    "拒绝的写请求不改磁盘主文件");

            HttpResponse<String> stale = sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/check-in",
                    map("expectedRevision", 0));
            assertError(stale, 409, "REVISION_CONFLICT");
            t.equal(1, server.service.state().revision(), "过期版本拒绝且不推进版本");

            HttpResponse<String> checked = sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/check-in",
                    map("expectedRevision", 1));
            AppState afterCheckIn = successState(checked, 200);
            t.equal(2, afterCheckIn.revision(), "签到成功版本为 2");
            t.equal(List.of(first.id()), afterCheckIn.finalOrder(), "唯一签到者进入候诊顺序");
            t.equal(VisitStatus.WAITING,
                    afterCheckIn.visits().get(0).status(), "签到只进入候诊，不再自动就诊中");
            t.check(QueueEngine.allowedActions(afterCheckIn, afterCheckIn.visits().get(0))
                            .contains(AllowedAction.CALL),
                    "空闲时候诊首位可叫号");

            AppState afterSecondReg = successState(sendJson(
                    server, "POST", "/api/registrations",
                    map("expectedRevision", 2,
                            "newPatient", map("name", "接口普通甲", "sex", "MALE",
                                    "birthDate", "1990-01-01"))), 200);
            Visit second = afterSecondReg.visits().get(1);
            t.equal("P0002", second.patientId(), "第二位接口新增患者获得 P0002（被拒挂号未占号）");
            t.equal("3002", displayOf(second), "普通新患者共享后缀流水并显示 3002");
            AppState afterSecondIn = successState(sendJson(
                    server, "POST", "/api/visits/" + second.id() + "/check-in",
                    map("expectedRevision", 3)), 200);
            t.equal(VisitStatus.WAITING, afterSecondIn.visits().get(1).status(),
                    "第二位签到者也只进入候诊");

            AppState afterThirdReg = successState(sendJson(
                    server, "POST", "/api/registrations",
                    map("expectedRevision", 4,
                            "newPatient", map("name", "接口普通乙", "sex", "FEMALE",
                                    "birthDate", "1990-01-01"))), 200);
            Visit third = afterThirdReg.visits().get(2);
            t.equal("P0003", third.patientId(), "第三位接口新增患者获得 P0003");
            t.equal("3003", displayOf(third), "第三号显示 3003");
            AppState afterThirdIn = successState(sendJson(
                    server, "POST", "/api/visits/" + third.id() + "/check-in",
                    map("expectedRevision", 5)), 200);
            t.equal(VisitStatus.WAITING, afterThirdIn.visits().get(2).status(),
                    "第三位签到者等候");

            HttpResponse<String> blankReason = sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/priority",
                    map("expectedRevision", 6, "priority", true, "reason", "   "));
            assertError(blankReason, 400, "REASON_REQUIRED");
            t.equal(6, server.service.state().revision(), "空原因拒绝且不推进版本");

            HttpResponse<String> priority = sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/priority",
                    map("expectedRevision", 6, "priority", true,
                            "reason", " 接口人工升级 "));
            AppState afterPriority = successState(priority, 200);
            Visit raised = afterPriority.visits().get(2);
            t.check(Boolean.TRUE.equals(raised.manualPriorityOverride()),
                    "接口人工改优先写入覆盖");
            t.equal(3L, raised.suffix(), "接口改优先不改后缀");
            t.equal("1003", displayOf(afterPriority.visits().get(2)),
                    "接口改优先只换前缀为 1003");
            t.equal("接口人工升级",
                    afterPriority.audit().get(afterPriority.audit().size() - 1).reason(),
                    "接口改优先原因去空白进入审计");
            t.equal(QueueCategory.PRIORITY_FIRST,
                    afterPriority.audit().get(afterPriority.audit().size() - 1).queueAfter(),
                    "接口改优先审计记录目标队列");

            AppState afterHold = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/hold",
                    map("expectedRevision", 7)), 200);
            t.equal(VisitStatus.SUSPENDED, afterHold.visits().get(2).status(), "接口挂起成功");
            AppState afterRecall = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/recall",
                    map("expectedRevision", 8)), 200);
            t.equal(VisitStatus.WAITING, afterRecall.visits().get(2).status(), "接口召回成功");
            AppState afterRestore = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/priority/restore-auto",
                    map("expectedRevision", 9, "reason", "接口恢复自动")), 200);
            t.check(afterRestore.visits().get(2).manualPriorityOverride() == null,
                    "接口恢复自动清理覆盖");
            t.equal("3003", displayOf(afterRestore.visits().get(2)),
                    "接口恢复自动实际改变显示回 3003");
            t.equal("接口恢复自动",
                    afterRestore.audit().get(afterRestore.audit().size() - 1).reason(),
                    "接口恢复自动原因进入审计");

            AppState afterCall = successState(sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/call",
                    map("expectedRevision", 10)), 200);
            t.equal(11, afterCall.revision(), "接口叫号推进版本");
            t.equal(VisitStatus.CALLED, afterCall.visits().get(0).status(), "接口叫号成功");
            t.check(afterCall.visits().get(0).actualStartAt() == null,
                    "接口叫号不写 actualStartAt");
            t.equal(List.of(second.id(), third.id()), afterCall.finalOrder(),
                    "叫号把首位移出候诊顺序");

            AppState afterReCall = successState(sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/call-again",
                    map("expectedRevision", 11)), 200);
            t.equal(VisitStatus.CALLED, afterReCall.visits().get(0).status(),
                    "接口重呼不改变状态");
            t.equal(AuditAction.RE_CALL,
                    afterReCall.audit().get(afterReCall.audit().size() - 1).action(),
                    "接口重呼写入审计");

            AppState afterStart = successState(sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/start",
                    map("expectedRevision", 12)), 200);
            t.equal(13, afterStart.revision(), "接口开始接诊推进版本");
            t.equal(VisitStatus.IN_CONSULTATION, afterStart.visits().get(0).status(),
                    "接口开始接诊成功");
            t.check(afterStart.visits().get(0).actualStartAt() != null,
                    "接口开始接诊写 actualStartAt");
            t.equal(List.of(second.id(), third.id()), afterStart.finalOrder(),
                    "开始接诊不改候诊顺序");

            AppState afterComplete = successState(sendJson(server, "POST",
                    "/api/visits/" + first.id() + "/complete",
                    map("expectedRevision", 13)), 200);
            t.equal(14, afterComplete.revision(), "接口完成当前推进版本");
            t.equal(List.of(second.id(), third.id()), afterComplete.finalOrder(),
                    "接口完成后候诊顺序不变");
            t.equal(VisitStatus.WAITING, afterComplete.visits().get(1).status(),
                    "接口完成后旧第 2 位仍候诊，不自动就诊中");
            t.equal(VisitStatus.WAITING, afterComplete.visits().get(2).status(),
                    "接口完成后旧第 3 位仍候诊");

            AppState afterNoShow = successState(sendJson(server, "POST",
                    "/api/visits/" + second.id() + "/call",
                    map("expectedRevision", 14)), 200);
            t.equal(VisitStatus.CALLED, visit(afterNoShow, second.id()).status(),
                    "接口叫号第二位");
            afterNoShow = successState(sendJson(server, "POST",
                    "/api/visits/" + second.id() + "/no-show",
                    map("expectedRevision", 15)), 200);
            t.equal(VisitStatus.ABSENT, visit(afterNoShow, second.id()).status(),
                    "接口过号成功");
            t.check(visit(afterNoShow, second.id()).actualStartAt() == null,
                    "接口过号不写 actualStartAt");
            t.equal(List.of(third.id()), afterNoShow.finalOrder(),
                    "过号后候诊顺序只剩第三位");
            afterNoShow = successState(sendJson(server, "POST",
                    "/api/visits/" + second.id() + "/requeue",
                    map("expectedRevision", 16)), 200);
            t.equal(VisitStatus.WAITING, visit(afterNoShow, second.id()).status(),
                    "接口过号恢复候诊成功");
            t.equal(List.of(third.id(), second.id()), afterNoShow.finalOrder(),
                    "过号恢复候诊不得挤掉锁定在前的第三位，只能排到其后");
            t.equal(List.of(second.id(), third.id()),
                    afterNoShow.queues().get(QueueCategory.STANDARD_FIRST),
                    "接口恢复候诊按 suffix 插回类别视图原位");

            AppState afterThirdCall = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/call",
                    map("expectedRevision", 17)), 200);
            t.equal(VisitStatus.CALLED, visit(afterThirdCall, third.id()).status(),
                    "接口叫号锁定前缀之后当前最终队首");
            AppState afterThirdStart = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/start",
                    map("expectedRevision", 18)), 200);
            t.equal(VisitStatus.IN_CONSULTATION, visit(afterThirdStart, third.id()).status(),
                    "接口开始接诊第三位");
            AppState afterThirdComplete = successState(sendJson(server, "POST",
                    "/api/visits/" + third.id() + "/complete",
                    map("expectedRevision", 19)), 200);
            t.equal(List.of(second.id()), afterThirdComplete.finalOrder(),
                    "第三位完成后候诊顺序只剩恢复候诊的第二位");

            HttpResponse<String> cancelMissingReason = sendJson(server, "POST",
                    "/api/visits/" + second.id() + "/cancel",
                    map("expectedRevision", 20));
            assertError(cancelMissingReason, 400, "REASON_REQUIRED");
            AppState afterCancel = successState(sendJson(server, "POST",
                    "/api/visits/" + second.id() + "/cancel",
                    map("expectedRevision", 20, "reason", " 接口退号 ")), 200);
            t.equal(visit(afterCancel, second.id()).status(), VisitStatus.CANCELLED,
                    "接口退号成功");
            t.equal("接口退号", afterCancel.audit().get(afterCancel.audit().size() - 1).reason(),
                    "接口退号原因进入审计");
            t.check(afterCancel.finalOrder().isEmpty(), "退号后候诊顺序为空");

            AppState afterReregister = successState(sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", 21, "patientId", third.patientId())), 200);
            Visit reregistered = afterReregister.visits()
                    .get(afterReregister.visits().size() - 1);
            t.equal("3004", displayOf(reregistered), "退号后重新挂号取新后缀，不复用旧号");
            t.check(reregistered.status() == VisitStatus.PENDING_CHECK_IN,
                    "重新挂号回到待签到");

            AppState fetched = stateById(server);
            t.equal(afterReregister, fetched, "GET /api/state 与最后一次写响应一致");
            AppState reloaded = new FileStateRepository(directory).load().state();
            t.equal(afterReregister, reloaded, "全部接口写操作已原子持久化，可在真实重开读取");
            InvariantChecker.requireValid(reloaded);
        }
    }

    private void snapshotExposesDerivedPatientFields(Path directory) throws Exception {
        try (TestServer server = new TestServer(directory)) {
            AppState state = successState(sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", 0,
                            "newPatient", map("name", "派生字段测试", "sex", "FEMALE",
                                    "birthDate", "1946-12-22"))), 200);
            Visit visit = state.visits().get(0);
            Map<String, Object> snapshot = snapshotObject(server);
            t.equal(79L, objectValue(listValue(snapshot.get("patients")).get(0)).get("age"),
                    "API 快照按当前虚拟日期给出患者年龄：生日前一天 79 岁");
            t.equal(Boolean.FALSE,
                    objectValue(listValue(snapshot.get("visits")).get(0)).get("checkedIn"),
                    "待签到者的 API 快照 checkedIn=false");
            String persisted = Files.readString(
                    directory.resolve(FileStateRepository.MAIN_FILE), StandardCharsets.UTF_8);
            t.check(!persisted.contains("\"age\":") && !persisted.contains("\"checkedIn\":"),
                    "年龄与 checkedIn 只是 API 派生展示字段，不写入持久化快照");

            state = successState(sendJson(server, "PUT", "/api/clock",
                    map("expectedRevision", state.revision(), "now", "2026-12-22T08:30:00+08:00")), 200);
            snapshot = snapshotObject(server);
            t.equal(80L, objectValue(listValue(snapshot.get("patients")).get(0)).get("age"),
                    "虚拟日期到生日当天，API 快照的年龄变为 80 岁");
            t.check(!state.visits().get(0).effectivePriority(),
                    "展示年龄随虚拟日期变化，但不重算挂号时冻结的自动优先");

            state = successState(sendJson(server, "POST", "/api/visits/" + visit.id() + "/check-in",
                    map("expectedRevision", state.revision())), 200);
            snapshot = snapshotObject(server);
            t.equal(Boolean.TRUE,
                    objectValue(listValue(snapshot.get("visits")).get(0)).get("checkedIn"),
                    "签到成功后 API 快照 checkedIn=true");

            state = successState(sendJson(server, "POST", "/api/visits/" + visit.id() + "/cancel",
                    map("expectedRevision", state.revision(), "reason", "派生字段退号测试")), 200);
            snapshot = snapshotObject(server);
            t.equal(Boolean.TRUE,
                    objectValue(listValue(snapshot.get("visits")).get(0)).get("checkedIn"),
                    "签到后退号仍保留 checkedIn=true 的已签到事实");

            successState(sendJson(server, "POST", "/api/registrations",
                    map("expectedRevision", state.revision(), "patientId", visit.patientId())), 200);
            snapshot = snapshotObject(server);
            t.equal(Boolean.FALSE,
                    objectValue(listValue(snapshot.get("visits")).get(1)).get("checkedIn"),
                    "退号后重新挂号的新就诊 checkedIn=false");
        }
    }

    private void clockOperatorExampleResetAndErrors(Path directory) throws Exception {
        try (TestServer server = new TestServer(directory)) {
            AppState state = successState(sendJson(server, "PUT", "/api/clock",
                    map("expectedRevision", 0, "now", "2027-01-02T03:04:05+08:00")), 200);
            t.equal("2027-01-02T03:04:05+08:00", state.clock().now().toOffsetDateTime().toString(),
                    "PUT /api/clock 设置虚拟时刻");
            t.check(state.audit().isEmpty(), "设置时钟不追加业务审计");
            state = successState(sendJson(server, "POST", "/api/clock/advance",
                    map("expectedRevision", 1, "seconds", 120)), 200);
            t.equal("2027-01-02T03:06:05+08:00", state.clock().now().toOffsetDateTime().toString(),
                    "POST /api/clock/advance 快进正整数秒");
            state = successState(sendJson(server, "PUT", "/api/operator",
                    map("expectedRevision", 2, "name", "接口操作员")), 200);
            t.equal("接口操作员", state.operator(), "PUT /api/operator 更新操作员标签");

            HttpResponse<String> resetNo = sendJson(server, "POST", "/api/demo/reset",
                    map("expectedRevision", 3, "confirm", false));
            assertError(resetNo, 400, "RESET_CONFIRM_REQUIRED");
            t.equal(3, server.service.state().revision(), "拒绝重置不改状态");
            HttpResponse<String> resetYes = sendJson(server, "POST", "/api/demo/reset",
                    map("expectedRevision", 3, "confirm", true));
            AppState afterReset = successState(resetYes, 200);
            t.equal(AppState.initial().withRevision(4), afterReset,
                    "确认重置得到空初态且 revision 不回退");

            HttpResponse<String> example = sendJson(server, "POST", "/api/demo/example",
                    map("expectedRevision", 4));
            AppState afterExample = successState(example, 200);
            t.equal(5, afterExample.revision(), "载入示例只推进一次版本");
            t.equal(17L, afterExample.nextSuffix(), "接口示例 nextSuffix=17");
            List<String> displays = afterExample.finalOrder().stream()
                    .map(id -> afterExample.visits().stream()
                            .filter(v -> v.id().equals(id)).findFirst().orElseThrow())
                    .map(HttpApiTest::displayOf)
                    .toList();
            t.equal(List.of(
                            "1013", "3005", "2009", "4001", "1014", "3006", "2010", "4002",
                            "1015", "3007", "2011", "4003", "1016", "3008", "2012", "4004"),
                    displays, "POST /api/demo/example 返回并保存两级交替的最终队列");

            Visit waiting = afterExample.visits().stream()
                    .filter(v -> v.status() == VisitStatus.WAITING
                            && v.category() == QueueCategory.STANDARD_RETURN)
                    .findFirst().orElseThrow();
            assertError(sendJson(server, "POST",
                    "/api/visits/" + waiting.id() + "/priority",
                    map("expectedRevision", 5, "priority", true, "reason", " ")),
                    400, "REASON_REQUIRED");
            assertError(sendJson(server, "POST",
                    "/api/visits/" + waiting.id() + "/priority",
                    map("expectedRevision", 5, "priority", false, "reason", "无变化")),
                    409, "PRIORITY_UNCHANGED");
            assertError(sendJson(server, "POST",
                    "/api/visits/" + waiting.id() + "/priority/restore-auto",
                    map("expectedRevision", 5, "reason", "无覆盖")),
                    409, "NO_MANUAL_OVERRIDE");
            assertError(sendJson(server, "POST",
                    "/api/visits/" + waiting.id() + "/complete",
                    map("expectedRevision", 5)),
                    409, "ACTION_NOT_ALLOWED");
            assertError(sendJson(server, "POST", "/api/visits/missing/hold",
                    map("expectedRevision", 5)), 404, "VISIT_NOT_FOUND");
            assertError(sendJson(server, "GET",
                    "/api/visits/" + waiting.id() + "/check-in", null),
                    405, "METHOD_NOT_ALLOWED");
            assertError(sendJson(server, "POST", "/api/visits/missing/unknown",
                    map("expectedRevision", 5)), 404, "NOT_FOUND");
            t.equal(5, server.service.state().revision(), "所有拒绝映射均不改版本");

            assertError(sendRaw(server, "POST", "/api/registrations", "{bad", JSON, null),
                    400, "INVALID_JSON");
            assertError(sendRaw(server, "POST", "/api/registrations", "[]", JSON, null),
                    400, "INVALID_JSON");
            ByteArrayOutputStream invalidUtf8 = new ByteArrayOutputStream();
            invalidUtf8.write("{\"expectedRevision\":5,\"name\":\"A".getBytes(StandardCharsets.UTF_8));
            invalidUtf8.write(new byte[] {(byte) 0xFF, (byte) 0xFE});
            invalidUtf8.write("\"}".getBytes(StandardCharsets.UTF_8));
            assertError(sendRawBytes(server, "PUT", "/api/operator",
                    invalidUtf8.toByteArray(), JSON), 400, "INVALID_JSON");
            HttpResponse<String> wrongType = sendRaw(server, "POST", "/api/registrations",
                    "{\"expectedRevision\":5}", "text/plain", null);
            assertError(wrongType, 415, "UNSUPPORTED_MEDIA_TYPE");
            assertError(sendRaw(server, "POST", "/api/registrations",
                    "{\"expectedRevision\":5}", null, null),
                    415, "UNSUPPORTED_MEDIA_TYPE");
            assertError(sendRaw(server, "POST", "/api/registrations", "{}", JSON, null),
                    409, "REVISION_CONFLICT");
            assertError(sendRaw(server, "POST", "/api/registrations",
                    "{\"expectedRevision\":\"5\"}", JSON, null),
                    409, "REVISION_CONFLICT");
            assertError(sendRaw(server, "POST", "/api/registrations",
                    "{\"expectedRevision\":5.5}", JSON, null),
                    409, "REVISION_CONFLICT");

            String oversized = oversizedResponse(server);
            t.check(oversized.startsWith("HTTP/1.1 413"),
                    "Content-Length 超过 256 KiB 返回 413");
            t.check(oversized.contains("\"code\":\"PAYLOAD_TOO_LARGE\""),
                    "超限响应是 PAYLOAD_TOO_LARGE JSON，实际响应："
                            + oversized.replace("\r", "\\r").replace("\n", "\\n"));
            t.check(!oversized.contains("Exception"), "超限响应不泄露异常堆栈");
            assertError(sendRaw(server, "PUT", "/api/clock",
                    "{\"expectedRevision\":5,\"now\":\"not-a-time\"}", JSON, null),
                    400, "VALIDATION_ERROR");
            assertError(sendRaw(server, "POST", "/api/clock/advance",
                    "{\"expectedRevision\":5,\"seconds\":0}", JSON, null),
                    400, "VALIDATION_ERROR");
            HttpResponse<String> extremeAdvance = sendRaw(server, "POST", "/api/clock/advance",
                    "{\"expectedRevision\":5,\"seconds\":9223372036854775807}", JSON, null);
            assertError(extremeAdvance, 400, "VALIDATION_ERROR");
            t.check(!extremeAdvance.body().contains("EpochDay")
                            && !extremeAdvance.body().contains("Invalid value"),
                    "极端快进返回可读中文范围提示，不暴露 JDK 英文内部文本");
            assertError(sendRaw(server, "POST", "/api/registrations",
                    "{\"expectedRevision\":5,\"newPatient\":{\"name\":\"负年\","
                            + "\"sex\":\"UNSPECIFIED\",\"birthDate\":\"-0001-01-01\"}}",
                    JSON, null), 400, "VALIDATION_ERROR");
            assertError(sendRaw(server, "PUT", "/api/operator",
                    "{\"expectedRevision\":5,\"name\":\" \"}", JSON, null),
                    400, "VALIDATION_ERROR");
            t.equal(5, server.service.state().revision(), "畸形/超限/非法输入均不改版本");
            t.equal(afterExample, server.service.state(), "错误风暴后业务快照完整不变");

            AppState restored = successState(sendJson(server, "POST", "/api/clock/restore",
                    map("expectedRevision", 5)), 200);
            t.equal(6, restored.revision(), "还原系统时间推进一次版本");
            t.equal(0L, restored.clock().offsetSeconds(), "还原接口将时间偏移清零");
            t.equal(VirtualClock.INITIAL, restored.clock().now(),
                    "还原接口立即回到注入的系统时间并保留实时跟随");
        }
    }

    private HttpResponse<String> send(
            TestServer server,
            String method,
            String path,
            String body,
            String contentType,
            Map<String, String> headers
    ) throws IOException, InterruptedException {
        return sendRaw(server, method, path, body, contentType, headers);
    }

    private HttpResponse<String> sendJson(
            TestServer server,
            String method,
            String path,
            Map<String, Object> body
    ) throws IOException, InterruptedException {
        String text = body == null ? null : Json.stringify(body);
        return sendRaw(server, method, path, text,
                body == null && "GET".equals(method) ? null : JSON, null);
    }

    private HttpResponse<String> sendRaw(
            TestServer server,
            String method,
            String path,
            String body,
            String contentType,
            Map<String, String> headers
    ) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.app.port() + path))
                .timeout(Duration.ofSeconds(5));
        if (body != null) {
            if (contentType != null) {
                builder.header("Content-Type", contentType);
            }
            builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                builder.header(header.getKey(), header.getValue());
            }
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> sendRawBytes(
            TestServer server,
            String method,
            String path,
            byte[] body,
            String contentType
    ) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.app.port() + path))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", contentType)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String oversizedResponse(TestServer server) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", server.app.port()), 2000);
            socket.setSoTimeout(4000);
            String request = "POST /api/registrations HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + (256 * 1024 + 1) + "\r\n"
                    + "Connection: close\r\n\r\n";
            OutputStream output = socket.getOutputStream();
            output.write(request.getBytes(StandardCharsets.US_ASCII));
            output.flush();
            // The declared Content-Length alone triggers 413 before the body is read.
            // Closing the request side avoids a Windows TCP reset racing the response
            // when a second thread floods bytes that the server is already rejecting.
            socket.shutdownOutput();
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            try (InputStream input = socket.getInputStream()) {
                int value;
                while ((value = input.read()) != -1) {
                    response.write(value);
                    if (response.toString(StandardCharsets.UTF_8)
                            .contains("\"code\":\"PAYLOAD_TOO_LARGE\"")) {
                        break;
                    }
                }
            } catch (IOException ignored) {
                // The assertion below reports a reset before a complete 413 response.
            }
            return response.toString(StandardCharsets.UTF_8);
        }
    }

    private AppState successState(HttpResponse<String> response, int status) {
        t.equal(status, response.statusCode(), "接口成功状态码 " + status);
        Map<String, Object> parsed = object(response.body());
        t.equal(Boolean.TRUE, parsed.get("ok"), "成功响应 ok=true");
        return StateCodec.decode(Json.stringify(parsed.get("state")));
    }

    private void assertError(HttpResponse<String> response, int status, String code) {
        t.equal(status, response.statusCode(), "错误状态码 " + code);
        Map<String, Object> parsed = object(response.body());
        t.equal(Boolean.FALSE, parsed.get("ok"), "错误响应 ok=false");
        Map<String, Object> error = objectValue(parsed.get("error"));
        t.equal(code, error.get("code"), "错误码 " + code);
        t.check(error.get("message") instanceof String message && !message.isBlank(),
                "错误响应包含可读 message");
        t.check(!Json.stringify(parsed).contains("Exception"), "错误响应不泄露异常堆栈");
    }

    private AppState stateById(TestServer server) throws Exception {
        HttpResponse<String> response = send(server, "GET", "/api/state", null, null, null);
        t.equal(200, response.statusCode(), "GET /api/state 成功");
        Map<String, Object> parsed = object(response.body());
        t.equal(Boolean.TRUE, parsed.get("ok"), "GET state ok=true");
        return StateCodec.decode(Json.stringify(parsed.get("state")));
    }

    private Map<String, Object> snapshotObject(TestServer server) throws Exception {
        HttpResponse<String> response = send(server, "GET", "/api/state", null, null, null);
        t.equal(200, response.statusCode(), "GET /api/state 成功");
        Map<String, Object> parsed = object(response.body());
        t.equal(Boolean.TRUE, parsed.get("ok"), "GET state ok=true");
        return objectValue(parsed.get("state"));
    }

    private static List<?> listValue(Object value) {
        return (List<?>) value;
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            result.put((String) pairs[index], pairs[index + 1]);
        }
        return result;
    }

    private static String displayOf(Visit visit) {
        return Numbering.displayNumber(visit.suffix(), visit.category());
    }

    private static Visit visit(AppState state, String visitId) {
        return state.visits().stream()
                .filter(item -> item.id().equals(visitId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到测试就诊: " + visitId));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String json) {
        return (Map<String, Object>) Json.parse(json);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectValue(Object value) {
        return (Map<String, Object>) value;
    }

    private static void cleanup(Path root) {
        if (root == null || Files.notExists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException error) {
                    throw new java.io.UncheckedIOException(error);
                }
            });
        } catch (IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static final class TestIds implements IdGenerator {
        private int next = 1;

        @Override
        public String next(String prefix) {
            return String.format(Locale.ROOT, "%s-http-%03d", prefix, next++);
        }
    }

    private final class TestServer implements AutoCloseable {
        private final OpdService service;
        private final HttpApp app;

        private TestServer(Path directory) throws IOException {
        service = new OpdService(new FileStateRepository(directory), new TestIds(),
                TestKit.FIXED_SYSTEM);
            app = new HttpApp(0, service, Path.of("web"));
            app.start();
        }

        @Override
        public void close() {
            app.close();
        }
    }
}
