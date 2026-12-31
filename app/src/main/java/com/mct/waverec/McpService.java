package com.mct.waverec;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service that keeps MCP reachable while the user is in
 * another app, over either transport:
 *
 * - LAN: McpServer listening sockets (8765 + 38765), started
 *   in-process by MainActivity first (synchronously, so enabling
 *   either works immediately or reports why not).
 * - Remote: McpRelayClient holding one outbound WebSocket to the
 *   relay, so clients anywhere can connect with just a URL. No
 *   account, no port forwarding.
 *
 * Both transports dispatch through the same McpServer instance, so
 * the tool set is identical. The instance exists even when the LAN
 * listener is off (remote-only mode); only its sockets are gated
 * by the LAN toggle.
 *
 * This service is only the keep-alive + ongoing notification
 * layer. If the foreground service cannot start (OEM
 * restrictions, FGS start rules, notification problems), the
 * transports keep working while the app process lives and the
 * settings screen says so instead of silently turning off.
 *
 * The tool handler lives in MainActivity (it owns the project
 * state) and registers itself here.
 */
public class McpService extends Service {

    static final String ACTION_START = "com.mct.waverec.MCP_START";
    static final String ACTION_STOP = "com.mct.waverec.MCP_STOP";
    private static final String CHANNEL_ID = "mcp";
    private static final int NOTIFICATION_ID = 25;

    // Shared with MainActivity (same process).
    /** Dispatch instance; listening only while LAN is enabled. */
    static volatile McpServer server;
    static volatile McpServer.ToolHandler handler;
    /** Connection URLs for /pair; supplied by MainActivity. */
    static volatile McpServer.UrlSupplier urlSupplier;
    static volatile Runnable stateListener;
    /** Remote relay client while remote connection is enabled. */
    static volatile McpRelayClient relayClient;
    /** Token the current relay client was started with (compare
     *  only; never logged or shown). */
    private static volatile String relayToken = "";
    /** App context for notification updates from relay threads. */
    private static volatile Context appContext;
    /** True while the foreground service + notification are up. */
    static volatile boolean foregroundActive = false;
    /** Last hard failure, shown verbatim on the settings screen. */
    static volatile String lastError = "";
    /** Soft notice (fallback mode, port shift, notification off). */
    static volatile String notice = "";

    static void notifyStateChanged() {
        Runnable listener = stateListener;
        if (listener != null) listener.run();
    }

    /** Japanese one-line summary of a failure for the settings UI. */
    static String describeError(Throwable e) {
        if (e == null) return "不明なエラー";
        String name = e.getClass().getSimpleName();
        String message = e.getMessage();
        String detail = name + (message == null || message.isEmpty()
                ? "" : ": " + message);
        if (e instanceof java.net.BindException) {
            return "ポートが使用中です（" + detail + "）";
        }
        if ("ForegroundServiceStartNotAllowedException".equals(name)) {
            return "常駐サービスを開始できませんでした（Androidの"
                    + "バックグラウンド制限: " + detail + "）";
        }
        if (e instanceof SecurityException) {
            return "権限不足で開始できませんでした（" + detail + "）";
        }
        if (e instanceof IllegalStateException) {
            return "開始できませんでした（" + detail + "）";
        }
        return detail;
    }

    /**
     * The shared dispatch instance, created on first use. Exists
     * independently of the LAN listener so remote-only mode works
     * with the LAN toggle off.
     */
    static synchronized McpServer ensureDispatchServer(
            McpServer.ToolHandler toolHandler, String versionName) {
        handler = toolHandler;
        McpServer existing = server;
        if (existing == null) {
            existing = new McpServer(toolHandler, "utaite-wr25",
                    versionName);
            existing.setUrlSupplier(urlSupplier);
            server = existing;
        }
        return existing;
    }

    /**
     * Bind the LAN sockets right now, in this process: the LAN
     * port (8765) and the Tailscale port (38765, inside the
     * 30000-49999 range the Muse VM may reach over Tailscale) at
     * the same time, so the user never picks a port. Each walks to
     * the next free port when taken. Returns null on success (at
     * least one port listening; partial failures land in notice)
     * or a Japanese error summary; lastError/notice are updated
     * either way so the settings screen can show what happened.
     * On failure the dispatch instance is kept, so remote
     * connection keeps working.
     */
    static synchronized String startServerInProcess(
            McpServer.ToolHandler toolHandler, String token,
            String versionName) {
        McpServer instance = ensureDispatchServer(toolHandler,
                versionName);
        instance.setToken(token);
        instance.setUrlSupplier(urlSupplier);
        if (instance.isRunning()) {
            lastError = "";
            return null;
        }
        try {
            instance.startDual(McpServer.LAN_PORT,
                    McpServer.TAILSCALE_PORT, 10);
            lastError = "";
            notice = instance.bindNotice();
            return null;
        } catch (Exception e) {
            lastError = describeError(e);
            return lastError;
        }
    }

    /** Stop the LAN listener only; dispatch (remote) stays usable. */
    static void stopListening() {
        McpServer s = server;
        if (s != null) s.stop();
    }

    /**
     * Start (or keep) the remote relay connection for this
     * id/token pair. A changed pair replaces the old client, which
     * is how URL regeneration invalidates the old URL.
     */
    static synchronized void startRelay(
            McpServer.ToolHandler toolHandler, String versionName,
            String connectionId, String token) {
        ensureDispatchServer(toolHandler, versionName);
        McpRelayClient existing = relayClient;
        if (existing != null && existing.isActive()
                && connectionId.equals(existing.connectionId())
                && token.equals(relayToken)) {
            return;
        }
        stopRelay();
        McpRelayClient client = new McpRelayClient(
                McpRelayClient.RELAY_BASE_URL, connectionId, token,
                "utAIte-WR-25/" + versionName + " (Android; MCP relay)",
                (body, clientName) -> {
                    McpServer instance = server;
                    if (instance == null) {
                        throw new IllegalStateException(
                                "MCP dispatch is not ready");
                    }
                    return instance.dispatch(body);
                },
                (state, reason) -> {
                    notifyStateChanged();
                    updateNotification();
                });
        relayClient = client;
        relayToken = token;
        client.start();
    }

    static synchronized void stopRelay() {
        McpRelayClient client = relayClient;
        relayClient = null;
        relayToken = "";
        if (client != null) client.stop();
    }

    /** Stop both transports and clear both enabled flags. */
    private void stopEverything() {
        stopRelay();
        stopListening();
        SharedPreferences prefs =
                getSharedPreferences("waverec", MODE_PRIVATE);
        prefs.edit().putBoolean("mcp_enabled", false)
                .putBoolean("mcp_remote_enabled", false).apply();
        lastError = "";
        notice = "";
        foregroundActive = false;
        notifyStateChanged();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        appContext = getApplicationContext();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopEverything();
            return START_NOT_STICKY;
        }
        SharedPreferences prefs =
                getSharedPreferences("waverec", MODE_PRIVATE);
        boolean lanEnabled = prefs.getBoolean("mcp_enabled", false);
        boolean remoteEnabled =
                prefs.getBoolean("mcp_remote_enabled", false);
        if (!lanEnabled && !remoteEnabled) {
            // Stale start (both toggles off): nothing to keep alive.
            foregroundActive = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        String token = prefs.getString("mcp_token", "");
        // If a transport is not up yet (service started first),
        // bring it up here so the notification matches reality.
        // The handler only exists once MainActivity has run; a
        // service restarted without it can only show the
        // notification and wait for the app to be opened.
        if (handler != null) {
            if (lanEnabled
                    && (server == null || !server.isRunning())) {
                String error = startServerInProcess(handler, token,
                        versionName());
                if (error != null && !remoteEnabled) {
                    // Keep the error visible; do not silently flip
                    // the enabled flag off behind the user's back.
                    notifyStateChanged();
                    stopSelf();
                    return START_NOT_STICKY;
                }
            } else if (server != null) {
                server.setToken(token);
                server.setUrlSupplier(urlSupplier);
            }
            if (remoteEnabled) {
                String id = prefs.getString("mcp_remote_id", "");
                String remoteToken =
                        prefs.getString("mcp_remote_token", "");
                if (McpRelayClient.isValidConnectionId(id)
                        && McpRelayClient.isValidRemoteToken(
                                remoteToken)) {
                    startRelay(handler, versionName(), id, remoteToken);
                }
            }
        }
        try {
            startForegroundWithNotification(notificationText());
            foregroundActive = true;
        } catch (Exception e) {
            // The transports are already up in-process; losing the
            // foreground service only loses background keep-alive.
            foregroundActive = false;
            notice = "常駐不可（" + describeError(e)
                    + "）。アプリ表示中のみ有効です";
            notifyStateChanged();
            stopSelf();
            return START_NOT_STICKY;
        }
        notifyStateChanged();
        return START_NOT_STICKY;
    }

    /**
     * Android 15+ dataSync foreground services get a total runtime
     * budget (6 hours per 24 hours). When it runs out the system
     * calls this; stop cleanly and tell the user instead of being
     * killed silently.
     */
    @Override
    public void onTimeout(int startId, int fgsType) {
        stopRelay();
        stopListening();
        SharedPreferences prefs =
                getSharedPreferences("waverec", MODE_PRIVATE);
        prefs.edit().putBoolean("mcp_enabled", false)
                .putBoolean("mcp_remote_enabled", false).apply();
        lastError = "常駐サービスの時間制限（dataSync型は24時間で"
                + "最大6時間）に達したため停止しました。"
                + "もう一度有効にしてください";
        notice = "";
        foregroundActive = false;
        notifyStateChanged();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        foregroundActive = false;
        notifyStateChanged();
        super.onDestroy();
    }

    /** "8765・38765" style summary of the bound ports. */
    static String portsText() {
        McpServer s = server;
        if (s == null || !s.isRunning()) return "";
        StringBuilder sb = new StringBuilder();
        for (int p : s.ports()) {
            if (sb.length() > 0) sb.append("・");
            sb.append(p);
        }
        return sb.toString();
    }

    private String versionName() {
        try {
            return getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "2.12.0";
        }
    }

    /**
     * One-line summary of both transports for the notification,
     * e.g. "リレー接続中・ポート 8765・38765 で待ち受け中".
     */
    static String notificationText() {
        StringBuilder sb = new StringBuilder();
        Context context = appContext;
        boolean remoteEnabled = context != null && context
                .getSharedPreferences("waverec", MODE_PRIVATE)
                .getBoolean("mcp_remote_enabled", false);
        if (remoteEnabled) {
            McpRelayClient client = relayClient;
            String remote = "リレー接続準備中";
            if (client != null) {
                switch (client.state()) {
                    case CONNECTED:
                        remote = "リレー接続中";
                        break;
                    case CONNECTING:
                        remote = "リレーへ接続中";
                        break;
                    case RECONNECTING:
                        remote = "リレーに接続できません（再試行中）";
                        break;
                    case DISCONNECTED:
                        remote = "リレー切断（設定を確認してください）";
                        break;
                }
            }
            sb.append(remote);
        }
        String ports = portsText();
        if (!ports.isEmpty()) {
            if (sb.length() > 0) sb.append("・");
            sb.append("ポート ").append(ports).append(" で待ち受け中");
        }
        if (sb.length() == 0) {
            sb.append("アプリを開くとMCP接続を再開します");
        }
        return sb.toString();
    }

    /** Refresh the ongoing notification after a relay state change. */
    static void updateNotification() {
        Context context = appContext;
        if (context == null || !foregroundActive) return;
        NotificationManager manager = (NotificationManager)
                context.getSystemService(
                        Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        try {
            manager.notify(NOTIFICATION_ID,
                    buildNotification(context, notificationText()));
        } catch (Exception ignored) {}
    }

    private void startForegroundWithNotification(String text) {
        NotificationManager manager =
                (NotificationManager) getSystemService(
                        Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "MCP接続",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(
                    "MCP接続（リモート／LAN）が有効なときに表示されます");
            manager.createNotificationChannel(channel);
        }
        Notification notification = buildNotification(this, text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private static Notification buildNotification(Context context,
                                                  String text) {
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openIntent = PendingIntent.getActivity(
                context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(context, McpService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(
                context, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        return builder
                .setContentTitle("utAIte MCP接続中")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "停止", stopIntent).build())
                .build();
    }
}
