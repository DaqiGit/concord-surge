//! QuickJS-NG ephemeral sandbox runtime for Concord Surge Scripting.
//!
//! Each `execute()` call spins up a fresh `Runtime` + `Context`, enforces strict memory,
//! stack, and wall-clock timeout guardrails, runs the script (including ES modules and
//! top-level `await`), captures structured results, and drops the entire VM on exit.

use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use rquickjs::loader::{ImportAttributes, Loader, Resolver};
use rquickjs::module::Declared;
use rquickjs::{CatchResultExt, CaughtError, Context, Ctx, Error, Function, Module, Promise, Runtime, Value};
use serde::{Deserialize, Serialize};
use serde_json::Value as JsonValue;

use crate::host::HostBridge;

pub const DEFAULT_MAX_MEMORY_BYTES: usize = 16 * 1024 * 1024; // 16 MiB
pub const DEFAULT_MAX_STACK_BYTES: usize = 512 * 1024; // 512 KiB
pub const DEFAULT_TIMEOUT_MS: u64 = 5_000;

const RUNTIME_PRELUDE_JS: &str = include_str!("runtime_prelude.js");

const SCRIPTING_MODULE_SOURCE: &str = r#"
const m = globalThis.__concord_scripting_module;
export const VStack = m.VStack;
export const HStack = m.HStack;
export const ZStack = m.ZStack;
export const Text = m.Text;
export const Image = m.Image;
export const Spacer = m.Spacer;
export const Divider = m.Divider;
export const ProgressView = m.ProgressView;
export const Gauge = m.Gauge;
export const Rectangle = m.Rectangle;
export const RoundedRectangle = m.RoundedRectangle;
export const Circle = m.Circle;
export const Link = m.Link;
export const Button = m.Button;
export const Fragment = m.Fragment;
export const Widget = m.Widget;
export const Script = m.Script;
export const fetch = m.fetch;
export const Storage = m.Storage;
export const FileManager = m.FileManager;
export const Device = m.Device;
export const Pasteboard = m.Pasteboard;
export const Notification = m.Notification;
export const Safari = m.Safari;
export const Concord = m.Concord;
export const LiveActivity = m.LiveActivity;
export const Health = m.Health;
export const HealthKit = m.HealthKit;
export const Photos = m.Photos;
export const Calendar = m.Calendar;
export const Reminders = m.Reminders;
export const Contacts = m.Contacts;
export const Speech = m.Speech;
export const HapticFeedback = m.HapticFeedback;
export const Location = m.Location;
export const Dialog = m.Dialog;
export const Navigation = m.Navigation;
export const CloudKit = m.CloudKit;
export default m;
"#;

#[derive(Debug, Clone)]
pub struct ExecuteOptions {
    pub max_memory_bytes: usize,
    pub max_stack_bytes: usize,
    pub timeout_ms: u64,
}

impl Default for ExecuteOptions {
    fn default() -> Self {
        Self {
            max_memory_bytes: DEFAULT_MAX_MEMORY_BYTES,
            max_stack_bytes: DEFAULT_MAX_STACK_BYTES,
            timeout_ms: DEFAULT_TIMEOUT_MS,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScriptLogEntry {
    pub level: String,
    pub message: String,
    pub timestamp_ms: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExecuteResult {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub widget_tree: Option<JsonValue>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub output: Option<JsonValue>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reload_policy: Option<JsonValue>,
    pub logs: Vec<ScriptLogEntry>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_line: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error_column: Option<u32>,
    pub compile_ms: f64,
    pub run_ms: f64,
    pub peak_memory_bytes: usize,
}

struct ScriptingModuleResolver;

impl Resolver for ScriptingModuleResolver {
    fn resolve<'js>(
        &mut self,
        _ctx: &Ctx<'js>,
        _base: &str,
        name: &str,
        _attributes: Option<ImportAttributes<'js>>,
    ) -> rquickjs::Result<String> {
        match name {
            "scripting" | "@scripting" | "scripting.fun" | "concord:scripting" => {
                Ok("scripting".to_string())
            }
            _ => Err(Error::new_resolving(_base, name)),
        }
    }
}

struct ScriptingModuleLoader;

impl Loader for ScriptingModuleLoader {
    fn load<'js>(
        &mut self,
        ctx: &Ctx<'js>,
        name: &str,
        _attributes: Option<ImportAttributes<'js>>,
    ) -> rquickjs::Result<Module<'js, Declared>> {
        if name == "scripting" {
            Module::declare(ctx.clone(), "scripting", SCRIPTING_MODULE_SOURCE)
        } else {
            Err(Error::new_loading(name))
        }
    }
}

fn update_peak(peak: &AtomicUsize, current: usize) {
    let mut prev = peak.load(Ordering::Relaxed);
    while current > prev {
        match peak.compare_exchange_weak(prev, current, Ordering::Relaxed, Ordering::Relaxed) {
            Ok(_) => break,
            Err(actual) => prev = actual,
        }
    }
}

fn is_exit_sentinel(msg: &str) -> bool {
    msg.contains("__CONCORD_SCRIPT_EXIT__")
}

fn extract_line_col_from_stack(stack: &str) -> (Option<u32>, Option<u32>) {
    // QuickJS stack frames look like: `at <eval> (script.js:12:5)` or `at script.js:12:5`
    for line in stack.lines() {
        if let Some(pos) = line.find("script.js:") {
            let rest = &line[pos + "script.js:".len()..];
            let trimmed = rest.trim_end_matches(')');
            let mut parts = trimmed.split(':');
            let l = parts.next().and_then(|s| s.parse::<u32>().ok());
            let c = parts.next().and_then(|s| s.parse::<u32>().ok());
            if l.is_some() {
                return (l, c);
            }
        }
    }
    (None, None)
}

fn format_caught_error(
    err: CaughtError<'_>,
    timed_out: bool,
    timeout_ms: u64,
    max_memory_bytes: usize,
) -> (bool, String, Option<u32>, Option<u32>) {
    if timed_out {
        return (
            false,
            format!("Script execution timed out after {timeout_ms}ms"),
            None,
            None,
        );
    }
    match err {
        CaughtError::Exception(exc) => {
            let msg = exc.message().unwrap_or_else(|| format!("{exc}"));
            if is_exit_sentinel(&msg) {
                return (true, String::new(), None, None);
            }
            let stack = exc.stack().unwrap_or_default();
            let (line, col) = extract_line_col_from_stack(&stack);
            let full = if msg.is_empty() {
                format!("{exc}")
            } else {
                msg
            };
            (false, full, line, col)
        }
        CaughtError::Value(val) => {
            // QuickJS throws `null` when heap allocation fails under `set_memory_limit`.
            if val.is_null() || val.is_undefined() {
                return (
                    false,
                    format!(
                        "Out of memory: script exceeded {} MiB memory limit",
                        max_memory_bytes / (1024 * 1024)
                    ),
                    None,
                    None,
                );
            }
            let s = val
                .as_string()
                .and_then(|js| js.to_string().ok())
                .unwrap_or_else(|| format!("{val:?}"));
            if is_exit_sentinel(&s) {
                return (true, String::new(), None, None);
            }
            (false, s, None, None)
        }
        CaughtError::Error(e) => {
            let msg = e.to_string();
            if is_exit_sentinel(&msg) {
                return (true, String::new(), None, None);
            }
            if msg.to_lowercase().contains("interrupted") && timed_out {
                return (
                    false,
                    format!("Script execution timed out after {timeout_ms}ms"),
                    None,
                    None,
                );
            }
            if msg.to_lowercase().contains("out of memory") || msg.contains("Exception") {
                return (
                    false,
                    format!(
                        "Out of memory: script exceeded {} MiB memory limit",
                        max_memory_bytes / (1024 * 1024)
                    ),
                    None,
                    None,
                );
            }
            (false, msg, None, None)
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct TimerDrainInfo {
    fired: usize,
    next_due: i64,
    pending: usize,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SnapshotState {
    widget_tree: Option<JsonValue>,
    output: Option<JsonValue>,
    reload_policy: Option<JsonValue>,
    logs: Vec<ScriptLogEntry>,
}

/// Execute pre-transpiled ES2020 JavaScript inside an ephemeral QuickJS-NG sandbox.
pub fn execute(
    compiled_js: &str,
    context_json: &str,
    options: ExecuteOptions,
    host: Arc<dyn HostBridge>,
) -> ExecuteResult {
    let started = Instant::now();
    let timeout_ms = options.timeout_ms.max(50);
    let deadline = started + Duration::from_millis(timeout_ms);
    let timed_out = Arc::new(AtomicBool::new(false));
    let peak_mem = Arc::new(AtomicUsize::new(0));

    let rt = match Runtime::new() {
        Ok(r) => r,
        Err(e) => {
            return ExecuteResult {
                ok: false,
                widget_tree: None,
                output: None,
                reload_policy: None,
                logs: vec![],
                error: Some(format!("Failed to initialize QuickJS runtime: {e}")),
                error_line: None,
                error_column: None,
                compile_ms: 0.0,
                run_ms: started.elapsed().as_secs_f64() * 1000.0,
                peak_memory_bytes: 0,
            };
        }
    };

    rt.set_memory_limit(options.max_memory_bytes);
    rt.set_max_stack_size(options.max_stack_bytes);
    rt.set_loader(ScriptingModuleResolver, ScriptingModuleLoader);

    let timed_out_flag = Arc::clone(&timed_out);
    rt.set_interrupt_handler(Some(Box::new(move || {
        if Instant::now() >= deadline {
            timed_out_flag.store(true, Ordering::SeqCst);
            true
        } else {
            false
        }
    })));

    let ctx = match Context::full(&rt) {
        Ok(c) => c,
        Err(e) => {
            return ExecuteResult {
                ok: false,
                widget_tree: None,
                output: None,
                reload_policy: None,
                logs: vec![],
                error: Some(format!("Failed to initialize QuickJS context: {e}")),
                error_line: None,
                error_column: None,
                compile_ms: 0.0,
                run_ms: started.elapsed().as_secs_f64() * 1000.0,
                peak_memory_bytes: rt.memory_usage().malloc_size.max(0) as usize,
            };
        }
    };

    let mut exec_error: Option<(String, Option<u32>, Option<u32>)> = None;

    let setup_result: Result<(), String> = ctx.with(|ctx| {
        let globals = ctx.globals();

        // Inject context metadata JSON safely
        let safe_ctx_json = if context_json.trim().is_empty() {
            "{}"
        } else {
            context_json
        };
        let parse_ctx_script = format!(
            "globalThis.__concord_context = JSON.parse({});",
            serde_json::to_string(safe_ctx_json).unwrap_or_else(|_| "\"{}\"".to_string())
        );
        ctx.eval::<(), _>(parse_ctx_script)
            .map_err(|e| format!("Invalid context JSON: {e}"))?;

        // Bind synchronous host bridge with timeout check
        let host_clone = Arc::clone(&host);
        let timed_out_host = Arc::clone(&timed_out);
        let host_fn = Function::new(
            ctx.clone(),
            move |action: String, payload_json: String| -> String {
                if Instant::now() >= deadline {
                    timed_out_host.store(true, Ordering::SeqCst);
                    return serde_json::json!({
                        "ok": false,
                        "error": format!("Script execution timed out after {timeout_ms}ms")
                    })
                    .to_string();
                }
                // Inject remaining budget into http.fetch calls so network I/O respects timeoutMs
                let effective_payload = if action == "http.fetch" {
                    let remaining_ms = deadline
                        .saturating_duration_since(Instant::now())
                        .as_millis() as u64;
                    if let Ok(mut obj) = serde_json::from_str::<JsonValue>(&payload_json) {
                        if let Some(map) = obj.as_object_mut() {
                            map.insert(
                                "remainingTimeoutMs".to_string(),
                                JsonValue::from(remaining_ms.max(100)),
                            );
                        }
                        obj.to_string()
                    } else {
                        payload_json
                    }
                } else {
                    payload_json
                };
                host_clone.invoke(&action, &effective_payload)
            },
        )
        .map_err(|e| format!("Failed to bind host bridge: {e}"))?;

        globals
            .set("__native_host_call", host_fn)
            .map_err(|e| format!("Failed to register __native_host_call: {e}"))?;

        // Evaluate built-in prelude
        ctx.eval::<(), _>(RUNTIME_PRELUDE_JS)
            .catch(&ctx)
            .map_err(|e| {
                let (_, msg, _, _) =
                    format_caught_error(e, false, timeout_ms, options.max_memory_bytes);
                format!("Runtime prelude error: {msg}")
            })?;

        Ok(())
    });

    update_peak(&peak_mem, rt.memory_usage().malloc_size.max(0) as usize);

    if let Err(err_msg) = setup_result {
        let peak = peak_mem.load(Ordering::Relaxed);
        drop(ctx);
        drop(rt);
        return ExecuteResult {
            ok: false,
            widget_tree: None,
            output: None,
            reload_policy: None,
            logs: vec![],
            error: Some(err_msg),
            error_line: None,
            error_column: None,
            compile_ms: 0.0,
            run_ms: started.elapsed().as_secs_f64() * 1000.0,
            peak_memory_bytes: peak,
        };
    }

    // Evaluate user script as ES Module (supports import from "scripting" + top-level await + classic JS)
    let eval_outcome: Result<(), (String, Option<u32>, Option<u32>)> = ctx.with(|ctx| {
        let module = Module::declare(ctx.clone(), "script.js", compiled_js)
            .catch(&ctx)
            .map_err(|e| {
                let (_, msg, line, col) = format_caught_error(
                    e,
                    timed_out.load(Ordering::SeqCst),
                    timeout_ms,
                    options.max_memory_bytes,
                );
                (msg, line, col)
            })?;

        let (evaluated, promise): (Module<'_, _>, Promise<'_>) =
            module.eval().catch(&ctx).map_err(|e| {
                let (is_exit, msg, line, col) = format_caught_error(
                    e,
                    timed_out.load(Ordering::SeqCst),
                    timeout_ms,
                    options.max_memory_bytes,
                );
                if is_exit {
                    return (String::new(), None, None);
                }
                (msg, line, col)
            })?;

        let drain_event_loop = |ctx: &Ctx<'_>| -> Result<(), (String, Option<u32>, Option<u32>)> {
            loop {
                if Instant::now() >= deadline {
                    timed_out.store(true, Ordering::SeqCst);
                    return Err((
                        format!("Script execution timed out after {timeout_ms}ms"),
                        None,
                        None,
                    ));
                }

                if let Err(job_err) = ctx.drain_jobs() {
                    let caught = match job_err.into_value(ctx) {
                        Ok(val) => match val.clone().into_exception() {
                            Some(ex) => CaughtError::Exception(ex),
                            None => CaughtError::Value(val),
                        },
                        Err(e) => CaughtError::Error(e),
                    };
                    let (is_exit, msg, line, col) = format_caught_error(
                        caught,
                        timed_out.load(Ordering::SeqCst),
                        timeout_ms,
                        options.max_memory_bytes,
                    );
                    if is_exit {
                        return Ok(());
                    }
                    return Err((msg, line, col));
                }

                let exited = ctx
                    .eval::<bool, _>("Boolean(globalThis.__concord_state && globalThis.__concord_state.exited)")
                    .unwrap_or(false);
                if exited {
                    break;
                }

                let drain_json = ctx
                    .eval::<String, _>("globalThis.__concord_drain_timers()")
                    .catch(ctx)
                    .map_err(|e| {
                        let (is_exit, msg, line, col) = format_caught_error(
                            e,
                            timed_out.load(Ordering::SeqCst),
                            timeout_ms,
                            options.max_memory_bytes,
                        );
                        if is_exit {
                            return (String::new(), None, None);
                        }
                        (msg, line, col)
                    });

                let drain_str = match drain_json {
                    Ok(s) => s,
                    Err((msg, _, _)) if msg.is_empty() => break,
                    Err(e) => return Err(e),
                };

                let info: TimerDrainInfo = serde_json::from_str(&drain_str).unwrap_or(TimerDrainInfo {
                    fired: 0,
                    next_due: -1,
                    pending: 0,
                });

                if info.fired > 0 {
                    continue;
                }

                if info.pending > 0 {
                    let now_ms = std::time::SystemTime::now()
                        .duration_since(std::time::UNIX_EPOCH)
                        .map(|d| d.as_millis() as i64)
                        .unwrap_or(0);
                    let wait_ms = (info.next_due - now_ms).clamp(1, 25) as u64;
                    let remaining = deadline.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        timed_out.store(true, Ordering::SeqCst);
                        return Err((
                            format!("Script execution timed out after {timeout_ms}ms"),
                            None,
                            None,
                        ));
                    }
                    thread::sleep(Duration::from_millis(wait_ms).min(remaining));
                    continue;
                }

                break;
            }
            Ok(())
        };

        // Drive initial top-level microtasks & cooperative timers
        drain_event_loop(&ctx)?;

        // Inspect top-level module promise rejection (e.g. rejected top-level await)
        if let Some(res) = promise.result::<Value<'_>>() {
            if let Err(e) = res.catch(&ctx) {
                let (is_exit, msg, line, col) = format_caught_error(
                    e,
                    timed_out.load(Ordering::SeqCst),
                    timeout_ms,
                    options.max_memory_bytes,
                );
                if !is_exit {
                    return Err((msg, line, col));
                }
            }
        }

        // If the script did not already present a widget or exit, check for an Egern-style
        // `export default async function(ctx)` (or `module.exports = function(ctx)`).
        let already_done = ctx
            .eval::<bool, _>(
                "Boolean(globalThis.__concord_state && (globalThis.__concord_state.widgetTree != null || globalThis.__concord_state.exited))",
            )
            .unwrap_or(false);

        if !already_done {
            let default_fn: Option<Function<'_>> = evaluated
                .get::<_, Value<'_>>("default")
                .ok()
                .and_then(|v| v.into_function())
                .or_else(|| {
                    ctx.eval::<Value<'_>, _>("globalThis.module && globalThis.module.exports")
                        .ok()
                        .and_then(|v| v.into_function())
                });

            if let Some(entry_fn) = default_fn {
                let invoker: Function<'_> = ctx
                    .globals()
                    .get("__concord_invoke_default_export")
                    .catch(&ctx)
                    .map_err(|e| {
                        let (_, msg, line, col) = format_caught_error(
                            e,
                            timed_out.load(Ordering::SeqCst),
                            timeout_ms,
                            options.max_memory_bytes,
                        );
                        (msg, line, col)
                    })?;

                let invoke_promise: Promise<'_> = invoker
                    .call((entry_fn,))
                    .catch(&ctx)
                    .map_err(|e| {
                        let (is_exit, msg, line, col) = format_caught_error(
                            e,
                            timed_out.load(Ordering::SeqCst),
                            timeout_ms,
                            options.max_memory_bytes,
                        );
                        if is_exit {
                            return (String::new(), None, None);
                        }
                        (msg, line, col)
                    })?;

                drain_event_loop(&ctx)?;

                if let Some(res) = invoke_promise.result::<Value<'_>>() {
                    if let Err(e) = res.catch(&ctx) {
                        let (is_exit, msg, line, col) = format_caught_error(
                            e,
                            timed_out.load(Ordering::SeqCst),
                            timeout_ms,
                            options.max_memory_bytes,
                        );
                        if !is_exit {
                            return Err((msg, line, col));
                        }
                    }
                }
            }
        }

        Ok(())
    });

    if let Err((msg, line, col)) = eval_outcome {
        if !msg.is_empty() {
            exec_error = Some((msg, line, col));
        }
    }

    update_peak(&peak_mem, rt.memory_usage().malloc_size.max(0) as usize);

    // Extract captured widgetTree, output, reloadPolicy, and logs before destroying the VM
    let snapshot: SnapshotState = ctx.with(|ctx| {
        let json_str = ctx
            .eval::<String, _>(
                r#"JSON.stringify({
                    widgetTree: globalThis.__concord_state.widgetTree ?? null,
                    output: globalThis.__concord_state.output === undefined ? null : globalThis.__concord_state.output,
                    reloadPolicy: globalThis.__concord_state.reloadPolicy ?? null,
                    logs: globalThis.__concord_state.logs || [],
                    exited: Boolean(globalThis.__concord_state.exited)
                })"#,
            )
            .unwrap_or_default();
        serde_json::from_str(&json_str).unwrap_or(SnapshotState {
            widget_tree: None,
            output: None,
            reload_policy: None,
            logs: vec![],
        })
    });

    update_peak(&peak_mem, rt.memory_usage().malloc_size.max(0) as usize);
    let peak = peak_mem.load(Ordering::Relaxed);

    // Immediately destroy VM — zero resident memory!
    drop(ctx);
    drop(rt);

    let run_ms = started.elapsed().as_secs_f64() * 1000.0;
    let is_ok = exec_error.is_none();
    let (error, error_line, error_column) = match exec_error {
        Some((m, l, c)) => (Some(m), l, c),
        None => (None, None, None),
    };

    ExecuteResult {
        ok: is_ok,
        widget_tree: snapshot.widget_tree,
        output: snapshot.output,
        reload_policy: snapshot.reload_policy,
        logs: snapshot.logs,
        error,
        error_line,
        error_column,
        compile_ms: 0.0,
        run_ms,
        peak_memory_bytes: peak,
    }
}
