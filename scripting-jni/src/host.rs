//! Host bridge abstraction for calling into Android/Kotlin (or test doubles on host).

/// Synchronous RPC bridge from the QuickJS sandbox to the embedding host.
///
/// Every call passes an `action` (e.g. `"http.fetch"`, `"storage.get"`, `"concord.status"`)
/// and a UTF-8 JSON `payload_json`, and returns a UTF-8 JSON envelope:
/// `{"ok": true, "data": ...}` or `{"ok": false, "error": "..."}`.
pub trait HostBridge: Send + Sync {
    fn invoke(&self, action: &str, payload_json: &str) -> String;
}

/// Default no-op host bridge used when no host callback is supplied.
pub struct NullHostBridge;

impl HostBridge for NullHostBridge {
    fn invoke(&self, action: &str, _payload_json: &str) -> String {
        serde_json::json!({
            "ok": false,
            "error": format!("Host action '{action}' is not available in standalone mode")
        })
        .to_string()
    }
}
