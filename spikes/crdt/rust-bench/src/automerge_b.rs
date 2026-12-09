use crate::common::*;
use automerge::marks::{ExpandMark, Mark as AMark};
use automerge::transaction::Transactable;
use automerge::{AutoCommit, ChangeHash, ObjId, ObjType, ReadDoc, ScalarValue, ROOT};
use serde_json::{json, Value};

pub struct A {
    doc: AutoCommit,
    obj: ObjId,
}

impl Engine for A {
    type Ver = Vec<ChangeHash>;
    const NAME: &'static str = "automerge";
    fn new() -> Self {
        let mut doc = AutoCommit::new();
        let obj = doc.put_object(ROOT, "t", ObjType::Text).unwrap();
        A { doc, obj }
    }
    fn load(bytes: &[u8]) -> Self {
        let doc = AutoCommit::load(bytes).unwrap();
        let (_, obj) = doc.get(ROOT, "t").unwrap().unwrap();
        A { doc, obj }
    }
    fn insert(&mut self, pos: usize, s: &str) {
        self.doc.splice_text(&self.obj, pos, 0, s).unwrap();
    }
    fn delete(&mut self, pos: usize, len: usize) {
        self.doc.splice_text(&self.obj, pos, len as isize, "").unwrap();
    }
    fn mark(&mut self, m: &Mark) {
        let v: ScalarValue = match &m.val {
            MarkVal::Bool => ScalarValue::Boolean(true),
            MarkVal::Str(s) => ScalarValue::Str(s.as_str().into()),
            MarkVal::Num(n) => ScalarValue::F64(*n),
        };
        let expand = if m.key == "link" { ExpandMark::None } else { ExpandMark::After };
        self.doc.mark(&self.obj, AMark::new(m.key.to_string(), v, m.start, m.end), expand).unwrap();
    }
    fn commit(&mut self) {
        self.doc.commit();
    }
    fn text(&mut self) -> String {
        self.doc.text(&self.obj).unwrap()
    }
    fn len(&mut self) -> usize {
        self.doc.length(&self.obj)
    }
    fn snapshot(&mut self) -> Vec<u8> {
        self.doc.save()
    }
    fn extra_snapshots(&mut self) -> Vec<(&'static str, Vec<u8>)> {
        vec![]
    }
    fn version(&mut self) -> Vec<ChangeHash> {
        self.doc.get_heads()
    }
    fn export_since(&mut self, v: &Vec<ChangeHash>) -> Vec<u8> {
        self.doc.save_after(v)
    }
    fn import(&mut self, bytes: &[u8]) {
        self.doc.load_incremental(bytes).unwrap();
    }
    fn run_count(&mut self) -> usize {
        self.doc.spans(&self.obj).unwrap().count()
    }
}

pub fn run(which: &str) -> Value {
    let (load, snap) = scenario_load::<A>();
    let mut out = json!({ "load": load });
    if which == "all" || which == "typing" {
        out["typing"] = scenario_typing::<A>(&snap);
    }
    if which == "all" || which == "merge" {
        out["merge"] = scenario_merge::<A>(&snap);
    }
    let (_, hwm) = rss_kb();
    out["peak_rss_kb_total"] = json!(hwm);
    out
}

/// Why is a remote apply ~35 ms on a 200k doc? Compare load_incremental vs apply_changes, with and without marks.
pub fn probe() -> Value {
    let mut rows = Vec::new();
    for (len, with_marks) in [(20_000usize, true), (200_000, false), (200_000, true)] {
        let b = body(len, 1);
        let mut a = A::new();
        a.insert(0, &b);
        a.commit();
        if with_marks {
            for m in marks(len, 1) {
                a.mark(&m);
            }
            a.commit();
        }
        let snap = a.snapshot();
        let mut x = A::load(&snap);
        let mut y = A::load(&snap);
        let mut z = A::load(&snap);
        let mut v = x.version();
        let (mut t_inc, mut t_chg, mut t_merge) = (0.0, 0.0, 0.0);
        for i in 0..50 {
            x.insert(len / 2 + i * 10, "abcdefghij");
            x.commit();
            let up = x.export_since(&v);
            let changes: Vec<automerge::Change> = x.doc.get_changes(&v);
            v = x.version();
            let t = Timer::start();
            y.import(&up);
            t_inc += t.ms();
            let t = Timer::start();
            z.doc.apply_changes(changes).unwrap();
            t_chg += t.ms();
        }
        let mut w = A::load(&snap);
        let mut x2 = A::load(&snap);
        for i in 0..50 {
            x2.insert(len / 2 + i * 10, "abcdefghij");
            x2.commit();
            let t = Timer::start();
            w.doc.merge(&mut x2.doc).unwrap();
            t_merge += t.ms();
        }
        rows.push(json!({"len": len, "marks": with_marks, "load_incremental_ms_avg": t_inc / 50.0, "apply_changes_ms_avg": t_chg / 50.0, "merge_ms_avg": t_merge / 50.0}));
    }
    json!(rows)
}
