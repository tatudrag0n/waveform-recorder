// utAIte WR-25 desktop shell.
//
// Intentionally minimal. The frontend talks to the OS through the official
// dialog, fs, websocket and opener plugins, gated by the capability file in
// `capabilities/default.json` (file access is limited to paths the user
// picked in a native dialog; the websocket plugin exists because the MCP
// relay needs an Authorization header the browser WebSocket API cannot
// send. See desktop/README.md).
//
// The only custom commands are the YouTube search child window below:
// YouTube refuses iframe embedding of its search page (X-Frame-Options),
// so search runs in a separate WebView window owned by Rust. When the
// user navigates to a watch page, Rust extracts the video ID, emits it to
// the main window and closes the child. No audio is downloaded or
// extracted, no login is requested, and the child window has no
// capability entry, so the remote page cannot call Tauri commands.

use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};

const YT_SEARCH_LABEL: &str = "yt-search";

/// Extract a YouTube video ID from a watch/shorts/live/youtu.be URL.
fn youtube_video_id(url: &tauri::Url) -> Option<String> {
    let host = url.host_str()?;
    let valid = |id: &str| {
        id.len() == 11
            && id.chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
    };
    if host == "youtu.be" {
        let id = url.path_segments()?.next()?;
        return valid(id).then(|| id.to_string());
    }
    if !(host == "youtube.com" || host.ends_with(".youtube.com")) {
        return None;
    }
    let mut segments = url.path_segments()?;
    match segments.next()? {
        "watch" => url
            .query_pairs()
            .find(|(k, _)| k == "v")
            .and_then(|(_, v)| valid(&v).then(|| v.into_owned())),
        "shorts" | "live" | "embed" => {
            let id = segments.next()?;
            valid(id).then(|| id.to_string())
        }
        _ => None,
    }
}

/// Navigation allow-list for the search window: YouTube itself plus the
/// consent page. External links (descriptions, ads) do not open.
fn youtube_navigation_allowed(url: &tauri::Url) -> bool {
    match url.scheme() {
        "https" | "http" => {}
        _ => return false,
    }
    match url.host_str() {
        Some(host) => {
            host == "youtube.com"
                || host.ends_with(".youtube.com")
                || host == "youtu.be"
                || host == "consent.youtube.com"
                || host == "accounts.google.com"
        }
        None => false,
    }
}

fn emit_search_state(app: &AppHandle, state: &str, video_id: Option<&str>) {
    let _ = app.emit_to(
        "main",
        "yt-search-state",
        serde_json::json!({ "state": state, "videoId": video_id }),
    );
}

/// Open (or refocus) the in-app YouTube search window at `url`
/// (a youtube.com/results URL built by the frontend; re-validated here).
#[tauri::command]
fn open_youtube_search(app: AppHandle, url: String) -> Result<(), String> {
    let parsed: tauri::Url = url.parse().map_err(|_| "invalid url".to_string())?;
    if parsed.host_str() != Some("www.youtube.com") || parsed.path() != "/results" {
        return Err("only youtube search urls are allowed".to_string());
    }
    if let Some(win) = app.get_webview_window(YT_SEARCH_LABEL) {
        let _ = win.navigate(parsed);
        let _ = win.set_focus();
        emit_search_state(&app, "loading", None);
        return Ok(());
    }
    let nav_app = app.clone();
    let load_app = app.clone();
    let win = WebviewWindowBuilder::new(&app, YT_SEARCH_LABEL, WebviewUrl::External(parsed))
        .title("YouTubeで探す（動画を選ぶと自動で戻ります）")
        .inner_size(1024.0, 720.0)
        .center()
        .on_navigation(move |url| {
            if let Some(id) = youtube_video_id(url) {
                emit_search_state(&nav_app, "selected", Some(&id));
                // Close from another thread: closing inside the navigation
                // callback can deadlock on some platforms.
                let app = nav_app.clone();
                std::thread::spawn(move || {
                    if let Some(win) = app.get_webview_window(YT_SEARCH_LABEL) {
                        let _ = win.close();
                    }
                });
                return false;
            }
            youtube_navigation_allowed(url)
        })
        .on_page_load(move |_win, payload| {
            use tauri::webview::PageLoadEvent;
            match payload.event() {
                PageLoadEvent::Started => emit_search_state(&load_app, "loading", None),
                PageLoadEvent::Finished => emit_search_state(&load_app, "loaded", None),
            }
        })
        .build()
        .map_err(|e| e.to_string())?;
    let close_app = app.clone();
    win.on_window_event(move |event| {
        if let tauri::WindowEvent::Destroyed = event {
            emit_search_state(&close_app, "closed", None);
        }
    });
    emit_search_state(&app, "loading", None);
    Ok(())
}

#[tauri::command]
fn close_youtube_search(app: AppHandle) {
    if let Some(win) = app.get_webview_window(YT_SEARCH_LABEL) {
        let _ = win.close();
    }
}

#[tauri::command]
fn youtube_search_back(app: AppHandle) {
    if let Some(win) = app.get_webview_window(YT_SEARCH_LABEL) {
        let _ = win.eval("history.back()");
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_fs::init())
        .plugin(tauri_plugin_websocket::init())
        .plugin(tauri_plugin_opener::init())
        .invoke_handler(tauri::generate_handler![
            open_youtube_search,
            close_youtube_search,
            youtube_search_back
        ])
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

#[cfg(test)]
mod tests {
    use super::*;

    fn id(url: &str) -> Option<String> {
        youtube_video_id(&url.parse().unwrap())
    }

    #[test]
    fn extracts_video_ids() {
        assert_eq!(id("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10").as_deref(),
                   Some("dQw4w9WgXcQ"));
        assert_eq!(id("https://www.youtube.com/shorts/dQw4w9WgXcQ").as_deref(),
                   Some("dQw4w9WgXcQ"));
        assert_eq!(id("https://youtu.be/dQw4w9WgXcQ").as_deref(), Some("dQw4w9WgXcQ"));
        assert_eq!(id("https://www.youtube.com/results?search_query=x"), None);
        assert_eq!(id("https://example.com/watch?v=dQw4w9WgXcQ"), None);
        assert_eq!(id("https://www.youtube.com/watch?v=short"), None);
    }

    #[test]
    fn navigation_allow_list() {
        let ok = |u: &str| youtube_navigation_allowed(&u.parse().unwrap());
        assert!(ok("https://www.youtube.com/results?search_query=x"));
        assert!(ok("https://consent.youtube.com/m?continue=x"));
        assert!(!ok("https://example.com/"));
        assert!(!ok("javascript:alert(1)"));
    }
}
