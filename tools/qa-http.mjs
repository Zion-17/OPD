import { spawn, spawnSync } from "node:child_process";
import { once } from "node:events";
import { existsSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import http from "node:http";
import net from "node:net";
import path from "node:path";
import process from "node:process";

const args = process.argv.slice(2);
const option = (name, fallback) => {
    const index = args.indexOf(name);
    return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback;
};
const root = process.cwd();
const port = Number(option("--port", "18186"));
const outputDir = path.resolve(option("--out", "docs/qa/evidence/http"));
const dataDir = path.resolve(root, "build", "qa-http-data");
const maxBody = 256 * 1024;
const report = {
    startedAt: new Date().toISOString(),
    maybeFinishedAt: null,
    baseUrl: `http://127.0.0.1:${port}`,
    assertions: [],
    cases: [],
    failures: [],
    serverErrors: [],
    notes: [],
};
let child = null;
let currentCase = "boot";
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function check(condition, id, message, actual = null) {
    const entry = {
        case: currentCase,
        id,
        ok: Boolean(condition),
        message,
        actual,
    };
    report.assertions.push(entry);
    if (!entry.ok) report.failures.push(entry);
    return Boolean(condition);
}

async function runCase(id, title, body) {
    const previous = currentCase;
    currentCase = id;
    const start = report.assertions.length;
    let error = null;
    try {
        await body();
    } catch (caught) {
        error = caught?.stack ?? String(caught);
        report.assertions.push({
            case: id, id: `${id}.exception`, ok: false, message: "场景未完成", actual: error,
        });
    }
    const failures = report.assertions.slice(start).filter((item) => !item.ok).length;
    report.cases.push({
        id, title, ok: !error && failures === 0,
        assertions: report.assertions.length - start,
        failed: failures, error,
    });
    const entry = report.cases.at(-1);
    console.log(`${entry.ok ? "PASS" : "FAIL"} ${id} ${title} (${entry.assertions - entry.failed}/${entry.assertions})`);
    currentCase = previous;
}

function startServer() {
    const proc = spawn("java", [
        "-Dfile.encoding=UTF-8",
        "-cp", path.join(root, "build", "classes"),
        "opd.App",
        "--port", String(port),
        "--data-dir", dataDir,
        "--web-dir", path.join(root, "web"),
    ], { cwd: root, windowsHide: true, stdio: ["ignore", "ignore", "pipe"] });
    proc.stderr.on("data", (chunk) => {
        report.serverErrors.push(chunk.toString("utf8").slice(0, 4000));
    });
    return proc;
}

async function stopServer() {
    if (!child) return;
    const proc = child;
    child = null;
    if (proc.exitCode !== null) return;
    if (process.platform === "win32") {
        // The JDK launcher used on this host is a shim that creates the real
        // java.exe as a child. Kill the whole tree while the shim still links it.
        spawnSync("taskkill", ["/PID", String(proc.pid), "/T", "/F"], {
            stdio: "ignore", windowsHide: true,
        });
    } else {
        proc.kill();
    }
    await Promise.race([once(proc, "exit"), sleep(4000)]);
    if (proc.exitCode === null) {
        proc.kill("SIGKILL");
        await Promise.race([once(proc, "exit"), sleep(1000)]);
    }
}

function sendDeclaredOversize(method, route, contentLength) {
    return new Promise((resolve, reject) => {
        const socket = net.createConnection({ host: "127.0.0.1", port });
        const chunks = [];
        socket.setTimeout(8000, () => socket.destroy(new Error("oversize response timeout")));
        socket.on("error", reject);
        socket.on("data", (chunk) => chunks.push(chunk));
        socket.on("end", () => {
            const raw = Buffer.concat(chunks);
            const marker = raw.indexOf("\r\n\r\n");
            const headerText = marker >= 0 ? raw.subarray(0, marker).toString("ascii") : raw.toString("utf8");
            const bodyText = marker >= 0 ? raw.subarray(marker + 4).toString("utf8") : "";
            const status = Number(/^HTTP\/1\.[01] (\d{3})/.exec(headerText)?.[1] ?? 0);
            let json = null;
            try {
                json = JSON.parse(bodyText);
            } catch {
                json = null;
            }
            resolve({ status, headers: {}, text: bodyText, json });
        });
        socket.on("connect", () => {
            socket.write(
                method + " " + route + " HTTP/1.1\r\n"
                + "Host: 127.0.0.1\r\n"
                + "Content-Type: application/json\r\n"
                + "Content-Length: " + contentLength + "\r\n"
                + "Connection: close\r\n\r\n",
            );
            socket.end();
        });
    });
}

async function waitServer(timeoutMs = 15000) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
        if (child?.exitCode !== null) {
            throw new Error(`Server exited early: ${report.serverErrors.join("")}`);
        }
        try {
            const response = await send("GET", "/api/health");
            if (response.status === 200) return;
        } catch {
            // Startup is not complete yet.
        }
        await sleep(120);
    }
    throw new Error(`Server did not become healthy on port ${port}`);
}

function send(method, route, { json, rawBody, headers = {} } = {}) {
    return new Promise((resolve, reject) => {
        let body;
        const finalHeaders = { ...headers };
        if (json !== undefined) {
            body = Buffer.from(JSON.stringify(json), "utf8");
            if (!Object.keys(finalHeaders).some((key) => key.toLowerCase() === "content-type")) {
                finalHeaders["Content-Type"] = "application/json; charset=utf-8";
            }
        } else if (rawBody !== undefined) {
            body = Buffer.isBuffer(rawBody) ? rawBody : Buffer.from(rawBody, "utf8");
        }
        if (body !== undefined && !Object.keys(finalHeaders).some((key) => key.toLowerCase() === "content-length")) {
            finalHeaders["Content-Length"] = String(body.length);
        }
        const request = http.request({
            hostname: "127.0.0.1",
            port,
            path: route,
            method,
            headers: finalHeaders,
        }, (response) => {
            const chunks = [];
            response.on("data", (chunk) => chunks.push(chunk));
            response.on("end", () => {
                const buffer = Buffer.concat(chunks);
                const text = buffer.toString("utf8");
                let parsed = null;
                try {
                    parsed = JSON.parse(text);
                } catch {
                    parsed = null;
                }
                resolve({
                    status: response.statusCode,
                    headers: response.headers,
                    buffer,
                    text,
                    json: parsed,
                });
            });
        });
        request.on("error", reject);
        request.setTimeout(8000, () => request.destroy(new Error("request timeout")));
        if (body !== undefined) request.write(body);
        request.end();
    });
}

async function state() {
    const response = await send("GET", "/api/state");
    if (response.status !== 200 || response.json?.ok !== true) {
        throw new Error(`GET /api/state failed: ${response.status} ${response.text}`);
    }
    return response.json.state;
}

async function mutate(route, method, body = {}) {
    const current = await state();
    const response = await send(method, route, {
        json: { ...body, expectedRevision: current.revision },
    });
    if (response.status !== 200 || response.json?.ok !== true) {
        throw new Error(`${method} ${route} failed: ${response.status} ${response.text}`);
    }
    return response.json.state;
}

async function resetEmpty() {
    return mutate("/api/demo/reset", "POST", { confirm: true });
}

async function register(name, birthDate = "1990-01-01") {
    const next = await mutate("/api/registrations", "POST", {
        newPatient: { name, sex: "UNSPECIFIED", birthDate },
    });
    return { state: next, visit: next.visits.at(-1) };
}

function assertError(response, status, code, message) {
    check(response.status === status, `${message}.status`, `${message}：HTTP ${status}`, response.status);
    check(response.json?.ok === false, `${message}.ok`, `${message}：ok=false`, response.json?.ok);
    check(response.json?.error?.code === code, `${message}.code`, `${message}：错误码 ${code}`, response.json?.error);
    check(typeof response.json?.error?.message === "string" && response.json.error.message.length > 0,
        `${message}.message`, `${message}：包含可读 message`);
    check(!response.text.includes("Exception"), `${message}.no-stack`, `${message}：响应不泄露异常堆栈`);
}

async function main() {
    const resolvedData = path.resolve(dataDir);
    const buildRoot = path.resolve(root, "build") + path.sep;
    if (!resolvedData.startsWith(buildRoot)) {
        throw new Error(`Refusing to remove data outside build/: ${resolvedData}`);
    }
    rmSync(resolvedData, { recursive: true, force: true });
    mkdirSync(outputDir, { recursive: true });
    child = startServer();
    try {
        await waitServer();

        await runCase("QA-HTTP-BASIC", "健康、初态、静态资源、同源与 404/405 错误信封", async () => {
            const health = await send("GET", "/api/health");
            check(health.status === 200 && health.text === "{\"ok\":true,\"data\":{\"status\":\"UP\"}}",
                "http.health", "GET /api/health 返回约定 200 JSON", health.text);
            check(String(health.headers["content-type"]).startsWith("application/json"),
                "http.health.type", "健康响应为 application/json", health.headers["content-type"]);
            check(health.headers["cache-control"] === "no-store" && health.headers["x-content-type-options"] === "nosniff",
                "http.health.headers", "API 响应带 no-store 与 nosniff", health.headers);
            check(!("access-control-allow-origin" in health.headers), "http.no-cors", "API 不启 CORS");
            let initial = await state();
            check(initial.schemaVersion === 1 && initial.revision === 0 && initial.clock.now === "2026-12-21T08:30:00+08:00"
                    && initial.operator === "演示操作员" && initial.nextSuffix === 1 && initial.patients.length === 0
                    && initial.visits.length === 0 && initial.audit.length === 0 && initial.finalOrder.length === 0,
                "http.initial", "无数据目录启动后 GET /api/state 为规范初态", initial);

            const index = await send("GET", "/");
            check(index.status === 200 && String(index.headers["content-type"]).startsWith("text/html")
                    && String(index.headers["content-security-policy"]).includes("script-src 'self'")
                    && index.headers["x-content-type-options"] === "nosniff" && index.headers["cache-control"] === "no-store",
                "http.static.headers", "静态首页 200，带 CSP/nosniff/no-store", index.headers);
            check(index.text.includes("id=\"final-queue\"") && index.text.includes("/favicon.svg")
                    && !index.text.includes("innerHTML"),
                "http.static.content", "首页包含必要区域、favicon 链接且无 innerHTML");
            const favicon = await send("GET", "/favicon.svg");
            check(favicon.status === 200 && String(favicon.headers["content-type"]).startsWith("image/svg+xml"),
                "http.static.favicon", "favicon.svg 200 且 MIME 为 image/svg+xml", favicon.headers["content-type"]);
            const script = await send("GET", "/js/app.js");
            check(script.status === 200 && String(script.headers["content-type"]).startsWith("application/javascript")
                    && script.text.includes("api.state()"),
                "http.static.script", "白名单脚本 200 且类型正确");
            for (const candidate of ["/missing.js", "/README.md", "/%2e%2e/README.md", "/js/../../README.md"]) {
                const missing = await send("GET", candidate);
                check(missing.status === 404, `http.static.${candidate}`, `静态路径 ${candidate} 被拒为 404`, missing.status);
            }
            const staticPost = await send("POST", "/", { rawBody: "{}", headers: { "Content-Type": "application/json" } });
            check(staticPost.status === 405 && staticPost.headers.allow === "GET",
                "http.static.method", "静态只读：POST / 返回 405 且 Allow: GET", staticPost.headers);

            const wrongMethod = await send("POST", "/api/state", { rawBody: "{}" });
            assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED", "POST /api/state");
            check(wrongMethod.headers.allow === "GET", "http.allow.get", "POST /api/state 的 Allow 为 GET", wrongMethod.headers.allow);
            const wrongWrite = await send("GET", "/api/registrations");
            assertError(wrongWrite, 405, "METHOD_NOT_ALLOWED", "GET /api/registrations");
            check(wrongWrite.headers.allow === "POST", "http.allow.post", "GET /api/registrations 的 Allow 为 POST", wrongWrite.headers.allow);
            const missingApi = await send("GET", "/api/missing");
            assertError(missingApi, 404, "NOT_FOUND", "未知 API");
            check(!("access-control-allow-origin" in missingApi.headers), "http.error.no-cors", "错误响应也不包含 CORS 放行头");

            const badOrigin = await send("POST", "/api/demo/reset", {
                json: { expectedRevision: 0, confirm: true },
                headers: { Origin: "http://evil.example" },
            });
            assertError(badOrigin, 400, "VALIDATION_ERROR", "跨源写请求");
            check((await state()).revision === 0, "http.origin.reject-no-write", "跨源请求被拒且不改 revision");
            const goodOrigin = await send("POST", "/api/demo/reset", {
                json: { expectedRevision: 0, confirm: true },
                headers: { Origin: `http://127.0.0.1:${port}` },
            });
            check(goodOrigin.status === 200 && goodOrigin.json?.state?.revision === 1,
                "http.origin.same", "同源 Origin 写请求 200 并推进 revision", goodOrigin.status);
        });

        await runCase("QA-HTTP-INPUT-BOUNDARIES", "revision、Content-Type、JSON/UTF-8、256KiB、字段与极端时间", async () => {
            await resetEmpty();
            const before = await state();
            const baseline = JSON.stringify(before);

            for (const [label, body] of [
                ["缺失 revision", { confirm: true }],
                ["字符串 revision", { expectedRevision: String(before.revision), confirm: true }],
                ["小数 revision", { expectedRevision: 1.5, confirm: true }],
                ["负数 revision", { expectedRevision: -1, confirm: true }],
                ["过期 revision", { expectedRevision: before.revision + 50, confirm: true }],
            ]) {
                const response = await send("POST", "/api/demo/reset", {
                    rawBody: JSON.stringify(body), headers: { "Content-Type": "application/json" },
                });
                assertError(response, 409, "REVISION_CONFLICT", label);
            }
            check(JSON.stringify(await state()) === baseline, "http.revision.failures-no-change", "revision 类失败后完整快照不变");

            const noType = await send("POST", "/api/demo/reset", {
                rawBody: JSON.stringify({ expectedRevision: before.revision, confirm: true }),
                headers: { "Content-Type": "text/plain" },
            });
            assertError(noType, 415, "UNSUPPORTED_MEDIA_TYPE", "错误 Content-Type");
            const missingType = await send("POST", "/api/demo/reset", {
                rawBody: JSON.stringify({ expectedRevision: before.revision, confirm: true }),
            });
            assertError(missingType, 415, "UNSUPPORTED_MEDIA_TYPE", "缺失 Content-Type");

            const emptyBody = await send("POST", "/api/registrations", {
                rawBody: Buffer.alloc(0), headers: { "Content-Type": "application/json" },
            });
            assertError(emptyBody, 400, "INVALID_JSON", "空请求体");
            const malformed = await send("POST", "/api/registrations", {
                rawBody: "{bad", headers: { "Content-Type": "application/json" },
            });
            assertError(malformed, 400, "INVALID_JSON", "截断 JSON");
            const arrayBody = await send("POST", "/api/registrations", {
                rawBody: "[]", headers: { "Content-Type": "application/json" },
            });
            assertError(arrayBody, 400, "INVALID_JSON", "非对象 JSON");
            const invalidUtf8 = Buffer.concat([
                Buffer.from("{\"expectedRevision\":" + before.revision + ",\"name\":\"A", "utf8"),
                Buffer.from([0xFF, 0xFE]),
                Buffer.from("\"}", "utf8"),
            ]);
            const badUtf = await send("PUT", "/api/operator", {
                rawBody: invalidUtf8, headers: { "Content-Type": "application/json" },
            });
            assertError(badUtf, 400, "INVALID_JSON", "非法 UTF-8");
            const fullWidthHex = Buffer.from("{\"expectedRevision\":" + before.revision
                + ",\"name\":\"\\u" + String.fromCharCode(0xFF11, 0xFF12, 0xFF13, 0xFF14) + "\"}", "utf8");
            const badHex = await send("PUT", "/api/operator", {
                rawBody: fullWidthHex, headers: { "Content-Type": "application/json" },
            });
            assertError(badHex, 400, "INVALID_JSON", "全角数字的 \\u 转义");
            const badDate = await send("POST", "/api/registrations", {
                json: {
                    expectedRevision: before.revision,
                    newPatient: { name: "负年", sex: "UNSPECIFIED", birthDate: "-0001-01-01" },
                },
            });
            assertError(badDate, 400, "VALIDATION_ERROR", "带符号扩展年出生日期");
            const extremeTime = await send("POST", "/api/clock/advance", {
                json: { expectedRevision: before.revision, seconds: 9223372036854775807 },
            });
            assertError(extremeTime, 400, "VALIDATION_ERROR", "极端快进");
            check(!extremeTime.text.includes("EpochDay") && !extremeTime.text.includes("Invalid value"),
                "http.extreme.readable", "极端快进消息为可读中文，不暴露 JDK 内部异常文本", extremeTime.json?.error);
            const missingVisit = await send("POST", "/api/visits/missing/hold", {
                json: { expectedRevision: before.revision },
            });
            assertError(missingVisit, 404, "VISIT_NOT_FOUND", "未知就诊");
            check(JSON.stringify(await state()) === baseline, "http.input.failures-no-change", "畸形/非法/超限输入失败后业务快照不变");

            const exact = await state();
            const prefix = `{"expectedRevision":${exact.revision},"name":"`;
            const suffix = "\"}";
            const remaining = maxBody - Buffer.byteLength(prefix) - Buffer.byteLength(suffix);
            const exactBody = Buffer.from(prefix + "x".repeat(remaining) + suffix, "utf8");
            check(exactBody.length === maxBody, "http.limit.construct", "构造恰好 262144 字节的请求体", exactBody.length);
            const exactResponse = await send("PUT", "/api/operator", {
                rawBody: exactBody, headers: { "Content-Type": "application/json" },
            });
            check(exactResponse.status === 200 && exactResponse.json?.state?.operator.length === remaining,
                "http.limit.exact-256k", "恰好 256 KiB 的合法写请求成功", { status: exactResponse.status, len: exactResponse.json?.state?.operator?.length });
            const afterExact = await state();
            const overPrefix = `{"expectedRevision":${afterExact.revision},"name":"`;
            const overRemaining = maxBody + 1 - Buffer.byteLength(overPrefix) - Buffer.byteLength(suffix);
            const overBody = Buffer.from(overPrefix + "x".repeat(overRemaining) + suffix, "utf8");
            check(overBody.length === maxBody + 1, "http.limit.construct-over", "构造 262145 字节请求体", overBody.length);
            const overResponse = await sendDeclaredOversize("PUT", "/api/operator", overBody.length);
            assertError(overResponse, 413, "PAYLOAD_TOO_LARGE", "超过 256 KiB");
            check((await state()).revision === afterExact.revision, "http.limit.over-no-change", "413 请求不推进 revision");
            await resetEmpty();
        });

        await runCase("QA-HTTP-CONCURRENCY", "同 revision 并发快进恰一成功，其余 409，无双重推进", async () => {
            let stateBefore = await resetEmpty();
            const requests = Array.from({ length: 4 }, () => send("POST", "/api/clock/advance", {
                json: { expectedRevision: stateBefore.revision, seconds: 1 },
            }));
            const responses = await Promise.all(requests);
            const successes = responses.filter((response) => response.status === 200);
            const conflicts = responses.filter((response) => response.status === 409
                && response.json?.error?.code === "REVISION_CONFLICT");
            check(successes.length === 1 && conflicts.length === 3,
                "http.concurrent.one-winner", "四个同版本并发写恰一成功、三 409", responses.map((response) => response.status));
            const after = await state();
            check(after.revision === stateBefore.revision + 1
                    && after.clock.now === "2026-12-21T08:30:01+08:00" && after.audit.length === 0,
                "http.concurrent.final-state", "并发后只推进一次版本、只快进 1 秒、不追加业务审计", after);
        });

        await runCase("QA-HTTP-ACTIONS-PERSIST", "真实 HTTP 业务流、关停重启逐字段恢复、恢复后继续写", async () => {
            await resetEmpty();
            let current = await register("持久甲", "1946-12-21");
            const elder = current.visit;
            current.state = await mutate(`/api/visits/${elder.id}/check-in`, "POST");
            current = await register("持久乙");
            const second = current.visit;
            current.state = await mutate(`/api/visits/${second.id}/check-in`, "POST");
            current = await register("持久丙");
            const third = current.visit;
            current.state = await mutate(`/api/visits/${third.id}/check-in`, "POST");
            current.state = await mutate(`/api/visits/${third.id}/priority`, "POST", {
                priority: true, reason: "持久化前人工升级",
            });
            current.state = await mutate(`/api/visits/${third.id}/hold`, "POST");
            current.state = await mutate(`/api/visits/${third.id}/recall`, "POST");
            current.state = await mutate(`/api/visits/${third.id}/priority/restore-auto`, "POST", {
                reason: "恢复自动后持久化",
            });
            current.state = await mutate(`/api/visits/${elder.id}/complete`, "POST");
            current.state = await mutate("/api/operator", "PUT", { name: "恢复验证员" });
            current.state = await mutate("/api/clock/advance", "POST", { seconds: 120 });
            const beforeRestart = await state();
            check(beforeRestart.revision === current.state.revision && beforeRestart.audit.length === 11
                    && beforeRestart.audit.some((entry) => entry.reason === "持久化前人工升级")
                    && beforeRestart.audit.some((entry) => entry.reason === "恢复自动后持久化")
                    && beforeRestart.operator === "恢复验证员" && beforeRestart.clock.now === "2026-12-21T08:32:00+08:00"
                    && beforeRestart.nextSuffix === 4,
                "http.persist.nontrivial", "重启前快照含审计原因、换队、操作员、钟与后缀", {
                    revision: beforeRestart.revision, audit: beforeRestart.audit.length,
                    operator: beforeRestart.operator, clock: beforeRestart.clock.now, nextSuffix: beforeRestart.nextSuffix,
                });
            const beforeJson = JSON.stringify(beforeRestart);
            await stopServer();
            child = startServer();
            await waitServer();
            const afterRestart = await state();
            check(JSON.stringify(afterRestart) === beforeJson, "http.persist.restart-identical", "停服重启后 GET /api/state 与重启前逐字段一致");
            const afterWrite = await mutate("/api/clock/advance", "POST", { seconds: 60 });
            check(afterWrite.revision === beforeRestart.revision + 1
                    && afterWrite.clock.now === "2026-12-21T08:33:00+08:00",
                "http.persist.continue-after-restart", "重启后使用恢复的 revision 继续快进 60 秒成功", afterWrite.clock.now);
        });

        await runCase("QA-HTTP-SLOW-CLIENT", "一个只发部分正文的连接不冻结健康检查或写半状态", async () => {
            await resetEmpty();
            const before = await state();
            const slow = net.createConnection({ host: "127.0.0.1", port });
            await once(slow, "connect");
            slow.write(
                "POST /api/registrations HTTP/1.1\r\n"
                + "Host: 127.0.0.1\r\n"
                + `Origin: http://127.0.0.1:${port}\r\n`
                + "Content-Type: application/json\r\n"
                + "Content-Length: 128\r\n"
                + "Connection: keep-alive\r\n\r\n"
                + "{\"expectedRevision\":" + before.revision + ",",
            );
            await sleep(180);
            const started = Date.now();
            const health = await send("GET", "/api/health");
            const elapsed = Date.now() - started;
            check(health.status === 200 && elapsed < 1500,
                "http.slow.health-responsive", "慢连接挂起时健康检查仍快速 200", { status: health.status, elapsed });
            check(JSON.stringify(await state()) === JSON.stringify(before), "http.slow.no-half-write", "不完整写请求不发布半写状态");
            slow.destroy();
            await sleep(120);
            const after = await state();
            check(JSON.stringify(after) === JSON.stringify(before), "http.slow.closed-still-empty", "关闭慢连接后仍无半写记录");
        });
    } finally {
        await stopServer();
        report.maybeFinishedAt = new Date().toISOString();
        mkdirSync(outputDir, { recursive: true });
        writeFileSync(path.join(outputDir, "result.json"), `${JSON.stringify(report, null, 2)}\n`);
        rmSync(resolvedData, { recursive: true, force: true });
    }
    const failed = report.assertions.filter((item) => !item.ok).length;
    console.log(`QA HTTP finished: ${report.assertions.length - failed}/${report.assertions.length} assertions, ${report.cases.length} cases, ${failed} failures`);
    process.exitCode = failed > 0 || report.cases.some((item) => !item.ok) ? 1 : 0;
}

await main();
