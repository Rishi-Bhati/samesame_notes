//! Thin JNI facade over `loro` 1.20 for Android and JVM (`sync:text-crdt-loro`).
//!
//! All text indices are UTF-16 code units matching Kotlin `String`. Style expand rules match
//! `sync:text-crdt-api`'s `TextCrdtMarks` and `spikes/crdt/FINDINGS.md`.

use std::collections::BTreeMap;
use std::sync::Mutex;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use loro::{
    ExpandType, ExportMode, LoroDoc, LoroValue, StyleConfig, StyleConfigMap, TextDelta,
    VersionVector,
};
use serde::Serialize;

const CONTAINER_NAME: &str = "t";

const EXPAND_AFTER_KEYS: &[&str] = &[
    "bold",
    "italic",
    "underline",
    "strike",
    "color",
    "highlight",
    "size",
];

const EXPAND_NONE_KEYS: &[&str] = &[
    "link",
    "obj",
    "p.align",
    "p.indent",
    "p.list",
    "p.checkbox",
    "p.checked",
];

struct DocHandle {
    doc: Mutex<LoroDoc>,
}

fn configure_styles(doc: &LoroDoc) {
    let mut map = StyleConfigMap::new();
    for key in EXPAND_AFTER_KEYS {
        map.insert(
            (*key).into(),
            StyleConfig {
                expand: ExpandType::After,
            },
        );
    }
    for key in EXPAND_NONE_KEYS {
        map.insert(
            (*key).into(),
            StyleConfig {
                expand: ExpandType::None,
            },
        );
    }
    doc.config_text_style(map);
}

fn new_configured_doc() -> LoroDoc {
    let doc = LoroDoc::new();
    configure_styles(&doc);
    doc
}

fn throw_ise(env: &mut JNIEnv, msg: &str) {
    let _ = env.throw_new("java/lang/IllegalStateException", msg);
}

fn with_doc<F, R>(env: &mut JNIEnv, handle: jlong, f: F) -> Option<R>
where
    F: FnOnce(&LoroDoc) -> Result<R, String>,
{
    if handle == 0 {
        throw_ise(env, "TextCrdt handle is closed");
        return None;
    }
    let holder = unsafe { &*(handle as *const DocHandle) };
    let guard = match holder.doc.lock() {
        Ok(g) => g,
        Err(_) => {
            throw_ise(env, "TextCrdt mutex poisoned");
            return None;
        }
    };
    match f(&guard) {
        Ok(v) => Some(v),
        Err(e) => {
            throw_ise(env, &e);
            None
        }
    }
}

#[derive(Serialize)]
struct DeltaSpan<'a> {
    t: &'a str,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    a: BTreeMap<&'a str, TypedVal<'a>>,
}

#[derive(Serialize)]
#[serde(tag = "k", content = "v")]
enum TypedVal<'a> {
    #[serde(rename = "b")]
    Bool(bool),
    #[serde(rename = "s")]
    Str(&'a str),
    #[serde(rename = "d")]
    Double(f64),
    #[serde(rename = "i")]
    Int(i64),
}

fn serialize_delta(deltas: &[TextDelta]) -> Result<String, String> {
    let mut out = Vec::with_capacity(deltas.len());
    for delta in deltas {
        if let TextDelta::Insert { insert, attributes } = delta {
            let mut attrs = BTreeMap::new();
            if let Some(map) = attributes {
                for (k, v) in map {
                    let typed = match v {
                        LoroValue::Bool(b) => Some(TypedVal::Bool(*b)),
                        LoroValue::String(s) => Some(TypedVal::Str(s.as_str())),
                        LoroValue::Double(d) => Some(TypedVal::Double(*d)),
                        LoroValue::I64(i) => Some(TypedVal::Int(*i)),
                        _ => None,
                    };
                    if let Some(tv) = typed {
                        attrs.insert(k.as_str(), tv);
                    }
                }
            }
            out.push(DeltaSpan {
                t: insert.as_str(),
                a: attrs,
            });
        }
    }
    serde_json::to_string(&out).map_err(|e| format!("delta json error: {e}"))
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeCreate(
    mut env: JNIEnv,
    _class: JClass,
) -> jlong {
    let doc = new_configured_doc();
    let text = doc.get_text(CONTAINER_NAME);
    if let Err(e) = text.insert_utf16(0, "\n") {
        throw_ise(&mut env, &format!("init newline failed: {e}"));
        return 0;
    }
    doc.commit();
    Box::into_raw(Box::new(DocHandle {
        doc: Mutex::new(doc),
    })) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeLoad(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
) -> jlong {
    let raw = match env.convert_byte_array(&bytes) {
        Ok(b) => b,
        Err(e) => {
            throw_ise(&mut env, &format!("read bytes failed: {e}"));
            return 0;
        }
    };
    let doc = new_configured_doc();
    if !raw.is_empty() {
        if let Err(e) = doc.import(&raw) {
            throw_ise(&mut env, &format!("loro import failed: {e}"));
            return 0;
        }
    }
    Box::into_raw(Box::new(DocHandle {
        doc: Mutex::new(doc),
    })) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeFree(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut DocHandle));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeInsert(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    utf16_index: jint,
    text: JString,
) {
    let s: String = match env.get_string(&text) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid string: {e}"));
            return;
        }
    };
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.insert_utf16(utf16_index.max(0) as usize, &s)
            .map_err(|e| format!("insert_utf16 failed: {e}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeDelete(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    utf16_index: jint,
    utf16_len: jint,
) {
    if utf16_len <= 0 {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.delete_utf16(utf16_index.max(0) as usize, utf16_len as usize)
            .map_err(|e| format!("delete_utf16 failed: {e}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeMarkBool(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    key: JString,
    value: jboolean,
) {
    let k: String = match env.get_string(&key) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid key: {e}"));
            return;
        }
    };
    let s = start.max(0) as usize;
    let e = end.max(start) as usize;
    if s == e {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.mark_utf16(s..e, &k, value != 0)
            .map_err(|err| format!("mark_utf16(bool) failed: {err}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeMarkStr(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    key: JString,
    value: JString,
) {
    let k: String = match env.get_string(&key) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid key: {e}"));
            return;
        }
    };
    let v: String = match env.get_string(&value) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid value: {e}"));
            return;
        }
    };
    let s = start.max(0) as usize;
    let e = end.max(start) as usize;
    if s == e {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.mark_utf16(s..e, &k, v.as_str())
            .map_err(|err| format!("mark_utf16(str) failed: {err}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeMarkDouble(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    key: JString,
    value: jdouble,
) {
    let k: String = match env.get_string(&key) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid key: {e}"));
            return;
        }
    };
    let s = start.max(0) as usize;
    let e = end.max(start) as usize;
    if s == e {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.mark_utf16(s..e, &k, value)
            .map_err(|err| format!("mark_utf16(double) failed: {err}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeMarkLong(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    key: JString,
    value: jlong,
) {
    let k: String = match env.get_string(&key) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid key: {e}"));
            return;
        }
    };
    let s = start.max(0) as usize;
    let e = end.max(start) as usize;
    if s == e {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.mark_utf16(s..e, &k, value as i64)
            .map_err(|err| format!("mark_utf16(i64) failed: {err}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeUnmark(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    key: JString,
) {
    let k: String = match env.get_string(&key) {
        Ok(js) => js.into(),
        Err(e) => {
            throw_ise(&mut env, &format!("invalid key: {e}"));
            return;
        }
    };
    let s = start.max(0) as usize;
    let e = end.max(start) as usize;
    if s == e {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        let t = doc.get_text(CONTAINER_NAME);
        t.unmark_utf16(s..e, &k)
            .map_err(|err| format!("unmark_utf16 failed: {err}"))
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeCommit(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    with_doc(&mut env, handle, |doc| {
        doc.commit();
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeRawText(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let Some(s) = with_doc(&mut env, handle, |doc| {
        Ok(doc.get_text(CONTAINER_NAME).to_string())
    }) else {
        return std::ptr::null_mut();
    };
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(e) => {
            throw_ise(&mut env, &format!("new_string failed: {e}"));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeToDeltaJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    let Some(json) = with_doc(&mut env, handle, |doc| {
        let deltas = doc.get_text(CONTAINER_NAME).to_delta();
        serialize_delta(&deltas)
    }) else {
        return std::ptr::null_mut();
    };
    match env.new_string(json) {
        Ok(js) => js.into_raw(),
        Err(e) => {
            throw_ise(&mut env, &format!("new_string failed: {e}"));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeVersion<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass,
    handle: jlong,
) -> JByteArray<'l> {
    let Some(bytes) = with_doc(&mut env, handle, |doc| Ok(doc.oplog_vv().encode())) else {
        return JByteArray::default();
    };
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr,
        Err(e) => {
            throw_ise(&mut env, &format!("byte_array_from_slice failed: {e}"));
            JByteArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeExportSnapshot<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass,
    handle: jlong,
) -> JByteArray<'l> {
    let Some(bytes) = with_doc(&mut env, handle, |doc| {
        doc.export(ExportMode::Snapshot)
            .map_err(|e| format!("export snapshot failed: {e}"))
    }) else {
        return JByteArray::default();
    };
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr,
        Err(e) => {
            throw_ise(&mut env, &format!("byte_array_from_slice failed: {e}"));
            JByteArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeExportShallowSnapshot<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass,
    handle: jlong,
) -> JByteArray<'l> {
    let Some(bytes) = with_doc(&mut env, handle, |doc| {
        let frontiers = doc.state_frontiers();
        doc.export(ExportMode::shallow_snapshot(&frontiers))
            .map_err(|e| format!("export shallow snapshot failed: {e}"))
    }) else {
        return JByteArray::default();
    };
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr,
        Err(e) => {
            throw_ise(&mut env, &format!("byte_array_from_slice failed: {e}"));
            JByteArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeExportUpdates<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass,
    handle: jlong,
    since_version: JByteArray,
) -> JByteArray<'l> {
    let since_bytes = if since_version.is_null() {
        Vec::new()
    } else {
        match env.convert_byte_array(&since_version) {
            Ok(b) => b,
            Err(e) => {
                throw_ise(&mut env, &format!("read since_version failed: {e}"));
                return JByteArray::default();
            }
        }
    };
    let Some(bytes) = with_doc(&mut env, handle, |doc| {
        if since_bytes.is_empty() {
            doc.export(ExportMode::all_updates())
                .map_err(|e| format!("export all_updates failed: {e}"))
        } else {
            let vv = VersionVector::decode(&since_bytes)
                .map_err(|e| format!("decode version vector failed: {e}"))?;
            doc.export(ExportMode::updates(&vv))
                .map_err(|e| format!("export updates failed: {e}"))
        }
    }) else {
        return JByteArray::default();
    };
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr,
        Err(e) => {
            throw_ise(&mut env, &format!("byte_array_from_slice failed: {e}"));
            JByteArray::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_sync_textcrdt_loro_LoroJniBridge_nativeApplyUpdate(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    bytes: JByteArray,
) {
    let raw = match env.convert_byte_array(&bytes) {
        Ok(b) => b,
        Err(e) => {
            throw_ise(&mut env, &format!("read update bytes failed: {e}"));
            return;
        }
    };
    if raw.is_empty() {
        return;
    }
    with_doc(&mut env, handle, |doc| {
        doc.import(&raw)
            .map_err(|e| format!("loro import failed: {e}"))?;
        Ok(())
    });
}
