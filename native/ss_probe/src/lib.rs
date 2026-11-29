//! Probe crate: proves the Rust -> JVM path (build, packaging, loading, JNI) with one small function.
use jni::objects::{JByteArray, JObject};
use jni::sys::jstring;
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativeprobe_rust_RustContentHasher_blake3HexNative<'local>(
    env: JNIEnv<'local>,
    _this: JObject<'local>,
    input: JByteArray<'local>,
) -> jstring {
    let bytes = match env.convert_byte_array(&input) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    let hex = blake3::hash(&bytes).to_hex().to_string();
    match env.new_string(hex) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
