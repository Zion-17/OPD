import { spawn } from "node:child_process";
import {
    existsSync,
    mkdirSync,
    mkdtempSync,
    readFileSync,
    rmSync,
    writeFileSync,
} from "node:fs";
import path from "node:path";
import process from "node:process";

const args = process.argv.slice(2);
const option = (name, fallback) => {
    const index = args.indexOf(name);
    return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback;
};

const baseUrl = option("--url", "http://127.0.0.1:18084").replace(/\/$/, "");
const outputPath = option("--out", "benchmarks/ui-result.json");
const runs = Number(option("--runs", "7"));
const chromePath = option(
    "--chrome",
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
);
const profileDir = mkdtempSync(path.resolve("build", "ui-bench-profile-"));
const WIDTH = 1440;
const HEIGHT = 900;

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitForFile(file, timeoutMs) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        if (existsSync(file)) {
            return;
        }
        await sleep(50);
    }
    throw new Error(`Timed out waiting for ${file}`);
}

class Cdp {
    constructor(webSocketUrl) {
        this.id = 0;
        this.pending = new Map();
        this.socket = new WebSocket(webSocketUrl);
        this.socket.addEventListener("message", (event) => {
            const message = JSON.parse(event.data);
            if (message.id && this.pending.has(message.id)) {
                const { resolve, reject } = this.pending.get(message.id);
                this.pending.delete(message.id);
                if (message.error) {
                    reject(new Error(`${message.error.code}: ${message.error.message}`));
                } else {
                    resolve(message.result);
                }
            }
        });
    }

    async open() {
        if (this.socket.readyState === WebSocket.OPEN) {
            return;
        }
        await new Promise((resolve, reject) => {
            this.socket.addEventListener("open", resolve, { once: true });
            this.socket.addEventListener("error", reject, { once: true });
        });
    }

    send(method, params = {}) {
        const id = ++this.id;
        return new Promise((resolve, reject) => {
            this.pending.set(id, { resolve, reject });
            this.socket.send(JSON.stringify({ id, method, params }));
        });
    }

    async evaluate(expression) {
        const result = await this.send("Runtime.evaluate", {
            expression,
            awaitPromise: true,
            returnByValue: true,
        });
        if (result.exceptionDetails) {
            const detail = result.exceptionDetails.exception?.description
                ?? result.exceptionDetails.text;
            throw new Error(`Page evaluation failed: ${detail}`);
        }
        return result.result.value;
    }

    close() {
        this.socket.close();
    }
}

async function api(method, urlPath, body) {
    const response = await fetch(baseUrl + urlPath, {
        method,
        headers: body === undefined ? undefined : { "Content-Type": "application/json" },
        body: body === undefined ? undefined : JSON.stringify(body),
    });
    const payload = await response.json();
    if (!response.ok || payload.ok !== true) {
        throw new Error(`API ${method} ${urlPath} failed: ${JSON.stringify(payload)}`);
    }
    return payload;
}

async function getState() {
    return (await api("GET", "/api/state")).state;
}

async function resetToEmpty() {
    const current = await getState();
    return (await api("POST", "/api/demo/reset", {
        expectedRevision: current.revision,
        confirm: true,
    })).state;
}

async function resetToExample() {
    const empty = await resetToEmpty();
    return (await api("POST", "/api/demo/example", {
        expectedRevision: empty.revision,
    })).state;
}

async function waitFor(cdp, expression, timeoutMs = 8000) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        if (await cdp.evaluate(expression)) {
            return;
        }
        await sleep(12);
    }
    throw new Error(`Timed out waiting for: ${expression}`);
}

async function navigateFresh(cdp, tag) {
    const url = `${baseUrl}/?bench=${tag}-${Date.now()}-${Math.random()}`;
    await cdp.send("Page.navigate", { url });
    await waitFor(
        cdp,
        `document.readyState === "complete"
            && document.querySelector("#revision")?.textContent !== "—"`,
    );
}

async function openView(cdp, view) {
    const hasTabs = await cdp.evaluate(
        `Boolean(document.querySelector('a[data-view="${view}"]'))`,
    );
    if (!hasTabs) {
        return false;
    }
    await cdp.evaluate(
        `document.querySelector('a[data-view="${view}"]').click()`,
    );
    await waitFor(
        cdp,
        `document.querySelector('#view-${view}')?.hidden === false`,
    );
    return true;
}

const IN_VIEW = `(el) => {
    const rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0
        && rect.top >= 0 && rect.bottom <= window.innerHeight
        && rect.left >= 0 && rect.right <= window.innerWidth;
}`;

async function bringIntoView(cdp, elementExpression) {
    return cdp.evaluate(`(async () => {
        const element = ${elementExpression};
        if (!element) throw new Error("Target replacement is missing");
        const inView = ${IN_VIEW};
        if (inView(element)) return { scrolled: false };
        element.scrollIntoView({ behavior: "smooth", block: "center" });
        const started = performance.now();
        await new Promise((resolve, reject) => {
            const tick = () => {
                if (inView(element)) resolve();
                else if (performance.now() - started > 3000) {
                    reject(new Error("Smooth scroll did not bring target into view"));
                } else {
                    requestAnimationFrame(tick);
                }
            };
            tick();
        });
        return { scrolled: true };
    })()`);
}

async function clickWhenVisible(cdp, elementExpression) {
    const movement = await bringIntoView(cdp, elementExpression);
    await cdp.evaluate(`(${elementExpression}).click()`);
    return movement;
}

async function measureLayout(cdp) {
    return cdp.evaluate(`(() => {
        const inView = ${IN_VIEW};
        const rows = [...document.querySelectorAll("#final-queue tbody tr")];
        const sections = [...document.querySelectorAll("section")];
        const actions = [...document.querySelectorAll("button, a[href], input, select, textarea")]
            .filter((element) => inView(element));
        const cards = [...document.querySelectorAll("#source-queues .queue-card")];
        return {
            innerWidth: window.innerWidth,
            innerHeight: window.innerHeight,
            scrollHeight: document.documentElement.scrollHeight,
            scrollWidth: document.documentElement.scrollWidth,
            screens: +(document.documentElement.scrollHeight / window.innerHeight).toFixed(3),
            finalRowsTotal: rows.length,
            finalRowsVisible: rows.filter(inView).length,
            sourceQueuesVisible: cards.filter(inView).length,
            visibleInteractiveControls: actions.length,
            renderedSections: sections.length,
            activeView: document.querySelector("a[data-view].is-active")?.dataset.view ?? "all",
        };
    })()`);
}

async function waitExampleReady(cdp, revision) {
    await waitFor(
        cdp,
        `document.querySelector("#revision")?.textContent === "${revision}"
            && document.querySelectorAll("#final-queue tbody tr").length === 16`,
    );
}

async function waitEmptyReady(cdp, revision) {
    await waitFor(
        cdp,
        `document.querySelector("#revision")?.textContent === "${revision}"
            && document.querySelector("#final-queue")?.textContent.includes("最终队列为空")`,
    );
}

async function taskUpgradeAndAudit(cdp) {
    const state = await resetToExample();
    await navigateFresh(cdp, "upgrade");
    await waitExampleReady(cdp, state.revision);
    await openView(cdp, "workspace");

    const started = performance.now();
    const rowExpression = `([...document.querySelectorAll("#final-queue tbody tr")]
        .find((row) => row.textContent.includes("4001")))`;
    const buttonExpression = `([...(${rowExpression}).querySelectorAll("button")]
        .find((button) => button.textContent.trim() === "升为优先"))`;
    await clickWhenVisible(cdp, buttonExpression);
    await waitFor(
        cdp,
        `document.querySelector("#dialog")?.open === true
            && Boolean(document.querySelector("#dialog textarea"))`,
    );
    await cdp.evaluate(`(() => {
        const input = document.querySelector("#dialog textarea");
        input.value = "效率基准";
        input.dispatchEvent(new Event("input", { bubbles: true }));
    })()`);
    await cdp.evaluate(
        `[...document.querySelectorAll("#dialog .dialog-actions button")].at(-1).click()`,
    );
    await waitFor(
        cdp,
        `document.querySelector("#dialog")?.open === false
            && document.querySelector("#revision")?.textContent === "${state.revision + 1}"
            && document.querySelector("#final-queue").textContent.includes("2001")`,
    );
    const upgradedAt = performance.now();

    const hadTabs = await openView(cdp, "audit");
    await waitFor(
        cdp,
        `document.querySelector("#audit-log").textContent.includes("效率基准")`,
    );
    const reasonExpression = `([...document.querySelectorAll("#audit-log .audit-reason")]
        .find((element) => element.textContent.includes("效率基准")))`;
    await bringIntoView(cdp, reasonExpression);
    if (!hadTabs) {
        await waitFor(
            cdp,
            `(() => {
                const element = ${reasonExpression};
                const rect = element.getBoundingClientRect();
                return rect.top >= 0 && rect.bottom <= window.innerHeight;
            })()`,
        );
    }
    const finished = performance.now();
    return {
        upgradeMs: +(upgradedAt - started).toFixed(1),
        auditVisibleMs: +(finished - upgradedAt).toFixed(1),
        totalMs: +(finished - started).toFixed(1),
    };
}

async function taskRegisterCheckInAndView(cdp) {
    const state = await resetToEmpty();
    await navigateFresh(cdp, "register");
    await waitEmptyReady(cdp, state.revision);
    const started = performance.now();
    await openView(cdp, "intake");
    await waitFor(cdp, `Boolean(document.querySelector("#registration-panel input[name=name]"))`);

    const nameExpression = `document.querySelector("#registration-panel input[name=name]")`;
    const birthExpression = `document.querySelector("#registration-panel input[name=birthDate]")`;
    await bringIntoView(cdp, nameExpression);
    await cdp.evaluate(`(() => {
        const setValue = Object.getOwnPropertyDescriptor(
            HTMLInputElement.prototype, "value").set;
        const name = ${nameExpression};
        const birth = ${birthExpression};
        setValue.call(name, "效率测试");
        setValue.call(birth, "1946-12-21");
        name.dispatchEvent(new Event("input", { bubbles: true }));
        birth.dispatchEvent(new Event("input", { bubbles: true }));
    })()`);
    const registerExpression = `([...document.querySelectorAll("#registration-panel button")]
        .find((button) => button.textContent.trim() === "挂号取号"))`;
    await clickWhenVisible(cdp, registerExpression);
    await waitFor(
        cdp,
        `document.querySelector("#revision")?.textContent === "${state.revision + 1}"
            && document.querySelector("#pending-list").textContent.includes("效率测试")`,
    );
    const registeredAt = performance.now();

    await openView(cdp, "intake");
    const checkInExpression = `([...document.querySelectorAll("#pending-list .mini-card")]
        .find((card) => card.textContent.includes("效率测试"))
        .querySelector("button"))`;
    await clickWhenVisible(cdp, checkInExpression);
    await waitFor(
        cdp,
        `document.querySelector("#revision")?.textContent === "${state.revision + 2}"
            && !document.querySelector("#pending-list").textContent.includes("效率测试")`,
    );
    const checkedInAt = performance.now();

    await openView(cdp, "workspace");
    const finalRowExpression = `([...document.querySelectorAll("#final-queue tbody tr")]
        .find((row) => row.textContent.includes("效率测试")))`;
    await waitFor(cdp, `Boolean(${finalRowExpression})`);
    await bringIntoView(cdp, finalRowExpression);
    const finished = performance.now();
    return {
        registerMs: +(registeredAt - started).toFixed(1),
        checkInMs: +(checkedInAt - registeredAt).toFixed(1),
        finalVisibleMs: +(finished - checkedInAt).toFixed(1),
        totalMs: +(finished - started).toFixed(1),
    };
}

function summarize(values) {
    const sorted = [...values].sort((a, b) => a - b);
    const middle = Math.floor(sorted.length / 2);
    return {
        median: sorted.length % 2 === 1
            ? sorted[middle]
            : +((sorted[middle - 1] + sorted[middle]) / 2).toFixed(1),
        min: sorted[0],
        max: sorted.at(-1),
        samples: sorted,
    };
}

async function main() {
    if (!existsSync(chromePath)) {
        throw new Error(`Chrome not found: ${chromePath}`);
    }
    const chrome = spawn(chromePath, [
        "--headless=new",
        "--disable-gpu",
        "--no-first-run",
        "--no-default-browser-check",
        "--disable-extensions",
        "--disable-background-networking",
        "--disable-component-update",
        "--disable-sync",
        "--mute-audio",
        `--user-data-dir=${profileDir}`,
        "--remote-debugging-port=0",
        `--window-size=${WIDTH},${HEIGHT}`,
        "about:blank",
    ], { stdio: "ignore", windowsHide: true });

    let cdp;
    try {
        const portFile = path.join(profileDir, "DevToolsActivePort");
        await waitForFile(portFile, 15000);
        const [port] = readFileSync(portFile, "utf8").trim().split(/\r?\n/);
        let targets;
        for (let attempt = 0; attempt < 50; attempt++) {
            try {
                targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
                if (targets.some((target) => target.type === "page")) {
                    break;
                }
            } catch {
                // Chrome is still opening its DevTools endpoint.
            }
            await sleep(100);
        }
        const page = targets?.find((target) => target.type === "page");
        if (!page) {
            throw new Error("Chrome did not expose a page target");
        }
        cdp = new Cdp(page.webSocketDebuggerUrl);
        await cdp.open();
        await cdp.send("Page.enable");
        await cdp.send("Runtime.enable");
        await cdp.send("Emulation.setDeviceMetricsOverride", {
            width: WIDTH,
            height: HEIGHT,
            deviceScaleFactor: 1,
            mobile: false,
        });
        const version = await cdp.send("Browser.getVersion");

        await resetToExample();
        await navigateFresh(cdp, "layout");
        const exampleState = await getState();
        await waitExampleReady(cdp, exampleState.revision);
        const layoutExample = await measureLayout(cdp);
        const layoutByView = {};
        for (const view of ["workspace", "intake", "audit", "control"]) {
            await openView(cdp, view);
            await sleep(40);
            layoutByView[view] = await measureLayout(cdp);
        }
        await openView(cdp, "workspace");

        const taskA = [];
        const taskB = [];
        for (let index = 0; index < runs + 1; index++) {
            const a = await taskUpgradeAndAudit(cdp);
            const b = await taskRegisterCheckInAndView(cdp);
            if (index > 0) {
                taskA.push(a);
                taskB.push(b);
            }
        }
        const result = {
            capturedAt: new Date().toISOString(),
            baseUrl,
            browser: version.product,
            userAgent: version.userAgent,
            requestedViewport: { width: WIDTH, height: HEIGHT },
            runs,
            warmupRunsDiscarded: 1,
            layoutExample,
            layoutByView,
            tasks: {
                upgradeAndAudit: {
                    full: summarize(taskA.map((item) => item.totalMs)),
                    upgradeStep: summarize(taskA.map((item) => item.upgradeMs)),
                    auditVisibleStep: summarize(taskA.map((item) => item.auditVisibleMs)),
                },
                registerCheckInView: {
                    full: summarize(taskB.map((item) => item.totalMs)),
                    registerStep: summarize(taskB.map((item) => item.registerMs)),
                    checkInStep: summarize(taskB.map((item) => item.checkInMs)),
                    finalVisibleStep: summarize(taskB.map((item) => item.finalVisibleMs)),
                },
            },
            method: {
                stateSetup: "HTTP reset + load example/reset to empty before each measured run",
                scrolling: "If the target is outside the viewport, use native smooth scroll and wait until it is visible; otherwise no scroll",
                input: "Set the form/textarea values through DOM setters, then click with DOM click; page reload excluded from timings",
                timing: "performance.now() inside the benchmark process around page interactions; includes CDP round trips and smooth scrolling",
            },
        };

        const directory = path.dirname(path.resolve(outputPath));
        mkdirSync(directory, { recursive: true });
        writeFileSync(path.resolve(outputPath), JSON.stringify(result, null, 2) + "\n");
        console.log(JSON.stringify(result, null, 2));
        await resetToExample();
    } finally {
        try {
            await cdp?.send("Browser.close");
        } catch {
            // The child process is terminated below if the protocol connection is already closed.
        }
        cdp?.close();
        chrome.kill();
        await sleep(300);
        rmSync(profileDir, { recursive: true, force: true });
    }
}

await main();
