// Drawing (pen pressure/tilt via CDP pen events, frame times at 2,000 strokes), text (typing, selection, clipboard,
// undo, IME composition), OPFS storage across reloads, and offline start after the service worker installed.
// Usage: node interact.mjs <dist> <outdir> [gpu|swiftshader]
import { chromium } from 'playwright-core';
import { serve } from './serve.mjs';
import fs from 'node:fs';

const [dist, out, mode = 'gpu'] = process.argv.slice(2);
const server = await serve(dist, 8933);
const url = 'http://127.0.0.1:8933/';
const args = mode === 'gpu' ? ['--enable-gpu', '--ignore-gpu-blocklist'] : [];
const udd = `${out}/profile-interact`;
fs.rmSync(udd, { recursive: true, force: true });
const ctx = await chromium.launchPersistentContext(udd, { executablePath: '/usr/bin/chromium', headless: true, args, viewport: { width: 1400, height: 1000 },
  permissions: ['clipboard-read', 'clipboard-write'] });
const page = ctx.pages()[0] || await ctx.newPage();
const logs = []; page.on('console', m => logs.push(m.text())); page.on('pageerror', e => logs.push('ERR ' + e.message));
const cdp = await ctx.newCDPSession(page);
const S = () => page.evaluate(() => ({ ...window.samesame }));
const res = { mode };
const sleep = ms => new Promise(r => setTimeout(r, ms));

async function penStroke(x0, y0, len, opts = {}) {
  const { pointerType = 'pen', steps = 120, intervalMs = 4 } = opts;
  const at = i => ({ x: x0 + len * i / steps, y: y0 + 40 * Math.sin(i / 12) });
  const ev = (type, i, force) => cdp.send('Input.dispatchMouseEvent', { type, ...at(i), button: 'left', buttons: type === 'mouseReleased' ? 0 : 1,
    clickCount: 1, pointerType, force, tiltX: 30, tiltY: -15 });
  await ev('mousePressed', 0, 0.2);
  for (let i = 1; i <= steps; i++) { await ev('mouseMoved', i, 0.2 + 0.7 * i / steps); await sleep(intervalMs); }
  await ev('mouseReleased', steps, 0);
  await sleep(200);
}

// ---- Drawing ----
for (const [label, hash] of [['empty', '#draw-0'], ['2000 strokes, bitmap cache', '#draw-2000'], ['2000 strokes, redraw all', '#draw-2000-nocache'], ['4000 strokes, redraw all', '#draw-4000-nocache']]) {
  await page.goto(url + hash); await page.reload();
  await page.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 60000 });
  if (hash !== '#draw-0') await page.waitForFunction(() => window.samesame.syntheticReady, null, { timeout: 60000 });
  await sleep(500);
  const r = [];
  for (let k = 0; k < 3; k++) { await penStroke(200 + k * 50, 400 + k * 120, 700); const s = await S(); r.push({ p50: s.frameP50, p95: s.frameP95, max: s.frameMax, over20: s.framesOver20, frames: s.frameCount, lastDrawMs: s.lastDrawMs }); }
  res['draw: ' + label] = r;
  if (hash === '#draw-2000') {
    const s = await S();
    res.pen = { composePointerType: s.composePointerType, composePressure: s.composePressure, domPressure: s.domPressure, domTiltX: s.domTiltX };
    await page.screenshot({ path: `${out}/web-draw-2000.png` });
    await penStroke(200, 800, 300, { pointerType: 'mouse' });
    const m = await S();
    res.mouse = { composePointerType: m.composePointerType, composePressure: m.composePressure, domPressure: m.domPressure };
  }
}

// ---- Text ----
await page.goto(url + '#text'); await page.reload();
await page.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 60000 });
await sleep(500);
await page.screenshot({ path: `${out}/web-text-before.png` });
const plainBox = { x: 300, y: 120 };
await page.mouse.click(plainBox.x, plainBox.y); await sleep(200);
await page.keyboard.press('End'); await page.keyboard.press('Control+End');
await page.keyboard.type(' Hello', { delay: 20 });
const t1 = (await S()).plainText;
// IME: Japanese composition (like ibus/mozc would send), then commit.
await cdp.send('Input.imeSetComposition', { text: 'に', selectionStart: 1, selectionEnd: 1 });
await cdp.send('Input.imeSetComposition', { text: 'にほ', selectionStart: 2, selectionEnd: 2 });
await cdp.send('Input.imeSetComposition', { text: 'にほんご', selectionStart: 4, selectionEnd: 4 });
await sleep(150);
const composing = (await S()).plainText;
await page.screenshot({ path: `${out}/web-text-composing.png` });
await cdp.send('Input.insertText', { text: '日本語' });
await sleep(150);
const t2 = (await S()).plainText;
// Hindi via insertText (what an IME commit does).
await cdp.send('Input.insertText', { text: ' नमस्ते' });
await sleep(150);
const t3 = (await S()).plainText;
// Select all + copy, then paste at the end.
await page.keyboard.press('Control+A'); await sleep(100); await page.keyboard.press('Control+C'); await sleep(300);
const clip = await page.evaluate(() => navigator.clipboard.readText().catch(e => 'ERR ' + e));
await page.keyboard.press('Control+End'); await sleep(100); await page.keyboard.press('Control+V'); await sleep(500);
const t4 = (await S()).plainText;
// Undo the paste.
await page.keyboard.press('Control+Z'); await sleep(300);
const t5 = (await S()).plainText;
// Undo granularity: type a word quickly, one Ctrl+Z.
await page.keyboard.press('Control+End'); await page.keyboard.type(' word', { delay: 15 }); await sleep(300);
const t5a = (await S()).plainText;
await page.keyboard.press('Control+Z'); await sleep(300);
const t5b = (await S()).plainText;
// Shift+Left selection then typing replaces it.
await page.keyboard.press('Control+End');
for (let i = 0; i < 3; i++) await page.keyboard.press('Shift+ArrowLeft');
await page.keyboard.type('XYZ'); await sleep(150);
const t6 = (await S()).plainText;
await page.screenshot({ path: `${out}/web-text-after.png` });
res.text = { afterTyping: t1, duringComposition: composing, afterImeCommit: t2, afterHindi: t3, clipboardAfterCopy: clip, afterPaste: t4, afterUndo: t5, typedWord: t5a, oneUndoAfterWord: t5b, afterShiftSelectReplace: t6 };

// ---- Storage (OPFS) across reload ----
await page.goto(url + '#storage'); await page.reload();
await page.waitForFunction(() => window.samesame && window.samesame.storedText !== undefined, null, { timeout: 60000 });
await sleep(300);
await page.screenshot({ path: `${out}/web-storage-before.png` });
await page.mouse.click(400, 100); await sleep(150);
await page.keyboard.press('Control+A');
const stamp = 'saved ' + Date.now();
await page.keyboard.type(stamp);
await sleep(300); // Compose Web applies typed text on the next frame; a click in the same frame sees the old value
await page.mouse.click(55, 164); await sleep(500);
await page.screenshot({ path: `${out}/web-storage-saved.png` });
await page.reload();
await page.waitForFunction(() => window.samesame && window.samesame.storedText !== undefined, null, { timeout: 60000 });
const after = await S();
res.storage = { wrote: stamp, savedText: after.savedText, readAfterReload: after.storedText, survived: after.storedText === stamp,
  persist: await page.evaluate(async () => ({ persisted: await navigator.storage.persisted(), persistRequest: await navigator.storage.persist(), estimate: await navigator.storage.estimate() })) };

// ---- Offline after install ----
await page.goto(url); await sleep(2000);
const sw = await page.evaluate(async () => { const r = await navigator.serviceWorker.getRegistration(); return { active: !!(r && r.active), controller: !!navigator.serviceWorker.controller, cached: (await (await caches.open('samesame-v1')).keys()).length }; });
server.close();
await ctx.setOffline(true);
await page.reload();
let offline;
try {
  await page.waitForFunction(() => window.samesame && window.samesame.noteReadyMs && window.samesame.fontsReadyMs, null, { timeout: 30000 });
  offline = { started: true, ...(await S()) };
} catch (e) { offline = { started: false, error: String(e) }; }
await page.screenshot({ path: `${out}/web-offline.png` });
res.offline = { sw, offline };
res.logs = logs.filter(l => !l.includes('WEBGL_debug_renderer_info')).slice(0, 30);
console.log(JSON.stringify(res, null, 1));
fs.writeFileSync(`${out}/interact-${mode}.json`, JSON.stringify(res, null, 1));
await ctx.close();
