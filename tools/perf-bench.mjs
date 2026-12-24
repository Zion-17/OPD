// Write-path benchmark for the OPD demo. Starts an isolated server on a temp port/data dir.
// Usage: node tools/perf-bench.mjs --out benchmarks/perf-before.json [--port 18295] [--writes 120]
import http from 'node:http';
import { spawn, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const argv = process.argv.slice(2);
function opt(name, fallback) {
  const i = argv.indexOf('--' + name);
  return i >= 0 && i + 1 < argv.length ? argv[i + 1] : fallback;
}
const port = Number(opt('port', '18295'));
const writes = Number(opt('writes', '120'));
const reads = Number(opt('reads', '120'));
const out = opt('out', '');
const label = opt('label', '');
const classes = opt('classes', 'build/classes');
const dataDir = join(root, 'benchmarks', '.perf-data-' + process.pid);

const agent = new http.Agent({ keepAlive: true, maxSockets: 1 });
function request(method, path, body) {
  return new Promise((resolvePromise, reject) => {
    const payload = body === undefined ? null : Buffer.from(JSON.stringify(body), 'utf8');
    const req = http.request(
      {
        host: '127.0.0.1', port, method, path, agent,
        headers: payload === null ? {} : {
          'Content-Type': 'application/json',
          'Content-Length': payload.length,
        },
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          let parsed = null;
          try { parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { /* status only */ }
          resolvePromise({ status: res.statusCode, body: parsed });
        });
      },
    );
    req.on('error', reject);
    if (payload !== null) req.write(payload);
    req.end();
  });
}

function stats(values) {
  const sorted = [...values].sort((a, b) => a - b);
  const pct = (p) => sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil(p * sorted.length) - 1))];
  const round = (n) => Math.round(n * 1000) / 1000;
  const total = sorted.reduce((a, b) => a + b, 0);
  return {
    count: sorted.length,
    totalMs: round(total),
    meanMs: round(total / sorted.length),
    p50Ms: round(pct(0.5)),
    p95Ms: round(pct(0.95)),
    maxMs: round(sorted[sorted.length - 1]),
    opsPerSecond: round(sorted.length / (total / 1000)),
  };
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  if (existsSync(dataDir)) throw new Error('temp data dir already exists: ' + dataDir);
  mkdirSync(dataDir, { recursive: true });
  const child = spawn(
    'java',
    ['-Dfile.encoding=UTF-8', '-cp', resolve(root, classes), 'opd.App',
      '--port', String(port), '--data-dir', dataDir, '--web-dir', join(root, 'web')],
    { cwd: root, stdio: 'ignore' },
  );
  try {
    let up = false;
    for (let i = 0; i < 100 && !up; i++) {
      try {
        const health = await request('GET', '/api/health');
        up = health.status === 200;
      } catch { /* still starting */ }
      if (!up) await sleep(100);
    }
    if (!up) throw new Error('server did not become healthy on port ' + port);

    let state = (await request('GET', '/api/state')).body.state;
    let rev = state.revision;
    const example = await request('POST', '/api/demo/example', { expectedRevision: rev });
    if (example.status !== 200) throw new Error('example failed: ' + JSON.stringify(example.body));
    rev = example.body.state.revision;

    // Warm up both paths (JIT, file system, TCP).
    for (let i = 0; i < 15; i++) {
      const r = await request('POST', '/api/clock/advance', { expectedRevision: rev, seconds: 1 });
      if (r.status !== 200) throw new Error('warmup failed: ' + JSON.stringify(r.body));
      rev = r.body.state.revision;
    }

    const writeMs = [];
    for (let i = 0; i < writes; i++) {
      const t0 = process.hrtime.bigint();
      const r = await request('POST', '/api/clock/advance', { expectedRevision: rev, seconds: 1 });
      const dt = Number(process.hrtime.bigint() - t0) / 1e6;
      if (r.status !== 200) throw new Error('write failed: ' + JSON.stringify(r.body));
      rev = r.body.state.revision;
      writeMs.push(dt);
    }

    const readMs = [];
    for (let i = 0; i < reads; i++) {
      const t0 = process.hrtime.bigint();
      const r = await request('GET', '/api/state');
      const dt = Number(process.hrtime.bigint() - t0) / 1e6;
      if (r.status !== 200) throw new Error('read failed');
      readMs.push(dt);
    }

    // A larger-state write pass: 160 completed visits + 1 active. Built through the
    // public API so the same script works before and after the model change.
    const report = {
      label,
      at: new Date().toISOString(),
      node: process.version,
      writes,
      reads,
      writePipeline: stats(writeMs),
      readState: stats(readMs),
      stateBytesApprox: Buffer.byteLength(JSON.stringify((await request('GET', '/api/state')).body.state), 'utf8'),
      finalRevision: rev,
    };
    if (out) writeFileSync(resolve(root, out), JSON.stringify(report, null, 2) + '\n', 'utf8');
    console.log(JSON.stringify(report, null, 2));
  } finally {
    if (process.platform === 'win32') {
      spawnSync('taskkill', ['/pid', String(child.pid), '/T', '/F'], { stdio: 'ignore' });
    } else {
      child.kill('SIGKILL');
    }
    agent.destroy();
    await sleep(300);
    try { rmSync(dataDir, { recursive: true, force: true }); } catch { /* best effort */ }
  }
}

main().catch((error) => {
  console.error(error.stack || String(error));
  process.exitCode = 1;
});
