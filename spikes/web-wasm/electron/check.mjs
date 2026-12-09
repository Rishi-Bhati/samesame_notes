// Launches the Electron app (hidden window) with the network blocked, waits for the note, opens a file through the
// native-dialog path and reports timings. Usage: node check.mjs <note file> <out dir>
import { _electron as electron } from '../tools/node_modules/playwright-core/index.mjs';
import path from 'node:path';
import fs from 'node:fs';

const [note, out] = process.argv.slice(2);
const res = {};
const t0 = Date.now();
const here = path.dirname(new URL(import.meta.url).pathname);
const app = await electron.launch({ executablePath: path.join(here, 'node_modules/electron/dist/electron'), args: ['.'], cwd: path.dirname(new URL(import.meta.url).pathname),
  env: { ...process.env, SAMESAME_TEST_OPEN: note, SAMESAME_HIDE: '1', SAMESAME_OFFLINE: '1' } });
const win = await app.firstWindow();
await win.waitForFunction(() => window.samesame && window.samesame.noteReadyMs && window.samesame.fontsReadyMs, null, { timeout: 60000 });
res.launchToNoteReadyMs = Date.now() - t0;
res.page = await win.evaluate(() => ({ ...window.samesame, native: !!window.samesameNative, online: navigator.onLine}));
res.externalFetch = await win.evaluate(() => fetch('https://example.com', { mode: 'no-cors' }).then(() => 'reached network').catch(e => 'blocked: ' + e.message));
// "Open file" tab = 5th tab; the click calls window.samesameNative.openFile() -> main process dialog.
const vp = await win.evaluate(() => ({ w: innerWidth }));
await win.mouse.click(vp.w * 0.9, 24);
await win.waitForFunction(() => window.samesame.openedFile, null, { timeout: 20000 });
await win.waitForTimeout(500);
res.opened = await win.evaluate(() => window.samesame.openedFile);
await win.screenshot({ path: `${out}/electron-opened.png` });
// OPFS in Electron
res.opfs = await win.evaluate(async () => { const r = await navigator.storage.getDirectory(); const d = await r.getDirectoryHandle('t', { create: true }); const f = await d.getFileHandle('x', { create: true }); const w = await f.createWritable(); await w.write('ok'); await w.close(); return await (await f.getFile()).text(); });
res.memory = await app.evaluate(async ({ app }) => app.getAppMetrics().map(m => ({ type: m.type, mb: Math.round(m.memory.workingSetSize / 1024) })));
await app.close();
console.log(JSON.stringify(res, null, 1));
fs.writeFileSync(`${out}/electron.json`, JSON.stringify(res, null, 1));
