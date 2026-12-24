import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";
import process from "node:process";

const args = process.argv.slice(2);
const option = (name, fallback) => {
    const index = args.indexOf(name);
    return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback;
};
const beforeUrl = option("--before-url", "http://127.0.0.1:18188").replace(/\/$/, "");
const afterUrl = option("--after-url", "http://127.0.0.1:18184").replace(/\/$/, "");
const output = path.resolve(option("--out", "benchmarks/ui-density-final.json"));
const chromePath = option("--chrome", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe");
const profile = mkdtempSync(path.resolve("build", "qa-density-profile-"));
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function waitForFile(file, timeoutMs) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
        if (existsSync(file)) return;
        await sleep(40);
    }
    throw new Error(`Timed out waiting for ${file}`);
}

class Cdp {
    constructor(url) {
        this.id = 0;
        this.pending = new Map();
        this.socket = new WebSocket(url);
        this.socket.addEventListener("message", (event) => {
            const message = JSON.parse(event.data);
            if (!message.id || !this.pending.has(message.id)) return;
            const { resolve, reject } = this.pending.get(message.id);
            this.pending.delete(message.id);
            if (message.error) reject(new Error(message.error.message));
            else resolve(message.result);
        });
    }

    async open() {
        if (this.socket.readyState === WebSocket.OPEN) return;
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
        const response = await this.send("Runtime.evaluate", {
            expression, awaitPromise: true, returnByValue: true,
        });
        if (response.exceptionDetails) {
            throw new Error(response.exceptionDetails.exception?.description ?? response.exceptionDetails.text);
        }
        return response.result.value;
    }
}

async function httpJson(base, method, route, body) {
    const response = await fetch(base + route, {
        method,
        headers: body === undefined ? undefined : { "Content-Type": "application/json" },
        body: body === undefined ? undefined : JSON.stringify(body),
    });
    const json = await response.json();
    if (!response.ok || json.ok !== true) throw new Error(`${method} ${base}${route}: ${JSON.stringify(json)}`);
    return json;
}

async function prepareExample(base) {
    let state = (await httpJson(base, "GET", "/api/state")).state;
    state = (await httpJson(base, "POST", "/api/demo/reset", {
        expectedRevision: state.revision, confirm: true,
    })).state;
    return (await httpJson(base, "POST", "/api/demo/example", {
        expectedRevision: state.revision,
    })).state;
}

function measure() {
    const visible = (element) => {
        const rect = element.getBoundingClientRect();
        const style = getComputedStyle(element);
        return rect.width > 0 && rect.height > 0 && style.display !== "none"
            && style.visibility !== "hidden" && rect.bottom > 0 && rect.top < innerHeight;
    };
    const view = [...document.querySelectorAll("[data-view-panel]")].find((node) => !node.hidden);
    const walker = document.createTreeWalker(view, NodeFilter.SHOW_TEXT);
    const range = document.createRange();
    let textBottom = 0;
    let textTop = innerHeight;
    while (walker.nextNode()) {
        const text = walker.currentNode.textContent.trim();
        if (!text) continue;
        const element = walker.currentNode.parentElement;
        if (!element || !visible(element)) continue;
        range.selectNodeContents(walker.currentNode);
        const rect = range.getBoundingClientRect();
        if (rect.height > 0) {
            textBottom = Math.max(textBottom, rect.bottom);
            textTop = Math.min(textTop, rect.top);
        }
    }
    const panels = [...view.querySelectorAll(".panel")].map((panel) => panel.getBoundingClientRect());
    const panelBottom = Math.max(...panels.map((rect) => rect.bottom));
    const controls = [...view.querySelectorAll("button, a[href], input, select, textarea")]
        .filter(visible)
        .map((node) => node.getBoundingClientRect().bottom);
    const contentBottom = Math.max(textBottom, ...controls);
    const count = (selector) => view.querySelectorAll(selector).length;
    return {
        view: view.dataset.viewPanel,
        innerWidth,
        innerHeight,
        scrollHeight: document.documentElement.scrollHeight,
        scrollWidth: document.documentElement.scrollWidth,
        screens: +(document.documentElement.scrollHeight / innerHeight).toFixed(3),
        panelBottomGapPx: +(innerHeight - panelBottom).toFixed(1),
        contentBottomGapPx: +(innerHeight - contentBottom).toFixed(1),
        contentTopPx: +textTop.toFixed(1),
        contentVerticalReachPct: +((contentBottom / innerHeight) * 100).toFixed(1),
        visibleInteractiveControls: controls.length,
        visibleTextCharacters: view.innerText.replace(/\s+/g, "").length,
        addedElements: {
            prefixRules: count(".prefix-rules li"),
            flowSteps: count(".flow-steps li"),
            statusTally: count(".status-tally-row"),
            quickSteps: count(".quick-step"),
            demoBrief: count(".demo-brief > div"),
            ledgerFacts: count(".ledger-fact"),
            keyMap: count(".key-map li"),
        },
    };
}

async function main() {
    if (!existsSync(chromePath)) throw new Error(`Chrome not found: ${chromePath}`);
    await prepareExample(beforeUrl);
    await prepareExample(afterUrl);
    const chrome = spawn(chromePath, [
        "--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
        "--disable-extensions", "--disable-background-networking", "--disable-sync",
        `--user-data-dir=${profile}`, "--remote-debugging-port=0", "--window-size=1440,900", "about:blank",
    ], { stdio: "ignore", windowsHide: true });
    let cdp;
    try {
        const portFile = path.join(profile, "DevToolsActivePort");
        await waitForFile(portFile, 15000);
        const [port] = readFileSync(portFile, "utf8").trim().split(/\r?\n/);
        let targets;
        for (let attempt = 0; attempt < 60; attempt += 1) {
            try {
                targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
                if (targets.some((target) => target.type === "page")) break;
            } catch {
                // Chrome DevTools endpoint is still starting.
            }
            await sleep(80);
        }
        const page = targets?.find((target) => target.type === "page");
        if (!page) throw new Error("Chrome page target missing");
        cdp = new Cdp(page.webSocketDebuggerUrl);
        await cdp.open();
        await cdp.send("Page.enable");
        await cdp.send("Runtime.enable");
        await cdp.send("Emulation.setDeviceMetricsOverride", {
            width: 1440, height: 900, deviceScaleFactor: 1, mobile: false,
        });
        const version = await cdp.send("Browser.getVersion");
        const result = {
            capturedAt: new Date().toISOString(),
            browser: version.product,
            viewport: { width: 1440, height: 900 },
            state: "fixed example, after reset+example via real HTTP",
            beforeUrl,
            afterUrl,
            measurements: {},
        };
        for (const [label, base] of [["before", beforeUrl], ["after", afterUrl]]) {
            result.measurements[label] = {};
            for (const view of ["intake", "control"]) {
                await cdp.send("Page.navigate", { url: `${base}/?density=${label}-${Date.now()}#${view}` });
                for (let attempt = 0; attempt < 100; attempt += 1) {
                    const ready = await cdp.evaluate(
                        `document.readyState === "complete"
                        && document.querySelector("#revision")?.textContent !== "—"
                        && [...document.querySelectorAll("[data-view-panel]")].some((node) => !node.hidden && node.dataset.viewPanel === ${JSON.stringify(view)})`,
                    );
                    if (ready) break;
                    await sleep(50);
                }
                await cdp.evaluate(`new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))))`);
                result.measurements[label][view] = await cdp.evaluate(`(${measure.toString()})()`);
            }
        }
        const compare = {};
        for (const view of ["intake", "control"]) {
            const before = result.measurements.before[view];
            const after = result.measurements.after[view];
            compare[view] = {
                contentBottomGapPxBefore: before.contentBottomGapPx,
                contentBottomGapPxAfter: after.contentBottomGapPx,
                bottomGapReductionPx: +(before.contentBottomGapPx - after.contentBottomGapPx).toFixed(1),
                contentVerticalReachPctBefore: before.contentVerticalReachPct,
                contentVerticalReachPctAfter: after.contentVerticalReachPct,
                visibleInteractiveControlsBefore: before.visibleInteractiveControls,
                visibleInteractiveControlsAfter: after.visibleInteractiveControls,
                visibleTextCharactersBefore: before.visibleTextCharacters,
                visibleTextCharactersAfter: after.visibleTextCharacters,
            };
        }
        result.comparison = compare;
        mkdirSync(path.dirname(output), { recursive: true });
        writeFileSync(output, `${JSON.stringify(result, null, 2)}\n`);
        console.log(JSON.stringify({ output, comparison: compare }, null, 2));
    } finally {
        try {
            await cdp?.send("Browser.close");
        } catch {
            // The browser process is terminated below.
        }
        chrome.kill();
        await sleep(200);
        rmSync(profile, { recursive: true, force: true });
    }
}

await main();
