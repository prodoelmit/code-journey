#!/usr/bin/env node
// Real-browser check of a built ticket page, under the same CSP the artifact server sends (sandbox, no scripts).
//   node browser_check.mjs BUNDLE_DIR [--expect-pr N]      serve the bundle locally with the sandbox CSP
//   node browser_check.mjs --url https://artifacts.prodoelmit.me/b/<hash>/   check a published bundle
// Needs chrome-headless-shell (never Google Chrome.app): CHROME_HEADLESS_SHELL env, or the newest one under
// ~/.cache/ticket-page (npx @puppeteer/browsers install chrome-headless-shell@stable --path ~/.cache/ticket-page),
// and node >= 22 (global WebSocket/fetch). Without the shell the check prints SKIP and exits 0. Exit 1 on a failed check.
// The shell always dies with the check: own process group, signal/exit handlers, and a detached watchdog for SIGKILL.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { spawn } from 'node:child_process';
import { findShell } from './headless_shell.mjs';

const CSP = 'sandbox allow-downloads allow-popups allow-popups-to-escape-sandbox';
const MIME = { '.html': 'text/html; charset=utf-8', '.png': 'image/png', '.jpg': 'image/jpeg', '.gif': 'image/gif', '.webp': 'image/webp' };
const args = process.argv.slice(2);
const opt = (name) => { const i = args.indexOf(name); return i < 0 ? null : args.splice(i, 2)[1]; };
const url = opt('--url'), expectPr = opt('--expect-pr');
const dir = args[0] && path.resolve(args[0]);
if (!url && !dir) { console.error('usage: browser_check.mjs BUNDLE_DIR | --url URL'); process.exit(2); }

let server, base = url;
if (!url) {
  server = http.createServer((req, res) => {
    let p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    // like the real artifact server: the bundle root serves index.html, no directory index below it
    if (p === '/') p = '/index.html';
    const file = path.join(dir, path.normalize(p));
    if (!file.startsWith(dir) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) { res.writeHead(404); return res.end('no'); }
    res.writeHead(200, { 'content-type': MIME[path.extname(file)] || 'application/octet-stream', 'content-security-policy': CSP });
    res.end(fs.readFileSync(file));
  }).listen(0, '127.0.0.1');
  await new Promise((r) => server.once('listening', r));
  base = `http://127.0.0.1:${server.address().port}/`;
}

const shell = findShell();
if (!shell) {
  console.log('SKIP browser check: chrome-headless-shell is not installed (npx @puppeteer/browsers install chrome-headless-shell@stable --path ~/.cache/ticket-page, or set CHROME_HEADLESS_SHELL). Google Chrome.app is never used.');
  server?.close();
  process.exit(0);
}
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'tp-chrome-'));
const chrome = spawn(shell, ['--disable-gpu', '--no-first-run', `--user-data-dir=${profile}`,
  '--remote-debugging-port=0', '--window-size=1200,800', 'about:blank'], { stdio: ['ignore', 'ignore', 'pipe'], detached: true });
const pgid = chrome.pid;
// SIGKILL of this process cannot be handled and macOS has no parent-death signal: a detached sh polls our pid and reaps the group.
const watchdog = spawn('sh', ['-c', 'while kill -0 "$1" 2>/dev/null; do sleep 0.5; done; kill -TERM -- "-$2" 2>/dev/null; sleep 1; kill -KILL -- "-$2" 2>/dev/null; rm -rf "$3"',
  'sh', String(process.pid), String(pgid), profile], { stdio: 'ignore', detached: true });
watchdog.unref();
let cleaned = false;
const cleanup = () => {
  if (cleaned) return; cleaned = true;
  for (const sig of ['SIGTERM', 'SIGKILL']) { try { process.kill(-pgid, sig); } catch {} }
  try { watchdog.kill(); } catch {}
  fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
  try { server?.close(); } catch {}
};
process.on('exit', cleanup);
for (const [sig, code] of [['SIGINT', 130], ['SIGTERM', 143], ['SIGHUP', 129]]) process.on(sig, () => { cleanup(); process.exit(code); });
process.on('uncaughtException', (e) => { console.error(e); cleanup(); process.exit(1); });
process.on('unhandledRejection', (e) => { console.error(e); cleanup(); process.exit(1); });
// opt-in (the python test sets it): if whoever started us is killed, we are reparented; clean up and go
if (process.env.TP_WATCH_PARENT) { const pp = process.ppid; setInterval(() => { if (process.ppid !== pp) process.exit(143); }, 500); }
const wsUrl = await new Promise((resolve, reject) => {
  let buf = '';
  chrome.stderr.on('data', (d) => { buf += d; const m = /DevTools listening on (ws:\/\/\S+)/.exec(buf); if (m) resolve(m[1]); });
  chrome.once('exit', () => reject(new Error('chrome exited before it was ready')));
  setTimeout(() => reject(new Error('chrome did not start')), 15000);
});
const ws = new WebSocket(wsUrl);
await new Promise((r) => ws.addEventListener('open', r));
let id = 0; const pending = new Map(); const waiters = [];
ws.addEventListener('message', (e) => {
  const m = JSON.parse(e.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
  else waiters.forEach((w) => w(m));
});
const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  const n = ++id; pending.set(n, (m) => (m.error ? reject(new Error(method + ': ' + m.error.message)) : resolve(m.result)));
  ws.send(JSON.stringify({ id: n, method, params, sessionId }));
});
const { targetId } = await send('Target.createTarget', { url: 'about:blank' });
const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
const cdp = (m, p) => send(m, p, sessionId);
await cdp('Page.enable');
const loaded = () => new Promise((r) => { const w = (m) => { if (m.method === 'Page.loadEventFired' && m.sessionId === sessionId) { waiters.splice(waiters.indexOf(w), 1); r(); } }; waiters.push(w); });
const goto = async (u) => { const l = loaded(); await cdp('Page.navigate', { url: u }); await l; };
const ev = async (expr) => (await cdp('Runtime.evaluate', { expression: expr, returnByValue: true })).result.value;

const failures = []; let checks = 0;
const check = (ok, msg) => { checks++; if (!ok) failures.push(msg); console.log((ok ? 'ok   ' : 'FAIL ') + msg); };
const RU = /[А-Яа-я]{4}/, EN_NOTE = 'PR is not open yet';
const state = () => ev(`JSON.stringify({lang: document.documentElement.lang, text: document.body.innerText,
  scripts: document.scripts.length, hdr: (()=>{const h=document.querySelector('header');const r=h.getBoundingClientRect();
  return {pos:getComputedStyle(h).position, top:r.top, h:r.height}})(),
  links: [...document.querySelectorAll('header a')].map(a=>a.getAttribute('href')),
  toggle: [...document.querySelectorAll('.toggle a')].map(a=>[a.textContent,a.getAttribute('href'),getComputedStyle(a).backgroundColor])})`).then(JSON.parse);

// test hooks for the cleanup tests (test_cleanup.py)
const fault = process.env.TP_TEST_FAULT;
if (fault === 'exception') throw new Error('injected exception');
if (fault === 'hold') { console.log('HOLDING'); await new Promise(() => setInterval(() => {}, 1000)); }
await goto(base);
let ru = await state();
check(fault !== 'fail' && ru.lang === 'ru' && RU.test(ru.text) && !/\bPR is not open yet\b|\bWhat changed\b/.test(ru.text), 'RU page: Russian text visible, English hidden');
check(ru.scripts === 0, 'page has no <script> (the server sandbox would block it anyway)');
const prLinks = (s) => s.links.filter((h) => /github\.com\/musescore\/MuseScore\/pull\/\d+$/i.test(h));
if (expectPr) check(prLinks(ru).some((h) => h.endsWith('/pull/' + expectPr)), `header holds the PR link #${expectPr}`);
else check(prLinks(ru).length > 0 || /не открыт/.test(ru.text.slice(0, 400)), 'header holds a PR link, or says the PR is not open yet');
check(ru.toggle.length === 2 && ru.toggle[0][0] === 'RU' && ru.toggle[1][0] === 'EN', 'header holds the RU/EN toggle');
await ev('window.scrollTo(0, 3000)');
const scrolled = await state();
check(Math.abs(scrolled.hdr.top) < 1, 'header stays at the top after scrolling to the bottom (fixed above the panes, sticky when stacked)');

// the real user path: click EN in the toggle
await ev("document.querySelector('.toggle .b-en').click()");
await new Promise((r) => setTimeout(r, 1500));
const en = await state();
check(en.lang === 'en' && !RU.test(en.text.replace(/RU|EN/g, '')), 'click EN: navigates to the English page, no Russian text visible');
check(Math.abs(en.hdr.top) < 1 && en.toggle.length === 2, 'English page has the sticky header and the toggle too');
for (const sel of ['img']) {
  const bad = await ev(`[...document.images].filter(i=>!i.complete||i.naturalWidth===0).length`);
  check(bad === 0, 'English page: every <img> loaded (relative paths climb to the bundle root)');
}
await ev("document.querySelector('.toggle .b-ru').click()");
await new Promise((r) => setTimeout(r, 1500));
check((await state()).lang === 'ru', 'click RU: back to the Russian page');

// ?lang=en cannot be honoured: the sandbox forbids scripts and the static server ignores the query
await goto(base + '?lang=en');
const q = await state();
check(q.lang === 'ru', 'NOTE ?lang=en on the page root still gives RU (expected: no script runs, the query is ignored) - use en/index.html');
await goto(base + 'en/index.html?lang=en');
check((await state()).lang === 'en', 'en/index.html directly is English');

// split view: the story pane and the code pane scroll on their own; code links are plain #anchors
const snap = () => ev(`JSON.stringify((()=>{const t=document.getElementById('textpane'),c=document.getElementById('codepane');
  return {t:t.scrollTop, c:c.scrollTop, cScrollable:c.scrollHeight>c.clientHeight+2, tScrollable:t.scrollHeight>t.clientHeight+2,
  win:[window.scrollX,window.scrollY,document.documentElement.scrollTop,document.body.scrollTop,document.scrollingElement.scrollTop],
  hash:location.hash, target:(document.querySelector(':target')||{}).id||null}})())`).then(JSON.parse);
const rectOf = (sel) => ev(`JSON.stringify((()=>{const e=${sel};if(!e)return null;const r=e.getBoundingClientRect();return {x:r.x,y:r.y,w:r.width,h:r.height}})())`).then(JSON.parse);
const inPane = (r, pane) => r && r.y >= pane.y - 2 && r.y + Math.min(r.h, 40) <= pane.y + pane.h + 2;
const click = async (sel) => {
  await ev(`(${sel}).scrollIntoView({block:'nearest'})`);
  const r = await rectOf(sel);
  const x = r.x + Math.min(r.w, 40) / 2, y = r.y + Math.min(r.h, 12) / 2;
  await cdp('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
  await cdp('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount: 1 });
  await cdp('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 });
  await new Promise((r) => setTimeout(r, 400));
};
const splitCheck = async (label, page, w, h) => {
  await cdp('Emulation.setDeviceMetricsOverride', { width: w, height: h, deviceScaleFactor: 1, mobile: false });
  await goto(page);
  const refs = await ev(`document.querySelectorAll('#textpane .refs a').length`);
  if (!refs) { console.log(`skip ${label}: the bundle has no code links`); return; }
  const wide = await ev(`getComputedStyle(document.getElementById('codepane')).overflowY === 'auto'`);
  check(wide === (w >= 900), `${label}: ${w >= 900 ? 'two scrolling panes' : 'panes stacked'} at ${w}px`);
  const last = `[...document.querySelectorAll('#textpane .refs a')].pop()`;
  const href = await ev(`${last}.getAttribute('href')`);
  const target = href.slice(1);
  check(/^#s\d+-(code|link|diff)\d+$/.test(href), `${label}: the code link in the story is a plain #anchor (${href})`);
  const step = await ev(`${last}.closest('.step').id`);
  await ev(`${last}.scrollIntoView({block:'center'})`);
  const before = await snap();
  await click(last);
  const after = await snap();
  const box = await rectOf(`document.getElementById('${target}')`);
  const codePane = await rectOf(`document.getElementById('codepane')`);
  check(after.hash === href && after.target === target, `${label}: click sets the hash and :target to the code block`);
  if (wide) {
    check(after.t === before.t, `${label}: the story pane did not move (${before.t} -> ${after.t})`);
    check(!after.cScrollable || after.c !== before.c || before.c === 0 && inPane(box, codePane),
      `${label}: the code pane scrolled to the block (${before.c} -> ${after.c})`);
    check(inPane(box, codePane), `${label}: the code block is visible in the code pane`);
    check(after.win.every((v) => v === 0), `${label}: the page window did not scroll (${after.win})`);
  } else {
    const vh = await ev('innerHeight');
    check(box && box.y >= -2 && box.y < vh, `${label}: the code block is scrolled into view`);
  }
  const win1 = after.win.slice();
  await click(`document.querySelector('#${target} .back')`);
  const back = await snap();
  const stepBox = await rectOf(`document.getElementById('${step}')`);
  check(back.hash === '#' + step && back.target === step, `${label}: the back link from the code returns to ${step}`);
  if (wide) {
    const textPane = await rectOf(`document.getElementById('textpane')`);
    check(inPane(stepBox, textPane), `${label}: the step is visible in the story pane`);
    check(back.c === after.c, `${label}: the code pane stayed where it was on the way back (${after.c} -> ${back.c})`);
    check(back.win.every((v) => v === 0), `${label}: the page window did not scroll on the way back (${back.win})`);
  } else {
    const hdr = await rectOf(`document.querySelector('header')`);
    check(stepBox && stepBox.y >= -2 && stepBox.y < 800, `${label}: the step is scrolled into view`);
    check(Math.abs(hdr.y) < 1, `${label}: header stays at the top`);
  }
  const wideOverflow = await ev(`document.documentElement.scrollWidth > innerWidth + 1`);
  check(!wideOverflow, `${label}: no horizontal page overflow`);
};
for (const [lang, page] of [['RU', base], ['EN', base + 'en/index.html']]) {
  await splitCheck(`${lang} wide`, page, 1200, 800);
  await splitCheck(`${lang} narrow`, page, 600, 800);
}
await cdp('Emulation.clearDeviceMetricsOverride');

if (!url) {
  const r = await fetch(base + 'en/');
  check(r.status === 404, 'local server: nested directory en/ is 404 like the real server');
}

console.log(`${checks - failures.length}/${checks} checks passed`);
ws.close();
cleanup();
process.exit(failures.length ? 1 : 0);
