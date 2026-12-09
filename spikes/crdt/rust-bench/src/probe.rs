//! Rich-text behaviour probes (index unit UTF-16 like Kotlin Strings, mark expand rules, unmark, concurrent marks).
use serde_json::{json, Value};

pub trait Pr: Sized {
    const NAME: &'static str;
    fn new() -> Self;
    fn fork(&mut self) -> Self; // same history, different peer
    fn ins(&mut self, pos: usize, s: &str); // UTF-16 index
    fn mark(&mut self, s: usize, e: usize, k: &str, v: &str); // string value, "true" => bool
    fn unmark(&mut self, s: usize, e: usize, k: &str);
    fn runs(&mut self) -> Vec<(String, String)>; // (text, "k=v,k=v")
    fn export_all(&mut self) -> Vec<u8>;
    fn import(&mut self, b: &[u8]);
}

fn fmt(r: &[(String, String)]) -> String {
    r.iter().map(|(t, a)| format!("[{}|{}]", t, a)).collect::<Vec<_>>().join("")
}

fn probe<P: Pr>() -> Value {
    // 1. expand behaviour
    let mut d = P::new();
    d.ins(0, "hello world");
    d.mark(0, 5, "bold", "true"); // "hello"
    d.mark(6, 11, "link", "https://x.org"); // "world"
    d.ins(5, "X"); // end of bold
    let after_end_bold = fmt(&d.runs());
    let mut d = P::new();
    d.ins(0, "hello world");
    d.mark(0, 5, "bold", "true");
    d.ins(0, "Y"); // start of bold
    let at_start_bold = fmt(&d.runs());
    let mut d = P::new();
    d.ins(0, "hello world");
    d.mark(6, 11, "link", "https://x.org");
    d.ins(11, "Z"); // end of link
    let end_link = fmt(&d.runs());
    // 2. unmark
    let mut d = P::new();
    d.ins(0, "hello world");
    d.mark(0, 8, "bold", "true");
    d.unmark(2, 5, "bold");
    let unmarked = fmt(&d.runs());
    // 3. concurrent same-key marks
    let mut a = P::new();
    a.ins(0, "hello world");
    let mut b = a.fork();
    a.mark(0, 5, "color", "#FF0000");
    b.mark(3, 8, "color", "#0000FF");
    let ua = a.export_all();
    let ub = b.export_all();
    a.import(&ub);
    b.import(&ua);
    let (ra, rb) = (fmt(&a.runs()), fmt(&b.runs()));
    // 4. concurrent: A bolds a range, B types inside it
    let mut a = P::new();
    a.ins(0, "hello world");
    let mut b = a.fork();
    a.mark(0, 11, "bold", "true");
    b.ins(5, "ZZ");
    let ua = a.export_all();
    let ub = b.export_all();
    a.import(&ub);
    b.import(&ua);
    let (r4a, r4b) = (fmt(&a.runs()), fmt(&b.runs()));
    // 5. UTF-16: "a😀b" mark 'b' at UTF-16 index 3..4, and 😀 at 1..3
    let mut d = P::new();
    d.ins(0, "a\u{1F600}b");
    d.mark(1, 3, "bold", "true");
    d.mark(3, 4, "italic", "true");
    let utf16 = fmt(&d.runs());
    // 6. paragraph attrs as marks on the newline char (scalar keys)
    let mut d = P::new();
    d.ins(0, "one\ntwo\n");
    d.mark(3, 4, "p.list", "bullet");
    d.mark(3, 4, "p.indent", "1");
    d.ins(4, "new");
    let para = fmt(&d.runs());
    json!({
        "lib": P::NAME,
        "typing_at_end_of_bold(expand after)": after_end_bold,
        "typing_at_start_of_bold": at_start_bold,
        "typing_at_end_of_link(expand none)": end_link,
        "unmark_middle": unmarked,
        "concurrent_colour_a": ra, "concurrent_colour_b": rb, "concurrent_colour_converged": ra == rb,
        "bold_range_vs_concurrent_typing_a": r4a, "bold_range_vs_concurrent_typing_b": r4b, "converged": r4a == r4b,
        "utf16_emoji": utf16,
        "newline_para_marks": para,
    })
}

// ---------- Loro ----------
pub struct PL(loro::LoroDoc, loro::LoroText);
fn lcfg(doc: &loro::LoroDoc) {
    use loro::{ExpandType, StyleConfig, StyleConfigMap};
    let mut m = StyleConfigMap::new();
    for k in ["bold", "italic", "color", "p.list", "p.indent"] {
        m.insert(k.into(), StyleConfig { expand: ExpandType::After });
    }
    m.insert("link".into(), StyleConfig { expand: ExpandType::None });
    doc.config_text_style(m);
}
impl Pr for PL {
    const NAME: &'static str = "loro";
    fn new() -> Self {
        let d = loro::LoroDoc::new();
        lcfg(&d);
        let t = d.get_text("t");
        PL(d, t)
    }
    fn fork(&mut self) -> Self {
        self.0.commit();
        let d = loro::LoroDoc::new();
        lcfg(&d);
        d.import(&self.0.export(loro::ExportMode::Snapshot).unwrap()).unwrap();
        let t = d.get_text("t");
        PL(d, t)
    }
    fn ins(&mut self, pos: usize, s: &str) {
        self.1.insert_utf16(pos, s).unwrap();
        self.0.commit();
    }
    fn mark(&mut self, s: usize, e: usize, k: &str, v: &str) {
        if v == "true" {
            self.1.mark_utf16(s..e, k, true).unwrap()
        } else {
            self.1.mark_utf16(s..e, k, v).unwrap()
        }
        self.0.commit();
    }
    fn unmark(&mut self, s: usize, e: usize, k: &str) {
        self.1.unmark_utf16(s..e, k).unwrap();
        self.0.commit();
    }
    fn runs(&mut self) -> Vec<(String, String)> {
        self.1
            .to_delta()
            .into_iter()
            .map(|d| match d {
                loro::TextDelta::Insert { insert, attributes } => {
                    let mut a: Vec<String> = attributes.map(|m| m.into_iter().map(|(k, v)| format!("{}={}", k, format!("{:?}", v).trim_matches('"'))).collect()).unwrap_or_default();
                    a.sort();
                    (insert, a.join(","))
                }
                _ => (String::new(), String::new()),
            })
            .collect()
    }
    fn export_all(&mut self) -> Vec<u8> {
        self.0.commit();
        self.0.export(loro::ExportMode::all_updates()).unwrap()
    }
    fn import(&mut self, b: &[u8]) {
        self.0.import(b).unwrap();
    }
}

// ---------- Yrs ----------
pub struct PY(yrs::Doc, yrs::TextRef);
fn ydoc() -> yrs::Doc {
    yrs::Doc::with_options(yrs::Options { offset_kind: yrs::OffsetKind::Utf16, ..Default::default() })
}
impl Pr for PY {
    const NAME: &'static str = "yrs";
    fn new() -> Self {
        use yrs::Transact;
        let _ = yrs::Doc::new().transact();
        let d = ydoc();
        let t = yrs::Doc::get_or_insert_text(&d, "t");
        PY(d, t)
    }
    fn fork(&mut self) -> Self {
        use yrs::{updates::decoder::Decode, ReadTxn, Transact};
        let b = self.export_all();
        let d = ydoc();
        let t = d.get_or_insert_text("t");
        d.transact_mut().apply_update(yrs::Update::decode_v1(&b).unwrap()).unwrap();
        PY(d, t)
    }
    fn ins(&mut self, pos: usize, s: &str) {
        use yrs::{Text, Transact};
        let mut t = self.0.transact_mut();
        self.1.insert(&mut t, pos as u32, s);
    }
    fn mark(&mut self, s: usize, e: usize, k: &str, v: &str) {
        use yrs::{Any, Text, Transact};
        let a: Any = if v == "true" { Any::from(true) } else { Any::from(v) };
        let mut at = std::collections::HashMap::new();
        at.insert(std::sync::Arc::from(k), a);
        let mut t = self.0.transact_mut();
        self.1.format(&mut t, s as u32, (e - s) as u32, at);
    }
    fn unmark(&mut self, s: usize, e: usize, k: &str) {
        use yrs::{Any, Text, Transact};
        let mut at = std::collections::HashMap::new();
        at.insert(std::sync::Arc::from(k), Any::Null);
        let mut t = self.0.transact_mut();
        self.1.format(&mut t, s as u32, (e - s) as u32, at);
    }
    fn runs(&mut self) -> Vec<(String, String)> {
        use yrs::{types::text::YChange, Text, Transact};
        let t = self.0.transact();
        self.1
            .diff(&t, YChange::identity)
            .into_iter()
            .map(|d| {
                let mut a: Vec<String> = d.attributes.map(|m| m.iter().map(|(k, v)| format!("{}={}", k, v.to_string().trim_matches('"'))).collect()).unwrap_or_default();
                a.sort();
                (d.insert.to_string(&t), a.join(","))
            })
            .collect()
    }
    fn export_all(&mut self) -> Vec<u8> {
        use yrs::{updates::encoder::Encode, ReadTxn, StateVector, Transact};
        self.0.transact().encode_state_as_update_v1(&StateVector::default())
    }
    fn import(&mut self, b: &[u8]) {
        use yrs::{updates::decoder::Decode, Transact};
        self.0.transact_mut().apply_update(yrs::Update::decode_v1(b).unwrap()).unwrap();
    }
}

// ---------- Automerge ----------
pub struct PA(automerge::AutoCommit, automerge::ObjId);
impl Pr for PA {
    const NAME: &'static str = "automerge";
    fn new() -> Self {
        use automerge::{transaction::Transactable, ObjType, ROOT};
        let mut d = automerge::AutoCommit::new_with_encoding(automerge::TextEncoding::Utf16CodeUnit);
        let o = d.put_object(ROOT, "t", ObjType::Text).unwrap();
        PA(d, o)
    }
    fn fork(&mut self) -> Self {
        let d = self.0.fork();
        PA(d, self.1.clone())
    }
    fn ins(&mut self, pos: usize, s: &str) {
        use automerge::transaction::Transactable;
        self.0.splice_text(&self.1, pos, 0, s).unwrap();
    }
    fn mark(&mut self, s: usize, e: usize, k: &str, v: &str) {
        use automerge::{marks::{ExpandMark, Mark}, transaction::Transactable, ScalarValue};
        let sv = if v == "true" { ScalarValue::Boolean(true) } else { ScalarValue::Str(v.into()) };
        let ex = if k == "link" { ExpandMark::None } else { ExpandMark::After };
        self.0.mark(&self.1, Mark::new(k.to_string(), sv, s, e), ex).unwrap();
    }
    fn unmark(&mut self, s: usize, e: usize, k: &str) {
        use automerge::{marks::ExpandMark, transaction::Transactable};
        self.0.unmark(&self.1, k, s, e, ExpandMark::After).unwrap();
    }
    fn runs(&mut self) -> Vec<(String, String)> {
        use automerge::ReadDoc;
        self.0
            .spans(&self.1)
            .unwrap()
            .map(|s| match s {
                automerge::iter::Span::Text { text, marks } => {
                    let mut a: Vec<String> = marks.map(|m| m.iter().map(|(k, v)| format!("{}={}", k, v.to_string().trim_matches('"'))).collect()).unwrap_or_default();
                    a.sort();
                    (text, a.join(","))
                }
                other => (format!("{:?}", other), String::new()),
            })
            .collect()
    }
    fn export_all(&mut self) -> Vec<u8> {
        self.0.save()
    }
    fn import(&mut self, b: &[u8]) {
        self.0.load_incremental(b).unwrap();
    }
}

pub fn run(lib: &str) -> Value {
    match lib {
        "loro" => probe::<PL>(),
        "yrs" => probe::<PY>(),
        _ => probe::<PA>(),
    }
}
