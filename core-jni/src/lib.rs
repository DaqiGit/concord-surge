//! Thin Android JNI bridge between `io.concordsurge.core.jni.ConcordNative` and Concord's C ABI.

#[cfg(target_os = "android")]
mod concord;
#[cfg(target_os = "android")]
mod logcat;

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
mod bridge_support {
    use std::collections::HashMap;
    use std::sync::RwLock;

    /// Maximum positive UID -> package entries cached in Rust to avoid repeated JNI upcalls.
    pub(crate) const UID_PACKAGE_CACHE_CAPACITY: usize = 512;

    /// Stack-buffer cutoff for `nativeSend`: >95% of frames (all `$/credit` and small RPCs) fit
    /// without heap allocation; larger frames fall back to `Vec<u8>`.
    pub(crate) const SEND_STACK_BUF_LEN: usize = 4096;

    /// Bounded concurrent cache mapping positive Android UIDs to resolved package names.
    ///
    /// Only positive (non-empty) package names are cached so newly installed apps or transient
    /// JNI errors are never pinned as stale negative entries.
    pub(crate) struct UidPackageCache {
        capacity: usize,
        entries: RwLock<HashMap<i32, Box<str>>>,
    }

    impl UidPackageCache {
        pub(crate) fn new(capacity: usize) -> Self {
            Self {
                capacity,
                entries: RwLock::new(HashMap::new()),
            }
        }

        /// Copies a cached package name directly into the caller's raw output buffer under a
        /// shared read lock with zero heap allocations. Returns `Some(byte_len)` on a cache hit.
        pub(crate) fn get_into(&self, uid: i32, buffer: *mut u8, capacity: usize) -> Option<usize> {
            if uid < 0 {
                return None;
            }
            let map = self.entries.read().unwrap_or_else(|e| e.into_inner());
            let package = map.get(&uid)?;
            Some(copy_bytes_to_raw(package.as_bytes(), buffer, capacity))
        }

        pub(crate) fn insert(&self, uid: i32, package: &str) {
            if uid < 0 || package.is_empty() || self.capacity == 0 {
                return;
            }
            let mut map = self.entries.write().unwrap_or_else(|e| e.into_inner());
            if !map.contains_key(&uid) && map.len() >= self.capacity {
                if let Some(&victim) = map.keys().next() {
                    map.remove(&victim);
                }
            }
            map.insert(uid, Box::<str>::from(package));
        }

        pub(crate) fn clear(&self) {
            let mut map = self.entries.write().unwrap_or_else(|e| e.into_inner());
            map.clear();
        }

        #[cfg(test)]
        pub(crate) fn get(&self, uid: i32) -> Option<Box<str>> {
            if uid < 0 {
                return None;
            }
            let map = self.entries.read().unwrap_or_else(|e| e.into_inner());
            map.get(&uid).cloned()
        }

        #[cfg(test)]
        pub(crate) fn len(&self) -> usize {
            self.entries.read().unwrap_or_else(|e| e.into_inner()).len()
        }
    }

    /// Copies `bytes` into `buffer` if non-empty, non-null, and `bytes.len() <= capacity`,
    /// always returning `bytes.len()` per Concord's `resolve_package` C ABI contract.
    #[inline]
    pub(crate) fn copy_bytes_to_raw(bytes: &[u8], buffer: *mut u8, capacity: usize) -> usize {
        if !bytes.is_empty() && bytes.len() <= capacity && !buffer.is_null() {
            // SAFETY: Caller guarantees `buffer` is valid for writes of `capacity` bytes and
            // does not overlap `bytes`.
            unsafe {
                std::ptr::copy_nonoverlapping(bytes.as_ptr(), buffer, bytes.len());
            }
        }
        bytes.len()
    }

    /// Zero-copy view of JNI `jbyte` (`i8`) slice as `&[u8]`.
    #[inline]
    pub(crate) fn jbytes_as_u8_slice(bytes: &[i8]) -> &[u8] {
        // SAFETY: `i8` and `u8` have identical size (1) and alignment (1), and all bit patterns
        // are valid for both types.
        unsafe { std::slice::from_raw_parts(bytes.as_ptr() as *const u8, bytes.len()) }
    }

    /// Reads an outgoing frame of `len` bytes into a stack buffer when `len <= SEND_STACK_BUF_LEN`
    /// and falls back to a heap `Vec<u8>` only for larger frames.
    pub(crate) fn send_with_stack_fast_path<E, R>(
        len: usize,
        read_region: impl FnOnce(&mut [i8]) -> Result<(), E>,
        read_heap: impl FnOnce() -> Result<Vec<u8>, E>,
        dispatch: impl FnOnce(&[u8]) -> R,
    ) -> Result<R, E> {
        if len <= SEND_STACK_BUF_LEN {
            let mut stack_buf = [0i8; SEND_STACK_BUF_LEN];
            if len > 0 {
                read_region(&mut stack_buf[..len])?;
            }
            Ok(dispatch(jbytes_as_u8_slice(&stack_buf[..len])))
        } else {
            let bytes = read_heap()?;
            Ok(dispatch(&bytes))
        }
    }
}

#[cfg(target_os = "android")]
mod android {
    use std::ffi::{CStr, c_char, c_void};
    use std::panic::{AssertUnwindSafe, catch_unwind};
    use std::sync::OnceLock;

    use jni::objects::{GlobalRef, JByteArray, JClass, JMethodID, JObject, JString, JValue};
    use jni::signature::{Primitive, ReturnType};
    use jni::sys::{JNI_VERSION_1_6, jint, jlong};
    use jni::{JNIEnv, JavaVM};

    use crate::bridge_support::{
        UID_PACKAGE_CACHE_CAPACITY, UidPackageCache, copy_bytes_to_raw, send_with_stack_fast_path,
    };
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
    static UID_PACKAGE_CACHE: OnceLock<UidPackageCache> = OnceLock::new();

    fn uid_package_cache() -> &'static UidPackageCache {
        UID_PACKAGE_CACHE.get_or_init(|| UidPackageCache::new(UID_PACKAGE_CACHE_CAPACITY))
    }

    fn with_env<T>(what: &str, f: impl FnOnce(&mut JNIEnv<'_>, &CachedIds) -> jni::errors::Result<T>) -> Option<T> {
        let cache = CACHE.get()?;
        let outcome = catch_unwind(AssertUnwindSafe(|| {
            // Fast path: Concord's Tokio worker threads are attached permanently in `on_thread_start`,
            // so `get_env()` resolves via thread-local lookup without JNI attach overhead.
            let mut env = match cache.vm.get_env() {
                Ok(env) => env,
                Err(_) => cache.vm.attach_current_thread_as_daemon()?,
            };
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
        if context.is_null() || uid < 0 {
            return 0;
        }
        let cache = uid_package_cache();
        if let Some(len) = cache.get_into(uid, buffer, capacity) {
            return len;
        }

        let host = unsafe { &*(context as *const GlobalRef) };
        let package = with_env("PlatformHost.resolvePackage", |env, ids| {
            let ret = unsafe {
                env.call_method_unchecked(
                    host.as_obj(),
                    ids.host_resolve_package,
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

        if !package.is_empty() {
            cache.insert(uid, &package);
        }
        copy_bytes_to_raw(package.as_bytes(), buffer, capacity)
    }

    unsafe extern "C" fn release_host(context: *mut c_void) {
        if context.is_null() {
            return;
        }
        let _ = catch_unwind(AssertUnwindSafe(|| {
            uid_package_cache().clear();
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
        catch_unwind(|| {
            uid_package_cache().clear();
            unsafe { concord::concord_start(Some(on_thread_start), std::ptr::null_mut()) }
        })
        .unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_io_concordsurge_core_jni_ConcordNative_nativeSetPlatformHost(
        env: JNIEnv<'_>,
        _class: JClass<'_>,
        host: JObject<'_>,
    ) -> jint {
        catch_unwind(AssertUnwindSafe(|| {
            uid_package_cache().clear();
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
            let Ok(raw_len) = env.get_array_length(&data) else {
                logcat::warn("nativeSend: failed to read byte array length");
                return 0;
            };
            if raw_len < 0 {
                return 0;
            }
            match send_with_stack_fast_path(
                raw_len as usize,
                |buf| env.get_byte_array_region(&data, 0, buf),
                || env.convert_byte_array(&data),
                |bytes| unsafe { concord::concord_send(session as u64, bytes.as_ptr(), bytes.len()) },
            ) {
                Ok(rc) => rc,
                Err(err) => {
                    logcat::warn(&format!("nativeSend: failed to read byte array: {err}"));
                    0
                }
            }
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

#[cfg(test)]
mod tests {
    use super::bridge_support::{
        SEND_STACK_BUF_LEN, UID_PACKAGE_CACHE_CAPACITY, UidPackageCache, copy_bytes_to_raw,
        jbytes_as_u8_slice, send_with_stack_fast_path,
    };

    #[test]
    fn uid_cache_stores_positive_hits_and_skips_empty_or_negative_uids() {
        let cache = UidPackageCache::new(UID_PACKAGE_CACHE_CAPACITY);
        cache.insert(-1, "com.invalid.neg");
        cache.insert(10001, "");
        assert_eq!(cache.len(), 0);
        assert_eq!(cache.get(-1), None);
        assert_eq!(cache.get(10001), None);

        cache.insert(10042, "com.example.browser");
        assert_eq!(cache.len(), 1);
        assert_eq!(cache.get(10042).as_deref(), Some("com.example.browser"));

        let mut buf = [0u8; 64];
        let written = cache.get_into(10042, buf.as_mut_ptr(), buf.len());
        assert_eq!(written, Some("com.example.browser".len()));
        assert_eq!(&buf[..written.unwrap()], b"com.example.browser");

        // Insufficient buffer capacity reports full length without overflowing or writing partial bytes.
        let mut tiny = [0xAAu8; 4];
        let needed = cache.get_into(10042, tiny.as_mut_ptr(), tiny.len());
        assert_eq!(needed, Some("com.example.browser".len()));
        assert_eq!(tiny, [0xAAu8; 4]);

        // Null buffer reports full required length safely.
        assert_eq!(cache.get_into(10042, std::ptr::null_mut(), 0), Some("com.example.browser".len()));

        cache.clear();
        assert_eq!(cache.len(), 0);
        assert_eq!(cache.get_into(10042, buf.as_mut_ptr(), buf.len()), None);
    }

    #[test]
    fn uid_cache_enforces_bounded_capacity_with_clean_eviction() {
        let cap = 4;
        let cache = UidPackageCache::new(cap);
        for uid in 0..cap as i32 {
            cache.insert(uid, &format!("com.app.{uid}"));
        }
        assert_eq!(cache.len(), cap);

        // Updating an existing entry does not evict or grow past capacity.
        cache.insert(1, "com.app.1.updated");
        assert_eq!(cache.len(), cap);
        assert_eq!(cache.get(1).as_deref(), Some("com.app.1.updated"));

        // Inserting beyond capacity keeps length strictly bounded at `cap`.
        for uid in (cap as i32)..20 {
            cache.insert(uid, &format!("com.app.{uid}"));
            assert!(cache.len() <= cap);
        }
        assert_eq!(cache.len(), cap);
        assert_eq!(cache.get(19).as_deref(), Some("com.app.19"));
    }

    #[test]
    fn jbytes_as_u8_slice_preserves_all_bit_patterns() {
        let signed: [i8; 5] = [0, 1, 127, -128, -1];
        assert_eq!(jbytes_as_u8_slice(&signed), &[0x00, 0x01, 0x7F, 0x80, 0xFF]);
    }

    #[test]
    fn copy_bytes_to_raw_honors_capacity_and_null_buffer() {
        let mut buf = [0u8; 8];
        assert_eq!(copy_bytes_to_raw(b"abc", buf.as_mut_ptr(), buf.len()), 3);
        assert_eq!(&buf[..3], b"abc");
        assert_eq!(copy_bytes_to_raw(b"", buf.as_mut_ptr(), buf.len()), 0);
        assert_eq!(copy_bytes_to_raw(b"toolongpayload", buf.as_mut_ptr(), buf.len()), 14);
        assert_eq!(copy_bytes_to_raw(b"abc", std::ptr::null_mut(), 8), 3);
    }

    #[test]
    fn send_with_stack_fast_path_uses_stack_up_to_4096_and_heap_above() {
        // 0-byte frame does not invoke either reader and dispatches an empty slice.
        let zero = send_with_stack_fast_path::<&str, usize>(
            0,
            |_| panic!("region reader should not be called for empty frame"),
            || panic!("heap reader should not be called for empty frame"),
            |bytes| bytes.len(),
        );
        assert_eq!(zero, Ok(0));

        // Typical $/credit frame (42 bytes) stays on stack fast path.
        let credit = br#"{"method":"$/credit","params":{"sub":1,"n":1}}"#;
        let small = send_with_stack_fast_path::<&str, Vec<u8>>(
            credit.len(),
            |buf| {
                for (dst, &src) in buf.iter_mut().zip(credit.iter()) {
                    *dst = src as i8;
                }
                Ok(())
            },
            || panic!("heap reader should not be called for small frame"),
            |bytes| bytes.to_vec(),
        );
        assert_eq!(small.as_deref(), Ok(credit.as_slice()));

        // Exact boundary (4096 bytes) stays on stack fast path.
        let boundary = send_with_stack_fast_path::<&str, (usize, u8)>(
            SEND_STACK_BUF_LEN,
            |buf| {
                assert_eq!(buf.len(), SEND_STACK_BUF_LEN);
                buf.fill(-2i8); // 0xFE
                Ok(())
            },
            || panic!("heap reader should not be called at exact 4096 boundary"),
            |bytes| (bytes.len(), bytes[SEND_STACK_BUF_LEN - 1]),
        );
        assert_eq!(boundary, Ok((SEND_STACK_BUF_LEN, 0xFE)));

        // Above boundary (4097 bytes) falls back to heap Vec<u8>.
        let large_len = SEND_STACK_BUF_LEN + 1;
        let large = send_with_stack_fast_path::<&str, (usize, u8)>(
            large_len,
            |_| panic!("stack region reader should not be called above 4096 bytes"),
            || Ok(vec![0xAB; large_len]),
            |bytes| (bytes.len(), bytes[large_len - 1]),
        );
        assert_eq!(large, Ok((large_len, 0xAB)));
    }
}
