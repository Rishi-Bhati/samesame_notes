//! Full-text note search engine backed by Tantivy, exposed to the JVM via JNI.
mod analyzer;
mod engine;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::engine::{encode_hits, SearchDocInput, SearchEngine};

fn get_string(env: &mut JNIEnv<'_>, s: &JString<'_>) -> Option<String> {
    env.get_string(s).ok().map(|js| js.into())
}

unsafe fn borrow_engine<'a>(handle: jlong) -> Option<&'a SearchEngine> {
    if handle == 0 {
        None
    } else {
        Some(&*(handle as *const SearchEngine))
    }
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_openNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    index_dir: JString<'local>,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(dir) = get_string(&mut env, &index_dir) else {
            return 0;
        };
        match SearchEngine::open_or_create(Path::new(&dir)) {
            Ok(engine) => Box::into_raw(Box::new(engine)) as jlong,
            Err(_) => 0,
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_upsertNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: jlong,
    note_id: JString<'local>,
    title: JString<'local>,
    body: JString<'local>,
    checklist: JString<'local>,
    pdf_text: JString<'local>,
    modified_at_millis: jlong,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = (unsafe { borrow_engine(handle) }) else {
            return JNI_FALSE;
        };
        let (Some(note_id), Some(title), Some(body), Some(checklist), Some(pdf_text)) = (
            get_string(&mut env, &note_id),
            get_string(&mut env, &title),
            get_string(&mut env, &body),
            get_string(&mut env, &checklist),
            get_string(&mut env, &pdf_text),
        ) else {
            return JNI_FALSE;
        };
        let doc = SearchDocInput {
            note_id,
            title,
            body,
            checklist,
            pdf_text,
            modified_at_millis,
        };
        if engine.upsert(doc).is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_deleteNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: jlong,
    note_id: JString<'local>,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = (unsafe { borrow_engine(handle) }) else {
            return JNI_FALSE;
        };
        let Some(note_id) = get_string(&mut env, &note_id) else {
            return JNI_FALSE;
        };
        if engine.delete(&note_id).is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_searchNative<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: jlong,
    query: JString<'local>,
    limit: jint,
) -> jbyteArray {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = (unsafe { borrow_engine(handle) }) else {
            return std::ptr::null_mut();
        };
        let Some(query_str) = get_string(&mut env, &query) else {
            return std::ptr::null_mut();
        };
        if limit <= 0 {
            return match env.byte_array_from_slice(&0u32.to_be_bytes()) {
                Ok(arr) => arr.into_raw(),
                Err(_) => std::ptr::null_mut(),
            };
        }
        let Ok(hits) = engine.search(&query_str, limit as usize) else {
            return std::ptr::null_mut();
        };
        let encoded = encode_hits(&hits);
        match env.byte_array_from_slice(&encoded) {
            Ok(arr) => arr.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }))
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_clearNative<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: jlong,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = (unsafe { borrow_engine(handle) }) else {
            return JNI_FALSE;
        };
        if engine.clear().is_ok() {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativesearch_rust_RustNoteSearchIndex_closeNative<'local>(
    _env: JNIEnv<'local>,
    _this: JObject<'local>,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if handle != 0 {
            let engine = unsafe { Box::from_raw(handle as *mut SearchEngine) };
            let _ = engine.flush();
            drop(engine);
        }
    }));
}
