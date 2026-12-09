// The same production web build in Electron: served from a privileged app:// scheme (wasm streaming, fetch, OPFS
// work like on https), no network needed. One native extra: window.samesameNative.openFile() (preload) opens a
// note through the OS file dialog. SAMESAME_TEST_OPEN=<path> answers the dialog for automated checks.
const { app, BrowserWindow, protocol, net, ipcMain, dialog, session } = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const { pathToFileURL } = require('node:url');

const WEB = path.join(__dirname, 'web');
protocol.registerSchemesAsPrivileged([
  { scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, corsEnabled: true, stream: true } },
]);

ipcMain.handle('open-file', async (e) => {
  let file = process.env.SAMESAME_TEST_OPEN;
  if (!file) {
    const r = await dialog.showOpenDialog(BrowserWindow.fromWebContents(e.sender), {
      properties: ['openFile'], filters: [{ name: 'SameSame note', extensions: ['ssnote'] }],
    });
    if (r.canceled || !r.filePaths.length) return null;
    file = r.filePaths[0];
  }
  return { name: path.basename(file), bytes: fs.readFileSync(file) };
});

app.whenReady().then(() => {
  // SAMESAME_OFFLINE=1: cancel every http(s)/ws request, to prove it needs no network.
  if (process.env.SAMESAME_OFFLINE === '1') {
    session.defaultSession.webRequest.onBeforeRequest((d, cb) => cb({ cancel: /^(https?|wss?):/.test(d.url) }));
  }
  protocol.handle('app', (req) => {
    const p = decodeURIComponent(new URL(req.url).pathname);
    const file = path.normalize(path.join(WEB, p === '/' ? 'index.html' : p));
    if (!file.startsWith(WEB)) return new Response('', { status: 404 });
    return net.fetch(pathToFileURL(file).toString());
  });
  const win = new BrowserWindow({
    width: 1280, height: 900, show: process.env.SAMESAME_HIDE !== '1',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, sandbox: true },
  });
  win.loadURL('app://samesame/' + (process.env.SAMESAME_HASH || ''));
});
app.on('window-all-closed', () => app.quit());
