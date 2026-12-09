//! Shared deterministic workload: same text, same marks, same edits for every library.
use std::time::Instant;

pub struct Rng(pub u64);
impl Rng {
    pub fn next(&mut self) -> u64 {
        // xorshift64*
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        x.wrapping_mul(0x2545F4914F6CDD1D)
    }
    pub fn below(&mut self, n: usize) -> usize {
        (self.next() % n as u64) as usize
    }
}

const WORDS: &[&str] = &[
    "note", "ink", "page", "sync", "the", "of", "and", "text", "stroke", "folder", "pen", "paper", "quick", "brown", "fox",
    "jumps", "over", "lazy", "dog", "meeting", "agenda", "todo", "idea", "draft", "review", "week", "plan", "list",
    "alpha", "beta", "gamma", "delta", "summary", "chapter", "lecture", "formula", "diagram", "label", "cloud", "device",
];

/// ~`len` chars of ASCII words, a newline every 40..140 chars. Exactly `len` chars.
pub fn body(len: usize, seed: u64) -> String {
    let mut r = Rng(seed);
    let mut s = String::with_capacity(len + 16);
    let mut line = 0usize;
    let mut limit = 40 + r.below(100);
    while s.len() < len {
        let w = WORDS[r.below(WORDS.len())];
        if line >= limit {
            s.push('\n');
            line = 0;
            limit = 40 + r.below(100);
        } else if line > 0 {
            s.push(' ');
            line += 1;
        }
        s.push_str(w);
        line += w.len();
    }
    s.truncate(len);
    s
}

#[derive(Clone, Debug)]
pub struct Mark {
    pub start: usize,
    pub end: usize,
    pub key: &'static str,
    pub val: MarkVal,
}
#[derive(Clone, Debug)]
pub enum MarkVal {
    Bool,
    Str(String),
    Num(f64),
}

/// One mark about every 200 chars, 5..30 chars long, rotating over our span model's attributes.
pub fn marks(len: usize, seed: u64) -> Vec<Mark> {
    let mut r = Rng(seed ^ 0x9E3779B97F4A7C15);
    let mut out = Vec::new();
    let mut pos = 50;
    let mut k = 0;
    while pos + 40 < len {
        let start = pos + r.below(100);
        let end = start + 5 + r.below(25);
        let (key, val) = match k % 8 {
            0 => ("bold", MarkVal::Bool),
            1 => ("italic", MarkVal::Bool),
            2 => ("underline", MarkVal::Bool),
            3 => ("strike", MarkVal::Bool),
            4 => ("color", MarkVal::Str(format!("#{:06X}", r.below(0xFFFFFF)))),
            5 => ("highlight", MarkVal::Str(format!("#{:06X}", r.below(0xFFFFFF)))),
            6 => ("size", MarkVal::Num(10.0 + r.below(30) as f64)),
            _ => ("link", MarkVal::Str(format!("https://example.org/p/{}", r.below(100000)))),
        };
        out.push(Mark { start, end: end.min(len), key, val });
        k += 1;
        pos += 200;
    }
    out
}

/// A plan of simulated typing: (position, text) per batch, positions relative to the doc after prior batches.
pub fn typing_batches(doc_len: usize, total: usize, per_batch: usize, seed: u64) -> Vec<(usize, String)> {
    let mut r = Rng(seed ^ 0xABCDEF);
    let mut pos = doc_len / 2;
    let mut out = Vec::new();
    let mut typed = 0;
    while typed < total {
        let n = per_batch.min(total - typed);
        let mut s = String::new();
        for _ in 0..n {
            s.push((b'a' + r.below(26) as u8) as char);
        }
        out.push((pos, s));
        pos += n;
        typed += n;
    }
    out
}

/// One offline edit: insert a short word at `pos`, or delete `del` chars at `pos`.
pub enum Edit {
    Ins(usize, String),
    Del(usize, usize),
}

/// `n` edits inside one paragraph window [base, base+window). Sequence is self-consistent for a single replica
/// (positions are relative to that replica's own doc at the time of the edit). `len` is tracked locally.
pub fn offline_edits(base: usize, window: usize, n: usize, seed: u64) -> Vec<Edit> {
    let mut r = Rng(seed);
    let mut len = window;
    let mut out = Vec::new();
    for _ in 0..n {
        if len > 40 && r.below(3) == 0 {
            let d = 1 + r.below(4);
            let p = base + r.below(len - d);
            out.push(Edit::Del(p, d));
            len -= d;
        } else {
            let w = WORDS[r.below(WORDS.len())];
            let s = format!("{} ", w);
            let p = base + r.below(len);
            len += s.len();
            out.push(Edit::Ins(p, s));
        }
    }
    out
}

pub fn rss_kb() -> (u64, u64) {
    let s = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
    let get = |k: &str| -> u64 {
        s.lines()
            .find(|l| l.starts_with(k))
            .and_then(|l| l.split_whitespace().nth(1))
            .and_then(|v| v.parse().ok())
            .unwrap_or(0)
    };
    (get("VmRSS:"), get("VmHWM:"))
}

pub struct Timer(Instant);
impl Timer {
    pub fn start() -> Self {
        Timer(Instant::now())
    }
    pub fn ms(&self) -> f64 {
        self.0.elapsed().as_secs_f64() * 1000.0
    }
}

pub fn pct(v: &mut Vec<usize>, p: f64) -> usize {
    v.sort();
    if v.is_empty() {
        return 0;
    }
    v[((v.len() as f64 - 1.0) * p) as usize]
}

use crate::common::MarkVal as MV;
use serde_json::{json, Value};
use std::io::Write;

pub fn deflate_len(b: &[u8]) -> usize {
    let mut e = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::default());
    e.write_all(b).unwrap();
    e.finish().unwrap().len()
}

/// The thing a library has to do for the benchmark. ASCII-only workload, so byte/char/UTF-16 offsets agree.
pub trait Engine: Sized {
    type Ver;
    const NAME: &'static str;
    fn new() -> Self;
    fn load(bytes: &[u8]) -> Self;
    fn insert(&mut self, pos: usize, s: &str);
    fn delete(&mut self, pos: usize, len: usize);
    fn mark(&mut self, m: &Mark);
    fn commit(&mut self);
    fn text(&mut self) -> String;
    fn len(&mut self) -> usize;
    fn snapshot(&mut self) -> Vec<u8>;
    /// Alternative encodings worth reporting (v2, shallow, ...).
    fn extra_snapshots(&mut self) -> Vec<(&'static str, Vec<u8>)>;
    fn version(&mut self) -> Self::Ver;
    fn export_since(&mut self, v: &Self::Ver) -> Vec<u8>;
    fn import(&mut self, bytes: &[u8]);
    /// Number of formatted runs (for sanity: all libs should see about the same count).
    fn run_count(&mut self) -> usize;
}

const BODY: usize = 200_000;

pub fn build<E: Engine>() -> (E, String) {
    let b = body(BODY, 1);
    let mut e = E::new();
    e.insert(0, &b);
    e.commit();
    for m in marks(BODY, 1) {
        e.mark(&m);
    }
    e.commit();
    (e, b)
}

pub fn scenario_load<E: Engine>() -> (Value, Vec<u8>) {
    let (rss0, _) = rss_kb();
    let t = Timer::start();
    let (mut e, b) = build::<E>();
    let build_ms = t.ms();
    let (rss1, _) = rss_kb();
    let t = Timer::start();
    let snap = e.snapshot();
    let snap_ms = t.ms();
    let extras: Vec<Value> = e
        .extra_snapshots()
        .into_iter()
        .map(|(n, v)| json!({"name": n, "bytes": v.len(), "deflate_bytes": deflate_len(&v)}))
        .collect();
    let runs = e.run_count();
    let ok = e.text() == b;
    drop(e);
    let (rss2, _) = rss_kb();
    let t = Timer::start();
    let mut l = E::load(&snap);
    let load_ms = t.ms();
    let (rss3, hwm) = rss_kb();
    let t = Timer::start();
    let txt = l.text();
    let tostring_ms = t.ms();
    let load_ok = txt == b;
    let r = json!({
        "lib": E::NAME,
        "body_chars": BODY,
        "marks": marks(BODY, 1).len(),
        "build_ms": build_ms,
        "build_text_ok": ok,
        "formatted_runs": runs,
        "snapshot_bytes": snap.len(),
        "snapshot_deflate_bytes": deflate_len(&snap),
        "snapshot_export_ms": snap_ms,
        "extra_snapshots": extras,
        "load_ms": load_ms,
        "load_text_ok": load_ok,
        "to_string_ms": tostring_ms,
        "rss_kb": { "baseline": rss0, "after_build": rss1, "after_drop": rss2, "after_load_only": rss3, "peak_hwm": hwm },
        "load_rss_delta_kb": rss3 as i64 - rss2 as i64,
    });
    (r, snap)
}

fn typing<E: Engine>(snap: &[u8], per_batch: usize, total: usize) -> Value {
    let mut a = E::load(snap);
    let mut b = E::load(snap);
    let n0 = a.len();
    let plan = typing_batches(n0, total, per_batch, 7);
    let mut local = Vec::new(); // microseconds
    let mut apply = Vec::new();
    let mut sizes = Vec::new();
    let mut tot_local = 0.0;
    let mut v = a.version();
    for (pos, s) in &plan {
        let t = Timer::start();
        a.insert(*pos, s);
        a.commit();
        let up = a.export_since(&v);
        let ms = t.ms();
        v = a.version();
        let t2 = Timer::start();
        b.import(&up);
        apply.push((t2.ms() * 1000.0) as usize);
        local.push((ms * 1000.0) as usize);
        tot_local += ms;
        sizes.push(up.len());
    }
    let same = a.text() == b.text();
    let (mut l, mut ap, mut sz) = (local.clone(), apply.clone(), sizes.clone());
    let total_bytes: usize = sizes.iter().sum();
    let final_snap = a.snapshot();
    json!({
        "batches": plan.len(),
        "chars_per_batch": per_batch,
        "replicas_converged": same,
        "local_us": {"p50": pct(&mut l, 0.5), "p95": pct(&mut l, 0.95), "max": pct(&mut l, 1.0), "total_ms": tot_local},
        "remote_apply_us": {"p50": pct(&mut ap, 0.5), "p95": pct(&mut ap, 0.95), "max": pct(&mut ap, 1.0)},
        "update_bytes": {"p50": pct(&mut sz, 0.5), "p95": pct(&mut sz, 0.95), "max": pct(&mut sz, 1.0), "total": total_bytes},
        "snapshot_after_typing_bytes": final_snap.len(),
        "snapshot_after_typing_deflate_bytes": deflate_len(&final_snap),
    })
}

pub fn scenario_typing<E: Engine>(snap: &[u8]) -> Value {
    json!({
        "lib": E::NAME,
        "typing_10k_as_1000x10": typing::<E>(snap, 10, 10_000),
        "typing_10k_as_100x100": typing::<E>(snap, 100, 10_000),
    })
}

fn apply_edits<E: Engine>(e: &mut E, base: usize, edits: &[Edit]) {
    for ed in edits {
        match ed {
            Edit::Ins(p, s) => e.insert(*p, s),
            Edit::Del(p, d) => e.delete(*p, *d),
        }
    }
    e.commit();
}

pub fn scenario_merge<E: Engine>(snap: &[u8]) -> Value {
    let base = 100_000usize;
    let window = 400usize;
    let mut a = E::load(snap);
    let mut b = E::load(snap);
    let v0 = a.version();
    let ea = offline_edits(base, window, 500, 11);
    let eb = offline_edits(base, window, 500, 22);
    let ta = Timer::start();
    apply_edits(&mut a, base, &ea);
    // 20 overlapping marks each (A: bold/color, B: italic/color: colour conflicts on purpose)
    let mut r1 = Rng(5);
    let la = a.len();
    for i in 0..20 {
        let s = base + r1.below(window - 60);
        let key = if i % 2 == 0 { "bold" } else { "color" };
        let val = if i % 2 == 0 { MV::Bool } else { MV::Str("#FF0000".into()) };
        a.mark(&Mark { start: s, end: (s + 40).min(la), key, val });
    }
    a.commit();
    let a_ms = ta.ms();
    let tb = Timer::start();
    apply_edits(&mut b, base, &eb);
    let mut r2 = Rng(6);
    let lb = b.len();
    for i in 0..20 {
        let s = base + r2.below(window - 60);
        let key = if i % 2 == 0 { "italic" } else { "color" };
        let val = if i % 2 == 0 { MV::Bool } else { MV::Str("#0000FF".into()) };
        b.mark(&Mark { start: s, end: (s + 40).min(lb), key, val });
    }
    b.commit();
    let b_ms = tb.ms();
    let ua = a.export_since(&v0);
    let ub = b.export_since(&v0);
    let t = Timer::start();
    a.import(&ub);
    let merge_a_ms = t.ms();
    let t = Timer::start();
    b.import(&ua);
    let merge_b_ms = t.ms();
    let ta_ = a.text();
    let tb_ = b.text();
    let converged = ta_ == tb_;
    let ra = a.run_count();
    let rb = b.run_count();
    let snap_after = a.snapshot();
    json!({
        "lib": E::NAME,
        "edits_per_replica": 500,
        "marks_per_replica": 20,
        "apply_local_ms": {"a": a_ms, "b": b_ms},
        "update_bytes": {"a_to_b": ua.len(), "b_to_a": ub.len()},
        "merge_ms": {"a_imports_b": merge_a_ms, "b_imports_a": merge_b_ms},
        "text_converged": converged,
        "runs_converged": ra == rb,
        "final_len": ta_.len(),
        "snapshot_after_merge_bytes": snap_after.len(),
    })
}

/// Cross-platform fixture: Rust writes snapshot + an update (typing + marks) + expected text; JS/Wasm applies it,
/// makes its own edit and exports an update back; `verify` applies both in Rust and compares with the Wasm result.
pub fn fixture<E: Engine>(dir: &str) -> Value {
    std::fs::create_dir_all(dir).unwrap();
    let (mut e, _b) = build::<E>();
    let snap = e.snapshot();
    let mut a = E::load(&snap);
    let v = a.version();
    for (pos, s) in typing_batches(a.len(), 500, 10, 3) {
        a.insert(pos, &s);
    }
    a.commit();
    // marks across the typed region, incl. a link and an overlapping colour
    a.mark(&Mark { start: 100_000, end: 100_040, key: "bold", val: MV::Bool });
    a.mark(&Mark { start: 100_020, end: 100_060, key: "color", val: MV::Str("#FF8800".into()) });
    a.mark(&Mark { start: 100_100, end: 100_130, key: "link", val: MV::Str("https://example.org/x".into()) });
    a.commit();
    let upd = a.export_since(&v);
    let txt = a.text();
    std::fs::write(format!("{dir}/snap.bin"), &snap).unwrap();
    std::fs::write(format!("{dir}/rust-upd.bin"), &upd).unwrap();
    std::fs::write(format!("{dir}/rust-expected.txt"), &txt).unwrap();
    json!({"lib": E::NAME, "snap": snap.len(), "upd": upd.len(), "text_len": txt.len(), "runs": a.run_count()})
}

pub fn verify<E: Engine>(dir: &str) -> Value {
    let snap = std::fs::read(format!("{dir}/snap.bin")).unwrap();
    let ru = std::fs::read(format!("{dir}/rust-upd.bin")).unwrap();
    let wu = std::fs::read(format!("{dir}/wasm-upd.bin")).unwrap();
    let want = std::fs::read_to_string(format!("{dir}/wasm-expected.txt")).unwrap();
    let want_runs: usize = std::fs::read_to_string(format!("{dir}/wasm-runs.txt")).unwrap().trim().parse().unwrap();
    let mut e = E::load(&snap);
    e.import(&ru);
    e.import(&wu);
    let got = e.text();
    json!({"lib": E::NAME, "rust_applies_wasm_update_text_equal": got == want, "runs_rust": e.run_count(), "runs_wasm": want_runs, "runs_equal": e.run_count() == want_runs})
}
