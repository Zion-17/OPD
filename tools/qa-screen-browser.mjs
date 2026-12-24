// 患者大屏与屏幕前两位递补的隔离浏览器验证。
// Usage: node tools/qa-screen-browser.mjs [--port 18433] [--chrome <path>]
import { spawn, spawnSync } from 'node:child_process';
import {
    existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync,
} from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const argv = process.argv.slice(2);
const opt = (name, fallback) => {
    const i = argv.indexOf('--' + name);
    return i >= 0 && i + 1 < argv.length ? argv[i + 1] : fallback;
};
const port = Number(opt('port', String(18400 + (process.pid % 400))));
const chromePath = opt('chrome', 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe');
const evidenceDir = join(root, 'docs', 'qa', 'evidence', 'screen-workbench-browser');
const shotsDir = join(evidenceDir, 'screenshots');
mkdirSync(shotsDir, { recursive: true });
const dataDir = join(root, 'build', '.qa-screen-data-' + process.pid);
const profileDir = mkdtempSync(join(root, 'build', 'qa-screen-profile-'));
const report = { startedAt: new Date().toISOString(), assertions: [], failures: [], console: [], screenshots: [] };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function check(condition, message) {
    report.assertions.push({ ok: Boolean(condition), message });
    if (!condition) report.failures.push(message);
}
async function waitForFile(file, timeoutMs) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        if (existsSync(file)) return;
        await sleep(40);
    }
    throw new Error('Timed out waiting for ' + file);
}
class Cdp {
    constructor(url) {
        this.id = 0;
        this.pending = new Map();
        this.listeners = new Map();
        this.socket = new WebSocket(url);
        this.socket.addEventListener('message', (event) => {
            const message = JSON.parse(event.data);
            if (message.id && this.pending.has(message.id)) {
                const { resolve: res, reject } = this.pending.get(message.id);
                this.pending.delete(message.id);
                if (message.error) reject(new Error(`${message.error.code}: ${message.error.message}`));
                else res(message.result);
                return;
            }
            for (const listener of this.listeners.get(message.method) ?? []) listener(message.params);
        });
    }
    on(method, listener) {
        if (!this.listeners.has(method)) this.listeners.set(method, []);
        this.listeners.get(method).push(listener);
    }
    async open() {
        if (this.socket.readyState === WebSocket.OPEN) return;
        await new Promise((res, rej) => {
            this.socket.addEventListener('open', res, { once: true });
            this.socket.addEventListener('error', rej, { once: true });
        });
    }
    send(method, params = {}) {
        const id = ++this.id;
        return new Promise((res, rej) => {
            this.pending.set(id, { resolve: res, reject: rej });
            this.socket.send(JSON.stringify({ id, method, params }));
        });
    }
    close() { this.socket.close(); }
}
let cdp;
async function evaluate(expression) {
    const response = await cdp.send('Runtime.evaluate', {
        expression, awaitPromise: true, returnByValue: true, userGesture: true,
    });
    if (response.exceptionDetails) {
        throw new Error(response.exceptionDetails.exception?.description
            ?? response.exceptionDetails.text ?? 'evaluate failed');
    }
    return response.result.value;
}
async function waitFor(expression, timeoutMs = 8000) {
    const start = Date.now();
    let last = null;
    while (Date.now() - start < timeoutMs) {
        try {
            if (await evaluate(expression)) return;
        } catch (error) { last = error; }
        await sleep(60);
    }
    throw new Error('waitFor timeout: ' + expression + (last ? ' / ' + last.message : ''));
}
async function waitIdle() {
    await waitFor('!document.body.classList.contains("is-busy")');
    await sleep(80);
}
async function click(scopeSelector, text) {
    const result = await evaluate(`(() => {
        const scope = document.querySelector(${JSON.stringify(scopeSelector)});
        if (!scope) return 'no-scope';
        const button = [...scope.querySelectorAll('button')].find((b) =>
            b.textContent.trim() === ${JSON.stringify(text)} && !b.disabled);
        if (!button) return 'missing';
        button.click();
        return 'clicked';
    })()`);
    if (result !== 'clicked') throw new Error(`click ${text} in ${scopeSelector}: ${result}`);
    await sleep(50);
    await waitIdle();
}
async function shot(name) {
    const result = await cdp.send('Page.captureScreenshot', { format: 'png' });
    const file = join(shotsDir, name);
    writeFileSync(file, Buffer.from(result.data, 'base64'));
    report.screenshots.push(file);
}
const text = (selector) => evaluate(`document.querySelector(${JSON.stringify(selector)})?.textContent ?? ""`);
const rowCount = () => evaluate('document.querySelectorAll("#final-queue tbody tr").length');
const screenCards = () => evaluate(`[...document.querySelectorAll('#final-queue .screen-card')].map((card) => {
    const rect = card.getBoundingClientRect();
    return {
        visitId: card.dataset.visitId ?? null,
        status: card.dataset.screenStatus ?? null,
        text: card.innerText,
        buttons: [...card.querySelectorAll('button')].map((b) => b.textContent.trim()),
        actionButtons: [...card.querySelectorAll('.screen-actions button')].map((b) => b.textContent.trim()),
        identityMarks: [...card.querySelectorAll('.tag[data-category], .manual-flag')].map((n) => n.textContent.trim()),
        top: rect.top,
        bottom: rect.bottom,
        left: rect.left,
        width: rect.width,
    };
})`);
const LOCKED_BUTTONS = ['改为优先', '改为普通', '恢复自动'];
const screenLocked = (card) => !card.buttons.some((label) => LOCKED_BUTTONS.includes(label));
async function apiAttempt(path, payload) {
    const before = (await (await fetch(`http://127.0.0.1:${port}/api/state`)).json()).state;
    const response = await fetch(`http://127.0.0.1:${port}${path}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...payload, expectedRevision: before.revision }),
    });
    const body = await response.json().catch(() => ({}));
    const after = (await (await fetch(`http://127.0.0.1:${port}/api/state`)).json()).state;
    return {
        status: response.status,
        code: body?.error?.code ?? null,
        revisionBefore: before.revision,
        revisionAfter: after.revision,
        auditBefore: before.audit.length,
        auditAfter: after.audit.length,
    };
}

async function main() {
    if (!existsSync(chromePath)) throw new Error('Chrome not found: ' + chromePath);
    mkdirSync(dataDir, { recursive: true });
    const server = spawn('java', [
        '-Dfile.encoding=UTF-8', '-cp', join(root, 'build', 'classes'), 'opd.App',
        '--port', String(port), '--data-dir', dataDir, '--web-dir', join(root, 'web'),
    ], { cwd: root, stdio: 'ignore' });
    const chrome = spawn(chromePath, [
        '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
        '--disable-extensions', '--disable-background-networking', '--disable-component-update',
        '--disable-sync', '--mute-audio', '--hide-scrollbars',
        `--user-data-dir=${profileDir}`, '--remote-debugging-port=0', '--window-size=1440,900',
        'about:blank',
    ], { stdio: 'ignore', windowsHide: true });
    try {
        let healthy = false;
        for (let i = 0; i < 100 && !healthy; i++) {
            try { healthy = (await fetch(`http://127.0.0.1:${port}/api/health`)).ok; } catch { /* starting */ }
            if (!healthy) await sleep(100);
        }
        if (!healthy) throw new Error('server did not start');
        const portFile = join(profileDir, 'DevToolsActivePort');
        await waitForFile(portFile, 15000);
        const [devtoolsPort] = readFileSync(portFile, 'utf8').trim().split(/\r?\n/);
        let targets = [];
        for (let i = 0; i < 60; i++) {
            try {
                targets = await (await fetch(`http://127.0.0.1:${devtoolsPort}/json/list`)).json();
                if (targets.some((t) => t.type === 'page')) break;
            } catch { /* still opening */ }
            await sleep(80);
        }
        const page = targets.find((t) => t.type === 'page');
        if (!page) throw new Error('no page target');
        cdp = new Cdp(page.webSocketDebuggerUrl);
        await cdp.open();
        await cdp.send('Page.enable');
        await cdp.send('Runtime.enable');
        await cdp.send('Log.enable');
        cdp.on('Runtime.exceptionThrown', (e) => report.console.push({
            kind: 'exception',
            text: e.exceptionDetails?.exception?.description ?? e.exceptionDetails?.text,
        }));
        cdp.on('Log.entryAdded', (e) => {
            if (e.entry.level === 'error') report.console.push({ kind: 'log.error', text: e.entry.text });
        });
        await cdp.send('Emulation.setDeviceMetricsOverride',
            { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
        await cdp.send('Page.navigate', { url: `http://127.0.0.1:${port}/` });
        await waitFor('document.readyState === "complete" && !!document.querySelector("#final-queue") && !document.querySelector("#final-queue").textContent.includes("正在加载")');
        await waitIdle();

        const loaded = await evaluate(`(async () => {
            const state = (await (await fetch('/api/state')).json()).state;
            const response = await fetch('/api/demo/example', { method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: state.revision }) });
            return response.status;
        })()`);
        check(loaded === 200, '示例载入成功');
        await cdp.send('Page.reload', { ignoreCache: true });
        await waitFor('document.readyState === "complete" && !!document.querySelector("#final-queue") && !document.querySelector("#final-queue").textContent.includes("正在加载")');
        await waitIdle();

        const tv = await evaluate(`(() => {
            const frame = document.querySelector('#final-queue .tv-frame');
            const grid = document.querySelector('#final-queue .screen-grid');
            const main = document.querySelector('.work-main');
            const cards = [...document.querySelectorAll('#final-queue .screen-card')];
            const frameRect = frame.getBoundingClientRect();
            const mainRect = main.getBoundingClientRect();
            const first = cards[0].getBoundingClientRect();
            const second = cards[1].getBoundingClientRect();
            const cardStyle = getComputedStyle(cards[0]);
            return {
                frameWidth: frameRect.width,
                mainWidth: mainRect.width,
                leftGap: frameRect.left - mainRect.left,
                rightGap: mainRect.right - frameRect.right,
                columns: getComputedStyle(grid).gridTemplateColumns.split(' ').length,
                sameLeft: Math.abs(first.left - second.left) < 1.5,
                sameWidth: Math.abs(first.width - second.width) < 1.5,
                stacked: second.top >= first.bottom - 1,
                cardBackground: cardStyle.backgroundColor,
                cardColor: cardStyle.color,
                sectionBackground: getComputedStyle(document.querySelector('#final-queue .patient-screen')).backgroundColor,
            };
        })()`);
        check(tv.frameWidth <= 760 && tv.frameWidth < tv.mainWidth - 80,
            '患者大屏是电视式窗口，不占满左侧主列全宽');
        check(Math.abs(tv.leftGap - tv.rightGap) < 3, '电视窗口在左侧主列内水平居中');
        check(tv.columns === 1 && tv.sameLeft && tv.sameWidth && tv.stacked,
            '大屏两位上下两行堆叠，不再左右并列');
        check(tv.cardBackground === 'rgb(246, 247, 243)' && tv.cardColor === 'rgb(23, 34, 35)'
            && tv.sectionBackground === 'rgba(0, 0, 0, 0)',
            '大屏主体使用纸白底与墨色文字，不再是深色底');

        let cards = await screenCards();
        check(cards.length === 2 && cards.every((c) => c.visitId === null),
            '首次呼叫前大屏为空，两张屏幕卡都没有患者');
        check(await rowCount() === 16, '首次呼叫前 16 人全部在下方等候列表');
        check((await text('#final-queue')).includes('尚未呼叫'), '大屏明确提示尚未呼叫');
        await shot('01-before-first-call.png');

        const preDowngrade = await apiAttempt('/api/visits/v-example-13/priority',
            { priority: false, reason: 'QA：首次呼叫前队首可改优先' });
        check(preDowngrade.status === 200
            && preDowngrade.revisionAfter === preDowngrade.revisionBefore + 1
            && preDowngrade.auditAfter === preDowngrade.auditBefore + 1,
            '首次呼叫前大屏为空，队首 1013 仍可人工降级');
        const preRestore = await apiAttempt('/api/visits/v-example-13/priority/restore-auto',
            { reason: 'QA：首次呼叫前恢复自动' });
        check(preRestore.status === 200 && preRestore.revisionAfter === preRestore.revisionBefore + 1,
            '首次呼叫前队首 1013 可恢复自动');
        const preState = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            return {
                firstTwo: s.finalOrder.slice(0, 2),
                number: s.visits.find((v) => v.id === 'v-example-13').displayNumber,
            };
        })()`);
        check(preState.firstTwo[0] === 'v-example-13' && preState.firstTwo[1] === 'v-example-05'
            && preState.number === '1013' && await rowCount() === 16,
            '首次呼叫前改回自动后队首恢复 1013、3005，全部 16 人仍在下方');
        await cdp.send('Page.reload', { ignoreCache: true });
        await waitFor('document.readyState === "complete" && !!document.querySelector("#final-queue") && !document.querySelector("#final-queue").textContent.includes("正在加载")');
        await waitIdle();

        await click('#consultation-panel', '呼叫');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("呼叫中")');
        cards = await screenCards();
        check(cards[0].visitId === 'v-example-13' && cards[0].status === '呼叫中',
            '呼叫 1013 后屏幕第一位显示呼叫中');
        check(cards[1].visitId === 'v-example-05' && cards[1].status === '准备',
            '屏幕第二位由 3005 显示准备');
        check(await rowCount() === 14, '已在屏幕的 1013、3005 不再重复出现在下方等候表');
        check(cards[0].actionButtons.length === 0, '屏幕第一位呼叫中卡片不提供操作按钮');
        check(screenLocked(cards[1]) && cards[1].buttons.includes('挂起') && cards[1].buttons.includes('退号'),
            '已上屏准备者 3005 不显示改为优先/改为普通/恢复自动，挂起与退号保留');
        check(cards[0].identityMarks.length === 0 && cards[1].identityMarks.length === 0,
            '大屏两位不显示优/普等类别标签与“人工”覆盖标记');
        for (const [path, payload, message] of [
            ['/api/visits/v-example-05/priority', { priority: true, reason: 'QA：上屏准备者不可升级' }, '屏幕准备位 3005 升级被拒'],
            ['/api/visits/v-example-05/priority/restore-auto', { reason: 'QA：上屏准备者不可恢复自动' }, '屏幕准备位 3005 恢复自动被拒'],
            ['/api/visits/v-example-13/priority', { priority: false, reason: 'QA：呼叫中不可降级' }, '屏幕第一位呼叫中 1013 降级被拒'],
            ['/api/visits/v-example-13/priority/restore-auto', { reason: 'QA：呼叫中不可恢复自动' }, '屏幕第一位呼叫中 1013 恢复自动被拒'],
        ]) {
            const attempt = await apiAttempt(path, payload);
            check(attempt.status === 409 && attempt.code === 'ACTION_NOT_ALLOWED'
                && attempt.revisionAfter === attempt.revisionBefore
                && attempt.auditAfter === attempt.auditBefore, message + '，状态、版本、审计不变');
        }
        check((await text('#final-queue tbody tr')).includes('2009'), '下方等候表从 2009 开始');
        await shot('02-called-screen-ready.png');

        // 准备者挂起：整条候诊队列按现行规则重新派生，新队首 1014 补屏幕第二位。
        const prepareHold = await evaluate(`(() => {
            const card = document.querySelector('#final-queue .screen-card[data-visit-id="v-example-05"]');
            const button = [...card.querySelectorAll('button')].find((b) => b.textContent.trim() === '挂起' && !b.disabled);
            if (!button) return 'missing';
            button.click();
            return 'clicked';
        })()`);
        check(prepareHold === 'clicked', '大屏准备者卡片提供挂起');
        await waitIdle();
        await waitFor('document.querySelector("#final-queue .screen-card[data-visit-id=\\"v-example-14\\"]")');
        cards = await screenCards();
        check(cards[0].visitId === 'v-example-13' && cards[0].status === '呼叫中'
            && cards[1].visitId === 'v-example-14' && cards[1].status === '准备',
            '准备者 3005 挂起后整条候诊队列刷新，1014 补屏幕第二位准备');
        check(screenLocked(cards[1]), '补位到屏幕的 1014 同样不显示身份变更按钮');
        const rowsAfterHold = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr .number")].map((n) => n.textContent.trim())');
        check(JSON.stringify(rowsAfterHold) === JSON.stringify([
            '3006', '2009', '4001', '1015', '3007', '2010', '4002',
            '1016', '3008', '2011', '4003', '2012', '4004',
        ]), '挂起 3005 后屏幕下方整条候诊队列按四类循环重新派生为 3006,2009,4001,1015,…');
        await click('#suspended-panel', '召回');
        await waitFor('!document.querySelector("#suspended-panel [data-visit-id]")');
        cards = await screenCards();
        check(cards[0].visitId === 'v-example-13' && cards[0].status === '呼叫中'
            && cards[1].visitId === 'v-example-14' && cards[1].status === '准备',
            '召回 3005 后当前屏幕准备的 1014 不被挤掉');
        const afterRecall = await evaluate(`(async () => {
            const state = (await (await fetch('/api/state')).json()).state;
            return {
                index: state.finalOrder.indexOf('v-example-05'),
                firstRow: document.querySelector('#final-queue tbody tr .number')?.textContent.trim() ?? '',
            };
        })()`);
        check(afterRecall.index === 1 && afterRecall.firstRow === '3005',
            '被召回的 3005 回到屏幕下方等候队列队首，不挤掉已上屏的 1014');
        await shot('03-prepared-hold-recall.png');

        await click('#consultation-panel', '开始接诊');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("就诊中")');
        cards = await screenCards();
        check(cards[0].status === '就诊中' && cards[1].visitId === 'v-example-14' && cards[1].status === '准备',
            '开始接诊后屏幕第一位就诊中、第二位准备 1014');
        check(screenLocked(cards[1]), '就诊中时第二位准备者仍不显示身份变更按钮');
        const consultLock = await apiAttempt('/api/visits/v-example-13/priority',
            { priority: false, reason: 'QA：就诊中不可降级' });
        check(consultLock.status === 409 && consultLock.code === 'ACTION_NOT_ALLOWED'
            && consultLock.revisionAfter === consultLock.revisionBefore
            && consultLock.auditAfter === consultLock.auditBefore,
            '屏幕第一位就诊中 1013 仍不可降级，状态、版本、审计不变');
        check(await evaluate('[...document.querySelectorAll("#consultation-panel button")].some((b) => b.textContent.trim() === "挂起" && !b.disabled)'),
            '就诊中提供挂起按钮');
        await shot('04-in-consultation-screen.png');

        await click('#consultation-panel', '挂起');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("接诊位空闲")');
        cards = await screenCards();
        check(cards[0].visitId === 'v-example-14' && cards[0].status === '准备'
            && cards[1].visitId === 'v-example-05' && cards[1].status === '准备',
            '就诊中挂起后整条队列刷新：1014 升第一位、3005 升第二位，二者仍为准备');
        check(screenLocked(cards[0]) && screenLocked(cards[1]), '接诊位空档时屏幕两位准备者均不显示身份变更按钮');
        check(cards[0].identityMarks.length === 0 && cards[1].identityMarks.length === 0,
            '接诊位空档时屏幕两位均不显示类别标签与“人工”标记');
        const doubleLock = await apiAttempt('/api/visits/v-example-05/priority',
            { priority: true, reason: 'QA：双准备位第二位不可升级' });
        check(doubleLock.status === 409 && doubleLock.code === 'ACTION_NOT_ALLOWED'
            && doubleLock.revisionAfter === doubleLock.revisionBefore
            && doubleLock.auditAfter === doubleLock.auditBefore,
            '接诊位空档时第二位准备者 3005 升级被拒，状态、版本、审计不变');
        check((await text('#consultation-panel')).includes('1014')
            && await evaluate('[...document.querySelectorAll("#consultation-panel button")].some((b) => b.textContent.trim() === "呼叫" && !b.disabled)'),
            '升到第一位的准备者等待医生再次呼叫');
        await shot('05-first-held-two-preparing.png');

        await click('#consultation-panel', '呼叫');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("呼叫中")');
        cards = await screenCards();
        check(cards[0].visitId === 'v-example-14' && cards[0].status === '呼叫中'
            && cards[1].visitId === 'v-example-05' && cards[1].status === '准备',
            '再次呼叫后原准备者 1014 变为呼叫中，3005 补准备');
        await shot('06-recalled-prompt-called.png');

        // 追加场景：带人工覆盖且升为优先的患者上屏后，大屏仍只显示患者身份信息。
        const reloadExample = await apiAttempt('/api/demo/example', {});
        check(reloadExample.status === 200, '追加场景：重新载入固定示例');
        const manualSet = await apiAttempt('/api/visits/v-example-05/priority',
            { priority: true, reason: 'QA：制造人工覆盖患者' });
        check(manualSet.status === 200, '追加场景：将 3005 人工改为优先');
        await cdp.send('Page.reload', { ignoreCache: true });
        await waitFor('document.readyState === "complete" && !!document.querySelector("#final-queue") && !document.querySelector("#final-queue").textContent.includes("正在加载")');
        await waitIdle();
        await click('#consultation-panel', '呼叫');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("呼叫中")');
        cards = await screenCards();
        const manualOnScreen = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            const v = s.visits.find((item) => item.id === 'v-example-05');
            return { manual: v.manualPriorityOverride, category: v.category, display: v.displayNumber };
        })()`);
        check(manualOnScreen.manual === true && manualOnScreen.category === 'PRIORITY_FIRST'
            && manualOnScreen.display === '1005'
            && cards[0].visitId === 'v-example-05'
            && cards[0].identityMarks.length === 0 && cards[1].identityMarks.length === 0,
            '带人工优先覆盖的患者上屏后，大屏不显示优/普类别标签与“人工”标记');
        await shot('07-manual-override-on-screen.png');

        report.finalState = await evaluate(`(async () => (await (await fetch('/api/state')).json()).state.visits.filter((v) => ['CALLED','IN_CONSULTATION','SUSPENDED'].includes(v.status)).map((v) => ({id:v.id,status:v.status})))()`);
    } finally {
        try { if (cdp) cdp.close(); } catch { /* ignore */ }
        if (process.platform === 'win32') {
            for (const child of [chrome, server]) {
                if (child.pid) spawnSync('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore' });
            }
        } else {
            chrome.kill('SIGKILL');
            server.kill('SIGKILL');
        }
        await sleep(300);
        try { rmSync(profileDir, { recursive: true, force: true }); } catch { /* ignore */ }
        try { rmSync(dataDir, { recursive: true, force: true }); } catch { /* ignore */ }
    }
}
main().catch((error) => {
    report.failures.push('FATAL ' + (error.stack || String(error)));
}).finally(() => {
    report.finishedAt = new Date().toISOString();
    report.ok = report.failures.length === 0 && report.console.length === 0;
    writeFileSync(join(evidenceDir, 'report.json'), JSON.stringify(report, null, 2) + '\n');
    const passed = report.assertions.filter((a) => a.ok).length;
    console.log(`browser screen QA: ${passed}/${report.assertions.length} assertions, `
        + `${report.failures.length} failures, ${report.console.length} console errors`);
    for (const failure of report.failures) console.log('FAIL ' + failure);
    for (const item of report.console) console.log('CONSOLE ' + item.kind + ': ' + item.text);
    process.exitCode = report.ok ? 0 : 1;
});
