import { spawnSync } from "node:child_process";
import { readFileSync, readdirSync, writeFileSync, mkdirSync } from "node:fs";
import path from "node:path";
import process from "node:process";

const args = process.argv.slice(2);
const option = (name, fallback) => {
    const index = args.indexOf(name);
    return index >= 0 && index + 1 < args.length ? args[index + 1] : fallback;
};
const output = path.resolve(option("--out", "docs/qa/evidence/static.json"));
const webRoot = path.resolve("web");
const files = [];

function walk(directory) {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
        const full = path.join(directory, entry.name);
        if (entry.isDirectory()) {
            walk(full);
        } else {
            files.push(path.relative(webRoot, full).replaceAll("\\", "/"));
        }
    }
}
walk(webRoot);
files.sort();

const report = {
    capturedAt: new Date().toISOString(),
    files,
    checks: [],
    failures: [],
};

function check(id, condition, message, actual = null) {
    const entry = { id, ok: Boolean(condition), message, actual };
    report.checks.push(entry);
    if (!entry.ok) report.failures.push(entry);
}

for (const file of files.filter((item) => item.endsWith(".js"))) {
    const content = readFileSync(path.join(webRoot, file), "utf8");
    const result = spawnSync(process.execPath, ["--input-type=module", "--check"], {
        input: content,
        encoding: "utf8",
    });
    check(`syntax.${file}`, result.status === 0, `${file} ES module 语法通过`, result.stderr.trim());
}

const codeFiles = files.filter((file) => file.endsWith(".js"));
const allCode = codeFiles.map((file) => ({ file, text: readFileSync(path.join(webRoot, file), "utf8") }));
const html = readFileSync(path.join(webRoot, "index.html"), "utf8");
const css = readFileSync(path.join(webRoot, "styles.css"), "utf8");
for (const pattern of [/\binnerHTML\b/, /\bouterHTML\b/, /\beval\s*\(/, /new\s+Function\b/, /document\.write\b/]) {
    const matches = allCode.flatMap(({ file, text }) => pattern.test(text) ? [file] : []);
    check(`ban.${pattern}`, matches.length === 0, `前端 JS 不含危险模式 ${pattern}`, matches);
}
check("ban.inline-script", !/<script(?![^>]*\bsrc=)[^>]*>/i.test(html), "首页不含内联脚本");
check("ban.inline-event", !/\son(?:click|load|error|submit|change|input|keydown|keyup)\s*=/i.test(html),
    "首页不含内联事件处理属性");
check("ban.remote-reference", !/(?:src|href)\s*=\s*["'](?:https?:)?\/\//i.test(html)
    && !/url\(\s*["']?(?:https?:)?\/\//i.test(css)
    && !/from\s+["'](?:https?:)?\/\//i.test(allCode.map((item) => item.text).join("\n")),
    "运行时 HTML/CSS/JS 不引用远程脚本、样式、字体或模块");
check("css.braces", [...css].reduce((depth, char) => depth + (char === "{" ? 1 : char === "}" ? -1 : 0), 0) === 0,
    "styles.css 花括号平衡");
check("html.lang", html.includes('<html lang="zh-CN">'), "首页 lang 为 zh-CN");
check("html.skip-link", html.includes('class="skip-link" href="#main"'), "首页提供跳到主要内容链接");
check("html.favicon", html.includes('href="/favicon.svg"'), "首页声明本地 favicon 避免默认 404");

const staticSource = readFileSync(path.resolve("src/main/java/opd/http/StaticFiles.java"), "utf8");
const allowBlock = /ALLOWED_FILES\s*=\s*Set\.of\(([\s\S]*?)\);/.exec(staticSource)?.[1] ?? "";
const allowed = [...allowBlock.matchAll(/"([^"]+)"/g)].map((match) => match[1]).sort();
check("whitelist.exact", JSON.stringify(allowed) === JSON.stringify(files),
    "web/ 下运行时文件与 StaticFiles 白名单逐项一致（无多漏）", { allowed, files });
check("csp.script-self", staticSource.includes("script-src 'self'") && staticSource.includes("default-src 'self'"),
    "静态 CSP 保持 default-src/script-src 'self'");

mkdirSync(path.dirname(output), { recursive: true });
writeFileSync(output, `${JSON.stringify(report, null, 2)}\n`);
for (const failure of report.failures) {
    console.log(`FAIL ${failure.id} ${failure.message} actual=${JSON.stringify(failure.actual)}`);
}
console.log(`QA static: ${report.checks.length - report.failures.length}/${report.checks.length} checks passed`);
process.exitCode = report.failures.length ? 1 : 0;
