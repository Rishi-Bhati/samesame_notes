//! Global quick-note hotkey (desktop-app.md 4a R4). Registers OS-wide shortcuts through `global-hotkey`
//! (X11 on Linux, Windows and macOS) and exposes them with a small C ABI plus JNI wrappers for the Kotlin
//! `RustGlobalHotkeys`. The JVM never gets a native -> JVM callback: Kotlin polls `ss_hotkey_poll`.

mod chord;

use global_hotkey::hotkey::HotKey;
use global_hotkey::{GlobalHotKeyEvent, GlobalHotKeyManager, HotKeyState};
use jni::objects::{JObject, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

struct State {
    manager: GlobalHotKeyManager,
    hotkeys: HashMap<u32, HotKey>,
}

fn state() -> &'static Mutex<Option<State>> {
    static STATE: OnceLock<Mutex<Option<State>>> = OnceLock::new();
    STATE.get_or_init(|| Mutex::new(None))
}

fn last_error() -> &'static Mutex<String> {
    static LAST_ERROR: OnceLock<Mutex<String>> = OnceLock::new();
    LAST_ERROR.get_or_init(|| Mutex::new(String::new()))
}

fn set_error(message: impl Into<String>) {
    if let Ok(mut guard) = last_error().lock() {
        *guard = message.into();
    }
}

fn clear_error() {
    if let Ok(mut guard) = last_error().lock() {
        guard.clear();
    }
}

fn error_text() -> String {
    last_error().lock().map(|g| g.clone()).unwrap_or_default()
}

/// Runs `f` with a manager, creating it on first use (the OS event loop must be on this thread: Windows and
/// macOS require the manager on the thread with the event loop, so Kotlin calls availability/register on it).
fn with_manager<T>(
    f: impl FnOnce(&GlobalHotKeyManager, &mut HashMap<u32, HotKey>) -> Result<T, String>,
) -> Result<T, String> {
    let mut guard = state()
        .lock()
        .map_err(|_| "global hotkey state is poisoned".to_string())?;
    if guard.is_none() {
        let manager =
            GlobalHotKeyManager::new().map_err(|e| format!("cannot create hotkey manager: {e}"))?;
        *guard = Some(State {
            manager,
            hotkeys: HashMap::new(),
        });
    }
    let State { manager, hotkeys } = guard.as_mut().expect("manager was just created");
    f(manager, hotkeys)
}

fn availability_impl() -> c_int {
    match with_manager(|_, _| Ok(())) {
        Ok(()) => {
            clear_error();
            0
        }
        Err(message) => {
            set_error(message);
            -1
        }
    }
}

fn register_impl(modifiers: u32, key: *const c_char) -> c_int {
    if key.is_null() {
        set_error("key is null");
        return -1;
    }
    let key = match unsafe { CStr::from_ptr(key) }.to_str() {
        Ok(key) => key,
        Err(_) => {
            set_error("key is not valid UTF-8");
            return -1;
        }
    };
    let code = match chord::code_for_key(key) {
        Some(code) => code,
        None => {
            set_error(format!("unsupported hotkey key: {key}"));
            return -1;
        }
    };
    let modifiers = chord::modifiers_from_bits(modifiers);
    let hotkey = HotKey::new(
        if modifiers.is_empty() {
            None
        } else {
            Some(modifiers)
        },
        code,
    );

    match with_manager(|manager, hotkeys| {
        if let Some(previous) = hotkeys.remove(&hotkey.id()) {
            let _ = manager.unregister(previous);
        }
        manager
            .register(hotkey)
            .map_err(|e| format!("cannot register hotkey: {e}"))?;
        hotkeys.insert(hotkey.id(), hotkey);
        Ok(hotkey.id() as c_int)
    }) {
        Ok(id) => {
            clear_error();
            id
        }
        Err(message) => {
            set_error(message);
            -1
        }
    }
}

fn unregister_impl(id: c_int) -> c_int {
    if id < 0 {
        set_error(format!("unknown hotkey id: {id}"));
        return -1;
    }
    let id = id as u32;
    match with_manager(|manager, hotkeys| {
        let hotkey = hotkeys
            .remove(&id)
            .ok_or_else(|| format!("unknown hotkey id: {id}"))?;
        manager
            .unregister(hotkey)
            .map_err(|e| format!("cannot unregister hotkey: {e}"))
    }) {
        Ok(()) => {
            clear_error();
            0
        }
        Err(message) => {
            set_error(message);
            -1
        }
    }
}

fn poll_impl() -> c_int {
    loop {
        match GlobalHotKeyEvent::receiver().try_recv() {
            Ok(event) => {
                if event.state != HotKeyState::Pressed {
                    continue;
                }
                let known = state()
                    .lock()
                    .ok()
                    .and_then(|guard| guard.as_ref().map(|s| s.hotkeys.contains_key(&event.id)))
                    .unwrap_or(false);
                if known {
                    return event.id as c_int;
                }
            }
            Err(_) => return -1,
        }
    }
}

fn last_error_impl(buffer: *mut c_char, length: c_int) -> c_int {
    if buffer.is_null() || length <= 0 {
        return -1;
    }
    let message = error_text();
    let bytes = message.as_bytes();
    let max = (length as usize).saturating_sub(1);
    let count = bytes.len().min(max);
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), buffer as *mut u8, count);
        *buffer.add(count) = 0;
    }
    count as c_int
}

/// 0 when global hotkeys are available, -1 with a reason in `ss_hotkey_last_error` otherwise.
#[no_mangle]
pub extern "C" fn ss_hotkey_availability() -> c_int {
    catch_unwind(availability_impl).unwrap_or_else(|_| {
        set_error("panic while checking hotkey availability");
        -1
    })
}

/// Registers a chord (modifier bits, key name) and returns its id, or -1.
#[no_mangle]
pub extern "C" fn ss_hotkey_register(modifiers: u32, key: *const c_char) -> c_int {
    catch_unwind(|| register_impl(modifiers, key)).unwrap_or_else(|_| {
        set_error("panic while registering the hotkey");
        -1
    })
}

/// Removes a registered chord; 0 on success, -1 on error.
#[no_mangle]
pub extern "C" fn ss_hotkey_unregister(id: c_int) -> c_int {
    catch_unwind(|| unregister_impl(id)).unwrap_or_else(|_| {
        set_error("panic while unregistering the hotkey");
        -1
    })
}

/// Polled from a Kotlin daemon thread: the id of a pressed registered chord, or -1 when none is pending.
#[no_mangle]
pub extern "C" fn ss_hotkey_poll() -> c_int {
    catch_unwind(poll_impl).unwrap_or_else(|_| {
        set_error("panic while polling hotkeys");
        -1
    })
}

/// Copies the last error (NUL-terminated) into `buffer`; returns the length written, or -1.
#[no_mangle]
pub extern "C" fn ss_hotkey_last_error(buffer: *mut c_char, length: c_int) -> c_int {
    catch_unwind(|| last_error_impl(buffer, length)).unwrap_or(-1)
}

// JNI wrappers: Kotlin's `RustGlobalHotkeys` external functions. They only forward to the C ABI above.

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativehotkey_rust_RustGlobalHotkeys_nativeAvailability(
    _env: JNIEnv,
    _this: JObject,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| ss_hotkey_availability())).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativehotkey_rust_RustGlobalHotkeys_nativeRegister(
    mut env: JNIEnv,
    _this: JObject,
    modifiers: jint,
    key: JString,
) -> jint {
    let key: String = match env.get_string(&key) {
        Ok(value) => value.into(),
        Err(_) => {
            set_error("key string is not readable");
            return -1;
        }
    };
    let key = match CString::new(key) {
        Ok(value) => value,
        Err(_) => {
            set_error("key string contains a NUL byte");
            return -1;
        }
    };
    catch_unwind(AssertUnwindSafe(|| {
        register_impl(modifiers as u32, key.as_ptr())
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativehotkey_rust_RustGlobalHotkeys_nativeUnregister(
    _env: JNIEnv,
    _this: JObject,
    id: jint,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| unregister_impl(id))).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativehotkey_rust_RustGlobalHotkeys_nativePoll(
    _env: JNIEnv,
    _this: JObject,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| ss_hotkey_poll())).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_org_samesame_notes_nativehotkey_rust_RustGlobalHotkeys_nativeLastError(
    env: JNIEnv,
    _this: JObject,
) -> jstring {
    let mut buffer = [0 as c_char; 1024];
    let written = ss_hotkey_last_error(buffer.as_mut_ptr(), buffer.len() as c_int);
    let message = if written <= 0 {
        String::new()
    } else {
        unsafe { CStr::from_ptr(buffer.as_ptr()) }
            .to_string_lossy()
            .into_owned()
    };
    match env.new_string(message) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
