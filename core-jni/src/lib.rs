//! Thin Android JNI bridge between `io.concordsurge.core.jni.ConcordNative` and Concord's C ABI.

#[cfg(target_os = "android")]
mod concord;
#[cfg(target_os = "android")]
mod logcat;

#[cfg(target_os = "android")]
mod android {
    use std::ffi::{CStr, c_char, c_void};
    use std::panic::{AssertUnwindSafe, catch_unwind};
    use std::sync::OnceLock;

    use jni::objects::{GlobalRef, JByteArray, JClass, JMethodID, JObject, JString, JValue};
    use jni::signature::{Primitive, ReturnType};
    use jni::sys::{JNI_VERSION_1_6, jint, jlong};
    use jni::{JNIEnv, JavaVM};

    use crate::{concord, logcat};

    struct CachedIds {
        vm: JavaVM,
        // GlobalRefs keep the app classes alive and loaded across Tokio worker threads.
        _receiver_class: GlobalRef,
        receiver_on_frame: JMethodID,
        receiver_on_closed: JMethodID,
        _host_class: GlobalRef,
        host_protect: JMethodID,
        host_resolve_uid: JMethodID,
        host_resolve_package: JMethodID,
    }

    // SAFETY: GlobalRef and JMethodID are valid across all JNI-attached threads for the JVM lifetime.
    unsafe impl Send for CachedIds {}
    unsafe impl Sync for CachedIds {}

    /// Local references one callback may create (at most two strings, a result and an exception).
    const LOCAL_FRAME_CAPACITY: i32 = 8;

    static CACHE: OnceLock<CachedIds> = OnceLock::new();

    fn with_env<T>(what: &str, f: impl FnOnce(&mut JNIEnv<'_>, &CachedIds) -> jni::errors::Result<T>) -> Option<T> {
        let cache = CACHE.get()?;
        let outcome = catch_unwind(AssertUnwindSafe(|| {
            let mut env = cache.vm.attach_current_thread_as_daemon()?;
            // Concord's worker threads stay attached for their whole life and never return to Java,
            // so nothing would ever free the local references a callback creates. Without this frame
            // every delivered RPC frame leaks its `byte[]` until the local reference table overflows.
            let result = env.with_local_frame(LOCAL_FRAME_CAPACITY, |env| f(env, cache));
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_describe();
                let _ = env.exception_clear();
            }
            result
        }));
        match outcome {
            Ok(Ok(value)) => Some(value),
            Ok(Err(err)) => {
                logcat::warn(&format!("{what} failed: {err}"));
                None
            }
            Err(_) => {
                logcat::error(&format!("{what} panicked"));
                None
            }
        }
    }

    unsafe extern "C" fn on_thread_start(_context: *mut c_void) {
        let Some(cache) = CACHE.get() else {
            return;
        };
        let _ = catch_unwind(AssertUnwindSafe(|| {
            if let Err(err) = cache.vm.attach_current_thread_permanently() {
                logcat::warn(&format!("attach_current_thread_permanently failed: {err}"));
            }
        }));
    }

    unsafe extern "C" fn deliver_frame(context: *mut c_void, data: *const u8, len: usize) -> bool {
        if context.is_null() {
            return false;
        }
        let receiver = unsafe { &*(context as *const GlobalRef) };
        let slice = if len == 0 || data.is_null() {
            &[]
        } else {
            unsafe { std::slice::from_raw_parts(data, len) }
        };
        with_env("FrameReceiver.onFrame", |env, cache| {
            let array = env.byte_array_from_slice(slice)?;
            let arg = JValue::Object(&array);
            let ret = unsafe {
                env.call_method_unchecked(
                    receiver.as_obj(),
                    cache.receiver_on_frame,
                    ReturnType::Primitive(Primitive::Boolean),
                    &[arg.as_jni()],
                )?
            };
            ret.z()
        })
        .unwrap_or(false)
    }

    unsafe extern "C" fn release_receiver(context: *mut c_void) {
        if context.is_null() {
            return;
        }
        let receiver = unsafe { Box::from_raw(context as *mut GlobalRef) };
        with_env("FrameReceiver.onClosed", |env, cache| {
            unsafe {
                env.call_method_unchecked(
                    receiver.as_obj(),
                    cache.receiver_on_closed,
                    ReturnType::Primitive(Primitive::Void),
                    &[],
                )?;
            }
            Ok(())
        });
        drop(receiver);
    }

    unsafe extern "C" fn host_protect(context: *mut c_void, fd: i32) -> bool {
        if context.is_null() {
            return false;
        }
        let host = unsafe { &*(context as *const GlobalRef) };
        with_env("PlatformHost.protect", |env, cache| {
            let ret = unsafe {
                env.call_method_unchecked(
                    host.as_obj(),
                    cache.host_protect,
                    ReturnType::Primitive(Primitive::Boolean),
                    &[JValue::Int(fd).as_jni()],
                )?
            };
            ret.z()
        })
        .unwrap_or(false)
    }

    unsafe extern "C" fn host_resolve_uid(
        context: *mut c_void,
        protocol: i32,
        source: *const c_char,
        target: *const c_char,
    ) -> i32 {
        if context.is_null() || source.is_null() || target.is_null() {
            return -1;
        }
        let host = unsafe { &*(context as *const GlobalRef) };
        let source_str = unsafe { CStr::from_ptr(source) }.to_string_lossy();
        let target_str = unsafe { CStr::from_ptr(target) }.to_string_lossy();
        with_env("PlatformHost.resolveUid", |env, cache| {
            let j_source = env.new_string(source_str.as_ref())?;
            let j_target = env.new_string(target_str.as_ref())?;
            let args = [
                JValue::Int(protocol).as_jni(),
                JValue::Object(&j_source).as_jni(),
                JValue::Object(&j_target).as_jni(),
            ];
            let ret = unsafe {
                env.call_method_unchecked(
                    host.as_obj(),
                    cache.host_resolve_uid,
                    ReturnType::Primitive(Primitive::Int),
                    &args,
                )?
            };
            ret.i()
        })
        .unwrap_or(-1)
    }

    unsafe extern "C" fn host_resolve_package(
        context: *mut c_void,
        uid: i32,
        buffer: *mut u8,
        capacity: usize,
    ) -> usize {
        if context.is_null() {
            return 0;
        }
        let host = unsafe { &*(context as *const GlobalRef) };
        let package = with_env("PlatformHost.resolvePackage", |env, cache| {
            let ret = unsafe {
                env.call_method_unchecked(
                    host.as_obj(),
                    cache.host_resolve_package,
                    ReturnType::Object,
                    &[JValue::Int(uid).as_jni()],
                )?
            };
            let obj = ret.l()?;
            if obj.is_null() {
                return Ok(String::new());
            }
            let jstr = JString::from(obj);
            let rust_str: String = env.get_string(&jstr)?.into();
            Ok(rust_str)
        })
        .unwrap_or_default();

        let bytes = package.as_bytes();
        if !bytes.is_empty() && bytes.len() <= capacity && !buffer.is_null() {
            unsafe {
                std::ptr::copy_nonoverlapping(bytes.as_ptr(), buffer, bytes.len());
            }
        }
        bytes.len()
    }

    unsafe extern "C" fn release_host(context: *mut c_void) {
        if context.is_null() {
            return;
        }
        let _ = catch_unwind(AssertUnwindSafe(|| {
            drop(unsafe { Box::from_raw(context as *mut GlobalRef) });
        }));
    }

    #[no_mangle]
    pub extern "system" fn JNI_OnLoad(vm: *mut jni::sys::JavaVM, _reserved: *mut c_void) -> jint {
        let ok = catch_unwind(|| -> jni::errors::Result<()> {
            let vm = unsafe { JavaVM::from_raw(vm)? };
            let mut env = vm.get_env()?;

            let receiver_cls = env.find_class("io/concordsurge/core/jni/ConcordFrameReceiver")?;
            let receiver_on_frame = env.get_method_id(&receiver_cls, "onFrame", "([B)Z")?;
            let receiver_on_closed = env.get_method_id(&receiver_cls, "onClosed", "()V")?;
            let receiver_global = env.new_global_ref(receiver_cls)?;

            let host_cls = env.find_class("io/concordsurge/core/jni/ConcordPlatformHost")?;
            let host_protect = env.get_method_id(&host_cls, "protect", "(I)Z")?;
            let host_resolve_uid = env.get_method_id(
                &host_cls,
                "resolveUid",
                "(ILjava/lang/String;Ljava/lang/String;)I",
            )?;
            let host_resolve_package =
                env.get_method_id(&host_cls, "resolvePackage", "(I)Ljava/lang/String;")?;
            let host_global = env.new_global_ref(host_cls)?;

            let _ = CACHE.set(CachedIds {
                vm,
                _receiver_class: receiver_global,
                receiver_on_frame,
                receiver_on_closed,
                _host_class: host_global,
                host_protect,
                host_resolve_uid,
                host_resolve_package,
            });
            logcat::info("JNI_OnLoad initialized callback class cache");
            Ok(())
        });

        match ok {
            Ok(Ok(())) => JNI_VERSION_1_6,
            Ok(Err(err)) => {
                logcat::error(&format!("JNI_OnLoad error: {err}"));
                jni::sys::JNI_ERR
            }
            Err(_) => {
                logcat::error("JNI_OnLoad panicked");
                jni::sys::JNI_ERR
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeStart(
        _env: JNIEnv<'_>,
        _class: JClass<'_>,
    ) -> jint {
        catch_unwind(|| unsafe { concord::concord_start(Some(on_thread_start), std::ptr::null_mut()) })
            .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeSetPlatformHost(
        env: JNIEnv<'_>,
        _class: JClass<'_>,
        host: JObject<'_>,
    ) -> jint {
        catch_unwind(AssertUnwindSafe(|| {
            if host.is_null() {
                return unsafe { concord::concord_set_platform_host(std::ptr::null()) };
            }
            let Ok(global) = env.new_global_ref(host) else {
                logcat::error("nativeSetPlatformHost: failed to create GlobalRef");
                return -1;
            };
            let ctx = Box::into_raw(Box::new(global)) as *mut c_void;
            let raw = concord::ConcordPlatformHost {
                context: ctx,
                protect: host_protect,
                resolve_uid: host_resolve_uid,
                resolve_package: host_resolve_package,
                release: Some(release_host),
            };
            // Concord copies the struct and invokes `release` immediately if it returns -1.
            unsafe { concord::concord_set_platform_host(&raw) }
        }))
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeOpenCallback(
        env: JNIEnv<'_>,
        _class: JClass<'_>,
        receiver: JObject<'_>,
    ) -> jlong {
        catch_unwind(AssertUnwindSafe(|| {
            if receiver.is_null() {
                return 0;
            }
            let Ok(global) = env.new_global_ref(receiver) else {
                logcat::error("nativeOpenCallback: failed to create GlobalRef");
                return 0;
            };
            let ctx = Box::into_raw(Box::new(global)) as *mut c_void;
            // Concord invokes `release_receiver` right away if it returns 0.
            unsafe { concord::concord_open_callback(deliver_frame, ctx, Some(release_receiver)) as jlong }
        }))
        .unwrap_or(0)
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeSend(
        env: JNIEnv<'_>,
        _class: JClass<'_>,
        session: jlong,
        data: JByteArray<'_>,
    ) -> jint {
        catch_unwind(AssertUnwindSafe(|| {
            if session <= 0 || data.is_null() {
                return 0;
            }
            let Ok(bytes) = env.convert_byte_array(data) else {
                logcat::warn("nativeSend: failed to convert byte array");
                return 0;
            };
            unsafe { concord::concord_send(session as u64, bytes.as_ptr(), bytes.len()) }
        }))
        .unwrap_or(0)
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeClose(
        _env: JNIEnv<'_>,
        _class: JClass<'_>,
        session: jlong,
    ) {
        let _ = catch_unwind(|| {
            if session > 0 {
                unsafe { concord::concord_close(session as u64) };
            }
        });
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeAdoptFd(
        _env: JNIEnv<'_>,
        _class: JClass<'_>,
        fd: jint,
    ) -> jlong {
        // Concord owns `fd` from here on and closes it even when it returns 0: the caller must
        // never close it again.
        catch_unwind(|| unsafe { concord::concord_adopt_fd(fd) as jlong }).unwrap_or(0)
    }
}
