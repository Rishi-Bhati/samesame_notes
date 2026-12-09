// Throttled cold loads, viewer screenshots and pixel-exact page renders for the desktop Skia golden comparison.
// Usage: node compare.mjs <dist> <outdir>
import { chromium } from 'playwright-core';
import { serve } from './serve.mjs';
import fs from 'node:fs';

const [dist, out] = process.argv.slice(2);
const server = await serve(dist, 8932);
const url = 'http://127.0.0.1:8932/';
const browser = await chromium.launch({ executablePath: '/usr/bin/chromium', headless: true, args: ['--enable-gpu', '--ignore-gpu-blocklist'] });
const res = { throttled: {} };

let port = 8940;
// Warm the shared brotli cache so throttled runs measure transfer, not compression.
{ const w = await browser.newPage(); await w.goto(url); await w.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 60000 }); await w.close(); }
for (const [name, mbps, rttMs] of [['cable-50Mbps-20ms', 50, 20], ['dsl-20Mbps-40ms', 20, 40], ['fast4g-9Mbps-60ms', 9, 60]]) {
  const s = await serve(dist, ++port, true, { mbps, rttMs });
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(`http://127.0.0.1:${port}/`);
  await page.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 120000 });
  res.throttled[name] = await page.evaluate(() => ({ fcp: performance.getEntriesByName('first-contentful-paint')[0]?.startTime, noteReadyMs: window.samesame.noteReadyMs, fontsReadyMs: window.samesame.fontsReadyMs }));
  await ctx.close(); s.close();
}

{
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  const page = await ctx.newPage();
  const logs = []; page.on('console', m => logs.push(m.text())); page.on('pageerror', e => logs.push('ERR ' + e.message));
  await page.goto(url);
  await page.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 60000 });
  await page.waitForTimeout(500);
  await page.screenshot({ path: `${out}/web-viewer-top.png` });
  await page.mouse.move(640, 500); await page.mouse.wheel(0, 900); await page.waitForTimeout(400);
  await page.screenshot({ path: `${out}/web-viewer-scrolled.png` });
  res.logs = logs;
  await ctx.close();
}

for (const p of [0, 1]) for (const theme of ['light', 'dark']) for (const ink of ['', '-ink']) {
  const ctx = await browser.newContext({ viewport: { width: 600, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  await page.goto(`${url}#compare-${p}-${theme}${ink}`);
  await page.waitForFunction(() => window.samesame && window.samesame.compareReady, null, { timeout: 60000 });
  const h = await page.evaluate(() => window.samesame.compareHeight);
  await page.screenshot({ path: `${out}/web-fixture-page${p}${ink}-${theme}.png`, clip: { x: 0, y: 0, width: 540, height: Math.min(h, 900) } });
  await ctx.close();
}
console.log(JSON.stringify(res, null, 1));
fs.writeFileSync(`${out}/compare.json`, JSON.stringify(res, null, 1));
await browser.close(); server.close();
