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

const baseUrl = option("--url", "http://127.0.0.1:18184").replace(/\/$/, "");
const outputDir = path.resolve(option("--out", "docs/qa/evidence/browser"));
const chromePath = option(
    "--chrome",
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
);
const screenshotDir = path.join(outputDir, "screenshots");
const profileDir = mkdtempSync(path.resolve("build", "qa-browser-profile-"));
const report = {
    startedAt: new Date().toISOString(),
    baseUrl,
    outputDir,
    browser: null,
    cases: [],
    assertions: [],
    failures: [],
    screenshots: [],
    layout: {},
    console: [],
    networkErrors: [],
};
let cdp;
let currentCase = "boot";
let navigationCounter = 0;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function waitForFile(file, timeoutMs) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
        if (existsSync(file)) {
            return;
        }
        await sleep(40);
    }
    throw new Error(`Timed out waiting for ${file}`);
}

class Cdp {
    constructor(webSocketUrl) {
        this.id = 0;
        this.pending = new Map();
        this.listeners = new Map();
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
                return;
            }
            for (const listener of this.listeners.get(message.method) ?? []) {
                listener(message.params);
            }
        });
    }

    on(method, listener) {
        if (!this.listeners.has(method)) {
            this.listeners.set(method, []);
        }
        this.listeners.get(method).push(listener);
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

    close() {
        this.socket.close();
    }
}

async function evaluate(expression) {
    const response = await cdp.send("Runtime.evaluate", {
        expression,
        awaitPromise: true,
        returnByValue: true,
        userGesture: true,
    });
    if (response.exceptionDetails) {
        const details = response.exceptionDetails;
        throw new Error(details.exception?.description ?? details.text ?? "Page evaluation failed");
    }
    return response.result.value;
}

async function waitFor(expression, { timeoutMs = 8000, intervalMs = 35, label = expression } = {}) {
    const started = Date.now();
    let lastError = null;
    while (Date.now() - started < timeoutMs) {
        try {
            if (await evaluate(expression)) {
                return;
            }
            lastError = null;
        } catch (error) {
            lastError = error;
        }
        await sleep(intervalMs);
    }
    const message = `Timed out waiting for: ${label}${lastError ? ` (${lastError.message})` : ""}`;
    let context = "";
    try {
        context = await evaluate(`JSON.stringify({
            hash: location.hash,
            revision: document.querySelector("#revision")?.textContent,
            notice: document.querySelector("#notice")?.textContent,
            dialogOpen: document.querySelector("#dialog")?.open ?? false,
            activeElement: document.activeElement?.tagName
        })`);
    } catch {
        context = "(page context unavailable)";
    }
    throw new Error(`${message}; context=${context}`);
}

function check(condition, id, message, actual = null) {
    const entry = {
        case: currentCase,
        id,
        ok: Boolean(condition),
        message,
        actual,
    };
    report.assertions.push(entry);
    if (!condition) {
        report.failures.push(entry);
    }
    return Boolean(condition);
}

async function runCase(id, title, body) {
    const previousCase = currentCase;
    currentCase = id;
    const start = report.assertions.length;
    let error = null;
    try {
        await body();
    } catch (caught) {
        error = caught?.stack ?? String(caught);
        report.assertions.push({
            case: id,
            id: `${id}.exception`,
            ok: false,
            message: "场景未完成",
            actual: error,
        });
    }
    const assertions = report.assertions.slice(start);
    const failed = assertions.filter((item) => !item.ok).length;
    const entry = {
        id,
        title,
        ok: !error && failed === 0,
        assertions: assertions.length,
        failed,
        error,
    };
    report.cases.push(entry);
    console.log(`${entry.ok ? "PASS" : "FAIL"} ${id} ${title} (${entry.assertions - failed}/${entry.assertions})`);
    currentCase = previousCase;
}

async function request(method, route, body, extraHeaders = {}) {
    const headers = { Accept: "application/json", ...extraHeaders };
    let requestBody;
    if (body !== undefined) {
        headers["Content-Type"] = "application/json";
        requestBody = JSON.stringify(body);
    }
    const response = await fetch(baseUrl + route, { method, headers, body: requestBody });
    const text = await response.text();
    let json = null;
    try {
        json = JSON.parse(text);
    } catch {
        json = { parseError: text.slice(0, 300) };
    }
    return { status: response.status, json, headers: response.headers };
}

async function getState() {
    const response = await request("GET", "/api/state");
    if (response.status !== 200 || response.json?.ok !== true) {
        throw new Error(`GET /api/state failed: ${JSON.stringify(response.json)}`);
    }
    return response.json.state;
}

async function mutate(route, method, body = {}) {
    const state = await getState();
    const response = await request(method, route, {
        ...body,
        expectedRevision: state.revision,
    });
    if (response.status !== 200 || response.json?.ok !== true) {
        throw new Error(`${method} ${route} failed: ${JSON.stringify(response.json)}`);
    }
    return response.json.state;
}

async function resetToEmpty() {
    return mutate("/api/demo/reset", "POST", { confirm: true });
}

async function resetToExample() {
    await resetToEmpty();
    return mutate("/api/demo/example", "POST", {});
}

async function navigate(tag, view = "workspace") {
    const url = `${baseUrl}/?qa=${encodeURIComponent(tag)}-${++navigationCounter}#${view}`;
    await cdp.send("Page.navigate", { url });
    await waitFor(
        `document.readyState === "complete"
            && document.querySelector("#revision")?.textContent !== "—"
            && document.querySelector("#view-${view}")?.hidden === false`,
        { label: `page ready at #${view}` },
    );
}

async function openView(view) {
    const result = await evaluate(`(() => {
        const link = document.querySelector('.nav-tab[data-view="${view}"]');
        if (!link) return false;
        link.click();
        return true;
    })()`);
    if (!result) {
        throw new Error(`nav link ${view} missing`);
    }
    await waitFor(
        `document.querySelector("#view-${view}")?.hidden === false
            && document.querySelector('.nav-tab[data-view="${view}"]')?.getAttribute("aria-current") === "page"`,
        { label: `view ${view} visible and current` },
    );
    await sleep(30);
}

async function setViewport(width, height) {
    await cdp.send("Emulation.setDeviceMetricsOverride", {
        width,
        height,
        deviceScaleFactor: 1,
        mobile: false,
    });
    await evaluate(`new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))))`);
}

async function captureScreenshot(name) {
    const result = await cdp.send("Page.captureScreenshot", {
        format: "png",
        fromSurface: true,
        captureBeyondViewport: false,
    });
    const target = path.join(screenshotDir, name);
    writeFileSync(target, Buffer.from(result.data, "base64"));
    report.screenshots.push(path.relative(outputDir, target).replaceAll("\\", "/"));
}

async function clickButton(scopeSelector, label, { exact = true } = {}) {
    const result = await evaluate(`(() => {
        const scope = document.querySelector(${JSON.stringify(scopeSelector)});
        if (!scope) return { ok: false, reason: "scope missing" };
        const buttons = [...scope.querySelectorAll("button")];
        const found = buttons.find((button) => ${exact ? "button.textContent.trim() ===" : "button.textContent.includes("} ${JSON.stringify(label)}${exact ? "" : ")"});
        if (!found) return { ok: false, reason: "button missing", buttons: buttons.map((button) => button.textContent.trim()) };
        if (found.disabled) return { ok: false, reason: "button disabled" };
        found.focus({ preventScroll: true });
        found.click();
        return { ok: true, label: found.textContent.trim() };
    })()`);
    if (!result.ok) {
        throw new Error(`clickButton(${scopeSelector}, ${label}) failed: ${JSON.stringify(result)}`);
    }
    return result;
}

async function clickAria(scopeSelector, ariaLabel) {
    const result = await evaluate(`(() => {
        const scope = document.querySelector(${JSON.stringify(scopeSelector)});
        if (!scope) return { ok: false, reason: "scope missing" };
        const found = [...scope.querySelectorAll("button")].find((button) => button.getAttribute("aria-label") === ${JSON.stringify(ariaLabel)});
        if (!found) return { ok: false, reason: "aria button missing", buttons: [...scope.querySelectorAll("button")].map((button) => button.getAttribute("aria-label") ?? button.textContent.trim()) };
        if (found.disabled) return { ok: false, reason: "button disabled" };
        found.focus({ preventScroll: true });
        found.click();
        return { ok: true };
    })()`);
    if (!result.ok) {
        throw new Error(`clickAria(${scopeSelector}, ${ariaLabel}) failed: ${JSON.stringify(result)}`);
    }
}

async function setField(selector, value) {
    const result = await evaluate(`(() => {
        const element = document.querySelector(${JSON.stringify(selector)});
        if (!element) return { ok: false, reason: "field missing" };
        const prototype = element instanceof HTMLSelectElement
            ? HTMLSelectElement.prototype
            : element instanceof HTMLTextAreaElement
                ? HTMLTextAreaElement.prototype
                : HTMLInputElement.prototype;
        const setter = Object.getOwnPropertyDescriptor(prototype, "value").set;
        setter.call(element, ${JSON.stringify(String(value))});
        element.dispatchEvent(new Event("input", { bubbles: true }));
        element.dispatchEvent(new Event("change", { bubbles: true }));
        return { ok: true, value: element.value };
    })()`);
    if (!result.ok) {
        throw new Error(`setField(${selector}) failed: ${JSON.stringify(result)}`);
    }
    return result;
}

async function notice() {
    return evaluate(`(() => {
        const node = document.querySelector("#notice");
        return { hidden: node.hidden, kind: node.dataset.kind ?? null, text: node.textContent };
    })()`);
}

async function waitRevision(revision) {
    await waitFor(
        `Number(document.querySelector("#revision")?.textContent) === ${revision}`,
        { label: `revision ${revision} in DOM` },
    );
}

async function clickFinalAction(number, label) {
    const result = await evaluate(`(() => {
        const row = [...document.querySelectorAll("#final-queue tbody tr")]
            .find((candidate) => candidate.querySelector(".number")?.textContent.trim() === ${JSON.stringify(number)});
        if (!row) return { ok: false, reason: "row missing" };
        const button = [...row.querySelectorAll("button")]
            .find((candidate) => candidate.textContent.trim() === ${JSON.stringify(label)});
        if (!button) return { ok: false, reason: "button missing", buttons: [...row.querySelectorAll("button")].map((item) => item.textContent.trim()) };
        if (button.disabled) return { ok: false, reason: "button disabled" };
        button.focus({ preventScroll: true });
        button.click();
        return { ok: true };
    })()`);
    if (!result.ok) {
        throw new Error(`clickFinalAction(${number}, ${label}) failed: ${JSON.stringify(result)}`);
    }
}

async function clickDialogButton(label) {
    return clickButton("#dialog", label);
}

async function dialogSnapshot() {
    return evaluate(`(() => {
        const dialog = document.querySelector("#dialog");
        const error = dialog.querySelector(".dialog-error");
        return {
            open: dialog.open,
            title: dialog.querySelector("h2")?.textContent ?? "",
            text: dialog.innerText,
            errorHidden: error ? error.hidden : null,
            errorText: error?.textContent ?? "",
            textareaValue: dialog.querySelector("textarea")?.value ?? null,
            activeTag: document.activeElement?.tagName,
            activeInDialog: dialog.contains(document.activeElement),
        };
    })()`);
}

async function waitDialog(open = true) {
    await waitFor(
        `document.querySelector("#dialog")?.open === ${open ? "true" : "false"}`,
        { label: `dialog open=${open}` },
    );
}

async function fillDialog(value) {
    await setField("#dialog textarea", value);
}

function visitByNumber(state, displayNumber) {
    return state.visits.find((visit) => visit.displayNumber === displayNumber);
}

function patientByName(state, name) {
    return state.patients.find((patient) => patient.name === name);
}

function queuePosition(state, category, visitId) {
    return (state.queues[category] ?? []).indexOf(visitId);
}

async function pressKey(key, { code = key, windowsVirtualKeyCode = 0, modifiers = 0 } = {}) {
    const event = {
        key,
        code,
        windowsVirtualKeyCode,
        nativeVirtualKeyCode: windowsVirtualKeyCode,
        modifiers,
    };
    await cdp.send("Input.dispatchKeyEvent", { type: "keyDown", ...event });
    await cdp.send("Input.dispatchKeyEvent", { type: "keyUp", ...event });
}

function pageAuditBasics() {
    const visible = (element) => {
        const rect = element.getBoundingClientRect();
        const style = getComputedStyle(element);
        return rect.width > 0 && rect.height > 0 && style.display !== "none"
            && style.visibility !== "hidden" && rect.bottom > 0 && rect.top < innerHeight;
    };
    const activeView = [...document.querySelectorAll("[data-view-panel]")].find((view) => !view.hidden);
    const interactiveSelector = "button, a[href], input:not([type=hidden]), select, textarea";
    const controls = [...document.querySelectorAll(interactiveSelector)].filter(visible);
    const nameOf = (element) => {
        const aria = element.getAttribute("aria-label")?.trim();
        if (aria) return aria;
        const labelledby = element.getAttribute("aria-labelledby");
        if (labelledby) {
            const text = labelledby.split(/\s+/).map((id) => document.getElementById(id)?.textContent ?? "").join(" ").trim();
            if (text) return text;
        }
        if (element instanceof HTMLInputElement || element instanceof HTMLSelectElement || element instanceof HTMLTextAreaElement) {
            const labels = [...(element.labels ?? [])].map((label) => label.textContent.trim()).filter(Boolean);
            if (labels.length) return labels.join(" ");
            if (element.getAttribute("placeholder")) return element.getAttribute("placeholder");
            if (element.getAttribute("title")) return element.getAttribute("title");
            return "";
        }
        return (element.innerText || element.textContent || "").trim() || element.getAttribute("title") || "";
    };
    const nameless = controls.filter((element) => !nameOf(element)).map((element) => element.outerHTML.slice(0, 180));
    const tinyTargets = controls.map((element) => {
        const rect = element.getBoundingClientRect();
        return {
            tag: element.tagName.toLowerCase(),
            text: nameOf(element).slice(0, 48),
            width: +rect.width.toFixed(1),
            height: +rect.height.toFixed(1),
        };
    }).filter((item) => item.width < 24 || item.height < 24);
    const ids = [...document.querySelectorAll("[id]")].map((element) => element.id);
    const duplicates = [...new Set(ids.filter((id, index) => ids.indexOf(id) !== index))];
    const headingCounts = {};
    for (let level = 1; level <= 6; level += 1) {
        headingCounts[`h${level}`] = activeView ? activeView.querySelectorAll(`h${level}`).length : 0;
    }
    const activeNav = [...document.querySelectorAll(".nav-tab[aria-current='page']")].map((link) => link.dataset.view);
    const routeHashes = new Set([...document.querySelectorAll("[data-view-panel]")]
        .map((view) => `#${view.dataset.viewPanel}`));
    const fragmentLinks = [...document.querySelectorAll("a[href^='#']")].filter(visible)
        .map((link) => link.getAttribute("href"))
        .filter((href) => href && href.length > 1 && !routeHashes.has(href)
            && !document.getElementById(href.slice(1)));
    return {
        lang: document.documentElement.lang,
        title: document.title,
        hiddenViewCount: [...document.querySelectorAll("[data-view-panel]")].filter((view) => view.hidden).length,
        activeView: activeView?.dataset.viewPanel ?? null,
        headingCounts,
        nameless,
        tinyTargets,
        duplicates,
        activeNav,
        skipLinkTarget: document.querySelector(".skip-link")?.getAttribute("href") ?? null,
        hasMainLandmark: Boolean(document.querySelector("main#main")),
        hasNavLandmark: Boolean(document.querySelector("nav[aria-label]")),
        fragmentLinksMissingTarget: fragmentLinks,
        liveNotice: document.querySelector("#notice")?.getAttribute("aria-live") ?? null,
    };
}

function pageContrastAudit() {
    const parseColor = (value) => {
        const match = value.match(/rgba?\(([^)]+)\)/);
        if (!match) return null;
        const parts = match[1].split(/[,\s/]+/).filter(Boolean).map(Number);
        return { r: parts[0], g: parts[1], b: parts[2], a: parts.length > 3 ? parts[3] : 1 };
    };
    const blend = (front, back) => ({
        r: front.r * front.a + back.r * (1 - front.a),
        g: front.g * front.a + back.g * (1 - front.a),
        b: front.b * front.a + back.b * (1 - front.a),
        a: 1,
    });
    const effectiveBackground = (element) => {
        const layers = [];
        let node = element;
        while (node) {
            const color = parseColor(getComputedStyle(node).backgroundColor);
            if (color && color.a > 0) layers.push(color);
            node = node.parentElement;
        }
        let result = { r: 255, g: 255, b: 255, a: 1 };
        for (const layer of layers.reverse()) result = blend(layer, result);
        return result;
    };
    const channel = (value) => {
        const normalized = value / 255;
        return normalized <= 0.04045 ? normalized / 12.92 : ((normalized + 0.055) / 1.055) ** 2.4;
    };
    const luminance = (color) => 0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b);
    const contrast = (a, b) => {
        const high = Math.max(luminance(a), luminance(b));
        const low = Math.min(luminance(a), luminance(b));
        return (high + 0.05) / (low + 0.05);
    };
    const visible = (element) => {
        const rect = element.getBoundingClientRect();
        const style = getComputedStyle(element);
        return rect.width > 0 && rect.height > 0 && style.display !== "none"
            && style.visibility !== "hidden" && rect.bottom > 0 && rect.top < innerHeight;
    };
    const failures = [];
    const seen = new Set();
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    while (walker.nextNode()) {
        const text = walker.currentNode.textContent.replace(/\s+/g, " ").trim();
        if (!text) continue;
        const element = walker.currentNode.parentElement;
        if (!element || !visible(element)) continue;
        if (element.closest("script, style, noscript, option, [hidden], [aria-hidden='true']")) continue;
        if (element.closest(":disabled")) continue;
        const style = getComputedStyle(element);
        if (parseFloat(style.opacity) < 0.99) continue;
        const foreground = parseColor(style.color);
        if (!foreground) continue;
        const background = effectiveBackground(element);
        const effectiveForeground = foreground.a < 1 ? blend(foreground, background) : foreground;
        const fontSize = parseFloat(style.fontSize);
        const fontWeight = parseInt(style.fontWeight, 10) || 400;
        const large = fontSize >= 24 || (fontSize >= 18.66 && fontWeight >= 700);
        const required = large ? 3 : 4.5;
        const ratio = contrast(effectiveForeground, background);
        if (ratio + 0.01 < required) {
            const key = `${element.tagName}.${element.className}:${style.color}:${Math.round(ratio * 100)}`;
            if (!seen.has(key)) {
                seen.add(key);
                failures.push({
                    tag: element.tagName.toLowerCase(),
                    cls: typeof element.className === "string" ? element.className : "",
                    text: text.slice(0, 60),
                    color: style.color,
                    background: `rgb(${Math.round(background.r)}, ${Math.round(background.g)}, ${Math.round(background.b)})`,
                    fontSize,
                    fontWeight,
                    required,
                    ratio: +ratio.toFixed(2),
                });
            }
        }
    }
    return failures;
}

async function axAudit() {
    const tree = await cdp.send("Accessibility.getFullAXTree");
    const interactiveRoles = new Set([
        "button", "link", "textbox", "combobox", "checkbox", "radio", "slider", "switch", "searchbox",
    ]);
    const nodes = tree.nodes.filter((node) => !node.ignored && interactiveRoles.has(node.role?.value));
    return {
        interactiveCount: nodes.length,
        nameless: nodes.filter((node) => !(node.name?.value ?? "").trim()).map((node) => ({
            role: node.role?.value,
            nodeId: node.nodeId,
        })),
    };
}

async function layoutMetrics() {
    return evaluate(`(() => {
        const view = [...document.querySelectorAll("[data-view-panel]")].find((node) => !node.hidden);
        if (!view) return { error: "no visible view" };
        const viewRect = view.getBoundingClientRect();
        const inViewport = (rect) => rect.bottom > 0 && rect.top < innerHeight
            && rect.right > 0 && rect.left < innerWidth;
        const panels = [...view.querySelectorAll(".panel")].map((panel) => {
            const rect = panel.getBoundingClientRect();
            return {
                cls: panel.className,
                top: +rect.top.toFixed(1),
                bottom: +rect.bottom.toFixed(1),
                left: +rect.left.toFixed(1),
                right: +rect.right.toFixed(1),
                width: +rect.width.toFixed(1),
                height: +rect.height.toFixed(1),
                clientHeight: panel.clientHeight,
                scrollHeight: panel.scrollHeight,
                clientWidth: panel.clientWidth,
                scrollWidth: panel.scrollWidth,
            };
        }).filter((panel) => inViewport({ top: panel.top, bottom: panel.bottom, left: panel.left, right: panel.right }));
        const internalOverflow = [];
        for (const node of view.querySelectorAll("*")) {
            const style = getComputedStyle(node);
            const rect = node.getBoundingClientRect();
            if (rect.width < 2 || rect.height < 2) continue;
            if (style.display === "none" || style.visibility === "hidden") continue;
            if (!["auto", "scroll", "hidden", "clip"].includes(style.overflowY)) continue;
            if (node.scrollHeight > node.clientHeight + 2) {
                internalOverflow.push({
                    tag: node.tagName.toLowerCase(),
                    id: node.id,
                    cls: typeof node.className === "string" ? node.className : "",
                    clientHeight: node.clientHeight,
                    scrollHeight: node.scrollHeight,
                    overflowY: style.overflowY,
                });
            }
        }
        const rows = [...document.querySelectorAll("#final-queue tbody tr")];
        const topbar = document.querySelector(".topbar");
        const nav = document.querySelector(".app-nav");
        const topbarRect = topbar.getBoundingClientRect();
        const navRect = nav.getBoundingClientRect();
        const main = document.querySelector("#main");
        const mainRect = main.getBoundingClientRect();
        const bottom = panels.length ? Math.max(...panels.map((panel) => panel.bottom)) : null;
        return {
            activeView: view.dataset.viewPanel,
            innerWidth,
            innerHeight,
            devicePixelRatio,
            documentScrollWidth: document.documentElement.scrollWidth,
            documentScrollHeight: document.documentElement.scrollHeight,
            bodyScrollWidth: document.body.scrollWidth,
            bodyScrollHeight: document.body.scrollHeight,
            horizontalOverflow: document.documentElement.scrollWidth > innerWidth + 1,
            verticalPageOverflow: document.documentElement.scrollHeight > innerHeight + 1,
            viewRect: { top: +viewRect.top.toFixed(1), bottom: +viewRect.bottom.toFixed(1), height: +viewRect.height.toFixed(1) },
            mainRect: { top: +mainRect.top.toFixed(1), bottom: +mainRect.bottom.toFixed(1), height: +mainRect.height.toFixed(1) },
            panels,
            bottomGap: bottom === null ? null : +(innerHeight - bottom).toFixed(1),
            internalOverflow,
            finalRowsTotal: rows.length,
            finalRowsInViewport: rows.filter((row) => {
                const rect = row.getBoundingClientRect();
                return rect.top >= 0 && rect.bottom <= innerHeight;
            }).length,
            topbar: {
                top: +topbarRect.top.toFixed(1),
                bottom: +topbarRect.bottom.toFixed(1),
                height: +topbarRect.height.toFixed(1),
                clientHeight: topbar.clientHeight,
                scrollHeight: topbar.scrollHeight,
                overflow: getComputedStyle(topbar).overflow,
                navTop: +navRect.top.toFixed(1),
                navBottom: +navRect.bottom.toFixed(1),
                navHeight: +navRect.height.toFixed(1),
                navContained: navRect.top >= topbarRect.top - 1 && navRect.bottom <= topbarRect.bottom + 1,
            },
            textLength: view.innerText.replace(/\\s+/g, "").length,
            interactiveCount: [...view.querySelectorAll("button, a[href], input, select, textarea")].filter((node) => {
                const rect = node.getBoundingClientRect();
                return rect.width >= 1 && rect.height >= 1 && rect.bottom > 0 && rect.top < innerHeight;
            }).length,
            counts: {
                prefixRules: view.querySelectorAll(".prefix-rules li").length,
                flowSteps: view.querySelectorAll(".flow-steps li").length,
                statusTally: view.querySelectorAll(".status-tally-row").length,
                quickSteps: view.querySelectorAll(".quick-step").length,
                demoBrief: view.querySelectorAll(".demo-brief > div").length,
                ledgerFacts: view.querySelectorAll(".ledger-fact").length,
                keyMap: view.querySelectorAll(".key-map li").length,
            },
        };
    })()`);
}

async function main() {
    if (!existsSync(chromePath)) {
        throw new Error(`Chrome not found: ${chromePath}`);
    }
    mkdirSync(screenshotDir, { recursive: true });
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
        "--hide-scrollbars",
        `--user-data-dir=${profileDir}`,
        "--remote-debugging-port=0",
        "--window-size=1440,900",
        "about:blank",
    ], { stdio: "ignore", windowsHide: true });

    try {
        const portFile = path.join(profileDir, "DevToolsActivePort");
        await waitForFile(portFile, 15000);
        const [port] = readFileSync(portFile, "utf8").trim().split(/\r?\n/);
        let targets;
        for (let attempt = 0; attempt < 60; attempt += 1) {
            try {
                targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
                if (targets.some((target) => target.type === "page")) {
                    break;
                }
            } catch {
                // Chrome is still opening its DevTools endpoint.
            }
            await sleep(80);
        }
        const page = targets?.find((target) => target.type === "page");
        if (!page) {
            throw new Error("Chrome did not expose a page target");
        }
        cdp = new Cdp(page.webSocketDebuggerUrl);
        await cdp.open();
        await cdp.send("Page.enable");
        await cdp.send("Runtime.enable");
        await cdp.send("Log.enable");
        await cdp.send("Network.enable");
        cdp.on("Runtime.exceptionThrown", (event) => {
            report.console.push({
                case: currentCase,
                kind: "exception",
                text: event.exceptionDetails?.exception?.description ?? event.exceptionDetails?.text,
            });
        });
        cdp.on("Runtime.consoleAPICalled", (event) => {
            if (event.type === "error" || event.type === "assert") {
                report.console.push({
                    case: currentCase,
                    kind: `console.${event.type}`,
                    text: event.args.map((item) => item.value ?? item.description ?? item.type).join(" "),
                });
            }
        });
        cdp.on("Log.entryAdded", (event) => {
            if (event.entry.level === "error") {
                report.console.push({
                    case: currentCase,
                    kind: "log.error",
                    text: `${event.entry.text} ${event.entry.url ?? ""}`.trim(),
                });
            }
        });
        cdp.on("Network.loadingFailed", (event) => {
            if (!event.canceled) {
                report.networkErrors.push({
                    case: currentCase,
                    kind: "loadingFailed",
                    errorText: event.errorText,
                    type: event.type,
                });
            }
        });
        const version = await cdp.send("Browser.getVersion");
        report.browser = { product: version.product, userAgent: version.userAgent };
        await setViewport(1440, 900);

        await runCase("P5-LAYOUT-EMPTY", "四视图空态布局与截图", async () => {
            await resetToEmpty();
            for (const view of ["workspace", "intake", "audit", "control"]) {
                await navigate(`empty-${view}`, view);
                const metrics = await layoutMetrics();
                report.layout[`empty-${view}-1440x900`] = metrics;
                await captureScreenshot(`empty-${view}-1440x900.png`);
                check(metrics.activeView === view, `empty.${view}.active`, `${view} 空态为当前视图`, metrics.activeView);
                check(!metrics.horizontalOverflow, `empty.${view}.no-horizontal-overflow`, `${view} 空态无横向溢出`, metrics.documentScrollWidth);
                check(!metrics.verticalPageOverflow && metrics.bottomGap <= 24,
                    `empty.${view}.full-height`,
                    `${view} 空态桌面端占满视口，底距 ≤24px`,
                    { bottomGap: metrics.bottomGap, scrollHeight: metrics.documentScrollHeight });
            }
        });

        await runCase("P5-LAYOUT-EXAMPLE", "示例态四视图布局、密度与截图", async () => {
            const state = await resetToExample();
            for (const view of ["workspace", "intake", "audit", "control"]) {
                await navigate(`example-${view}`, view);
                const metrics = await layoutMetrics();
                report.layout[`example-${view}-1440x900`] = metrics;
                await captureScreenshot(`example-${view}-1440x900.png`);
                check(metrics.activeView === view, `example.${view}.active`, `${view} 示例态为当前视图`, metrics.activeView);
                check(!metrics.horizontalOverflow, `example.${view}.no-horizontal-overflow`, `${view} 示例态无横向溢出`, metrics.documentScrollWidth);
                check(!metrics.verticalPageOverflow && metrics.bottomGap <= 24,
                    `example.${view}.full-height`,
                    `${view} 示例态桌面端占满视口，底距 ≤24px`,
                    { bottomGap: metrics.bottomGap, scrollHeight: metrics.documentScrollHeight });
                if (view === "workspace") {
                    const numbers = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr .number")].map((node) => node.textContent.trim())`);
                    check(JSON.stringify(numbers) === JSON.stringify([
                        "1013", "3005", "2009", "4001", "1014", "3006", "2010", "4002",
                        "1015", "3007", "2011", "4003", "1016", "3008", "2012", "4004",
                    ]), "example.workspace.final-order-A", "最终队列按 A 的 16 个号", numbers);
                    check(metrics.finalRowsInViewport === 16, "example.workspace.16-rows", "16 行最终队列全部在首屏", metrics.finalRowsInViewport);
                    check(metrics.counts.prefixRules === 0 && metrics.counts.quickSteps === 0, "example.workspace.only-workspace", "工作台不渲染其他视图的附加元素");
                }
                if (view === "intake") {
                    check(metrics.counts.prefixRules === 4 && metrics.counts.flowSteps === 3 && metrics.counts.statusTally === 6,
                        "example.intake.reference-elements",
                        "取号页含 4 条号段口径、3 步到场流转与 6 项在院计数",
                        metrics.counts);
                }
                if (view === "control") {
                    check(metrics.counts.quickSteps === 4 && metrics.counts.demoBrief === 4 && metrics.counts.ledgerFacts === 6 && metrics.counts.keyMap === 4,
                        "example.control.reference-elements",
                        "控制台含 4 个快捷快进、4 项示例摘要、6 项实时台账与 4 个快捷键",
                        metrics.counts);
                }
            }
            const current = await getState();
            check(current.revision === state.revision, "layout.read-only", "仅浏览四视图不改变 revision", current.revision);
        });

        await runCase("P5-A-EXAMPLE", "A 示例：确认替换、取消零请求、16 号完整显示", async () => {
            await resetToEmpty();
            let rev = (await getState()).revision;
            await navigate("P5-A", "control");
            await clickButton("#view-control", "载入示例");
            await waitDialog(true);
            let snapshot = await dialogSnapshot();
            check(snapshot.title.includes("载入固定示例"), "example.dialog.title", "示例弹窗标题说明动作", snapshot.title);
            check(snapshot.text.includes("替换") && snapshot.text.includes("取消不会发送"), "example.dialog.explain", "示例弹窗说明替换范围与取消行为", snapshot.text);
            check(snapshot.activeInDialog && snapshot.activeTag === "BUTTON", "example.dialog.initial-focus", "确认弹窗打开时焦点在弹窗内", snapshot);
            await clickDialogButton("取消");
            await waitDialog(false);
            await sleep(120);
            check((await getState()).revision === rev, "example.cancel.no-write", "取消载入示例不发送写请求", rev);

            await clickButton("#view-control", "载入示例");
            await waitDialog(true);
            await clickDialogButton("确认载入示例");
            await waitRevision(rev + 1);
            await waitDialog(false);
            const toast = await notice();
            check(toast.kind === "success" && toast.text.includes("已载入示例"), "example.confirm.toast", "确认后显示成功反馈与实际结果", toast);
            let state = await getState();
            check(state.revision === rev + 1, "example.confirm.revision", "确认载入示例只推进一次 revision", state.revision);
            check(state.nextSuffix === 17 && state.visits.length === 16, "example.confirm.fixture", "示例快照为 16 人、nextSuffix=17", { nextSuffix: state.nextSuffix, visits: state.visits.length });
            await openView("workspace");
            await waitFor(`document.querySelectorAll("#final-queue tbody tr").length === 16`, { label: "16 example rows" });
            const numbers = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr .number")].map((node) => node.textContent.trim())`);
            check(JSON.stringify(numbers) === JSON.stringify([
                "1013", "3005", "2009", "4001", "1014", "3006", "2010", "4002",
                "1015", "3007", "2011", "4003", "1016", "3008", "2012", "4004",
            ]), "example.final-order-A", "DOM 中最终队列严格等于验收 A 顺序", numbers);
            const firstTwoStatuses = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr")]
                .slice(0, 2).map((row) => row.querySelector(".tag[data-status]")?.textContent.trim())`);
            check(firstTwoStatuses[0] === "就诊中" && firstTwoStatuses[1] === "准备", "example.first-two-status", "示例首两位为就诊中与准备", firstTwoStatuses);
            const queueCounts = await evaluate(`[...document.querySelectorAll("#source-queues .count")].map((node) => node.textContent.trim())`);
            check(queueCounts.length === 4 && queueCounts.every((item) => item === "4 人"), "example.source-queues", "四类来源队各显示 4 人", queueCounts);
        });

        await runCase("P5-INTAKE-DRAFT", "取号表单模式切换保留草稿并把焦点放回控件", async () => {
            await resetToEmpty();
            await navigate("P5-DRAFT", "intake");
            await setField("#registration-panel input[name='name']", "草稿患者");
            await setField("#registration-panel input[name='birthDate']", "1946-12-21");
            await setField("#registration-panel input[name='plannedAt']", "2026-12-22T09:00");
            await evaluate(`document.querySelector("#registration-panel input[name='name']").focus()`);
            await clickButton("#registration-panel", "已有患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "已有患者"`, { label: "existing tab active" });
            let focusText = await evaluate(`document.activeElement?.textContent?.trim()`);
            check(focusText === "已有患者", "draft.focus.to-toggle", "切换挂号对象后焦点留在新的活动分段", focusText);
            await clickButton("#registration-panel", "新患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "新患者"`, { label: "new tab active" });
            let values = await evaluate(`(() => {
                const root = document.querySelector("#registration-panel");
                return {
                    name: root.querySelector("input[name='name']").value,
                    birthDate: root.querySelector("input[name='birthDate']").value,
                    plannedAt: root.querySelector("input[name='plannedAt']").value,
                    focus: document.activeElement?.textContent?.trim(),
                };
            })()`);
            check(values.name === "草稿患者" && values.birthDate === "1946-12-21" && values.plannedAt === "2026-12-22T09:00",
                "draft.values-retained", "新患者→已有患者→新患者后三项草稿均保留", values);
            check(values.focus === "新患者", "draft.focus.returned", "切回新患者后焦点在新患者按钮", values.focus);
        });

        await runCase("P5-B-REGISTRATION", "B/E/F 统一流水、80 岁、24h 回诊、到场表单与完成预选", async () => {
            await resetToEmpty();
            await navigate("P5-B-REGROW", "intake");
            let state = await getState();
            let rev = state.revision;

            await setField("#registration-panel input[name='name']", "八十回诊");
            await setField("#registration-panel select[name='sex']", "MALE");
            await setField("#registration-panel input[name='birthDate']", "1946-12-21");
            await clickButton("#registration-panel", "挂号取号");
            await waitRevision(rev + 1);
            rev += 1;
            await waitFor(`document.activeElement?.getAttribute("name") === "name"`, { label: "focus returns to name after registration" });
            state = await getState();
            let first = visitByNumber(state, "1001");
            let toast = await notice();
            check(first && first.suffix === 1 && first.status === "PENDING_CHECK_IN" && first.autoPriority && !first.autoReturn,
                "B.first.prefix", "80 岁新患者取后缀 001，前缀 1、自动优先且不自动回诊", first);
            check(toast.kind === "success" && toast.text.includes("1001") && toast.text.includes("已满 80 周岁"),
                "B.first.explain", "挂号反馈显示 1001 与自动优先原因", toast);
            let pendingSnapshot = await evaluate(`({
                count: document.querySelectorAll("#pending-list .mini-card").length,
                text: document.querySelector("#pending-list").innerText,
                focusName: document.activeElement?.getAttribute("name"),
            })`);
            check(pendingSnapshot.count === 1 && pendingSnapshot.text.includes("1001") && pendingSnapshot.focusName === "name",
                "B.first.pending-ui-focus", "挂号后只进待签到，清空表单并把焦点移回姓名", pendingSnapshot);

            await clickAria("#pending-list", "为 1001 签到");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            first = visitByNumber(state, "1001");
            check(first.status === "IN_CONSULTATION" && state.finalOrder.length === 1 && state.finalOrder[0] === first.id
                    && first.actualStartAt === "2026-12-21T08:30:00+08:00",
                "B.first.check-in", "签到后成为最终第 1 位并记录 actualStartAt", first);
            await openView("workspace");
            await clickFinalAction("1001", "完成当前");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            first = visitByNumber(state, "1001");
            check(first.status === "COMPLETED" && first.completedAt === "2026-12-21T08:30:00+08:00" && state.finalOrder.length === 0,
                "B.first.complete", "完成当前后状态已完成且最终队列清空", first);

            await openView("control");
            const auditBeforeAdvance = state.audit.length;
            await clickAria("#clock-bar", "快进 1 分钟（60 秒）");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            first = visitByNumber(state, "1001");
            check(state.clock.now === "2026-12-21T08:31:00+08:00", "F.clock.advance", "快捷快进 +1 分钟只推进虚拟时钟 60 秒", state.clock.now);
            check(state.audit.length === auditBeforeAdvance && first.autoPriority && !first.autoReturn,
                "E.frozen-no-recompute", "调钟不重算已冻结资格、不追加业务审计", { audit: state.audit.length, first });

            await openView("intake");
            await clickButton("#registration-panel", "已有患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "已有患者"`, { label: "existing selected" });
            const firstPatient = patientByName(state, "八十回诊");
            await setField("#registration-panel select[name='patientId']", firstPatient.id);
            await clickButton("#registration-panel", "挂号取号");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            const priorReturn = visitByNumber(state, "2002");
            toast = await notice();
            check(priorReturn && priorReturn.suffix === 2 && priorReturn.autoPriority && priorReturn.autoReturn
                    && priorReturn.category === "PRIORITY_RETURN" && priorReturn.status === "PENDING_CHECK_IN",
                "B.second.priority-return", "80 岁且有 24h 内开始记录，后缀 002 显示 2002", priorReturn);
            check(toast.text.includes("2002") && toast.text.includes("自动优先") && toast.text.includes("自动回诊"),
                "B.second.explain", "再次挂号反馈同时解释自动优先与自动回诊", toast);

            await clickButton("#registration-panel", "新患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "新患者"`, { label: "new selected" });
            await setField("#registration-panel input[name='name']", "普通回诊");
            await setField("#registration-panel input[name='birthDate']", "1990-01-01");
            await clickButton("#registration-panel", "挂号取号");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            let ordinary = visitByNumber(state, "3003");
            toast = await notice();
            check(ordinary && !ordinary.autoPriority && !ordinary.autoReturn && toast.text.includes("未触发自动优先"),
                "B.third.ordinary", "普通新患者后缀 003 显示 3003，反馈未触发自动标记", { visit: ordinary, toast });

            await clickAria("#pending-list", "为 3003 签到");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            ordinary = visitByNumber(state, "3003");
            check(ordinary.status === "IN_CONSULTATION" && ordinary.actualStartAt === "2026-12-21T08:31:00+08:00",
                "F.actual-start-at", "普通患者签到成为首位，actualStartAt 用当前虚拟时刻", ordinary);
            await openView("workspace");
            await clickFinalAction("3003", "完成当前");
            await waitRevision(rev + 1);
            rev += 1;
            await openView("control");
            await clickAria("#clock-bar", "快进 1 分钟（60 秒）");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            check(state.clock.now === "2026-12-21T08:32:00+08:00", "F.clock.second-advance", "第二次快进后时钟到 08:32:00", state.clock.now);

            await openView("intake");
            await clickButton("#registration-panel", "已有患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "已有患者"`, { label: "existing selected again" });
            const ordinaryPatient = patientByName(state, "普通回诊");
            await setField("#registration-panel select[name='patientId']", ordinaryPatient.id);
            await clickButton("#registration-panel", "挂号取号");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            const ordinaryReturn = visitByNumber(state, "4004");
            toast = await notice();
            check(ordinaryReturn && ordinaryReturn.suffix === 4 && !ordinaryReturn.autoPriority && ordinaryReturn.autoReturn
                    && ordinaryReturn.category === "STANDARD_RETURN",
                "F.return-within-window", "普通患者 24h 内再次挂号取后缀 004、显示 4004（回）", ordinaryReturn);
            check(toast.text.includes("4004") && toast.text.includes("自动回诊") && !toast.text.includes("已满 80 周岁"),
                "F.return-explain", "回诊反馈只解释 24h 开始记录，不误报 80 岁", toast);

            await clickButton("#registration-panel", "新患者");
            await waitFor(`document.querySelector("#registration-panel .segment.is-active")?.textContent.trim() === "新患者"`, { label: "new selected again" });
            await setField("#registration-panel input[name='name']", "普通初诊");
            await setField("#registration-panel input[name='birthDate']", "1990-01-01");
            await clickButton("#registration-panel", "挂号取号");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            const ordinaryFirst = visitByNumber(state, "3005");
            check(ordinaryFirst && ordinaryFirst.suffix === 5 && !ordinaryFirst.autoPriority && !ordinaryFirst.autoReturn,
                "B.fourth.standard-first", "第五个后缀 005 给普通初诊，显示 3005", ordinaryFirst);
            check(state.nextSuffix === 6 && state.patients.length === 3 && state.visits.length === 5 && state.audit.length === 9,
                "B.shared-counter", "五次登记共用 001–005，nextSuffix=6，审计 9 条", { nextSuffix: state.nextSuffix, patients: state.patients.length, visits: state.visits.length, audit: state.audit.length });
            const intakeSnapshot = await evaluate(`({
                pendingCards: document.querySelectorAll("#pending-list .mini-card").length,
                completedCards: document.querySelectorAll("#completed-panel .mini-card").length,
                pendingCount: document.querySelector("#pending-count").textContent.trim(),
                completedCount: document.querySelector("#completed-count").textContent.trim(),
            })`);
            check(intakeSnapshot.pendingCards === 3 && intakeSnapshot.completedCards === 2
                    && intakeSnapshot.pendingCount === "3 人" && intakeSnapshot.completedCount === "2 人",
                "B.intake-cards", "待签到 3 张、已完成 2 张，计数与快照一致", intakeSnapshot);
            const metrics = await layoutMetrics();
            report.layout["filled-intake-1440x900"] = metrics;
            await captureScreenshot("p5-intake-filled-1440x900.png");
            check(metrics.bottomGap <= 24 && !metrics.verticalPageOverflow && !metrics.horizontalOverflow,
                "B.intake-filled-layout", "待签到/已完成非空时取号页仍占满一屏且不溢出", { bottomGap: metrics.bottomGap, overflow: metrics.internalOverflow.length });

            const completedVisitId = await evaluate(`document.querySelector("#completed-panel .mini-card")?.dataset.visitId`);
            const completedVisit = state.visits.find((visit) => visit.id === completedVisitId);
            const revisionBeforeSelect = state.revision;
            await clickButton("#completed-panel", "再次挂号（仅预选）");
            await sleep(160);
            const afterSelect = await evaluate(`({
                mode: document.querySelector("#registration-panel .segment.is-active")?.textContent.trim(),
                patientId: document.querySelector("#registration-panel select[name='patientId']")?.value,
                focusName: document.activeElement?.getAttribute("name"),
                notice: document.querySelector("#notice").textContent,
            })`);
            check((await getState()).revision === revisionBeforeSelect, "J.preselect.no-write", "再次挂号仅预选，不提交新挂号也不改 revision");
            check(afterSelect.mode === "已有患者" && afterSelect.patientId === completedVisit.patientId
                    && afterSelect.focusName === "patientId" && afterSelect.notice.includes("才会提交"),
                "J.preselect.form", "预选切到已有患者并选中该患者，焦点到下拉，提示说明尚需确认", afterSelect);
        });

        await runCase("P5-C-FOUR-BEAT", "C 四拍缺类：普 X,Y + 优回 A,B 显示 X→A→Y→B", async () => {
            let state = await resetToEmpty();
            const registerApi = async (name, birthDate = "1990-01-01") => {
                state = await mutate("/api/registrations", "POST", {
                    newPatient: { name, sex: "UNSPECIFIED", birthDate },
                });
                return state.visits.at(-1);
            };
            const checkInApi = async (visitId) => {
                state = await mutate(`/api/visits/${visitId}/check-in`, "POST");
            };
            const priorityReturns = [];
            for (const name of ["回诊甲", "回诊乙"]) {
                const firstVisit = await registerApi(name, "1946-12-21");
                await checkInApi(firstVisit.id);
                state = await mutate(`/api/visits/${firstVisit.id}/complete`, "POST");
                state = await mutate("/api/clock/advance", "POST", { seconds: 60 });
                const patient = patientByName(state, name);
                state = await mutate("/api/registrations", "POST", { patientId: patient.id });
                priorityReturns.push(state.visits.at(-1));
            }
            const x = await registerApi("普通甲");
            const y = await registerApi("普通乙");
            check(priorityReturns.length === 2 && priorityReturns.every((visit) =>
                visit.autoPriority && visit.autoReturn && visit.status === "PENDING_CHECK_IN"
                    && visit.category === "PRIORITY_RETURN"),
                "C.fixture.priority-return", "回诊甲/乙均持有已冻结的优先+回诊资格并待签到", priorityReturns);
            check([x, y].every((visit) => visit.category === "STANDARD_FIRST" && visit.status === "PENDING_CHECK_IN"),
                "C.fixture.standard-first", "普通甲/乙均为待签到的普通初诊", [x, y]);
            await checkInApi(x.id);
            await checkInApi(priorityReturns[0].id);
            await checkInApi(y.id);
            await checkInApi(priorityReturns[1].id);
            const expectedIds = [x.id, priorityReturns[0].id, y.id, priorityReturns[1].id];
            const nameOf = (visitId) => state.visits.find((visit) => visit.id === visitId)?.patientId;
            const patients = new Map(state.patients.map((patient) => [patient.id, patient.name]));
            const orderNames = state.finalOrder.map((visitId) => patients.get(nameOf(visitId)));
            check(JSON.stringify(state.finalOrder) === JSON.stringify(expectedIds)
                    && JSON.stringify(orderNames) === JSON.stringify(["普通甲", "回诊甲", "普通乙", "回诊乙"]),
                "C.final-order", "四次签到后最终顺序为 X(普)→A(优回)→Y(普)→B(优回)", orderNames);
            check(state.visits.find((visit) => visit.id === expectedIds[0]).status === "IN_CONSULTATION"
                    && state.visits.find((visit) => visit.id === expectedIds[1]).status === "READY"
                    && state.visits.find((visit) => visit.id === expectedIds[2]).status === "WAITING"
                    && state.visits.find((visit) => visit.id === expectedIds[3]).status === "WAITING",
                "C.statuses", "四拍顺序映射为就诊中/准备/等候/等候", state.finalOrder.map((visitId) => state.visits.find((visit) => visit.id === visitId).status));
            await navigate("P5-C", "workspace");
            const domNames = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr")].map((row) => row.children[2].textContent.trim())`);
            check(JSON.stringify(domNames) === JSON.stringify(["普通甲", "回诊甲", "普通乙", "回诊乙"]),
                "C.dom", "真实浏览器最终队列表格显示 X→A→Y→B", domNames);
        });

        await runCase("P5-D-G-H-ACTIONS", "D/E/G/H 工作台操作、人工覆盖可见性、原因与焦点回退", async () => {
            await resetToExample();
            await navigate("P5-ACTIONS", "workspace");
            let state = await getState();
            let rev = state.revision;
            const original4001 = visitByNumber(state, "4001");

            await clickFinalAction("4001", "挂起");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            let visit = state.visits.find((item) => item.id === original4001.id);
            check(visit.status === "SUSPENDED" && visit.displayNumber === "4001"
                    && !state.finalOrder.includes(visit.id)
                    && Object.values(state.queues).every((queue) => !queue.includes(visit.id)),
                "H.hold.moves-out", "挂起后移出最终队列和类别队，保留号与资格", visit);
            const suspendedUi = await evaluate(`({
                rows: document.querySelectorAll("#final-queue tbody tr").length,
                recall: document.querySelector("#suspended-panel button[aria-label='召回 4001']")?.textContent.trim(),
                active: document.activeElement?.getAttribute("aria-label"),
            })`);
            check(suspendedUi.rows === 15 && suspendedUi.recall === "召回", "H.hold.dom", "挂起后列表 15 行、已挂起区出现召回", suspendedUi);
            check(suspendedUi.active === "召回 4001", "H.hold.focus", "挂起后焦点从消失的行移到同就诊的召回按钮", suspendedUi.active);

            await clickAria("#suspended-panel", "召回 4001");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            visit = state.visits.find((item) => item.id === original4001.id);
            check(visit.status === "WAITING" && visit.displayNumber === "4001"
                    && state.finalOrder.includes(visit.id)
                    && queuePosition(state, visit.category, visit.id) === state.queues[visit.category].length - 1,
                "H.recall.tail", "召回回到原类别当前队尾，原号与类别不变", visit);
            check(state.audit.at(-1).action === "RECALL", "H.recall.audit", "召回追加一条 RECALL 审计", state.audit.at(-1));

            await clickFinalAction("4001", "升为优先");
            await waitDialog(true);
            let dialog = await dialogSnapshot();
            check(dialog.title.includes("将 4001 升为优先") && dialog.activeInDialog && dialog.activeTag === "TEXTAREA",
                "D.reason-dialog", "改优先弹窗说明对象并把焦点放在必填原因", dialog);
            await clickDialogButton("确认升为优先");
            await sleep(120);
            dialog = await dialogSnapshot();
            check(dialog.open && !dialog.errorHidden && dialog.errorText.includes("非空"), "D.reason.required", "空原因原地提示且不关闭弹窗", dialog);
            check((await getState()).revision === rev, "D.reason.required.no-write", "空原因不发送写请求、不改 revision", rev);
            await fillDialog("教学演示：升为优先");
            await clickDialogButton("确认升为优先");
            await waitRevision(rev + 1);
            rev += 1;
            await waitDialog(false);
            state = await getState();
            visit = state.visits.find((item) => item.id === original4001.id);
            const raiseAudit = state.audit.at(-1);
            check(visit.displayNumber === "2001" && visit.category === "PRIORITY_RETURN"
                    && visit.manualPriorityOverride === true && visit.effectivePriority === true && visit.autoReturn === true,
                "D.raise.prefix-and-override", "4001 升级为 2001，只换前缀并写人工覆盖，自动回诊保留", visit);
            check(queuePosition(state, "PRIORITY_RETURN", visit.id) === state.queues.PRIORITY_RETURN.length - 1,
                "D.raise.tail", "升级者接优先回诊队尾", state.queues.PRIORITY_RETURN);
            check(raiseAudit.action === "CHANGE_PRIORITY" && raiseAudit.reason === "教学演示：升为优先"
                    && raiseAudit.displayNumberBefore === "4001" && raiseAudit.displayNumberAfter === "2001"
                    && raiseAudit.queueBefore === "STANDARD_RETURN" && raiseAudit.queueAfter === "PRIORITY_RETURN",
                "D.raise.audit", "改级审计含原因、前后号与前后队列", raiseAudit);
            const overrideUi = await evaluate(`(() => {
                const row = [...document.querySelectorAll("#final-queue tbody tr")]
                    .find((item) => item.querySelector(".number")?.textContent.trim() === "2001");
                return {
                    manual: row?.querySelector(".manual-flag")?.textContent ?? null,
                    labels: row ? [...row.querySelectorAll("button")].map((button) => button.getAttribute("aria-label")) : [],
                    focusInRow: Boolean(document.activeElement?.closest("[data-visit-id]")),
                };
            })()`);
            check(overrideUi.manual === "人工" && overrideUi.labels.includes("将 2001 示例患者01 降为普通")
                    && overrideUi.labels.includes("恢复 2001 示例患者01 的自动优先") && overrideUi.focusInRow,
                "D.raise.dom-visible-override", "工作台持续标出人工覆盖，行按钮可访问名称含号与姓名，焦点留在该行", overrideUi);
            await captureScreenshot("p5-workspace-override-1440x900.png");

            await clickFinalAction("2001", "恢复自动");
            await waitDialog(true);
            await fillDialog("教学演示：撤销人工优先");
            await clickDialogButton("确认恢复自动");
            await waitRevision(rev + 1);
            rev += 1;
            await waitDialog(false);
            state = await getState();
            visit = state.visits.find((item) => item.id === original4001.id);
            check(visit.displayNumber === "4001" && visit.category === "STANDARD_RETURN"
                    && visit.manualPriorityOverride === null && !visit.effectivePriority && visit.autoReturn === true,
                "D.restore.moves-back", "恢复自动清空覆盖并回到 4001（普通回诊），未重算自动回诊", visit);
            check(state.audit.at(-1).action === "RESTORE_AUTO" && state.audit.at(-1).reason === "教学演示：撤销人工优先",
                "D.restore.audit", "恢复自动审计保留原因", state.audit.at(-1));

            const naturalPriority = visitByNumber(state, "2009");
            await clickFinalAction("2009", "降为普通");
            await waitDialog(true);
            await fillDialog("教学演示：人工降级");
            await clickDialogButton("确认降为普通");
            await waitRevision(rev + 1);
            rev += 1;
            await waitDialog(false);
            state = await getState();
            visit = state.visits.find((item) => item.id === naturalPriority.id);
            check(visit.displayNumber === "4009" && visit.category === "STANDARD_RETURN"
                    && visit.manualPriorityOverride === false && !visit.effectivePriority && visit.autoPriority && visit.autoReturn,
                "E.manual-downgrade", "自然优先者 2009 可被人工降为 4009，自动资格事实未改", visit);
            check(queuePosition(state, "STANDARD_RETURN", visit.id) === state.queues.STANDARD_RETURN.length - 1,
                "E.manual-downgrade.tail", "降级者接普通回诊队尾", state.queues.STANDARD_RETURN);

            await clickFinalAction("4009", "恢复自动");
            await waitDialog(true);
            await fillDialog("教学演示：恢复自然优先");
            await clickDialogButton("确认恢复自动");
            await waitRevision(rev + 1);
            rev += 1;
            await waitDialog(false);
            state = await getState();
            visit = state.visits.find((item) => item.id === naturalPriority.id);
            check(visit.displayNumber === "2009" && visit.category === "PRIORITY_RETURN"
                    && visit.manualPriorityOverride === null && visit.effectivePriority,
                "E.restore-natural-priority", "人工降级后恢复自动，实际优先改变，回到 2009", visit);
            check(queuePosition(state, "PRIORITY_RETURN", visit.id) === state.queues.PRIORITY_RETURN.length - 1
                    && state.audit.at(-1).action === "RESTORE_AUTO",
                "E.restore-natural-priority.tail", "恢复自动回优先回诊队尾并追加 RESTORE_AUTO 审计", state.audit.at(-1));
            const focusWhere = await evaluate(`document.activeElement?.closest("[data-visit-id]")?.dataset.visitId ?? null`);
            check(focusWhere === visit.id, "E.restore.focus", "恢复自动后键盘焦点仍在同一就诊行", focusWhere);
        });

        await runCase("P5-G-COMPLETE-FREEZE", "G 完成滑窗与新签到高优先不改冻结前两位", async () => {
            await resetToExample();
            let state = await getState();
            let rev = state.revision;
            await navigate("P5-G", "workspace");
            const oldSecond = state.finalOrder[1];
            const oldThird = state.finalOrder[2];
            await clickFinalAction("1013", "完成当前");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            let completed = visitByNumber(state, "1013");
            let second = state.visits.find((item) => item.id === oldSecond);
            let third = state.visits.find((item) => item.id === oldThird);
            check(completed.status === "COMPLETED" && second.status === "IN_CONSULTATION" && third.status === "READY",
                "G.complete.statuses", "完成 1013 后旧 2、3 位成为就诊中与准备", { completed: completed.status, second: second.status, third: third.status });
            check(state.finalOrder[0] === oldSecond && state.finalOrder[1] === oldThird
                    && !state.finalOrder.includes(completed.id) && state.audit.at(-1).action === "COMPLETE",
                "G.complete.window", "旧第 2、3 位直接组成新冻结窗口并追加 COMPLETE 审计", state.finalOrder.slice(0, 4));
            const firstTwoDom = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr")].slice(0, 3).map((row) => ({
                number: row.querySelector(".number")?.textContent.trim(),
                status: row.querySelector(".tag[data-status]")?.textContent.trim(),
            }))`);
            check(firstTwoDom[0].number === "3005" && firstTwoDom[0].status === "就诊中"
                    && firstTwoDom[1].number === "2009" && firstTwoDom[1].status === "准备",
                "G.complete.dom", "DOM 第 1、2 行同步为 3005 就诊中、2009 准备", firstTwoDom);

            state = await resetToEmpty();
            const registerApi = async (name, birthDate) => {
                state = await mutate("/api/registrations", "POST", {
                    newPatient: { name, sex: "UNSPECIFIED", birthDate },
                });
                return state.visits.at(-1);
            };
            const checkInApi = async (visitId) => {
                state = await mutate(`/api/visits/${visitId}/check-in`, "POST");
            };
            const a = await registerApi("冻结甲", "1990-01-01");
            await checkInApi(a.id);
            const b = await registerApi("冻结乙", "1990-01-01");
            await checkInApi(b.id);
            const p = await registerApi("冻结优先丙", "1946-12-21");
            await checkInApi(p.id);
            const beforeComplete = state.finalOrder;
            check(beforeComplete.length === 3 && beforeComplete[0] === a.id && beforeComplete[1] === b.id && beforeComplete[2] === p.id,
                "G.new-high-priority.check-in", "已有两位冻结时新签到优先者只能排到其后", beforeComplete);
            check(state.visits.find((item) => item.id === a.id).status === "IN_CONSULTATION"
                    && state.visits.find((item) => item.id === b.id).status === "READY"
                    && state.visits.find((item) => item.id === p.id).status === "WAITING",
                "G.new-high-priority.freeze", "新签到高优先不改变前两位的状态和相对顺序", beforeComplete);
            await navigate("P5-G-FREEZE", "workspace");
            rev = state.revision;
            const domBefore = await evaluate(`[...document.querySelectorAll("#final-queue tbody tr")].map((row) => row.querySelector(".number")?.textContent.trim())`);
            check(JSON.stringify(domBefore) === JSON.stringify(["3001", "3002", "1003"]), "G.freeze.dom", "自定义冻结队列 DOM 为 3001、3002、1003", domBefore);
            await clickFinalAction("3001", "完成当前");
            await waitRevision(rev + 1);
            state = await getState();
            check(state.finalOrder[0] === b.id && state.finalOrder[1] === p.id
                    && state.visits.find((item) => item.id === b.id).status === "IN_CONSULTATION"
                    && state.visits.find((item) => item.id === p.id).status === "READY",
                "G.freeze.complete", "完成冻结甲后乙升为就诊中，原第三位优先丙成为准备", state.finalOrder);
        });

        await runCase("P5-CONTROL-J", "控制台设钟/回拨/快进/操作员/重置与只读约束", async () => {
            await resetToExample();
            let state = await getState();
            let rev = state.revision;
            const orderBefore = JSON.stringify(state.finalOrder);
            const queuesBefore = JSON.stringify(state.queues);
            const eligibilityBefore = JSON.stringify(state.visits.map((visit) => [
                visit.id, visit.autoPriority, visit.autoReturn, visit.manualPriorityOverride, visit.actualStartAt,
            ]));
            const auditBefore = state.audit.length;
            await navigate("P5-CONTROL", "control");

            await setField("#clock-bar input[name='now']", "2026-12-21T09:15:00");
            await clickButton("#clock-bar", "设置虚拟时钟");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            check(state.clock.now === "2026-12-21T09:15:00+08:00", "control.clock.set", "设置虚拟时钟为 09:15:00 并规范为上海偏移", state.clock.now);
            check(state.audit.length === auditBefore && JSON.stringify(state.finalOrder) === orderBefore && JSON.stringify(state.queues) === queuesBefore
                    && JSON.stringify(state.visits.map((visit) => [
                        visit.id, visit.autoPriority, visit.autoReturn, visit.manualPriorityOverride, visit.actualStartAt,
                    ])) === eligibilityBefore,
                "control.clock.no-recompute", "设钟不追加业务审计、不重算资格、不改变最终队列或四队", { audit: state.audit.length });
            let clockUi = await evaluate(`({
                time: document.querySelector("#clock-bar .clock-time")?.innerText.replace(/\\s+/g, " ").trim(),
                dateTime: document.querySelector("#clock-bar .clock-time")?.getAttribute("datetime"),
                weekday: [...document.querySelectorAll("#clock-bar .clock-facts dd")].map((node) => node.textContent.trim()),
                ledgerNow: document.querySelector("#control-ledger")?.innerText,
            })`);
            check(clockUi.dateTime === "2026-12-21T09:15:00+08:00" && clockUi.time.includes("09:15:00")
                    && clockUi.weekday.includes("周一") && clockUi.ledgerNow.includes("1013"),
                "control.clock.ui", "时钟控件与右侧当前台账同步显示新时刻、星期和当前首位", clockUi);

            await setField("#clock-bar input[name='now']", "2026-12-21T08:00:00");
            await clickButton("#clock-bar", "设置虚拟时钟");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            check(state.clock.now === "2026-12-21T08:00:00+08:00", "control.clock.set-backwards", "接口与 UI 允许把虚拟时钟回拨到 08:00", state.clock.now);
            check(state.audit.length === auditBefore && JSON.stringify(state.finalOrder) === orderBefore, "control.clock.set-backwards.no-recompute", "回拨不重算或追加业务审计");

            await setField("#clock-bar input[name='seconds']", "0");
            await clickButton("#clock-bar", "快进虚拟时钟");
            await sleep(180);
            let validation = await evaluate(`document.querySelector("#clock-bar input[name='seconds']").validationMessage`);
            check((await getState()).revision === rev && state.clock.now === (await getState()).clock.now && validation.length > 0,
                "control.advance.zero-validation", "快进 0 秒被浏览器约束拦截，有可读校验消息且 revision 不变", validation);

            await setField("#clock-bar input[name='seconds']", "60");
            await clickButton("#clock-bar", "快进虚拟时钟");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            check(state.clock.now === "2026-12-21T08:01:00+08:00" && state.audit.length === auditBefore,
                "control.advance.form", "表单快进 60 秒生效且不追加业务审计", state.clock.now);

            await setField("#clock-bar input[name='operatorName']", "   ");
            await clickButton("#clock-bar", "更新操作员");
            await sleep(180);
            validation = await evaluate(`document.querySelector("#clock-bar input[name='operatorName']").validationMessage`);
            check((await getState()).revision === rev && validation.includes("操作员"), "control.operator.blank-validation", "纯空白操作员被拦截并给出中文校验消息", validation);

            await setField("#clock-bar input[name='operatorName']", "质控员");
            await clickButton("#clock-bar", "更新操作员");
            await waitRevision(rev + 1);
            rev += 1;
            state = await getState();
            check(state.operator === "质控员" && state.audit.length === auditBefore, "control.operator.update", "更新操作员标签成功且不追加业务审计", state.operator);
            const operatorUi = await evaluate(`({
                top: document.querySelector("#top-operator")?.textContent,
                input: document.querySelector("#clock-bar input[name='operatorName']")?.value,
                ledger: document.querySelector("#control-ledger")?.innerText,
            })`);
            check(operatorUi.top === "质控员" && operatorUi.input === "质控员" && operatorUi.ledger.includes("审计记录") && operatorUi.ledger.includes("0"),
                "control.operator.ui", "顶栏、表单和当前台账显示同一操作员/审计快照", operatorUi);
            await captureScreenshot("p5-control-after-actions-1440x900.png");

            const resetBase = state.revision;
            await clickButton("#view-control", "重置演示");
            await waitDialog(true);
            let dialog = await dialogSnapshot();
            check(dialog.title.includes("重置演示数据") && dialog.text.includes("revision 不回退") && dialog.text.includes("取消不会发送"),
                "J.reset.dialog", "重置弹窗解释清空范围、版本不回退与取消行为", dialog);
            await clickDialogButton("取消");
            await waitDialog(false);
            await sleep(120);
            check((await getState()).revision === resetBase, "J.reset.cancel", "取消重置不发送请求、不改 revision", resetBase);

            await clickButton("#view-control", "重置演示");
            await waitDialog(true);
            await clickDialogButton("确认重置");
            await waitRevision(resetBase + 1);
            await waitDialog(false);
            state = await getState();
            check(state.revision === resetBase + 1 && state.patients.length === 0 && state.visits.length === 0
                    && state.audit.length === 0 && state.nextSuffix === 1
                    && state.clock.now === "2026-12-21T08:30:00+08:00" && state.operator === "演示操作员",
                "J.reset.confirm", "确认重置清空业务到初态并恢复默认钟/操作员/后缀，但 revision 不回退", state);
            const emptyUi = await evaluate(`({
                topClock: document.querySelector("#top-clock").textContent,
                topOperator: document.querySelector("#top-operator").textContent,
                ledger: document.querySelector("#control-ledger").innerText,
                demo: document.querySelector("#demo-controls").innerText,
            })`);
            check(emptyUi.topClock.includes("2026-12-21 08:30:00") && emptyUi.topOperator === "演示操作员"
                    && emptyUi.ledger.includes("当前没有人正在就诊") && emptyUi.demo.includes("当前没有业务记录"),
                "J.reset.ui", "重置后控制台直接重绘为零状态台账与当前影响说明", emptyUi);
            await openView("workspace");
            const emptyWorkspace = await evaluate(`document.querySelector("#final-queue").innerText`);
            check(emptyWorkspace.includes("最终队列为空") && emptyWorkspace.includes("签到才会进入类别队"),
                "J.reset.workspace", "重置后工作台显示带下一步指引的空态", emptyWorkspace);
        });

        await runCase("P5-NAV-AND-DIALOG", "四视图导航、历史、数字键、弹窗焦点与 Esc 取消", async () => {
            await resetToExample();
            const before = await getState();
            await navigate("P5-NAV", "workspace");
            await openView("intake");
            check((await evaluate(`location.hash`)) === "#intake", "nav.hash.intake", "点击标签进入 #intake", await evaluate(`location.hash`));
            await evaluate(`history.back(); true`);
            await waitFor(`document.querySelector("#view-workspace")?.hidden === false && location.hash === "#workspace"`, { label: "history back to workspace" });
            check(true, "nav.history.back", "浏览器后退恢复工作台");
            await openView("audit");
            await openView("control");
            await evaluate(`history.back(); true`);
            await waitFor(`document.querySelector("#view-audit")?.hidden === false && location.hash === "#audit"`, { label: "history back to audit" });
            check(true, "nav.history.forward-back", "审计→控制台→后退恢复审计");

            await evaluate(`document.activeElement?.blur(); true`);
            await pressKey("2", { code: "Digit2", windowsVirtualKeyCode: 50 });
            await waitFor(`document.querySelector("#view-intake")?.hidden === false`, { label: "shortcut 2 to intake" });
            check((await evaluate(`location.hash`)) === "#intake", "nav.key.2", "数字键 2 切换到取号与到场");
            await evaluate(`document.querySelector("#registration-panel input[name='name']").focus(); true`);
            await pressKey("3", { code: "Digit3", windowsVirtualKeyCode: 51 });
            await sleep(120);
            check((await evaluate(`document.querySelector("#view-intake")?.hidden === false && location.hash === "#intake"`)),
                "nav.key.input-guard", "输入框有焦点时数字 3 不切换视图");
            await evaluate(`document.activeElement?.blur(); true`);
            await pressKey("4", { code: "Digit4", windowsVirtualKeyCode: 52 });
            await waitFor(`document.querySelector("#view-control")?.hidden === false`, { label: "shortcut 4 to control" });
            check(true, "nav.key.4", "数字键 4 切换到控制台");

            await clickButton("#view-control", "载入示例");
            await waitDialog(true);
            let dialog = await dialogSnapshot();
            check(dialog.activeInDialog && dialog.activeTag === "BUTTON", "dialog.confirm.focus", "确认类弹窗初始焦点在取消按钮", dialog);
            let stayedInside = true;
            for (let index = 0; index < 5; index += 1) {
                await pressKey("Tab", { code: "Tab", windowsVirtualKeyCode: 9 });
                const inside = await evaluate(`document.querySelector("#dialog")?.contains(document.activeElement) === true`);
                stayedInside = stayedInside && inside;
            }
            check(stayedInside, "dialog.confirm.focus-trap", "连续 Tab 时焦点保持在模态弹窗内");
            await pressKey("1", { code: "Digit1", windowsVirtualKeyCode: 49 });
            await sleep(100);
            check((await evaluate(`document.querySelector("#view-control")?.hidden === false && document.querySelector("#dialog")?.open === true`)),
                "dialog.shortcut-guard", "弹窗打开时数字键 1 不切换底层视图");
            await pressKey("Escape", { code: "Escape", windowsVirtualKeyCode: 27 });
            await waitDialog(false);
            await sleep(120);
            check((await getState()).revision === before.revision, "dialog.escape.no-write", "Esc 取消示例弹窗不改状态");
            const focusReturned = await evaluate(`document.activeElement?.textContent?.trim()`);
            check(focusReturned === "载入示例", "dialog.focus-return", "Esc 关闭确认弹窗后焦点回到触发按钮", focusReturned);

            await evaluate(`location.hash = "#not-a-view"; true`);
            await waitFor(`document.querySelector("#view-workspace")?.hidden === false && document.querySelector(".nav-tab[data-view='workspace']")?.getAttribute("aria-current") === "page"`,
                { label: "unknown hash falls back to workspace" });
            check(true, "nav.hash.unknown", "未知 hash 回落工作台并把 aria-current 指向工作台");
        });

        await runCase("P5-RESYNC-CONFLICT", "过期 revision：409 后自动重读最新快照并可继续操作", async () => {
            await resetToExample();
            await navigate("P5-RESYNC", "workspace");
            let state = await getState();
            const oldRevision = state.revision;
            const target = visitByNumber(state, "4001");
            state = await mutate(`/api/visits/${target.id}/priority`, "POST", {
                priority: true,
                reason: "其他标签页人工升级",
            });
            const latestRevision = state.revision;
            check(latestRevision === oldRevision + 1, "resync.setup", "测试前置：另一写入方把 revision 推进 1", latestRevision);
            await clickFinalAction("4001", "挂起");
            await waitRevision(latestRevision);
            const toast = await notice();
            check(toast.kind === "error" && toast.text.includes("REVISION_CONFLICT") && toast.text.includes("已重新同步")
                    && toast.text.includes(String(latestRevision)),
                "resync.toast", "冲突提示说明版本过期且已重读到最新 revision", toast);
            const afterConflict = await evaluate(`({
                has2001: [...document.querySelectorAll("#final-queue tbody tr .number")].some((node) => node.textContent.trim() === "2001"),
                has4001: [...document.querySelectorAll("#final-queue tbody tr .number")].some((node) => node.textContent.trim() === "4001"),
                manual: [...document.querySelectorAll("#final-queue tbody tr")]
                    .find((row) => row.querySelector(".number")?.textContent.trim() === "2001")?.querySelector(".manual-flag")?.textContent,
            })`);
            check(afterConflict.has2001 && !afterConflict.has4001 && afterConflict.manual === "人工",
                "resync.dom", "409 后页面重绘为最新 2001 人工覆盖状态，不再停留在过期 4001", afterConflict);
            check((await getState()).revision === latestRevision, "resync.no-retry-write", "自动重同步不擅自重试或重复写入", latestRevision);
            await clickFinalAction("2001", "挂起");
            await waitRevision(latestRevision + 1);
            const recovered = await getState();
            check(visitByNumber(recovered, "2001").status === "SUSPENDED", "resync.retry-succeeds", "确认最新界面后重试成功，2001 已挂起");
        });

        await runCase("P5-A11Y", "四视图语义、可访问名称、对比度、目标尺寸、键盘焦点与减少动态效果", async () => {
            await resetToExample();
            await navigate("P5-A11Y", "workspace");
            for (const view of ["workspace", "intake", "audit", "control"]) {
                await openView(view);
                const basics = await evaluate(`(${pageAuditBasics.toString()})()`);
                const contrast = await evaluate(`(${pageContrastAudit.toString()})()`);
                const ax = await axAudit();
                report.layout[`a11y-${view}`] = { basics, contrast, ax };
                check(basics.lang === "zh-CN" && basics.title.includes("门诊排队台"), `a11y.${view}.document`, "文档声明中文与产品标题", basics.title);
                check(basics.activeView === view && basics.hiddenViewCount === 3 && basics.activeNav.length === 1 && basics.activeNav[0] === view,
                    `a11y.${view}.visibility`, "仅当前视图可见且一个导航项 aria-current=page", { activeView: basics.activeView, activeNav: basics.activeNav, hidden: basics.hiddenViewCount });
                check(basics.headingCounts.h1 === 1, `a11y.${view}.h1`, "每个活动视图恰有一个 h1", basics.headingCounts);
                check(basics.hasMainLandmark && basics.hasNavLandmark && basics.skipLinkTarget === "#main",
                    `a11y.${view}.landmarks`, "存在 main/nav 地标与指向 main 的跳转链接", basics);
                check(basics.nameless.length === 0, `a11y.${view}.names`, "所有可见交互控件有可访问名称", basics.nameless);
                check(basics.duplicates.length === 0, `a11y.${view}.ids`, "文档内无重复 id", basics.duplicates);
                check(basics.tinyTargets.length === 0, `a11y.${view}.targets`, "可见交互目标均不小于 24×24 CSS px", basics.tinyTargets);
                check(basics.fragmentLinksMissingTarget.length === 0, `a11y.${view}.fragment-links`, "页内 hash 链接均有真实目标", basics.fragmentLinksMissingTarget);
                check(basics.liveNotice === "polite", `a11y.${view}.live`, "通知区域保留 polite live region", basics.liveNotice);
                check(ax.nameless.length === 0, `a11y.${view}.ax-names`, "Chrome AX 树中可见交互节点均有名称", ax.nameless);
                check(contrast.length === 0, `a11y.${view}.contrast`, "可见文本计算对比度达到 WCAG AA", contrast.slice(0, 12));
            }

            await openView("workspace");
            await evaluate(`document.activeElement?.blur(); window.scrollTo(0, 0); true`);
            await pressKey("Tab", { code: "Tab", windowsVirtualKeyCode: 9 });
            await sleep(60);
            let focus = await evaluate(`(() => {
                const node = document.activeElement;
                const rect = node.getBoundingClientRect();
                const style = getComputedStyle(node);
                return {
                    cls: node.className,
                    text: node.textContent.trim(),
                    top: rect.top,
                    bottom: rect.bottom,
                    outlineStyle: style.outlineStyle,
                    outlineWidth: parseFloat(style.outlineWidth),
                };
            })()`);
            check(focus.cls.includes("skip-link") && focus.top >= 0 && focus.outlineStyle !== "none" && focus.outlineWidth >= 2,
                "a11y.skip-link.focus-visible", "第一次 Tab 到跳到主要内容链接，链接可见且有清晰焦点轮廓", focus);
            const focusTrail = [];
            for (let index = 0; index < 4; index += 1) {
                await pressKey("Tab", { code: "Tab", windowsVirtualKeyCode: 9 });
                focusTrail.push(await evaluate(`(() => {
                    const node = document.activeElement;
                    const style = getComputedStyle(node);
                    return {
                        tag: node.tagName,
                        text: node.textContent.trim().replace(/\\s+/g, " ").slice(0, 36),
                        outlineStyle: style.outlineStyle,
                        outlineWidth: parseFloat(style.outlineWidth),
                    };
                })()`));
            }
            check(focusTrail.every((item) => item.outlineStyle !== "none" && item.outlineWidth >= 2),
                "a11y.tab.focus-visible", "顺序 Tab 经过品牌/四个主视图时均有可见焦点", focusTrail);

            await clickFinalAction("4001", "升为优先");
            await waitDialog(true);
            const dialogFocus = await evaluate(`({
                tag: document.activeElement?.tagName,
                inside: document.querySelector("#dialog").contains(document.activeElement),
                dialogRole: document.querySelector("#dialog").getAttribute("role"),
            })`);
            check(dialogFocus.tag === "TEXTAREA" && dialogFocus.inside, "a11y.reason-dialog.focus", "原因弹窗打开后焦点进入 textarea", dialogFocus);
            const dialogContrast = await evaluate(`(${pageContrastAudit.toString()})()`);
            check(dialogContrast.length === 0, "a11y.dialog.contrast", "原因弹窗文本对比度达到 WCAG AA", dialogContrast.slice(0, 10));
            const axDialog = await axAudit();
            check(axDialog.nameless.length === 0, "a11y.dialog.ax-names", "原因弹窗 AX 树控件均有名称", axDialog.nameless);
            const beforeEscape = (await getState()).revision;
            await pressKey("Escape", { code: "Escape", windowsVirtualKeyCode: 27 });
            await waitDialog(false);
            await sleep(120);
            const returnedLabel = await evaluate(`document.activeElement?.getAttribute("aria-label")`);
            check((await getState()).revision === beforeEscape && returnedLabel === "将 4001 示例患者01 升为优先",
                "a11y.reason-dialog.escape-focus", "Esc 关闭原因弹窗不写入，焦点回原行按钮", { returnedLabel, beforeEscape });

            await cdp.send("Emulation.setEmulatedMedia", {
                features: [{ name: "prefers-reduced-motion", value: "reduce" }],
            });
            const motion = await evaluate(`(() => {
                const style = getComputedStyle(document.querySelector(".btn"));
                const durations = style.transitionDuration.split(",").map((value) => {
                    const number = parseFloat(value);
                    return value.endsWith("ms") ? number : number * 1000;
                });
                return {
                    matches: matchMedia("(prefers-reduced-motion: reduce)").matches,
                    transitionDuration: style.transitionDuration,
                    maxMs: Math.max(...durations),
                };
            })()`);
            await cdp.send("Emulation.setEmulatedMedia", { features: [] });
            check(motion.matches && motion.maxMs <= 0.05, "a11y.reduced-motion", "prefers-reduced-motion=reduce 时过渡时长降至近零", motion);
        });

        await runCase("P5-RESPONSIVE", "1366/1024/390/720×450 响应式、缩放与页面导航可见性", async () => {
            await resetToExample();
            const sizes = [
                [1366, 768],
                [1024, 768],
                [390, 844],
                [720, 450],
            ];
            for (const [width, height] of sizes) {
                await setViewport(width, height);
                for (const view of ["workspace", "intake", "audit", "control"]) {
                    await navigate(`resp-${width}x${height}-${view}`, view);
                    const metrics = await layoutMetrics();
                    report.layout[`responsive-${width}x${height}-${view}`] = metrics;
                    check(!metrics.horizontalOverflow, `resp.${width}.${view}.no-horizontal-overflow`,
                        `${width}×${height} ${view} 无横向页面溢出`, metrics.documentScrollWidth);
                    check(metrics.activeView === view, `resp.${width}.${view}.active`, `${width}×${height} ${view} 视图正常渲染`, metrics.activeView);
                    if (width <= 980) {
                        check(metrics.topbar.navContained && metrics.topbar.navHeight >= 30 && metrics.topbar.scrollHeight <= metrics.topbar.clientHeight + 1,
                            `resp.${width}.${view}.topbar`, `${width}×${height} 顶栏/导航完整可见不被裁切`, metrics.topbar);
                    } else {
                        check(!metrics.verticalPageOverflow && metrics.bottomGap <= 24,
                            `resp.${width}.${view}.desktop-fit`, `${width}×${height} 桌面四视图不产生页面级纵向滚动并尽量占满`, { bottomGap: metrics.bottomGap, scrollHeight: metrics.documentScrollHeight });
                    }
                    if ((width === 390 && (view === "intake" || view === "control")) || (width === 1024 && view === "intake")) {
                        await captureScreenshot(`p5-${view}-${width}x${height}.png`);
                    }
                    if (width === 390 && view === "workspace") {
                        const reachable = await evaluate(`(() => {
                            const nav = document.querySelector(".app-nav");
                            const links = [...nav.querySelectorAll(".nav-tab")];
                            return {
                                scrollWidth: nav.scrollWidth,
                                clientWidth: nav.clientWidth,
                                count: links.length,
                                lastRightAfterScroll: (() => { nav.scrollLeft = nav.scrollWidth; return links.at(-1).getBoundingClientRect().right; })(),
                            };
                        })()`);
                        check(reachable.count === 4 && reachable.scrollWidth >= reachable.clientWidth && reachable.lastRightAfterScroll <= width + 1,
                            "resp.390.nav-scroll", "390px 下四个视图标签可横向滚动并全部可达", reachable);
                    }
                }
            }
            await setViewport(1440, 900);
            await navigate("resp-restored", "workspace");
        });

        await runCase("P5-CONSOLE", "全流程 console/资源错误为空", async () => {
            const severeConsole = report.console.filter((entry) => entry.kind !== "debug").filter((entry) =>
                !(entry.case === "P5-RESYNC-CONFLICT" && /409|Conflict/.test(entry.text)));
            check(severeConsole.length === 0, "console.clean", "四视图与关键交互全流程无 console error、未捕获异常或 log error", severeConsole);
            check(report.networkErrors.length === 0, "network.clean", "全流程无资源/接口加载失败（浏览器主动取消除外）", report.networkErrors);
        });
    } finally {
        report.finishedAt = new Date().toISOString();
        mkdirSync(outputDir, { recursive: true });
        writeFileSync(path.join(outputDir, "result.json"), `${JSON.stringify(report, null, 2)}\n`);
        try {
            await cdp?.send("Browser.close");
        } catch {
            // The browser process is terminated below if the protocol is already closed.
        }
        cdp?.close();
        chrome.kill();
        await sleep(250);
        rmSync(profileDir, { recursive: true, force: true });
    }
    const failed = report.assertions.filter((item) => !item.ok).length;
    console.log(`QA browser finished: ${report.assertions.length - failed}/${report.assertions.length} assertions, ${report.cases.length} cases, ${report.failures.length} failures`);
    process.exitCode = failed > 0 || report.cases.some((entry) => !entry.ok) ? 1 : 0;
}

await main();
