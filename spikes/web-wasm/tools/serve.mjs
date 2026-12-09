// Static server for the production build with brotli (like a real host / Cloudflare), correct wasm MIME type.
// Usage: node serve.mjs <dist dir> <port> [--no-compress]
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

/**
 * [throttle] = { mbps, rttMs }: one shared link (all responses split the bandwidth), each response waits one RTT first.
 * Done in the server because CDP network emulation didn't reliably slow the wasm fetches.
 */
// Brotli output shared by all servers in this process (precompressed once, like a static host).
const brCache = new Map();

export function serve(dir, port, compress = true, throttle = null) {
  let linkFreeAt = 0;
  const send = async (res, body) => {
    if (!throttle) return res.end(body);
    await new Promise(r => setTimeout(r, throttle.rttMs));
    const bytesPerMs = throttle.mbps * 125;
    for (let o = 0; o < body.length; o += 16384) {
      const chunk = body.subarray(o, o + 16384);
      const now = Date.now();
      linkFreeAt = Math.max(linkFreeAt, now) + chunk.length / bytesPerMs;
      if (linkFreeAt > now) await new Promise(r => setTimeout(r, linkFreeAt - now));
      res.write(chunk);
    }
    res.end();
  };
  const types = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm',
    '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.png': 'image/png', '.ttf': 'font/ttf',
    '.otf': 'font/otf', '.ssnote': 'application/zip' };
  const server = http.createServer((req, res) => {
    let p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    if (p.endsWith('/')) p += 'index.html';
    const file = path.join(dir, p);
    if (!file.startsWith(path.resolve(dir)) || !fs.existsSync(file)) { res.writeHead(404); return res.end(); }
    let body = fs.readFileSync(file);
    const ext = path.extname(file);
    const headers = { 'content-type': types[ext] || 'application/octet-stream', 'cache-control': ext === '.html' || p.endsWith('sw.js') || p.endsWith('precache.json') ? 'no-cache' : 'public, max-age=3600' };
    if (compress && /br/.test(req.headers['accept-encoding'] || '') && !['.png', '.ssnote'].includes(ext)) {
      if (!brCache.has(file)) brCache.set(file, zlib.brotliCompressSync(body, { params: { [zlib.constants.BROTLI_PARAM_QUALITY]: 9 } }));
      body = brCache.get(file); headers['content-encoding'] = 'br';
    }
    headers['content-length'] = body.length;
    res.writeHead(200, headers); send(res, body);
  });
  return new Promise(r => server.listen(port, '127.0.0.1', () => r(server)));
}

if (process.argv[1].endsWith('serve.mjs')) {
  const [dir, port, flag] = process.argv.slice(2);
  await serve(path.resolve(dir), Number(port), flag !== '--no-compress');
  console.log(`serving ${dir} on http://127.0.0.1:${port}`);
}
