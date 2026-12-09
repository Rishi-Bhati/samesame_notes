// Usage: node crosscheck.mjs <rustLib> <jsAdapter> <fixtureDir>
// rustLib in {loro,yrs,automerge}; jsAdapter in {loro,ywasm,yjs,automerge}. Applies the Rust-made update in JS/Wasm, edits, writes update back.
import fs from 'node:fs';
import { adapters } from './adapters.mjs';
const [, , rustLib, jsName, dir] = process.argv;
const d = `${dir}/${rustLib}`;
const snap = new Uint8Array(fs.readFileSync(`${d}/snap.bin`));
const ru = new Uint8Array(fs.readFileSync(`${d}/rust-upd.bin`));
const want = fs.readFileSync(`${d}/rust-expected.txt`, 'utf8');
const a = adapters[jsName]();
a.load(snap);
a.apply(ru);
const same = a.text() === want;
const v = a.ver();
a.insert(1000, 'FROM-WASM ');
a.mark(1000, 1005, 'bold', true);
const up = a.since(v);
fs.writeFileSync(`${d}/wasm-upd.bin`, up);
fs.writeFileSync(`${d}/wasm-expected.txt`, a.text());
fs.writeFileSync(`${d}/wasm-runs.txt`, String(a.runs()));
console.log(JSON.stringify({ rustLib, jsName, js_applied_rust_update_text_equal: same, runs_js: a.runs(), wasm_update_bytes: up.length }));
