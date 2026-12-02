//! Global quick-note hotkey (desktop-app.md 4a R4). Registers OS-wide shortcuts through `global-hotkey`
//! (X11 on Linux, Windows and macOS) and exposes them with a small C ABI plus JNI wrappers for the Kotlin
//! `RustGlobalHotkeys`. The JVM never gets a native -> JVM callback: Kotlin polls `ss_hotkey_poll`.
//!
//! Threading: on Windows the manager owns a hidden message window and only receives `WM_HOTKEY` while the
//! thread that created it pumps messages, and it is not `Send`. So on every platform except macOS a
//! dedicated `ss-hotkey` worker thread owns the manager and its hotkey table; entry points send commands
//! over an mpsc channel and wait for a reply. On macOS the manager must be created on the calling thread
//! with a run loop, so it stays in a thread-local exactly as before; that path is documented in `macos`.
//! `GlobalHotKeyEvent::receiver()` is a process-wide channel, so `ss_hotkey_poll` works from any thread.

mod chord;

use global_hotkey::hotkey::HotKey;
use global_hotkey::{GlobalHotKeyEvent, GlobalHotKeyManager, HotKeyState};
use jni::objects::{JObject, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use std::collections::{HashMap, HashSet};
use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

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

/// Ids of the chords currently registered. Kept here (not only on the worker thread) so `ss_hotkey_poll`
/// can filter events from any thread on every platform.
fn registered() -> &'static Mutex<HashSet<u32>> {
    static REGISTERED: OnceLock<Mutex<HashSet<u32>>> = OnceLock::new();
    REGISTERED.get_or_init(|| Mutex::new(HashSet::new()))
}

fn is_registered(id: u32) -> bool {
    registered()
        .lock()
        .map(|guard| guard.contains(&id))
        .unwrap_or(false)
}

fn mark_registered(id: u32) {
    if let Ok(mut guard) = registered().lock() {
        guard.insert(id);
    }
}

fn mark_unregistered(id: u32) {
    if let Ok(mut guard) = registered().lock() {
        guard.remove(&id);
    }
}

/// Shared registration logic for the worker thread and the macOS thread-local manager.
fn register_with(
    manager: &GlobalHotKeyManager,
    hotkeys: &mut HashMap<u32, HotKey>,
    hotkey: HotKey,
) -> Result<c_int, String> {
    if let Some(previous) = hotkeys.remove(&hotkey.id()) {
        let _ = manager.unregister(previous);
    }
    manager
        .register(hotkey)
        .map_err(|e| format!("cannot register hotkey: {e}"))?;
    hotkeys.insert(hotkey.id(), hotkey);
    Ok(hotkey.id() as c_int)
}

fn unregister_with(
    manager: &GlobalHotKeyManager,
    hotkeys: &mut HashMap<u32, HotKey>,
    id: u32,
) -> Result<(), String> {
    let hotkey = hotkeys
        .remove(&id)
        .ok_or_else(|| format!("unknown hotkey id: {id}"))?;
    manager
        .unregister(hotkey)
        .map_err(|e| format!("cannot unregister hotkey: {e}"))
}

#[cfg(not(target_os = "macos"))]
mod worker {
    //! Owns the `GlobalHotKeyManager` on one dedicated thread. On Windows that thread also pumps the
    //! Win32 message loop without which `WM_HOTKEY` is never delivered.

    use super::*;
    #[cfg(windows)]
    use std::sync::mpsc::TryRecvError;
    use std::sync::mpsc::{self, Receiver, RecvTimeoutError, SyncSender};
    use std::thread::JoinHandle;
    use std::time::Duration;

    pub(super) enum Command {
        Availability(SyncSender<Result<c_int, String>>),
        Register {
            hotkey: HotKey,
            reply: SyncSender<Result<c_int, String>>,
        },
        Unregister {
            id: u32,
            reply: SyncSender<Result<c_int, String>>,
        },
        UnregisterAll(SyncSender<Result<c_int, String>>),
        Shutdown(SyncSender<Result<c_int, String>>),
    }

    pub(super) struct Worker {
        commands: mpsc::Sender<Command>,
        join: Option<JoinHandle<()>>,
    }

    fn state() -> &'static Mutex<Option<Worker>> {
        static STATE: OnceLock<Mutex<Option<Worker>>> = OnceLock::new();
        STATE.get_or_init(|| Mutex::new(None))
    }

    /// Sends one command to the worker (starting it on first use) and waits up to two seconds for the reply.
    pub(super) fn call(
        make: impl FnOnce(SyncSender<Result<c_int, String>>) -> Command,
    ) -> Result<c_int, String> {
        let mut guard = state()
            .lock()
            .map_err(|_| "global hotkey state is poisoned".to_string())?;
        if guard.is_none() {
            *guard = Some(Worker::start()?);
        }
        guard
            .as_ref()
            .expect("worker was just started")
            .request(make)
    }

    impl Worker {
        fn start() -> Result<Self, String> {
            let (commands, receiver) = mpsc::channel();
            let join = std::thread::Builder::new()
                .name("ss-hotkey".to_string())
                .spawn(move || run(receiver))
                .map_err(|e| format!("cannot start hotkey thread: {e}"))?;
            Ok(Self {
                commands,
                join: Some(join),
            })
        }

        fn request(
            &self,
            make: impl FnOnce(SyncSender<Result<c_int, String>>) -> Command,
        ) -> Result<c_int, String> {
            let (reply, answer) = mpsc::sync_channel(1);
            self.commands
                .send(make(reply))
                .map_err(|_| "hotkey thread is not running".to_string())?;
            match answer.recv_timeout(Duration::from_secs(2)) {
                Ok(result) => result,
                Err(RecvTimeoutError::Timeout) | Err(RecvTimeoutError::Disconnected) => {
                    Err("hotkey thread did not answer".to_string())
                }
            }
        }
    }

    impl Drop for Worker {
        fn drop(&mut self) {
            let (reply, answer) = mpsc::sync_channel(1);
            let _ = self.commands.send(Command::UnregisterAll(reply));
            drop(answer);
            let (reply, answer) = mpsc::sync_channel(1);
            let _ = self.commands.send(Command::Shutdown(reply));
            drop(answer);
            if let Some(join) = self.join.take() {
                let _ = join.join();
            }
        }
    }

    fn new_manager() -> Result<GlobalHotKeyManager, String> {
        GlobalHotKeyManager::new().map_err(|e| format!("cannot create hotkey manager: {e}"))
    }

    #[derive(Default)]
    struct WorkerState {
        manager: Option<GlobalHotKeyManager>,
        hotkeys: HashMap<u32, HotKey>,
    }

    impl WorkerState {
        fn ensure_manager(&mut self) -> Result<&GlobalHotKeyManager, String> {
            if self.manager.is_none() {
                self.manager = Some(new_manager()?);
            }
            Ok(self.manager.as_ref().expect("manager was just created"))
        }

        fn register(&mut self, hotkey: HotKey) -> Result<c_int, String> {
            if self.manager.is_none() {
                self.manager = Some(new_manager()?);
            }
            let manager = self.manager.as_ref().expect("manager was just created");
            register_with(manager, &mut self.hotkeys, hotkey)
        }

        fn unregister(&mut self, id: u32) -> Result<(), String> {
            if self.manager.is_none() {
                self.manager = Some(new_manager()?);
            }
            let manager = self.manager.as_ref().expect("manager was just created");
            unregister_with(manager, &mut self.hotkeys, id)
        }

        fn unregister_all(&mut self) {
            if let Some(manager) = self.manager.as_ref() {
                let hotkeys: Vec<HotKey> = self.hotkeys.drain().map(|(_, hotkey)| hotkey).collect();
                if !hotkeys.is_empty() {
                    let _ = manager.unregister_all(&hotkeys);
                }
            }
        }

        /// Returns false when the worker should stop.
        fn handle(&mut self, command: Command) -> bool {
            match command {
                Command::Availability(reply) => {
                    let _ = reply.send(self.ensure_manager().map(|_| 0));
                }
                Command::Register { hotkey, reply } => {
                    let _ = reply.send(self.register(hotkey));
                }
                Command::Unregister { id, reply } => {
                    let _ = reply.send(self.unregister(id).map(|_| 0));
                }
                Command::UnregisterAll(reply) => {
                    self.unregister_all();
                    let _ = reply.send(Ok(0));
                }
                Command::Shutdown(reply) => {
                    self.unregister_all();
                    let _ = reply.send(Ok(0));
                    return false;
                }
            }
            true
        }
    }

    fn run(receiver: Receiver<Command>) {
        let mut state = WorkerState::default();
        #[cfg(windows)]
        {
            loop {
                loop {
                    match receiver.try_recv() {
                        Ok(command) => {
                            if !state.handle(command) {
                                return;
                            }
                        }
                        Err(TryRecvError::Empty) => break,
                        Err(TryRecvError::Disconnected) => {
                            state.unregister_all();
                            return;
                        }
                    }
                }
                pump_messages();
            }
        }
        #[cfg(not(windows))]
        {
            while let Ok(command) = receiver.recv() {
                if !state.handle(command) {
                    return;
                }
            }
            state.unregister_all();
        }
    }

    /// Pumps pending Win32 messages, then waits up to 10 ms for the next message or input event so new
    /// channel commands are picked up promptly.
    #[cfg(windows)]
    fn pump_messages() {
        use windows_sys::Win32::UI::WindowsAndMessaging::{
            DispatchMessageW, MsgWaitForMultipleObjects, PeekMessageW, TranslateMessage, MSG,
            PM_REMOVE, QS_ALLINPUT,
        };
        let mut message: MSG = unsafe { std::mem::zeroed() };
        while unsafe { PeekMessageW(&mut message, std::ptr::null_mut(), 0, 0, PM_REMOVE) } != 0 {
            unsafe {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
        unsafe {
            MsgWaitForMultipleObjects(0, std::ptr::null(), 0, 10, QS_ALLINPUT);
        }
    }
}

/// macOS: `global-hotkey` requires the manager on the thread with the run loop, which is the thread that
/// calls into the JNI functions today. Keep that behaviour: the manager and hotkey table live in a
/// thread-local and are created lazily on first use, exactly like the old global state did on the caller.
#[cfg(target_os = "macos")]
mod macos {
    use super::*;
    use std::cell::RefCell;

    struct State {
        manager: GlobalHotKeyManager,
        hotkeys: HashMap<u32, HotKey>,
    }

    thread_local! {
        static STATE: RefCell<Option<State>> = RefCell::new(None);
    }

    fn with_manager<T>(
        f: impl FnOnce(&GlobalHotKeyManager, &mut HashMap<u32, HotKey>) -> Result<T, String>,
    ) -> Result<T, String> {
        STATE.with(|cell| {
            let mut guard = cell.borrow_mut();
            if guard.is_none() {
                let manager = GlobalHotKeyManager::new()
                    .map_err(|e| format!("cannot create hotkey manager: {e}"))?;
                *guard = Some(State {
                    manager,
                    hotkeys: HashMap::new(),
                });
            }
            let state = guard.as_mut().expect("manager was just created");
            f(&state.manager, &mut state.hotkeys)
        })
    }

    pub(super) fn availability() -> Result<(), String> {
        with_manager(|_, _| Ok(()))
    }

    pub(super) fn register(hotkey: HotKey) -> Result<c_int, String> {
        with_manager(|manager, hotkeys| register_with(manager, hotkeys, hotkey))
    }

    pub(super) fn unregister(id: u32) -> Result<(), String> {
        with_manager(|manager, hotkeys| unregister_with(manager, hotkeys, id))
    }
}

#[cfg(target_os = "macos")]
fn availability() -> Result<(), String> {
    macos::availability()
}

#[cfg(not(target_os = "macos"))]
fn availability() -> Result<(), String> {
    worker::call(worker::Command::Availability).map(|_| ())
}

#[cfg(target_os = "macos")]
fn register_hotkey(hotkey: HotKey) -> Result<c_int, String> {
    macos::register(hotkey)
}

#[cfg(not(target_os = "macos"))]
fn register_hotkey(hotkey: HotKey) -> Result<c_int, String> {
    worker::call(move |reply| worker::Command::Register { hotkey, reply })
}

#[cfg(target_os = "macos")]
fn unregister_hotkey(id: u32) -> Result<(), String> {
    macos::unregister(id)
}

#[cfg(not(target_os = "macos"))]
fn unregister_hotkey(id: u32) -> Result<(), String> {
    worker::call(move |reply| worker::Command::Unregister { id, reply }).map(|_| ())
}

fn availability_impl() -> c_int {
    match availability() {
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

    match register_hotkey(hotkey) {
        Ok(id) => {
            mark_registered(id as u32);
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
    match unregister_hotkey(id) {
        Ok(()) => {
            mark_unregistered(id);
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
                if is_registered(event.id) {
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

#[cfg(test)]
mod tests {
    use super::*;

    /// The Windows failure was `GlobalHotKeyManager` (an HWND) inside a `static Mutex`; the state that
    /// is actually static must only hold `Send` things now.
    #[cfg(not(target_os = "macos"))]
    #[test]
    fn static_state_is_send_sync() {
        fn assert_send_sync<T: Send + Sync>() {}
        assert_send_sync::<Mutex<Option<worker::Worker>>>();
        assert_send_sync::<worker::Command>();
    }

    #[test]
    fn availability_register_unregister_round_trip() {
        if ss_hotkey_availability() != 0 {
            eprintln!(
                "skipping hotkey round trip (no usable display): {}",
                error_text()
            );
            return;
        }
        let key = CString::new("F24").expect("key has no NUL");
        let id = register_impl(chord::MOD_CONTROL | chord::MOD_ALT, key.as_ptr());
        if id < 0 {
            eprintln!(
                "skipping hotkey round trip (chord not registrable here): {}",
                error_text()
            );
            return;
        }
        assert!(is_registered(id as u32));
        assert_eq!(unregister_impl(id), 0);
        assert!(!is_registered(id as u32));
        assert_eq!(error_text(), "");
    }
}
