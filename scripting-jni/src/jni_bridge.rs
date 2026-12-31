//! Android JNI bridge between `io.concordsurge.scripting.jni.ScriptingNative`
//! and the QuickJS-NG + Oxc scripting engine.

use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, OnceLock};

use jni::objects::{GlobalRef, JClass, JMethodID, JObject, JString, JValue};
use jni::signature::ReturnType;
use jni::sys::{jboolean, jint, jlong, jstring, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM};

use crate::host::{HostBridge, NullHostBridge};
use crate::logcat;
use crate::runtime::{self, ExecuteOptions, DEFAULT_MAX_MEMORY_BYTES, DEFAULT_MAX_STACK_BYTES, DEFAULT_TIMEOUT_MS};
use crate::transpiler;

struct CachedIds {
    vm: JavaVM,
    _callback_class: GlobalRef,
    callback_invoke: JMethodID,
}

// SAFETY: GlobalRef and JMethodID remain valid for the JVM lifetime across all attached threads.
unsafe impl Send for CachedIds {}
unsafe impl Sync for CachedIds {}

const LOCAL_FRAME_CAPACITY: i32 = 16;

static CACHE: OnceLock<CachedIds> = OnceLock::new();

struct JniHostBridge {
    callback: GlobalRef,
}

impl HostBridge for JniHostBridge {
    fn invoke(&self, action: &str, payload_json: &str) -> String {
        let Some(cache) = CACHE.get() else {
            return serde_json::json!({
                "ok": false,
                "error": "JNI callback cache not initialized"
            })
            .to_string();
        };

        let outcome = catch_unwind(AssertUnwindSafe(|| -> jni::errors::Result<String> {
            let mut env = cache.vm.attach_current_thread()?;
            let res = env.with_local_frame(LOCAL_FRAME_CAPACITY, |env| {
                let j_action = env.new_string(action)?;
                let j_payload = env.new_string(payload_json)?;
                let args = [
                    JValue::Object(&j_action).as_jni(),
                    JValue::Object(&j_payload).as_jni(),
                ];
                let ret = unsafe {
                    env.call_method_unchecked(
                        self.callback.as_obj(),
                        cache.callback_invoke,
                        ReturnType::Object,
                        &args,
                    )?
                };
                let obj = ret.l()?;
                if obj.is_null() {
                    return Ok(serde_json::json!({ "ok": true, "data": null }).to_string());
                }
                let jstr = JString::from(obj);
                let rust_str: String = env.get_string(&jstr)?.into();
                Ok(rust_str)
            });
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_describe();
                let _ = env.exception_clear();
                return Ok(serde_json::json!({
                    "ok": false,
                    "error": format!("Host threw exception during '{action}'")
                })
                .to_string());
            }
            res
        }));

        match outcome {
            Ok(Ok(s)) => s,
            Ok(Err(err)) => {
                logcat::warn(&format!("ScriptingHostCallback.invoke({action}) failed: {err}"));
                serde_json::json!({
                    "ok": false,
                    "error": format!("JNI bridge error for '{action}': {err}")
                })
                .to_string()
            }
            Err(_) => {
                logcat::error(&format!("ScriptingHostCallback.invoke({action}) panicked"));
                serde_json::json!({
                    "ok": false,
                    "error": format!("JNI bridge panicked for '{action}'")
                })
                .to_string()
            }
        }
    }
}

fn to_jstring(env: &mut JNIEnv<'_>, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(err) => {
            logcat::error(&format!("Failed to allocate JString: {err}"));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: *mut jni::sys::JavaVM, _reserved: *mut c_void) -> jint {
    let ok = catch_unwind(|| -> jni::errors::Result<()> {
        let vm = unsafe { JavaVM::from_raw(vm)? };
        let mut env = vm.get_env()?;

        let callback_cls = env.find_class("io/concordsurge/scripting/jni/ScriptingHostCallback")?;
        let callback_invoke = env.get_method_id(
            &callback_cls,
            "invoke",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
        )?;
        let callback_global = env.new_global_ref(callback_cls)?;

        let _ = CACHE.set(CachedIds {
            vm,
            _callback_class: callback_global,
            callback_invoke,
        });
        logcat::info("JNI_OnLoad initialized scripting callback cache");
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
pub extern "system" fn Java_io_concordsurge_scripting_jni_ScriptingNative_nativeTranspile(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    source: JString<'_>,
    is_tsx: jboolean,
) -> jstring {
    let result_json = catch_unwind(AssertUnwindSafe(|| {
        let src: String = match env.get_string(&source) {
            Ok(s) => s.into(),
            Err(e) => {
                return serde_json::json!({
                    "ok": false,
                    "error": format!("Failed to read source string: {e}"),
                    "compileMs": 0.0
                })
                .to_string();
            }
        };
        let res = transpiler::transpile(&src, is_tsx != 0);
        serde_json::to_string(&res).unwrap_or_else(|e| {
            serde_json::json!({
                "ok": false,
                "error": format!("Serialization error: {e}"),
                "compileMs": 0.0
            })
            .to_string()
        })
    }))
    .unwrap_or_else(|_| {
        serde_json::json!({
            "ok": false,
            "error": "Transpiler panicked unexpectedly",
            "compileMs": 0.0
        })
        .to_string()
    });

    to_jstring(&mut env, &result_json)
}

#[no_mangle]
pub extern "system" fn Java_io_concordsurge_scripting_jni_ScriptingNative_nativeExecute(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    compiled_js: JString<'_>,
    context_json: JString<'_>,
    max_memory_bytes: jlong,
    timeout_ms: jlong,
    host_bridge: JObject<'_>,
) -> jstring {
    let result_json = catch_unwind(AssertUnwindSafe(|| {
        let js: String = match env.get_string(&compiled_js) {
            Ok(s) => s.into(),
            Err(e) => {
                return serde_json::json!({
                    "ok": false,
                    "logs": [],
                    "error": format!("Failed to read compiledJs: {e}"),
                    "compileMs": 0.0,
                    "runMs": 0.0,
                    "peakMemoryBytes": 0
                })
                .to_string();
            }
        };
        let ctx_str: String = if context_json.is_null() {
            "{}".to_string()
        } else {
            env.get_string(&context_json)
                .map(Into::into)
                .unwrap_or_else(|_| "{}".to_string())
        };

        let host: Arc<dyn HostBridge> = if host_bridge.is_null() {
            Arc::new(NullHostBridge)
        } else {
            match env.new_global_ref(host_bridge) {
                Ok(global) => Arc::new(JniHostBridge { callback: global }),
                Err(e) => {
                    logcat::warn(&format!("Failed to create GlobalRef for hostBridge: {e}"));
                    Arc::new(NullHostBridge)
                }
            }
        };

        let opts = ExecuteOptions {
            max_memory_bytes: if max_memory_bytes > 0 {
                max_memory_bytes as usize
            } else {
                DEFAULT_MAX_MEMORY_BYTES
            },
            max_stack_bytes: DEFAULT_MAX_STACK_BYTES,
            timeout_ms: if timeout_ms > 0 {
                timeout_ms as u64
            } else {
                DEFAULT_TIMEOUT_MS
            },
        };

        let res = runtime::execute(&js, &ctx_str, opts, host);
        serde_json::to_string(&res).unwrap_or_else(|e| {
            serde_json::json!({
                "ok": false,
                "logs": [],
                "error": format!("Result serialization error: {e}"),
                "compileMs": 0.0,
                "runMs": 0.0,
                "peakMemoryBytes": 0
            })
            .to_string()
        })
    }))
    .unwrap_or_else(|_| {
        serde_json::json!({
            "ok": false,
            "logs": [],
            "error": "Native scripting runtime panicked unexpectedly",
            "compileMs": 0.0,
            "runMs": 0.0,
            "peakMemoryBytes": 0
        })
        .to_string()
    });

    to_jstring(&mut env, &result_json)
}
