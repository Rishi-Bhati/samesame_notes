use crate::common::*;
use loro::{ExpandType, ExportMode, LoroDoc, LoroText, StyleConfig, StyleConfigMap, VersionVector};
use serde_json::{json, Value};

pub struct L {
    doc: LoroDoc,
    text: LoroText,
}

fn cfg(doc: &LoroDoc) {
    let mut m = StyleConfigMap::new();
    for k in ["bold", "italic", "underline", "strike", "color", "highlight", "size"] {
        m.insert(k.into(), StyleConfig { expand: ExpandType::After });
    }
    // links must not grow when typing at an end (matches RichTextOps.typingStyle)
    m.insert("link".into(), StyleConfig { expand: ExpandType::None });
    doc.config_text_style(m);
}

impl Engine for L {
    type Ver = VersionVector;
    const NAME: &'static str = "loro";
    fn new() -> Self {
        let doc = LoroDoc::new();
        cfg(&doc);
        let text = doc.get_text("t");
        L { doc, text }
    }
    fn load(bytes: &[u8]) -> Self {
        let doc = LoroDoc::new();
        cfg(&doc);
        doc.import(bytes).unwrap();
        let text = doc.get_text("t");
        L { doc, text }
    }
    fn insert(&mut self, pos: usize, s: &str) {
        self.text.insert(pos, s).unwrap();
    }
    fn delete(&mut self, pos: usize, len: usize) {
        self.text.delete(pos, len).unwrap();
    }
    fn mark(&mut self, m: &Mark) {
        let r = m.start..m.end;
        match &m.val {
            MarkVal::Bool => self.text.mark(r, m.key, true).unwrap(),
            MarkVal::Str(s) => self.text.mark(r, m.key, s.as_str()).unwrap(),
            MarkVal::Num(n) => self.text.mark(r, m.key, *n).unwrap(),
        }
    }
    fn commit(&mut self) {
        self.doc.commit();
    }
    fn text(&mut self) -> String {
        self.text.to_string()
    }
    fn len(&mut self) -> usize {
        self.text.len_unicode()
    }
    fn snapshot(&mut self) -> Vec<u8> {
        self.doc.export(ExportMode::Snapshot).unwrap()
    }
    fn extra_snapshots(&mut self) -> Vec<(&'static str, Vec<u8>)> {
        let f = self.doc.state_frontiers();
        vec![
            ("shallow_snapshot_at_head", self.doc.export(ExportMode::shallow_snapshot(&f)).unwrap()),
            ("all_updates", self.doc.export(ExportMode::all_updates()).unwrap()),
        ]
    }
    fn version(&mut self) -> VersionVector {
        self.doc.oplog_vv()
    }
    fn export_since(&mut self, v: &VersionVector) -> Vec<u8> {
        self.doc.export(ExportMode::updates(v)).unwrap()
    }
    fn import(&mut self, bytes: &[u8]) {
        self.doc.import(bytes).unwrap();
    }
    fn run_count(&mut self) -> usize {
        self.text.to_delta().len()
    }
}

pub fn run(which: &str) -> Value {
    let (load, snap) = scenario_load::<L>();
    let mut out = json!({ "load": load });
    if which == "all" || which == "typing" {
        out["typing"] = scenario_typing::<L>(&snap);
    }
    if which == "all" || which == "merge" {
        out["merge"] = scenario_merge::<L>(&snap);
    }
    let (_, hwm) = rss_kb();
    out["peak_rss_kb_total"] = json!(hwm);
    out
}
