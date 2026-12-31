package com.mct.waverec;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal MCP (Model Context Protocol) server: Streamable HTTP
 * transport with JSON-RPC 2.0, implemented directly on ServerSocket
 * so the app keeps zero external dependencies. Pure Java (no Android
 * APIs) so the desktop JVM tests can run a real socket round-trip.
 *
 * Supported methods: initialize, notifications/initialized (and any
 * other notification, answered 202), ping, tools/list, tools/call.
 * No server-initiated SSE stream: GET /mcp answers 405, which the
 * Streamable HTTP spec allows.
 *
 * Every /mcp request must carry "Authorization: Bearer <token>".
 * The one exception is POST /pair: the user reads a 6-digit pairing
 * code off the settings screen and tells it to the agent, which
 * exchanges it here for the token + connection URLs. The code is
 * single-use, expires after 5 minutes, and dies after 5 wrong
 * guesses, so the user never has to copy a token or a port number.
 *
 * The server listens on two ports at once (see startDual): 8765 for
 * the home LAN and 38765 because the Muse VM's Tailscale ACL only
 * allows TCP 30000-49999 to the phone, so 8765 is unreachable from
 * there. The user should never have to know or change a port.
 */
public final class McpServer {

    public static final String PROTOCOL_VERSION = "2025-03-26";
    private static final String[] KNOWN_VERSIONS = {
            "2025-06-18", "2025-03-26", "2024-11-05"};
    /** Cap request bodies (handoff import travels as base64). */
    private static final int MAX_BODY_BYTES = 96 * 1024 * 1024;

    /** LAN port (same Wi-Fi clients). */
    public static final int LAN_PORT = 8765;
    /**
     * Tailscale port. 38765 sits inside the TCP 30000-49999 range
     * the Muse VM is allowed to reach on the phone over Tailscale;
     * 8765 is outside that ACL and times out from the VM.
     */
    public static final int TAILSCALE_PORT = 38765;

    /** Pairing code lifetime and wrong-guess budget. */
    public static final long PAIRING_TTL_MS = 5 * 60 * 1000L;
    public static final int PAIRING_MAX_ATTEMPTS = 5;

    /** Supplies the connection URLs returned by /pair (app-side IPs). */
    public interface UrlSupplier {
        List<String> urls();
    }

    public static final class Tool {
        public final String name;
        public final String description;
        public final String inputSchemaJson;

        public Tool(String name, String description, String inputSchemaJson) {
            this.name = name;
            this.description = description;
            this.inputSchemaJson = inputSchemaJson;
        }
    }

    /** Implemented by the app; called on a worker thread, never the UI. */
    public interface ToolHandler {
        List<Tool> tools();
        /** Return a Map/List/String result; throw to report an error. */
        Object callTool(String name, Map<String, Object> args) throws Exception;
    }

    private final ToolHandler handler;
    private final String serverName;
    private final String serverVersion;
    private volatile String token = "";
    private final List<ServerSocket> sockets = new ArrayList<>();
    private volatile List<Integer> ports = new ArrayList<>();
    /** Partial-bind notice (one of the dual ports failed). */
    private volatile String bindNotice = "";
    private volatile long lastAccessMs = 0;
    private volatile String lastClient = "";
    private volatile int requestCount = 0;
    private volatile UrlSupplier urlSupplier;

    // Pairing state; guarded by pairingLock.
    private final Object pairingLock = new Object();
    private String pairingCode = "";
    private long pairingExpiresMs = 0;
    private int pairingAttemptsLeft = 0;

    public McpServer(ToolHandler handler, String serverName,
                     String serverVersion) {
        this.handler = handler;
        this.serverName = serverName;
        this.serverVersion = serverVersion;
    }

    public void setToken(String token) {
        this.token = token == null ? "" : token;
    }

    public void setUrlSupplier(UrlSupplier supplier) {
        this.urlSupplier = supplier;
    }

    /** Bind one socket; caller holds the monitor. */
    private int bindOne(int requestedPort, int attempts)
            throws IOException {
        IOException last = null;
        for (int i = 0; i < Math.max(1, attempts); i++) {
            int candidate = requestedPort + i;
            if (candidate > 65535) break;
            if (ports.contains(candidate)) continue;
            ServerSocket s = new ServerSocket();
            try {
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(candidate));
            } catch (java.net.BindException e) {
                last = e;
                try { s.close(); } catch (IOException ignored) {}
                continue;
            }
            sockets.add(s);
            ports.add(s.getLocalPort());
            Thread t = new Thread(() -> acceptLoop(s), "mcp-accept");
            t.setDaemon(true);
            t.start();
            return s.getLocalPort();
        }
        throw last != null ? last
                : new IOException("no port available from " + requestedPort);
    }

    public synchronized void start(int requestedPort) throws IOException {
        if (!sockets.isEmpty()) return;
        bindOne(requestedPort, 1);
        issuePairingCode();
    }

    /**
     * Start on requestedPort, or the next free port within attempts
     * tries when the requested one is already in use (BindException).
     * Returns the actual bound port. Other IOExceptions (permission,
     * address family, ...) are not retried: they would fail the same
     * way on every port, and the caller must surface them.
     */
    public synchronized int startWithFallback(int requestedPort,
                                              int attempts)
            throws IOException {
        if (!sockets.isEmpty()) return port();
        int actual = bindOne(requestedPort, attempts);
        issuePairingCode();
        return actual;
    }

    /**
     * Listen on the LAN port and the Tailscale port at the same
     * time, each with its own fallback walk. Succeeds when at
     * least one port binds; a partial failure is recorded in
     * bindNotice() instead of failing the whole enable. Throws
     * only when neither port could bind.
     */
    public synchronized List<Integer> startDual(int lanPort,
                                                int tailscalePort,
                                                int attempts)
            throws IOException {
        if (!sockets.isEmpty()) return ports();
        List<String> failures = new ArrayList<>();
        for (int requested : new int[]{lanPort, tailscalePort}) {
            try {
                int actual = bindOne(requested, attempts);
                if (actual != requested) {
                    failures.add("ポート" + requested
                            + "が使用中のため" + actual
                            + "で待ち受けています");
                }
            } catch (IOException e) {
                failures.add("ポート" + requested + "を開けませんでした（"
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage() + "）");
            }
        }
        if (sockets.isEmpty()) {
            throw new IOException(String.join(" / ", failures));
        }
        bindNotice = String.join(" / ", failures);
        issuePairingCode();
        return ports();
    }

    public synchronized void stop() {
        for (ServerSocket s : sockets) {
            try { s.close(); } catch (IOException ignored) {}
        }
        sockets.clear();
        ports = new ArrayList<>();
        bindNotice = "";
        synchronized (pairingLock) {
            pairingCode = "";
            pairingExpiresMs = 0;
            pairingAttemptsLeft = 0;
        }
    }

    public boolean isRunning() { return !sockets.isEmpty(); }
    /** Primary (first bound) port, or -1 when stopped. */
    public int port() { return ports.isEmpty() ? -1 : ports.get(0); }
    /** All bound ports in bind order (LAN first, Tailscale second). */
    public List<Integer> ports() { return new ArrayList<>(ports); }
    public String bindNotice() { return bindNotice; }
    public long lastAccessMs() { return lastAccessMs; }
    public String lastClient() { return lastClient; }
    public int requestCount() { return requestCount; }

    // -------------------------------------------------------- pairing

    /** Issue a fresh 6-digit pairing code (5 min, 5 guesses). */
    public String issuePairingCode() {
        return issuePairingCode(PAIRING_TTL_MS);
    }

    /** Visible for tests: issue with a custom lifetime. */
    public String issuePairingCode(long ttlMs) {
        String code = String.format(java.util.Locale.US, "%06d",
                new SecureRandom().nextInt(1_000_000));
        synchronized (pairingLock) {
            pairingCode = code;
            pairingExpiresMs = System.currentTimeMillis() + ttlMs;
            pairingAttemptsLeft = PAIRING_MAX_ATTEMPTS;
        }
        return code;
    }

    /**
     * The code to show on screen: the current one while it is
     * still valid, otherwise a freshly issued one. Returns ""
     * when the server is stopped.
     */
    public String ensurePairingCode() {
        if (!isRunning()) return "";
        synchronized (pairingLock) {
            if (!pairingCode.isEmpty()
                    && System.currentTimeMillis() < pairingExpiresMs
                    && pairingAttemptsLeft > 0) {
                return pairingCode;
            }
        }
        return issuePairingCode();
    }

    /** Milliseconds until the displayed code expires (0 = none). */
    public long pairingRemainingMs() {
        synchronized (pairingLock) {
            if (pairingCode.isEmpty()) return 0;
            return Math.max(0,
                    pairingExpiresMs - System.currentTimeMillis());
        }
    }

    /**
     * Exchange a pairing code for the token. Returns the token on
     * success (and immediately reissues a new code, so the used
     * one can never be replayed), or null on mismatch / expiry /
     * exhausted attempts (which also reissues, so the screen
     * always shows a live code while enabled).
     */
    /** Visible for tests; the /pair endpoint is the real caller. */
    public String redeemPairingCode(String given) {
        synchronized (pairingLock) {
            long now = System.currentTimeMillis();
            boolean live = !pairingCode.isEmpty()
                    && now < pairingExpiresMs
                    && pairingAttemptsLeft > 0;
            if (!live) {
                issuePairingCodeLocked();
                return null;
            }
            boolean match = given != null && MessageDigest.isEqual(
                    given.trim().getBytes(StandardCharsets.UTF_8),
                    pairingCode.getBytes(StandardCharsets.UTF_8));
            if (match) {
                String issued = token;
                issuePairingCodeLocked();
                return issued;
            }
            pairingAttemptsLeft--;
            if (pairingAttemptsLeft <= 0) issuePairingCodeLocked();
            return null;
        }
    }

    private void issuePairingCodeLocked() {
        pairingCode = String.format(java.util.Locale.US, "%06d",
                new SecureRandom().nextInt(1_000_000));
        pairingExpiresMs = System.currentTimeMillis() + PAIRING_TTL_MS;
        pairingAttemptsLeft = PAIRING_MAX_ATTEMPTS;
    }

    private void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket client = s.accept();
                Thread t = new Thread(() -> handle(client), "mcp-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (s.isClosed()) return;
            }
        }
    }

    // ------------------------------------------------------------ HTTP

    private void handle(Socket client) {
        try (Socket c = client) {
            c.setSoTimeout(120_000);
            InputStream in = new BufferedInputStream(c.getInputStream());
            OutputStream out = c.getOutputStream();
            String headerBlock = readHeaderBlock(in);
            if (headerBlock == null) return;
            String[] lines = headerBlock.split("\r\n");
            String[] requestLine = lines[0].split(" ");
            if (requestLine.length < 2) {
                respond(out, 400, "Bad Request", errorJson(null, -32700,
                        "malformed request line"));
                return;
            }
            String method = requestLine[0];
            String path = requestLine[1];
            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim()
                                    .toLowerCase(java.util.Locale.US),
                            lines[i].substring(colon + 1).trim());
                }
            }
            // Read (drain) the body before any rejection: closing a
            // socket with unread request bytes turns the response
            // into a TCP reset on some stacks.
            int length = 0;
            try {
                length = Integer.parseInt(
                        headers.getOrDefault("content-length", "0"));
            } catch (NumberFormatException ignored) {}
            if (length < 0 || length > MAX_BODY_BYTES) {
                respond(out, 413, "Payload Too Large", errorJson(null,
                        -32600, "request body too large"));
                return;
            }
            if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n"
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            byte[] body = readFully(in, length);
            String cleanPath = path.split("\\?", 2)[0];
            if ("/pair".equals(cleanPath)) {
                handlePair(out, method, body, headers);
                return;
            }
            if (!"/mcp".equals(cleanPath)) {
                respond(out, 404, "Not Found", errorJson(null, -32601,
                        "not found: use POST /mcp"));
                return;
            }
            if (!authorized(headers.get("authorization"))) {
                respond(out, 401, "Unauthorized", errorJson(null, -32001,
                        "unauthorized: Bearer token required"));
                return;
            }
            lastAccessMs = System.currentTimeMillis();
            requestCount++;
            String ua = headers.get("user-agent");
            if (ua != null && !ua.isEmpty()) lastClient = ua;
            if (!"POST".equals(method)) {
                // No server-initiated SSE stream on this endpoint.
                respond(out, 405, "Method Not Allowed", errorJson(null,
                        -32601, "only POST is supported on /mcp"));
                return;
            }
            String text = new String(body, StandardCharsets.UTF_8);
            RpcResult result = dispatch(text);
            if (result.body == null) {
                respondEmpty(out, 202, "Accepted");
            } else {
                respond(out, 200, "OK", result.body,
                        result.sessionId);
            }
        } catch (Exception ignored) {
            // A broken client must never take the server down.
        }
    }

    /**
     * POST /pair {"code":"123456"} -> {"token":..., "urls":[...]}.
     * No Bearer auth here by design: the 6-digit code the user
     * reads off the screen is the credential, and it is single-use
     * with a 5-minute life and a 5-guess budget.
     */
    private void handlePair(OutputStream out, String method, byte[] body,
                            Map<String, String> headers)
            throws IOException {
        if (!"POST".equals(method)) {
            respond(out, 405, "Method Not Allowed", errorJson(null,
                    -32601, "only POST is supported on /pair"));
            return;
        }
        String code = null;
        try {
            Object parsed = new ProjectStore.JsonParser(
                    new String(body, StandardCharsets.UTF_8)).parse();
            Map<String, Object> map = McpJson.asMap(parsed);
            if (map != null) {
                Object value = map.get("code");
                if (value instanceof String) code = (String) value;
                else if (value instanceof Number) {
                    code = String.format(java.util.Locale.US, "%06d",
                            ((Number) value).intValue());
                }
            }
        } catch (Exception ignored) {
            // Malformed body counts as a wrong code below.
        }
        String issued = redeemPairingCode(code);
        if (issued == null || issued.isEmpty()) {
            respond(out, 401, "Unauthorized", errorJson(null, -32001,
                    "pairing failed: wrong or expired code"));
            return;
        }
        lastAccessMs = System.currentTimeMillis();
        requestCount++;
        String ua = headers.get("user-agent");
        if (ua != null && !ua.isEmpty()) lastClient = ua;
        List<String> urls = new ArrayList<>();
        UrlSupplier supplier = urlSupplier;
        if (supplier != null) {
            try {
                List<String> supplied = supplier.urls();
                if (supplied != null) urls.addAll(supplied);
            } catch (Exception ignored) {}
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", issued);
        result.put("urls", new ArrayList<Object>(urls));
        result.put("ports", new ArrayList<Object>(ports()));
        respond(out, 200, "OK", McpJson.write(result));
    }

    private boolean authorized(String authorization) {
        String expected = token;
        if (expected.isEmpty() || authorization == null) return false;
        String prefix = "Bearer ";
        if (!authorization.startsWith(prefix)) return false;
        String given = authorization.substring(prefix.length()).trim();
        return MessageDigest.isEqual(
                given.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private static String readHeaderBlock(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if (buf.size() > 64 * 1024) return null;
            // Track the \r\n\r\n terminator.
            if ((matched == 0 && b == '\r') || (matched == 1 && b == '\n')
                    || (matched == 2 && b == '\r')
                    || (matched == 3 && b == '\n')) {
                matched++;
                if (matched == 4) break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        if (buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readFully(InputStream in, int length)
            throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) break;
            off += n;
        }
        return data;
    }

    private void respond(OutputStream out, int code, String reason,
                         String json) throws IOException {
        respond(out, code, reason, json, null);
    }

    private void respond(OutputStream out, int code, String reason,
                         String json, String sessionId) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason)
                .append("\r\nContent-Type: application/json\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n");
        if (sessionId != null) {
            head.append("Mcp-Session-Id: ").append(sessionId).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private void respondEmpty(OutputStream out, int code, String reason)
            throws IOException {
        out.write(("HTTP/1.1 " + code + " " + reason
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // -------------------------------------------------------- JSON-RPC

    /**
     * One dispatched JSON-RPC payload: response body (null for a
     * notification, answered 202) plus the session id issued by
     * initialize, if any. Public so the relay client
     * (McpRelayClient) can forward requests through the exact same
     * dispatch path as the LAN HTTP endpoint.
     */
    public static final class RpcResult {
        public String body;
        public String sessionId;

        public RpcResult() {}

        public RpcResult(String body, String sessionId) {
            this.body = body;
            this.sessionId = sessionId;
        }
    }

    /**
     * One JSON-RPC payload in, response JSON out. Shared by the LAN
     * HTTP handler and the remote relay client, so both transports
     * expose the identical tool set. Thread-safe: concurrent calls
     * are fine (tool handlers serialise where they must).
     */
    public RpcResult dispatch(String text) {
        RpcResult out = new RpcResult();
        Object parsed;
        try {
            parsed = new ProjectStore.JsonParser(text).parse();
        } catch (Exception e) {
            out.body = errorJson(null, -32700, "parse error");
            return out;
        }
        if (parsed instanceof List) {
            List<Object> responses = new ArrayList<>();
            for (Object item : (List<?>) parsed) {
                Map<String, Object> msg = McpJson.asMap(item);
                if (msg == null) continue;
                Object response = dispatchOne(msg, out);
                if (response != null) responses.add(response);
            }
            out.body = responses.isEmpty() ? null : McpJson.write(responses);
            return out;
        }
        Map<String, Object> msg = McpJson.asMap(parsed);
        if (msg == null) {
            out.body = errorJson(null, -32600, "invalid request");
            return out;
        }
        Object response = dispatchOne(msg, out);
        out.body = response == null ? null : McpJson.write(response);
        return out;
    }

    private Object dispatchOne(Map<String, Object> msg, RpcResult out) {
        Object id = msg.get("id");
        boolean isNotification = !msg.containsKey("id");
        String method = McpJson.str(msg, "method", "");
        Map<String, Object> params = McpJson.asMap(msg.get("params"));
        if (params == null) params = new LinkedHashMap<>();
        try {
            switch (method) {
                case "initialize": {
                    Map<String, Object> clientInfo =
                            McpJson.asMap(params.get("clientInfo"));
                    if (clientInfo != null) {
                        String name = McpJson.str(clientInfo, "name", "");
                        if (!name.isEmpty()) lastClient = name;
                    }
                    out.sessionId = newSessionId();
                    String requested = McpJson.str(params,
                            "protocolVersion", PROTOCOL_VERSION);
                    String version = PROTOCOL_VERSION;
                    for (String known : KNOWN_VERSIONS) {
                        if (known.equals(requested)) version = known;
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("protocolVersion", version);
                    Map<String, Object> caps = new LinkedHashMap<>();
                    caps.put("tools", new LinkedHashMap<>());
                    result.put("capabilities", caps);
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("name", serverName);
                    info.put("version", serverVersion);
                    result.put("serverInfo", info);
                    result.put("instructions",
                            "utAIte WR-25 (singing recorder/editor/mixer) "
                            + "on the user's Android phone. Recording "
                            + "cannot be started remotely; ask the user "
                            + "to record, then edit/mix/export here.");
                    return resultMessage(id, result);
                }
                case "ping":
                    return isNotification ? null
                            : resultMessage(id, new LinkedHashMap<>());
                case "tools/list": {
                    List<Object> tools = new ArrayList<>();
                    for (Tool tool : handler.tools()) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("name", tool.name);
                        entry.put("description", tool.description);
                        entry.put("inputSchema",
                                new McpJson.Raw(tool.inputSchemaJson));
                        tools.add(entry);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("tools", tools);
                    return resultMessage(id, result);
                }
                case "tools/call": {
                    String name = McpJson.str(params, "name", "");
                    boolean known = false;
                    for (Tool tool : handler.tools()) {
                        if (tool.name.equals(name)) { known = true; break; }
                    }
                    if (!known) {
                        return errorMessage(id, -32602,
                                "unknown tool: " + name);
                    }
                    Map<String, Object> args =
                            McpJson.asMap(params.get("arguments"));
                    if (args == null) args = new LinkedHashMap<>();
                    try {
                        Object value = handler.callTool(name, args);
                        Map<String, Object> result = new LinkedHashMap<>();
                        List<Object> content = new ArrayList<>();
                        Map<String, Object> textBlock =
                                new LinkedHashMap<>();
                        textBlock.put("type", "text");
                        textBlock.put("text", value instanceof String
                                ? (String) value : McpJson.write(value));
                        content.add(textBlock);
                        result.put("content", content);
                        if (value instanceof Map) {
                            result.put("structuredContent", value);
                        }
                        result.put("isError", false);
                        return resultMessage(id, result);
                    } catch (Exception e) {
                        Map<String, Object> result = new LinkedHashMap<>();
                        List<Object> content = new ArrayList<>();
                        Map<String, Object> textBlock =
                                new LinkedHashMap<>();
                        textBlock.put("type", "text");
                        String message = e.getMessage();
                        textBlock.put("text", message == null
                                ? e.getClass().getSimpleName() : message);
                        content.add(textBlock);
                        result.put("content", content);
                        result.put("isError", true);
                        return resultMessage(id, result);
                    }
                }
                default:
                    if (isNotification) return null;
                    return errorMessage(id, -32601,
                            "method not found: " + method);
            }
        } catch (Exception e) {
            return errorMessage(id, -32603,
                    "internal error: " + e.getMessage());
        }
    }

    private static Map<String, Object> resultMessage(Object id,
                                                     Object result) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("id", id);
        msg.put("result", result);
        return msg;
    }

    private static Map<String, Object> errorMessage(Object id, int code,
                                                    String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("id", id);
        msg.put("error", error);
        return msg;
    }

    private static String errorJson(Object id, int code, String message) {
        return McpJson.write(errorMessage(id, code, message));
    }

    private static String newSessionId() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Random access token (32 hex chars) for first enable / rotation. */
    public static String newToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
