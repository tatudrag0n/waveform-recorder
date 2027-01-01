// utAIte WR-25 desktop shell.
//
// Intentionally minimal: no custom Rust commands. The frontend talks to the
// OS only through the official dialog, fs, websocket and opener plugins,
// gated by the
// capability file in `capabilities/default.json` (file access is limited to
// paths the user picked in a native dialog; the websocket plugin exists
// because the MCP relay needs an Authorization header the browser WebSocket
// API cannot send. See desktop/README.md).
// Add a custom command here only when a plugin cannot cover the need, and
// record the reason in desktop/README.md.

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_fs::init())
        .plugin(tauri_plugin_websocket::init())
        .plugin(tauri_plugin_opener::init())
        // Microphone: recording is this app's core feature and only starts
        // from an explicit user action in the UI, so grant the webview's
        // microphone request (getUserMedia) instead of relying on the
        // WebView2 prompt, which some WebView2/wry combinations silently
        // deny. This does not bypass the Windows privacy setting for
        // microphone access, which still gates capture at the OS level.
        // Every other permission kind keeps the platform default flow.
        .on_permission_request(|_, kind| {
            use tauri::webview::{PermissionKind, PermissionResponse};
            match kind {
                PermissionKind::Microphone => PermissionResponse::Allow,
                _ => PermissionResponse::Default,
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running utAIte WR-25");
}
