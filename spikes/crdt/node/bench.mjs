// Usage: node bench.mjs <adapter> <fixtureDir>/<rustLib>  -- Wasm (or pure JS for yjs) timing on the same 200k-char snapshot.
import fs from 'node:fs';
import { performance } from 'node:perf_hooks';
import { adapters } from './adapters.mjs';
const [, , name, d] = process.argv;
const snap = new Uint8Array(fs.readFileSync(`${d}/snap.bin`));
const ru = new Uint8Array(fs.readFileSync(`${d}/rust-upd.bin`));
const rss = () => Math.round(process.memoryUsage().rss / 1024);
const pct = (a, p) => { const s = [...a].sort((x, y) => x - y); return s[Math.floor((s.length - 1) * p)]; };
const r0 = rss();
const a = adapters[name]();
let t = performance.now();
a.load(snap);
const load_ms = performance.now() - t;
const r1 = rss();
t = performance.now();
a.apply(ru);
const apply_rust_update_ms = performance.now() - t;
const b = adapters[name]();
b.load(snap);
b.apply(ru);
// typing 10k chars in 1000 batches of 10 at the middle, local edit + export since last version, remote apply on b
let v = a.ver();
const local = [], remote = [], sizes = [];
let pos = Math.floor(a.len() / 2);
for (let i = 0; i < 1000; i++) {
  const s = 'abcdefghij';
  const t0 = performance.now();
  a.insert(pos, s);
  const up = a.since(v);
  local.push((performance.now() - t0) * 1000);
  v = a.ver();
  const t1 = performance.now();
  b.apply(up);
  remote.push((performance.now() - t1) * 1000);
  sizes.push(up.length);
  pos += 10;
}
const out = {
  adapter: name,
  load_snapshot_ms: +load_ms.toFixed(2),
  apply_rust_update_ms: +apply_rust_update_ms.toFixed(2),
  typing_1000x10: {
    local_us: { p50: Math.round(pct(local, 0.5)), p95: Math.round(pct(local, 0.95)), max: Math.round(pct(local, 1)) },
    remote_apply_us: { p50: Math.round(pct(remote, 0.5)), p95: Math.round(pct(remote, 0.95)), max: Math.round(pct(remote, 1)) },
    update_bytes_p50: pct(sizes, 0.5),
    converged: a.text() === b.text(),
  },
  rss_kb: { start: r0, after_load: r1, end: rss() },
};
console.log(JSON.stringify(out));
