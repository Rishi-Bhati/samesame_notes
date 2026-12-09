//! Minimal JNI shim over the three spike engines (same Engine impls as rust-bench), to measure
//! JNI-boundary cost and prove the update bytes round-trip on the JVM. ASCII workload; one handle = one doc.
#![allow(dead_code)]
#[path = "../../rust-bench/src/common.rs"]
mod common;
#[cfg(feature = "loro")]
#[path = "../../rust-bench/src/loro_b.rs"]
mod loro_b;
#[cfg(feature = "yrs")]
#[path = "../../rust-bench/src/yrs_b.rs"]
mod yrs_b;
#[cfg(feature = "automerge")]
#[path = "../../rust-bench/src/automerge_b.rs"]
mod automerge_b;

use common::{Engine, Mark, MarkVal};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;

enum H {
    #[cfg(feature = "loro")]
    L(loro_b::L, <loro_b::L as Engine>::Ver),
    #[cfg(feature = "yrs")]
    Y(yrs_b::Y, <yrs_b::Y as Engine>::Ver),
    #[cfg(feature = "automerge")]
    A(automerge_b::A, <automerge_b::A as Engine>::Ver),
}

macro_rules! each {
    ($h:expr, $e:ident, $v:ident => $body:expr) => {
        match $h {
            #[cfg(feature = "loro")]
            H::L($e, $v) => $body,
            #[cfg(feature = "yrs")]
            H::Y($e, $v) => $body,
            #[cfg(feature = "automerge")]
            H::A($e, $v) => $body,
        }
    };
}

fn h<'a>(p: jlong) -> &'a mut H {
    unsafe { &mut *(p as *mut H) }
}
fn boxed(x: H) -> jlong {
    Box::into_raw(Box::new(x)) as jlong
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_create(_e: JNIEnv, _c: JClass, lib: jint) -> jlong {
    boxed(match lib {
        #[cfg(feature = "loro")]
        0 => { let mut e = loro_b::L::new(); let v = e.version(); H::L(e, v) }
        #[cfg(feature = "yrs")]
        1 => { let mut e = yrs_b::Y::new(); let v = e.version(); H::Y(e, v) }
        #[cfg(feature = "automerge")]
        2 => { let mut e = automerge_b::A::new(); let v = e.version(); H::A(e, v) }
        _ => panic!("engine not built"),
    })
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_load(env: JNIEnv, _c: JClass, lib: jint, bytes: JByteArray) -> jlong {
    let b = env.convert_byte_array(&bytes).unwrap();
    boxed(match lib {
        #[cfg(feature = "loro")]
        0 => { let mut e = loro_b::L::load(&b); let v = e.version(); H::L(e, v) }
        #[cfg(feature = "yrs")]
        1 => { let mut e = yrs_b::Y::load(&b); let v = e.version(); H::Y(e, v) }
        #[cfg(feature = "automerge")]
        2 => { let mut e = automerge_b::A::load(&b); let v = e.version(); H::A(e, v) }
        _ => panic!("engine not built"),
    })
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_free(_e: JNIEnv, _c: JClass, p: jlong) {
    unsafe { drop(Box::from_raw(p as *mut H)) }
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_insert(mut env: JNIEnv, _c: JClass, p: jlong, pos: jint, s: JString) {
    let s: String = env.get_string(&s).unwrap().into();
    each!(h(p), e, _v => e.insert(pos as usize, &s));
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_mark(mut env: JNIEnv, _c: JClass, p: jlong, s: jint, e_: jint, key: JString, val: JString) {
    let key: String = env.get_string(&key).unwrap().into();
    let key: &'static str = Box::leak(key.into_boxed_str());
    let val = if val.is_null() { MarkVal::Bool } else { MarkVal::Str(env.get_string(&val).unwrap().into()) };
    let m = Mark { start: s as usize, end: e_ as usize, key, val };
    each!(h(p), e, _v => e.mark(&m));
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_commit(_e: JNIEnv, _c: JClass, p: jlong) {
    each!(h(p), e, _v => e.commit());
}

/// Updates since the previous call (or creation); advances the remembered version.
#[no_mangle]
pub extern "system" fn Java_spike_Crdt_exportDelta<'l>(env: JNIEnv<'l>, _c: JClass, p: jlong) -> JByteArray<'l> {
    let out = each!(h(p), e, v => { let u = e.export_since(v); *v = e.version(); u });
    env.byte_array_from_slice(&out).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_snapshot<'l>(env: JNIEnv<'l>, _c: JClass, p: jlong) -> JByteArray<'l> {
    let out = each!(h(p), e, _v => e.snapshot());
    env.byte_array_from_slice(&out).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_importUpdate(env: JNIEnv, _c: JClass, p: jlong, bytes: JByteArray) {
    let b = env.convert_byte_array(&bytes).unwrap();
    each!(h(p), e, v => { e.import(&b); *v = e.version(); });
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_text(env: JNIEnv, _c: JClass, p: jlong) -> jstring {
    let t = each!(h(p), e, _v => e.text());
    env.new_string(t).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_spike_Crdt_runCount(_e: JNIEnv, _c: JClass, p: jlong) -> jint {
    each!(h(p), e, _v => e.run_count()) as jint
}
