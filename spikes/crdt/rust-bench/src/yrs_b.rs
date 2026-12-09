use crate::common::*;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::Arc;
use yrs::types::Attrs;
use yrs::updates::decoder::Decode;
use yrs::updates::encoder::Encode;
use yrs::{Any, Doc, GetString, ReadTxn, StateVector, Text, TextRef, Transact, Update};

pub struct Y {
    doc: Doc,
    text: TextRef,
}

impl Engine for Y {
    type Ver = StateVector;
    const NAME: &'static str = "yrs";
    fn new() -> Self {
        let doc = Doc::new();
        let text = doc.get_or_insert_text("t");
        Y { doc, text }
    }
    fn load(bytes: &[u8]) -> Self {
        let y = Y::new();
        y.doc.transact_mut().apply_update(Update::decode_v1(bytes).unwrap()).unwrap();
        y
    }
    fn insert(&mut self, pos: usize, s: &str) {
        let mut t = self.doc.transact_mut();
        self.text.insert(&mut t, pos as u32, s);
    }
    fn delete(&mut self, pos: usize, len: usize) {
        let mut t = self.doc.transact_mut();
        self.text.remove_range(&mut t, pos as u32, len as u32);
    }
    fn mark(&mut self, m: &Mark) {
        let v: Any = match &m.val {
            MarkVal::Bool => Any::from(true),
            MarkVal::Str(s) => Any::from(s.as_str()),
            MarkVal::Num(n) => Any::from(*n),
        };
        let mut attrs: Attrs = HashMap::new();
        attrs.insert(Arc::from(m.key), v);
        let mut t = self.doc.transact_mut();
        self.text.format(&mut t, m.start as u32, (m.end - m.start) as u32, attrs);
    }
    fn commit(&mut self) {}
    fn text(&mut self) -> String {
        let t = self.doc.transact();
        self.text.get_string(&t)
    }
    fn len(&mut self) -> usize {
        let t = self.doc.transact();
        self.text.len(&t) as usize
    }
    fn snapshot(&mut self) -> Vec<u8> {
        let t = self.doc.transact();
        t.encode_state_as_update_v1(&StateVector::default())
    }
    fn extra_snapshots(&mut self) -> Vec<(&'static str, Vec<u8>)> {
        let t = self.doc.transact();
        vec![("update_v2", t.encode_state_as_update_v2(&StateVector::default()))]
    }
    fn version(&mut self) -> StateVector {
        self.doc.transact().state_vector()
    }
    fn export_since(&mut self, v: &StateVector) -> Vec<u8> {
        self.doc.transact().encode_state_as_update_v1(v)
    }
    fn import(&mut self, bytes: &[u8]) {
        self.doc.transact_mut().apply_update(Update::decode_v1(bytes).unwrap()).unwrap();
    }
    fn run_count(&mut self) -> usize {
        let t = self.doc.transact();
        self.text.diff(&t, yrs::types::text::YChange::identity).len()
    }
}

pub fn run(which: &str) -> Value {
    let (load, snap) = scenario_load::<Y>();
    let mut out = json!({ "load": load });
    if which == "all" || which == "typing" {
        out["typing"] = scenario_typing::<Y>(&snap);
    }
    if which == "all" || which == "merge" {
        out["merge"] = scenario_merge::<Y>(&snap);
    }
    let (_, hwm) = rss_kb();
    out["peak_rss_kb_total"] = json!(hwm);
    out
}
