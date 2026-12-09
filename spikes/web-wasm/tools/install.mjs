// PWA installability as Chrome sees it (manifest, icons, SW with fetch handler). Usage: node install.mjs <dist> <out>
import { chromium } from 'playwright-core';
import { serve } from './serve.mjs';
import fs from 'node:fs';
const [dist, out] = process.argv.slice(2);
const server = await serve(dist, 8936);
fs.rmSync(`${out}/profile-install`, { recursive: true, force: true });
const browser = await chromium.launchPersistentContext(`${out}/profile-install`, { executablePath: '/usr/bin/chromium', headless: true });
const page = browser.pages()[0] || await browser.newPage();
await page.goto('http://127.0.0.1:8936/');
await page.waitForFunction(() => window.samesame && window.samesame.fontsReadyMs, null, { timeout: 60000 });
await page.waitForTimeout(2000);
const cdp = await browser.newCDPSession(page);
const errors = await cdp.send('Page.getInstallabilityErrors');
const manifest = await cdp.send('Page.getAppManifest');
const res = { installabilityErrors: errors.installabilityErrors, manifestErrors: manifest.errors, manifestUrl: manifest.url };
console.log(JSON.stringify(res, null, 1));
fs.writeFileSync(`${out}/install.json`, JSON.stringify(res, null, 1));
await browser.close(); server.close();
