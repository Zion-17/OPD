// Browser smoke for the explicit consultation state machine (schemaVersion 2).
// Starts an isolated server + headless Chrome, drives the real workbench, saves screenshots.
// Usage: node tools/qa-state-machine-browser.mjs [--port 18299] [--chrome <path>]
import { spawn, spawnSync } from 'node:child_process';
import {
    existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync,
    writeFileSync,
} from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const argv = process.argv.slice(2);
const opt = (name, fallback) => {
    const i = argv.indexOf('--' + name);
    return i >= 0 && i + 1 < argv.length ? argv[i + 1] : fallback;
};
const port = Number(opt('port', String(18300 + (process.pid % 500))));
const chromePath = opt('chrome', 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe');
const evidenceDir = join(root, 'docs', 'qa', 'evidence', 'two-level-queue-browser');
mkdirSync(evidenceDir, { recursive: true });
const shotsDir = join(evidenceDir, 'screenshots');
mkdirSync(shotsDir, { recursive: true });
const dataDir = join(root, 'build', '.qa-state-machine-data-' + process.pid);
const profileDir = mkdtempSync(join(root, 'build', 'qa-state-machine-profile-'));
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
async function click(scopeSelector, text, { exact = true } = {}) {
    const result = await evaluate(`(() => {
        const scope = document.querySelector(${JSON.stringify(scopeSelector)});
        if (!scope) return 'no-scope';
        const button = [...scope.querySelectorAll('button')].find((b) => {
            const label = b.textContent.trim();
            return (${exact ? 'label ===' : 'label.includes'} ${JSON.stringify(text)}) && !b.disabled;
        });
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
async function pageExpression(expression) {
    return evaluate(expression);
}
async function reload() {
    await cdp.send('Page.reload', { ignoreCache: true });
    await sleep(150);
    await waitFor('document.readyState === "complete" && /^\\d+$/.test(document.querySelector("#revision")?.textContent ?? "")');
    await waitIdle();
}
const text = (selector) => evaluate(`document.querySelector(${JSON.stringify(selector)})?.textContent ?? ""`);
const rowCount = () => evaluate('document.querySelectorAll("#final-queue tbody tr").length');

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
        await cdp.on('Runtime.exceptionThrown', (e) => report.console.push({
            kind: 'exception',
            text: e.exceptionDetails?.exception?.description ?? e.exceptionDetails?.text,
        }));
        cdp.on('Runtime.consoleAPICalled', (e) => {
            if (e.type === 'error' || e.type === 'assert') {
                report.console.push({ kind: 'console.' + e.type,
                    text: e.args.map((a) => a.value ?? a.description ?? a.type).join(' ') });
            }
        });
        cdp.on('Log.entryAdded', (e) => {
            if (e.entry.level === 'error') report.console.push({ kind: 'log.error', text: e.entry.text });
        });
        await cdp.send('Emulation.setDeviceMetricsOverride',
            { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
        await cdp.send('Page.navigate', { url: `http://127.0.0.1:${port}/` });
        await waitFor('document.readyState === "complete" && !!document.querySelector("#final-queue") && !document.querySelector("#final-queue").textContent.includes("正在加载")');
        await waitIdle();

        check((await text('#final-queue')).includes('候诊队列为空'), '空态显示候诊队列为空');
        check((await text('#consultation-panel')).includes('接诊位空闲'), '空态接诊位空闲');
        check((await text('#consultation-panel')).includes('候诊队列为空'), '空态接诊区说明');
        await shot('01-empty-1440x900.png');

        // Load the fixed example through the same HTTP endpoint the UI uses, then reload.
        const loadResult = await evaluate(`(async () => {
            const state = (await (await fetch('/api/state')).json()).state;
            const response = await fetch('/api/demo/example', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: state.revision }),
            });
            return response.status;
        })()`);
        check(loadResult === 200, '示例通过接口载入成功');
        await reload();
        check(await rowCount() === 16, '示例 16 人全部在候诊顺序');
        check((await text('#final-summary')).includes('16 人候诊') && (await text('#final-summary')).includes('接诊位空闲'), '摘要：16 人候诊、接诊位空闲');
        check((await text('#consultation-panel')).includes('1013'), '空闲时显示下一位候选 1013（优先患者，后缀 13）');
        check(await evaluate('[...document.querySelectorAll("#consultation-panel button")].some((b) => b.textContent.trim() === "叫号" && !b.disabled)'), '空闲时提供叫号按钮');
        const firstRow = await evaluate('document.querySelector("#final-queue tbody tr").innerText');
        check(firstRow.includes('1013') && firstRow.includes('下一位'), '最终候诊顺序首位 1013 标为下一位');
        check(await evaluate('document.querySelectorAll("#final-queue tbody tr [data-status]").length > 0'), '候诊行仍显示可用文字状态');
        const derived = await evaluate(`(async () => {
            const snapshot = (await (await fetch('/api/state')).json()).state;
            const patient = snapshot.patients.find((item) => item.id === 'P0001');
            const visit = snapshot.visits.find((item) => item.id === 'v-example-01');
            return { age: patient?.age, checkedIn: visit?.checkedIn };
        })()`);
        check(derived.age === 36 && derived.checkedIn === true,
            'API 快照提供派生展示字段：示例 4001 年龄 36、checkedIn=true');
        check(await evaluate(`document.querySelector('#final-queue tbody tr[data-visit-id="v-example-01"] .number-sub')?.textContent.trim() === '序号 1'`),
            '候诊行在显示号下显示患者挂号序号：4001 的序号为 1');
        const row01 = await evaluate(`document.querySelector('#final-queue tbody tr[data-visit-id="v-example-01"]').innerText`);
        check(row01.includes('男') && row01.includes('36 岁'),
            '候诊行在姓名旁显示性别与年龄');
        const profileOpened = await evaluate(`(() => {
            const trigger = document.querySelector('#final-queue tbody tr[data-visit-id="v-example-01"] .patient-link');
            if (!trigger) return 'missing';
            trigger.focus();
            trigger.click();
            return 'clicked';
        })()`);
        check(profileOpened === 'clicked', '候诊行患者姓名是患者资料入口');
        await waitFor('document.querySelector("#dialog")?.open === true');
        const profileText = await text('#dialog .patient-profile');
        for (const field of ['患者ID', '患者序号', '患者姓名', '性别', '年龄', '是否优先', '是否回诊',
            '挂号时间', '门诊时间', '等候状态', '是否签到']) {
            check(profileText.includes(field), '患者资料包含字段：' + field);
        }
        const profileFacts = await evaluate(`Object.fromEntries(
            [...document.querySelectorAll('#dialog .profile-fact')].map((node) => [
                node.querySelector('dt').textContent.trim(),
                node.querySelector('dd').textContent.trim(),
            ]))`);
        check(profileFacts['患者ID'] === 'P0001' && profileFacts['患者序号'] === '1'
            && profileFacts['患者姓名'] === '示例患者01', '患者资料显示患者ID、序号与姓名');
        check(profileFacts['性别'] === '男' && profileFacts['年龄'].startsWith('36 岁'),
            '患者资料显示性别与年龄');
        check(profileFacts['是否优先'].startsWith('否') && profileFacts['是否优先'].includes('自动判定'),
            '患者资料显示实际优先及其自动来源');
        check(profileFacts['是否回诊'].startsWith('是'), '患者资料显示是否回诊');
        check(profileFacts['门诊时间'].startsWith('—') && profileFacts['门诊时间'].includes('未填写'),
            '未填写计划门诊时间时患者资料显示空值与说明');
        check(profileFacts['是否签到'].startsWith('是') && profileFacts['等候状态'] === '候诊',
            '患者资料显示是否签到与等候状态');
        check(profileText.includes('挂号时间') && profileFacts['挂号时间'].includes('2026-12-21'),
            '患者资料显示挂号时间');
        await shot('10-patient-details-1440x900.png');
        await click('#dialog', '关闭');
        await waitFor('document.querySelector("#dialog")?.open === false');
        await waitFor('document.activeElement?.classList?.contains("patient-link") === true');
        check(await evaluate('document.activeElement?.classList?.contains("patient-link") === true'),
            '关闭患者资料后焦点回到原患者入口');
        await shot('02-example-idle-1440x900.png');

        const orderBeforeRuleChecks = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderBeforeRuleChecks === '1013,3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004',
            '固定示例最终队列为 Excel 两级交替：优患↔优回成优先队、普患↔普回成普通队，再优先队↔普通队');

        // 挂起普通回诊后缀 3 后，普通回诊 4004 提前补位；召回 4003 按其 suffix 回到普通回诊基础队原位。
        await click('#final-queue tr[data-visit-id="v-example-03"]', '挂起');
        await waitFor('document.querySelectorAll("#final-queue tbody tr").length === 15');
        check(!(await text('#final-queue')).includes('4003'), '挂起 4003 后移出候诊顺序');
        const orderAfterHold = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderAfterHold === '1013,3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,1016,3008,2012,4004',
            '挂起 4003 后只移除本人，其余候诊者保持既有顺序');
        check(await evaluate('document.querySelector("#suspended-panel").innerText.includes("召回")'),
            '挂起者出现在已挂起/已过号区并可召回');
        await shot('13-hold-removed-1440x900.png');
        await click('#suspended-panel', '召回');
        await waitFor('document.querySelectorAll("#final-queue tbody tr").length === 16');
        const orderAfterRecall = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderAfterRecall === orderBeforeRuleChecks,
            '召回 4003 按 suffix 3 回到普通回诊基础队原位，最终队列恢复为初始两级交替顺序');
        await shot('14-recall-restored-original-position-1440x900.png');

        // 把 suffix 5 从 3005 改为优先标记 1005：进入优先患者基础队并按 suffix 5 排在 13 前，最终名次真正提前。
        await click('#final-queue tr[data-visit-id="v-example-05"]', '改为优先');
        await waitFor('document.querySelector("#dialog")?.open === true');
        await evaluate(`(() => {
            const d = document.querySelector('#dialog');
            const t = d.querySelector('textarea');
            t.value = '浏览器验证：改优先进入基础队并按 suffix 落位';
            t.dispatchEvent(new Event('input', { bubbles: true }));
            [...d.querySelectorAll('button')].find((b) => b.textContent.trim() === '确认改为优先').click();
        })()`);
        await waitFor('document.querySelector("#dialog")?.open === false');
        await waitIdle();
        const priorityProof = await evaluate(`(async () => {
            const state = (await (await fetch('/api/state')).json()).state;
            const visit = state.visits.find((item) => item.id === 'v-example-05');
            return {
                displayNumber: visit.displayNumber,
                suffix: visit.suffix,
                category: visit.category,
                finalOrder: state.finalOrder,
                priorityQueue: state.queues.PRIORITY_FIRST,
                domOrder: [...document.querySelectorAll('#final-queue tbody tr strong.number')]
                    .map((node) => node.textContent.trim()).join(','),
                ruleText: document.querySelector('.rule-note')?.textContent ?? '',
            };
        })()`);
        check(priorityProof.displayNumber === '1005' && priorityProof.suffix === 5
            && priorityProof.category === 'PRIORITY_FIRST',
            '改优先标记只把 3005 改为 1005 并进入优先初诊分类');
        check(priorityProof.finalOrder.join(',')
                === 'v-example-05,v-example-06,v-example-09,v-example-01,v-example-13,v-example-07,v-example-10,v-example-02,v-example-14,v-example-08,v-example-11,v-example-03,v-example-15,v-example-12,v-example-04,v-example-16'
            && priorityProof.domOrder === '1005,3006,2009,4001,1013,3007,2010,4002,1014,3008,2011,4003,1015,2012,4004,1016',
            '改优先标记后后缀 5 进入优先患者基础队，最终队列按四类循环重排并成为第一位');
        check(priorityProof.priorityQueue.join(',')
                === 'v-example-05,v-example-13,v-example-14,v-example-15,v-example-16',
            '优先患者基础队内部按 suffix 升序：1005、1013、1014、1015、1016');
        check(priorityProof.ruleText.includes('四类基础队内后缀升序') && priorityProof.ruleText.includes('优患→普患→优回→普回')
            && priorityProof.ruleText.includes('前两位锁定'),
            '工作台明确公示四类循环与前两位锁定');
        await shot('15-priority-change-reorders-by-base-queue-suffix-1440x900.png');

        // 规则证据结束后重置回示例，后续原状态机流程从同一固定快照开始。
        const restoreExample = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            return (await fetch('/api/demo/example', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: s.revision }),
            })).status;
        })()`);
        check(restoreExample === 200, '规则证据结束后重新载入示例以继续状态机 smoke');
        await reload();

        await click('#consultation-panel', '叫号');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("已叫号")');
        check(await rowCount() === 15, '叫号后候诊顺序移出最终队首 1013，剩 15 人');
        check((await text('#consultation-panel')).includes('1013'), '接诊区显示已叫号 1013');
        check((await text('#consultation-panel')).includes('开始接诊'), '已叫号提供开始接诊');
        const nextAfterCall = await evaluate('document.querySelector("#final-queue tbody tr")?.innerText ?? ""');
        check(nextAfterCall.includes('3005') && nextAfterCall.includes('准备') === false,
            '叫号 1013 后原第二位 3005 成为队首；尚未开始接诊时不显示准备');
        const orderAfterCall = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderAfterCall === '3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004',
            '叫号 1013 后只移除本人，原第二位 3005 补位，后续顺序保持不变');
        await shot('03-called-1440x900.png');

        const beforeReCall = Number(await evaluate('Number(document.querySelector("#revision").textContent)'));
        await click('#consultation-panel', '重呼');
        await waitFor(`Number(document.querySelector("#revision").textContent) > ${beforeReCall}`);
        check((await text('#consultation-panel')).includes('已叫号'), '重呼后状态仍为已叫号');
        await click('#consultation-panel', '开始接诊');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("就诊中")');
        check(await rowCount() === 15, '开始接诊不改候诊人数');
        check((await text('#consultation-panel')).includes('开始接诊：'), '就诊中显示实际开始时间');
        check(await evaluate('[...document.querySelectorAll("#consultation-panel button")].some((b) => b.textContent.trim() === "完成当前")'), '就诊中出现完成当前按钮');
        check((await evaluate('document.querySelector("#final-queue tbody tr")?.innerText ?? ""')).includes('准备'),
            '开始接诊后最终队列首位显示准备');
        await shot('04-in-consultation-1440x900.png');

        // Sticky consultation: add + check in a brand-new ordinary patient while 1013 is in consultation.
        const added = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            let r = await fetch('/api/registrations', { method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: s.revision, newPatient: { name: '浏览器新来', sex: 'UNSPECIFIED', birthDate: '1990-01-01' } }) });
            let j = await r.json(); if (!r.ok) return 'register:' + r.status;
            const v = j.state.visits[j.state.visits.length - 1];
            r = await fetch('/api/visits/' + v.id + '/check-in', { method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: j.state.revision }) });
            return r.status === 200 ? 'ok' : 'checkin:' + r.status;
        })()`);
        check(added === 'ok', '在诊期间新患者挂号并签到成功');
        await reload();
        check((await text('#consultation-panel')).includes('就诊中') && (await text('#consultation-panel')).includes('1013'),
            '新签到后原就诊中 1013 不被降级');
        check(await rowCount() === 16, '新签到者进入候诊，候诊人数 15→16');
        check(await evaluate('document.querySelector("#final-queue").innerText.includes("浏览器新来")'), '新签到者出现在候诊顺序');
        const orderWithNew = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderWithNew === '3005,2009,4001,1014,3006,2010,4002,1015,3007,2011,4003,1016,3008,2012,4004,3017',
            '在诊时新增普通患者 3017 不得挤掉锁定前两位，按循环排到锁定前缀之后');
        check(await evaluate('document.body.innerText.includes("1013")')
            && (await text('#consultation-panel')).includes('1013'), '就诊中的 1013 仍在当前接诊区');

        await click('#consultation-panel', '完成当前');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("接诊位空闲")');
        check(await rowCount() === 16, '完成当前不自动开始下一位，候诊人数仍为 16');
        const candidateText = await text('#consultation-panel');
        const candidateNumber = /(\d{4})/.exec(candidateText)?.[1];
        check(candidateNumber === '3005', '完成后显示下一位候选 3005，不自动推进');
        await shot('05-completed-next-candidate-1440x900.png');

        await click('#consultation-panel', '叫号');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("已叫号")');
        await click('#consultation-panel', '过号');
        await waitFor('document.querySelector("#consultation-panel")?.textContent.includes("接诊位空闲")');
        check((await text('#suspended-panel')).includes('已过号'), '过号后右侧已挂起/已过号区显示记录');
        check(await rowCount() === 15, '过号后候诊人数 16→15');
        check(await evaluate('document.querySelector("#consultation-panel").textContent.length > 0'), '过号后接诊位空闲可再叫号');
        await shot('06-absent-1440x900.png');

        await click('#suspended-panel', '恢复候诊');
        await waitFor('document.querySelectorAll("#final-queue tbody tr").length === 16 && !document.querySelector("#suspended-panel").innerText.includes("恢复候诊")');
        check(await rowCount() === 16, '过号恢复候诊后回到候诊顺序');
        const orderAfterRestore = await evaluate(
            '[...document.querySelectorAll("#final-queue tbody tr strong.number")].map((node) => node.textContent.trim()).join(",")'
        );
        check(orderAfterRestore === '2009,4001,1014,3005,2010,4002,1015,3006,2011,4003,1016,3007,2012,4004,3008,3017',
            '过号恢复的 3005 不得挤掉锁定前两位，按继承的循环节拍排在锁定前缀之后');
        check(await evaluate('document.querySelectorAll("#suspended-panel [data-visit-id]").length') === 0,
            '恢复候诊后已过号区清空');

        // Pending-only patient cancelled through the real reason dialog in the intake view.
        const pendingAdded = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            const r = await fetch('/api/registrations', { method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ expectedRevision: s.revision, newPatient: { name: '待退号甲', sex: 'FEMALE', birthDate: '1990-06-06' }, plannedAt: '2026-12-21T10:30:00+08:00' }) });
            const j = await r.json();
            return r.ok ? j.state.visits[j.state.visits.length - 1].displayNumber : 'ERR:' + r.status;
        })()`);
        check(/^\d{4}$/.test(pendingAdded), '新增待签到患者成功，显示号 ' + pendingAdded);
        await evaluate('location.hash = "#intake"');
        await reload();
        check((await text('#pending-list')).includes('待退号甲'), '取号与到场视图显示待签到者');
        const pendingText = await text('#pending-list');
        check(pendingText.includes('退号'), '待签到行提供退号按钮');
        check(pendingText.includes('女 · 36 岁'), '待签到卡片在姓名旁显示性别与年龄');
        check(pendingText.includes('门诊时间：2026-12-21 10:30:00+08:00'),
            '待签到卡片显示门诊时间（计划就诊）');
        await shot('11-intake-pending-patient-1440x900.png');

        const birthLimit = await evaluate(`(() => {
            const input = document.querySelector('#registration-panel input[name="birthDate"]');
            if (!input) return null;
            const label = input.closest('label')?.querySelector('span')?.textContent ?? '';
            const today = new Date(Date.now() + 8 * 3600 * 1000).toISOString().slice(0, 10);
            input.value = '2099-12-31';
            input.dispatchEvent(new Event('input', { bubbles: true }));
            const result = {
                today,
                max: input.max,
                label,
                rangeOverflow: input.validity.rangeOverflow,
                formValid: input.form.checkValidity(),
            };
            input.value = '';
            input.dispatchEvent(new Event('input', { bubbles: true }));
            return result;
        })()`);
        check(birthLimit?.max === birthLimit?.today, '挂号出生日期输入上限等于当前业务日期');
        check(birthLimit?.label.includes('不晚于 ' + birthLimit?.today),
            '出生日期标签写明不晚于当前业务日期');
        check(birthLimit?.rangeOverflow === true && birthLimit?.formValid === false,
            '未来出生日期触发浏览器约束校验，表单不能提交');

        await click('#pending-list', '退号');
        await waitFor('document.querySelector("#dialog")?.open === true');
        await evaluate(`(() => {
            const d = document.querySelector('#dialog');
            const t = d.querySelector('textarea');
            t.value = '浏览器退号测试';
            t.dispatchEvent(new Event('input', { bubbles: true }));
            [...d.querySelectorAll('button')].find((b) => b.textContent.trim() === '确认退号').click();
        })()`);
        await waitFor('document.querySelector("#dialog")?.open === false', 8000);
        await waitIdle();
        check(!(await text('#pending-list')).includes('待退号甲'), '退号后待签到列表不再显示该患者');
        check((await text('#notice')).includes('已退号'), '退号成功提示出现在通知区');
        await shot('07-intake-cancelled-1440x900.png');

        const beforeUiRegister = Number(
            await evaluate('Number(document.querySelector("#revision").textContent)'));
        const uiSubmitted = await evaluate(`(() => {
            const form = document.querySelector('#registration-panel form.stack-form');
            if (!form) return 'missing-form';
            const set = (name, value) => {
                const control = form.elements[name];
                control.value = value;
                control.dispatchEvent(new Event('input', { bubbles: true }));
                control.dispatchEvent(new Event('change', { bubbles: true }));
            };
            set('name', '界面新患者');
            set('sex', 'FEMALE');
            set('birthDate', '1990-01-01');
            form.querySelector('button[type="submit"]').click();
            return 'clicked';
        })()`);
        check(uiSubmitted === 'clicked', '界面新患者挂号表单可提交');
        await waitFor(`Number(document.querySelector("#revision").textContent) > ${beforeUiRegister}`);
        await waitIdle();
        const uiPatientId = await evaluate(`(async () => {
            const snapshot = (await (await fetch('/api/state')).json()).state;
            const patient = [...snapshot.patients].reverse()
                .find((item) => item.name === '界面新患者');
            return patient ? patient.id : null;
        })()`);
        check(uiPatientId === 'P0019',
            '界面新增患者自动获得顺序ID P0019，实际=' + uiPatientId);
        check((await text('#pending-list')).includes('界面新患者'), '界面新增患者进入待签到列表');
        const newPatientOpened = await evaluate(`(() => {
            const trigger = [...document.querySelectorAll('#pending-list .patient-link')]
                .find((item) => item.textContent.includes('界面新患者'));
            if (!trigger) return 'missing';
            trigger.click();
            return 'clicked';
        })()`);
        check(newPatientOpened === 'clicked', '界面新增患者姓名可打开患者资料');
        await waitFor('document.querySelector("#dialog")?.open === true');
        const newPatientFacts = await evaluate(`Object.fromEntries(
            [...document.querySelectorAll('#dialog .profile-fact')].map((node) => [
                node.querySelector('dt').textContent.trim(),
                node.querySelector('dd').textContent.trim(),
            ]))`);
        check(newPatientFacts['患者ID'] === 'P0019', '患者资料显示新的顺序患者ID P0019');
        await click('#dialog', '关闭');
        await waitFor('document.querySelector("#dialog")?.open === false');

        const cancelledOpened = await evaluate(`(() => {
            const trigger = [...document.querySelectorAll('#completed-panel .patient-link')]
                .find((item) => item.textContent.includes('待退号甲'));
            if (!trigger) return 'missing';
            trigger.focus();
            trigger.click();
            return 'clicked';
        })()`);
        check(cancelledOpened === 'clicked', '已取消记录的患者姓名仍可打开患者资料');
        await waitFor('document.querySelector("#dialog")?.open === true');
        const cancelledFacts = await evaluate(`Object.fromEntries(
            [...document.querySelectorAll('#dialog .profile-fact')].map((node) => [
                node.querySelector('dt').textContent.trim(),
                node.querySelector('dd').textContent.trim(),
            ]))`);
        check(cancelledFacts['是否签到'] === '否' && cancelledFacts['等候状态'] === '已取消',
            '未签到即退号的记录在资料中显示是否签到=否、等候状态=已取消');
        check(cancelledFacts['门诊时间'].includes('2026-12-21 10:30:00+08:00'),
            '退号后的资料仍保留计划门诊时间');
        await shot('12-patient-details-cancelled-1440x900.png');
        await click('#dialog', '关闭');
        await waitFor('document.querySelector("#dialog")?.open === false');

        await evaluate('location.hash = "#audit"');
        await waitFor('document.querySelector("#view-audit") && !document.querySelector("#view-audit").hidden');
        await sleep(120);
        const auditText = await text('#audit-log');
        check(auditText.includes('叫号') && auditText.includes('重呼') && auditText.includes('开始接诊')
            && auditText.includes('过号') && auditText.includes('恢复候诊') && auditText.includes('退号')
            && auditText.includes('完成当前'), '审计视图显示新动作文字标签');
        await shot('08-audit-1440x900.png');

        await evaluate('location.hash = "#workspace"');
        await sleep(100);
        const metrics = await evaluate(`(() => {
            const se = document.scrollingElement;
            return { scrollWidth: se.scrollWidth, scrollHeight: se.scrollHeight,
                innerWidth: window.innerWidth, innerHeight: window.innerHeight,
                rows: document.querySelectorAll('#final-queue tbody tr').length };
        })()`);
        report.finalMetrics = metrics;
        check(metrics.rows === 16, '回归结束时候诊队列 16 人');

        await evaluate('location.hash = "#control"');
        await waitFor('document.querySelector("#view-control") && !document.querySelector("#view-control").hidden');
        await sleep(150);
        const firstClockText = await text('#top-clock');
        await sleep(1200);
        const secondClockText = await text('#top-clock');
        check(firstClockText !== secondClockText, '顶部业务时间每秒实时走动');
        const controlText = await text('#view-control');
        check(controlText.includes('设为指定业务时间') && controlText.includes('操作员') && controlText.includes('还原系统时间'),
            '控制台视图可渲染：业务时间、还原系统时间与操作员');
        check(controlText.includes('候诊 / 已叫号 / 就诊中') && controlText.includes('已挂起 / 已过号'),
            '控制台账显示新状态计数');
        check(controlText.includes('下一位候选') || controlText.includes('当前接诊'), '控制台账显示接诊位或下一位候选');
        await click('#clock-bar', '+1 小时');
        const offsetAfterFastForward = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            return s.clock.offsetSeconds;
        })()`);
        check(offsetAfterFastForward >= 3600, '控制台快进按钮增加时间偏移量');
        await click('#clock-bar', '还原系统时间');
        const offsetAfterRestore = await evaluate(`(async () => {
            const s = (await (await fetch('/api/state')).json()).state;
            return s.clock.offsetSeconds;
        })()`);
        check(offsetAfterRestore === 0, '还原系统时间按钮把偏移量清零');
        await shot('09-control-1440x900.png');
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
    console.log(`browser state-machine QA: ${passed}/${report.assertions.length} assertions, `
        + `${report.failures.length} failures, ${report.console.length} console errors`);
    for (const failure of report.failures) console.log('FAIL ' + failure);
    for (const item of report.console) console.log('CONSOLE ' + item.kind + ': ' + item.text);
    process.exitCode = report.ok ? 0 : 1;
});
