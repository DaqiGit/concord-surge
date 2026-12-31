//! Concord Surge Scripting Engine (QuickJS-NG + Oxc TS/TSX Transpiler + Android JNI Bridge).

pub mod host;
pub mod runtime;
pub mod transpiler;

#[cfg(target_os = "android")]
mod jni_bridge;
#[cfg(target_os = "android")]
mod logcat;

#[cfg(test)]
mod tests {
    use std::collections::HashMap;
    use std::sync::{Arc, Mutex};

    use serde_json::{json, Value};

    use crate::host::{HostBridge, NullHostBridge};
    use crate::runtime::{execute, ExecuteOptions};
    use crate::transpiler::transpile;

    struct MockHost {
        storage: Mutex<HashMap<String, String>>,
        http_responses: HashMap<String, (u16, String)>,
    }

    impl MockHost {
        fn new() -> Self {
            let mut http_responses = HashMap::new();
            http_responses.insert(
                "https://api.example.com/sub".to_string(),
                (
                    200,
                    json!({
                        "plan": "Pro 1TB",
                        "usedGb": 320,
                        "totalGb": 1000,
                        "expire": "2027-06-01"
                    })
                    .to_string(),
                ),
            );
            http_responses.insert(
                "https://api.ipify.org?format=json".to_string(),
                (200, json!({ "ip": "203.0.113.42" }).to_string()),
            );
            Self {
                storage: Mutex::new(HashMap::new()),
                http_responses,
            }
        }
    }

    impl HostBridge for MockHost {
        fn invoke(&self, action: &str, payload_json: &str) -> String {
            let payload: Value = serde_json::from_str(payload_json).unwrap_or(json!({}));
            match action {
                "http.fetch" => {
                    let url = payload.get("url").and_then(|v| v.as_str()).unwrap_or("");
                    if let Some((status, body)) = self.http_responses.get(url) {
                        json!({
                            "ok": true,
                            "data": {
                                "status": status,
                                "statusText": "OK",
                                "url": url,
                                "headers": { "content-type": "application/json" },
                                "body": body
                            }
                        })
                        .to_string()
                    } else {
                        json!({ "ok": false, "error": format!("404 mock not found: {url}") })
                            .to_string()
                    }
                }
                "storage.get" => {
                    let key = payload.get("key").and_then(|v| v.as_str()).unwrap_or("");
                    let guard = self.storage.lock().unwrap();
                    json!({ "ok": true, "data": guard.get(key).cloned() }).to_string()
                }
                "storage.set" => {
                    let key = payload.get("key").and_then(|v| v.as_str()).unwrap_or("");
                    let val = payload.get("value").and_then(|v| v.as_str()).unwrap_or("");
                    self.storage
                        .lock()
                        .unwrap()
                        .insert(key.to_string(), val.to_string());
                    json!({ "ok": true, "data": true }).to_string()
                }
                "storage.contains" => {
                    let key = payload.get("key").and_then(|v| v.as_str()).unwrap_or("");
                    let has = self.storage.lock().unwrap().contains_key(key);
                    json!({ "ok": true, "data": has }).to_string()
                }
                "storage.keys" => {
                    let keys: Vec<String> =
                        self.storage.lock().unwrap().keys().cloned().collect();
                    json!({ "ok": true, "data": keys }).to_string()
                }
                "concord.status" => json!({
                    "ok": true,
                    "data": {
                        "isRunning": true,
                        "activeProfileName": "HongKong-Main",
                        "outboundMode": "rule",
                        "uploadBytes": 1048576,
                        "downloadBytes": 52428800,
                        "uploadRateBps": 12000,
                        "downloadRateBps": 450000,
                        "policyGroups": [
                            { "name": "Proxy", "selected": "HK-01" }
                        ],
                        "httpProxyHost": "127.0.0.1",
                        "httpProxyPort": 6152
                    }
                })
                .to_string(),
                _ => json!({ "ok": true, "data": null }).to_string(),
            }
        }
    }

    #[test]
    fn executes_real_scripting_tsx_widget_with_types_and_jsx() {
        let tsx = r##"
import { VStack, HStack, Text, Image, ProgressView, Widget, Concord, LiveActivity } from "scripting";

interface StatusProps {
  title: string;
  active: boolean;
}

enum ModeLabel {
  Rule = "RULE",
  Global = "GLOBAL",
}

const Badge = ({ title, active }: StatusProps) => (
  <HStack spacing={6} padding={{ horizontal: 8, vertical: 4 }} cornerRadius={6}>
    <Image systemName={active ? "bolt.fill" : "pause.circle"} />
    <Text font="caption" fontWeight="semibold">{title}</Text>
  </HStack>
);

const status = Concord.getStatus();
const modeText: string = status.outboundMode === "rule" ? ModeLabel.Rule : ModeLabel.Global;
const items = ["Proxy", "Direct"];
// Touch an iOS-only stub to verify soft degradation
await LiveActivity.start();

const extra = { cornerRadius: 16 };
Widget.present(
  <VStack alignment="leading" spacing={8} padding={14} {...extra}>
    <>
      <Badge title={status.activeProfileName} active={status.isRunning} />
      <Text font="title" foregroundStyle={{ light: "#0F1C1D", dark: "#ECF1F1" }}>
        {modeText} · {Widget.family}
      </Text>
      <ProgressView value={0.65} total={1} title="Quota" />
      {items.map((name) => <Text font="caption">{name}</Text>)}
    </>
  </VStack>,
  { reloadPolicy: { policy: "after", date: new Date(Date.now() + 900_000) } }
);
"##;

        let compiled = transpile(tsx, true);
        assert!(compiled.ok, "transpile failed: {:?}", compiled.error);
        let code = compiled.code.unwrap();

        let host = Arc::new(MockHost::new());
        let ctx_json = json!({
            "scriptId": "concord-status",
            "scriptName": "Concord Status",
            "family": "systemMedium",
            "parameter": "",
            "device": { "isDarkMode": false, "batteryLevel": 0.82 }
        })
        .to_string();

        let res = execute(&code, &ctx_json, ExecuteOptions::default(), host);
        assert!(res.ok, "execution failed: {:?}", res.error);
        let tree = res.widget_tree.expect("widgetTree should be present");
        assert_eq!(tree["type"], "vstack");
        assert_eq!(tree["cornerRadius"], 16);
        let children = tree["children"].as_array().expect("children array");
        // Fragment flattened: Badge(hstack), Text, ProgressView, Text("Proxy"), Text("Direct")
        assert_eq!(children.len(), 5);
        assert_eq!(children[0]["type"], "hstack");
        assert_eq!(children[1]["text"], "RULE · systemMedium");
        assert_eq!(children[2]["type"], "progress");
        assert_eq!(children[3]["text"], "Proxy");
        assert_eq!(children[4]["text"], "Direct");
        assert!(res.reload_policy.is_some());
        assert!(res.logs.iter().any(|l| l.message.contains("LiveActivity")));
        assert!(res.peak_memory_bytes > 0);
        println!(
            "[BENCH] TSX compile: {:.3}ms, run: {:.3}ms, peakMem: {} bytes",
            compiled.compile_ms, res.run_ms, res.peak_memory_bytes
        );
    }

    #[test]
    fn executes_async_fetch_and_top_level_await() {
        let tsx = r#"
import { VStack, Text, ProgressView, Widget, fetch } from "scripting";

const resp = await fetch("https://api.example.com/sub", { proxy: "auto" });
const data = await resp.json() as { plan: string; usedGb: number; totalGb: number };

Widget.present(
  <VStack spacing={6} padding={12}>
    <Text font="headline">{data.plan}</Text>
    <ProgressView value={data.usedGb} total={data.totalGb} />
    <Text font="caption">{`${data.usedGb}/${data.totalGb} GB`}</Text>
  </VStack>
);
"#;

        let compiled = transpile(tsx, true);
        assert!(compiled.ok, "transpile failed: {:?}", compiled.error);

        let host = Arc::new(MockHost::new());
        let res = execute(
            compiled.code.as_deref().unwrap(),
            "{}",
            ExecuteOptions::default(),
            host,
        );
        assert!(res.ok, "execution failed: {:?}", res.error);
        let tree = res.widget_tree.expect("widgetTree expected");
        let children = tree["children"].as_array().unwrap();
        assert_eq!(children[0]["text"], "Pro 1TB");
        assert_eq!(children[1]["value"], 320);
        assert_eq!(children[1]["total"], 1000);
        assert_eq!(children[2]["text"], "320/1000 GB");
    }

    #[test]
    fn executes_egern_surge_compat_httpclient_store_and_done() {
        let js = r##"
const prev = $persistentStore.read("runs") || "0";
const next = String(Number(prev) + 1);
$persistentStore.write(next, "runs");

$httpClient.get("https://api.ipify.org?format=json", (err, resp, body) => {
  if (err) {
    $done({ title: "Error", content: String(err), icon: "xmark.circle.fill" });
    return;
  }
  const parsed = JSON.parse(body);
  $done({
    title: "Exit IP",
    content: `${parsed.ip} (run #${next})`,
    icon: "globe",
    backgroundColor: "#003634",
    refreshAfter: 1800
  });
});
"##;

        let compiled = transpile(js, false);
        assert!(compiled.ok, "transpile failed: {:?}", compiled.error);

        let host = Arc::new(MockHost::new());
        let res = execute(
            compiled.code.as_deref().unwrap(),
            "{}",
            ExecuteOptions::default(),
            host.clone(),
        );
        assert!(res.ok, "Egern script failed: {:?}", res.error);
        let tree = res.widget_tree.expect("Egern $done should produce widgetTree");
        assert_eq!(tree["type"], "vstack");
        assert_eq!(tree["widgetBackground"], "#003634");
        let text_blob = tree.to_string();
        assert!(text_blob.contains("203.0.113.42 (run #1)"));
        assert!(res.reload_policy.is_some());

        // Second execution persists count via $persistentStore
        let res2 = execute(
            compiled.code.as_deref().unwrap(),
            "{}",
            ExecuteOptions::default(),
            host,
        );
        assert!(res2.ok);
        assert!(res2.widget_tree.unwrap().to_string().contains("run #2"));
    }

    #[test]
    fn enforces_timeout_on_infinite_loop() {
        let js = "while (true) {}";
        let compiled = transpile(js, false);
        assert!(compiled.ok);

        let opts = ExecuteOptions {
            max_memory_bytes: 16 * 1024 * 1024,
            max_stack_bytes: 512 * 1024,
            timeout_ms: 150,
        };
        let res = execute(
            compiled.code.as_deref().unwrap(),
            "{}",
            opts,
            Arc::new(NullHostBridge),
        );
        assert!(!res.ok, "infinite loop must fail");
        let err = res.error.unwrap_or_default().to_lowercase();
        assert!(
            err.contains("timed out") || err.contains("interrupted"),
            "unexpected error: {err}"
        );
        assert!(
            res.run_ms < 2000.0,
            "timeout took too long: {:.1}ms",
            res.run_ms
        );
    }

    #[test]
    fn enforces_memory_limit_on_allocation_bomb() {
        let js = r#"
const chunks = [];
for (let i = 0; i < 10000; i++) {
  chunks.push("x".repeat(65536));
}
"#;
        let compiled = transpile(js, false);
        assert!(compiled.ok);

        let opts = ExecuteOptions {
            max_memory_bytes: 16 * 1024 * 1024,
            max_stack_bytes: 512 * 1024,
            timeout_ms: 3000,
        };
        let res = execute(
            compiled.code.as_deref().unwrap(),
            "{}",
            opts,
            Arc::new(NullHostBridge),
        );
        assert!(!res.ok, "allocation bomb must hit 16MB memory limit");
        let err = res.error.unwrap_or_default().to_lowercase();
        assert!(
            err.contains("memory") || err.contains("out of memory") || err.contains("allocation"),
            "expected OOM error, got: {err}"
        );
    }

    #[test]
    fn transpile_cache_second_run_skips_compile_cost() {
        let tsx = r#"
import { VStack, Text, Widget } from "scripting";
const nums: number[] = [1, 2, 3, 4, 5];
Widget.present(<VStack><Text>Sum: {nums.reduce((a, b) => a + b, 0)}</Text></VStack>);
"#;
        // Cold run: transpile + execute
        let compiled = transpile(tsx, true);
        assert!(compiled.ok);
        let code = compiled.code.unwrap();
        let cold_res = execute(&code, "{}", ExecuteOptions::default(), Arc::new(NullHostBridge));
        assert!(cold_res.ok);

        // Warm run: cached compiled JS (0ms compile)
        let warm_res = execute(&code, "{}", ExecuteOptions::default(), Arc::new(NullHostBridge));
        assert!(warm_res.ok);
        assert_eq!(warm_res.compile_ms, 0.0);
        println!(
            "[BENCH] Cold compile: {:.3}ms + run: {:.3}ms | Warm compile: 0.000ms + run: {:.3}ms",
            compiled.compile_ms, cold_res.run_ms, warm_res.run_ms
        );
    }

    #[test]
    fn reports_transpile_line_and_column_on_syntax_error() {
        let bad_tsx = "const a = 1;\nconst b = ;\n";
        let res = transpile(bad_tsx, true);
        assert!(!res.ok);
        assert_eq!(res.error_line, Some(2));
        assert!(res.error_column.unwrap_or(0) >= 10);
    }

    #[test]
    fn executes_egern_esm_default_export_widget_with_ctx_http_storage_env() {
        let egern_esm = r##"
export default async function (ctx) {
  const phone = (ctx.env.CM_PHONENUMBER || "").trim();
  const prev = ctx.storage.getJSON("cm_cache") || { hits: 0 };
  ctx.storage.setJSON("cm_cache", { hits: prev.hits + 1 });

  const resp = await ctx.http.get("https://api.example.com/sub");
  const data = await resp.json();

  return {
    type: "widget",
    padding: [10, 12],
    gap: 6,
    backgroundGradient: {
      type: "linear",
      colors: ["#003634", "#091111"],
    },
    refreshAfter: new Date(Date.now() + 1800_000).toISOString(),
    children: [
      {
        type: "stack",
        direction: "row",
        alignItems: "center",
        gap: 4,
        backgroundColor: "rgba(255, 255, 255, 0.14)",
        borderRadius: 12,
        padding: [4, 8],
        children: [
          { type: "image", src: "sf-symbol:antenna.radiowaves.left.and.right", width: 12, height: 12, color: "#63D4C6" },
          { type: "text", text: `${data.plan} · ${phone}`, font: { size: 13, weight: "semibold", family: "Menlo" }, textColor: "#ECF1F1", maxLines: 1 },
          { type: "spacer" },
          { type: "text", text: `${ctx.widgetFamily} #${prev.hits + 1}`, font: "caption1", textColor: "#A0ACAB" },
        ],
      },
      { type: "progress", value: data.usedGb, total: data.totalGb, color: "#63D4C6" },
    ],
  };
}
"##;

        let compiled = transpile(egern_esm, false);
        assert!(compiled.ok, "transpile failed: {:?}", compiled.error);

        let host = Arc::new(MockHost::new());
        let ctx_json = json!({
            "scriptId": "china-mobile-glass",
            "scriptName": "中国移动",
            "family": "systemMedium",
            "env": {
                "CM_PHONENUMBER": "13800138000",
                "CM_WIDGET_STYLE": "glass"
            }
        })
        .to_string();

        let res = execute(
            compiled.code.as_deref().unwrap(),
            &ctx_json,
            ExecuteOptions::default(),
            host.clone(),
        );
        assert!(res.ok, "Egern ESM default export failed: {:?}", res.error);
        let tree = res.widget_tree.expect("Expected normalized widgetTree");
        assert_eq!(tree["type"], "vstack");
        assert_eq!(tree["widgetBackground"], "#003634");
        assert_eq!(tree["padding"]["top"], 10);
        assert_eq!(tree["padding"]["leading"], 12);
        let children = tree["children"].as_array().unwrap();
        assert_eq!(children.len(), 2);
        assert_eq!(children[0]["type"], "hstack");
        assert_eq!(children[0]["cornerRadius"], 12);
        assert_eq!(children[0]["backgroundColor"], "#24ffffff");
        let row_children = children[0]["children"].as_array().unwrap();
        assert_eq!(row_children[0]["systemName"], "antenna.radiowaves.left.and.right");
        assert_eq!(row_children[1]["text"], "Pro 1TB · 13800138000");
        assert_eq!(row_children[1]["font"]["design"], "monospaced");
        assert_eq!(row_children[3]["text"], "systemMedium #1");
        assert_eq!(children[1]["type"], "progress");
        assert!(res.reload_policy.is_some());

        // Second execution reads persisted JSON from ctx.storage.getJSON
        let res2 = execute(
            compiled.code.as_deref().unwrap(),
            &ctx_json,
            ExecuteOptions::default(),
            host,
        );
        assert!(res2.ok);
        assert!(res2.widget_tree.unwrap().to_string().contains("systemMedium #2"));
    }
}
