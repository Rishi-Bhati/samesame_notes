// First (cold) and warm load times + memory in headless Chromium. Usage: node load.mjs <dist> <outdir>
import { chromium } from 'playwright-core';
import { serve } from './serve.mjs';
import fs from 'node:fs';
import { execSync } from 'node:child_process';

const [dist, out] = process.argv.slice(2);
const server = await serve(dist, 8931);
const url = 'http://127.0.0.1:8931/';
const results = [];
const wait = page => page.waitForFunction(() => window.samesame && window.samesame.noteReadyMs && window.samesame.fontsReadyMs, null, { timeout: 60000 });
const timing = page => page.evaluate(() => {
  const n = performance.getEntriesByType('navigation')[0];
  const fcp = performance.getEntriesByName('first-contentful-paint')[0];
  return { responseEnd: n.responseEnd, domContentLoaded: n.domContentLoadedEventEnd, load: n.loadEventEnd, fcp: fcp ? fcp.startTime : null,
    ...window.samesame, transferred: performance.getEntriesByType('resource').reduce((a, r) => a + (r.transferSize || 0), 0) + n.transferSize };
});
for (let run = 0; run < 3; run++) {
  const udd = `${out}/profile-load-${run}`;
  fs.rmSync(udd, { recursive: true, force: true });
  const ctx = await chromium.launchPersistentContext(udd, { executablePath: '/usr/bin/chromium', headless: true, viewport: { width: 1280, height: 900 } });
  const page = ctx.pages()[0] || await ctx.newPage();
  await page.goto(url); await wait(page);
  const cold = await timing(page);
  await page.waitForTimeout(1500); // let the SW finish precaching
  await page.reload(); await wait(page);
  const warm = await timing(page);
  const cdp = await ctx.newCDPSession(page);
  await cdp.send('Performance.enable');
  const m = Object.fromEntries((await cdp.send('Performance.getMetrics')).metrics.map(x => [x.name, x.value]));
  let rss = 0;
  try { rss = Number(execSync(`ps -o rss= -C chromium --sort=-rss | head -1`).toString().trim()) * 1024; } catch {}
  results.push({ run, cold, warm, jsHeapUsedMB: m.JSHeapUsedSize / 1048576, jsHeapTotalMB: m.JSHeapTotalSize / 1048576, largestChromiumRssMB: rss / 1048576 });
  await ctx.close();
}
console.log(JSON.stringify(results, null, 1));
fs.writeFileSync(`${out}/load.json`, JSON.stringify(results, null, 1));
server.close();
