package com.mct.waverec;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Remote MCP relay client: keeps one outbound WebSocket to the
 * relay (Cloudflare Worker) so MCP clients anywhere on the
 * internet can reach this phone without port forwarding, a LAN, or
 * an account. Pure Java (no Android APIs, no external libraries):
 * the RFC 6455 client below is the minimum needed for text frames,
 * ping/pong and close, over wss (SSLSocket with endpoint
 * identification) or plain ws (tests / local relays).
 *
 * Fixed protocol shared with the relay implementation:
 *   phone  -> GET /phone/<connectionId>   (WebSocket upgrade,
 *             Authorization: Bearer <token>)
 *   relay  -> {"type":"request","requestId":"...","body":"<JSON-RPC>",
 *              "client":"<user agent>"}
 *   phone  -> {"type":"response","requestId":"...","status":200,
 *              "body":"<response JSON or null>","sessionId":"<opt>"}
 * Notifications (no JSON-RPC response) answer status 202, body null.
 * Client-facing URL: <base>/mcp/<connectionId>/<token> (token in
 * the URL is the primary form); <base>/mcp/<connectionId> with an
 * Authorization header is the alternative.
 *
 * Duplicate connections are last-wins: the relay closes the older
 * socket with code 4001. On 4001 this client stops for good (no
 * reconnect fight over the same URL) and reports why; the user
 * re-enables remote connection or regenerates the URL to resume.
 *
 * The relay answers an unregistered id, a token mismatch and a
 * malformed credential all with a uniform HTTP 404 on the upgrade
 * (enumeration resistance), so 404 here means "auth failure". A
 * fresh registration can race briefly (e.g. right after URL
 * regeneration), so auth failures retry a few times with backoff
 * and then stop instead of reconnecting forever. 401/403 are
 * treated the same way, defensively.
 */
public final class McpRelayClient {

    /**
     * Relay base URL. The single place this is defined; everything
     * (phone WebSocket, client URLs, prompts) derives from it.
     */
    public static final String RELAY_BASE_URL =
            "https://utaite.mct-official.com";

    /** Close code the relay uses when a newer connection wins. */
    public static final int CLOSE_REPLACED = 4001;

    private static final String WS_GUID =
            "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    /** Cap one reassembled message (handoff import is base64). */
    private static final int MAX_MESSAGE_BYTES = 96 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int HANDSHAKE_TIMEOUT_MS = 15_000;
    private static final long DEFAULT_PING_INTERVAL_MS = 30_000;
    private static final long[] DEFAULT_BACKOFF_MS =
            {1_000, 2_000, 5_000, 10_000, 30_000, 60_000};
    /** Auth-failure (404) attempts before giving up for good. */
    private static final int DEFAULT_MAX_AUTH_FAILURES = 5;
    /** A session at least this long resets the backoff ladder. */
    private static final long STABLE_SESSION_MS = 10_000;

    public enum State {
        /** First connection attempt in flight. */
        CONNECTING,
        /** WebSocket up; requests can arrive. */
        CONNECTED,
        /** Down, waiting / retrying with backoff. */
        RECONNECTING,
        /** Stopped: disabled, replaced (4001) or auth rejected. */
        DISCONNECTED
    }

    /** Runs one JSON-RPC payload; called on a worker thread. */
    public interface Dispatcher {
        McpServer.RpcResult dispatch(String body, String client)
                throws Exception;
    }

    /** State changes; called on client threads, never the UI. */
    public interface Listener {
        void onStateChanged(State state, String reason);
    }

    // ----------------------------------------------------- identity

    /** Random connection id: 32 lowercase hex chars. */
    public static String newConnectionId() {
        return randomHex(16);
    }

    /** Random relay token: 48 lowercase hex chars. */
    public static String newRemoteToken() {
        return randomHex(24);
    }

    private static String randomHex(int bytes) {
        byte[] raw = new byte[bytes];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : raw) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    public static boolean isValidConnectionId(String id) {
        return isHex(id, 32);
    }

    public static boolean isValidRemoteToken(String token) {
        return isHex(token, 48);
    }

    private static boolean isHex(String value, int length) {
        if (value == null || value.length() != length) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /** Primary client URL, token included: paste-and-go. */
    public static String clientUrl(String connectionId, String token) {
        return clientUrl(RELAY_BASE_URL, connectionId, token);
    }

    public static String clientUrl(String baseUrl, String connectionId,
                                   String token) {
        return trimSlash(baseUrl) + "/mcp/" + connectionId + "/" + token;
    }

    /** Header-auth client URL (Authorization: Bearer <token>). */
    public static String clientHeaderUrl(String connectionId) {
        return clientHeaderUrl(RELAY_BASE_URL, connectionId);
    }

    public static String clientHeaderUrl(String baseUrl,
                                         String connectionId) {
        return trimSlash(baseUrl) + "/mcp/" + connectionId;
    }

    private static String trimSlash(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    // -------------------------------------------------------- state

    private final String baseUrl;
    private final String connectionId;
    private final String token;
    private final String userAgent;
    private final Dispatcher dispatcher;
    private final Listener listener;
    private final long pingIntervalMs;
    private final long[] backoffMs;
    private final int maxAuthFailures;
    private volatile ExecutorService workers;

    private volatile State state = State.DISCONNECTED;
    private volatile String reason = "";
    private volatile long lastRequestMs = 0;
    private volatile int requestCount = 0;
    private volatile String lastClient = "";
    private volatile boolean stopped = false;
    private volatile boolean terminal = false;
    private volatile Thread managerThread;
    private volatile Session session;
    /** Set by connectOnce once the upgrade succeeds. */
    private volatile boolean sessionHandshaken = false;

    public McpRelayClient(String baseUrl, String connectionId,
                          String token, String userAgent,
                          Dispatcher dispatcher, Listener listener) {
        this(baseUrl, connectionId, token, userAgent, dispatcher,
                listener, DEFAULT_PING_INTERVAL_MS, DEFAULT_BACKOFF_MS,
                DEFAULT_MAX_AUTH_FAILURES);
    }

    /**
     * Tunable variant (tests use short ping / backoff and few auth
     * retries; production uses the defaults above).
     */
    public McpRelayClient(String baseUrl, String connectionId, String token,
                   String userAgent, Dispatcher dispatcher,
                   Listener listener, long pingIntervalMs,
                   long[] backoffMs, int maxAuthFailures) {
        if (!isValidConnectionId(connectionId)) {
            throw new IllegalArgumentException(
                    "connection id must be 32 hex chars");
        }
        if (!isValidRemoteToken(token)) {
            throw new IllegalArgumentException(
                    "relay token must be 48 hex chars");
        }
        this.baseUrl = trimSlash(baseUrl);
        this.connectionId = connectionId;
        this.token = token;
        this.userAgent = userAgent == null || userAgent.isEmpty()
                ? "utAIte-WR-25 MCP relay" : userAgent;
        this.dispatcher = dispatcher;
        this.listener = listener;
        this.pingIntervalMs = Math.max(50, pingIntervalMs);
        this.backoffMs = backoffMs == null || backoffMs.length == 0
                ? DEFAULT_BACKOFF_MS : backoffMs.clone();
        this.maxAuthFailures = Math.max(1, maxAuthFailures);
        this.workers = newWorkerPool();
    }

    /** Bounded pool: parallel tool calls, capped for the phone. */
    private static ExecutorService newWorkerPool() {
        return Executors.newFixedThreadPool(8, runnable -> {
            Thread t = new Thread(runnable, "mcp-relay-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public State state() { return state; }
    /** Japanese reason for the current state ("" when connected). */
    public String reason() { return reason; }
    public long lastRequestMs() { return lastRequestMs; }
    public int requestCount() { return requestCount; }
    public String lastClient() { return lastClient; }
    public String connectionId() { return connectionId; }
    /** Manager thread alive and not terminally stopped. */
    public boolean isActive() {
        Thread t = managerThread;
        return t != null && t.isAlive() && !terminal;
    }
    public boolean isTerminal() { return terminal; }

    private void setState(State next, String nextReason) {
        state = next;
        reason = nextReason == null ? "" : nextReason;
        Listener l = listener;
        if (l != null) {
            try {
                l.onStateChanged(next, reason);
            } catch (Exception ignored) {}
        }
    }

    // ----------------------------------------------------- lifecycle

    /** Start connecting (idempotent while active). */
    public synchronized void start() {
        if (managerThread != null && managerThread.isAlive()) return;
        stopped = false;
        terminal = false;
        if (workers.isShutdown()) workers = newWorkerPool();
        Thread t = new Thread(this::runLoop, "mcp-relay");
        t.setDaemon(true);
        managerThread = t;
        t.start();
    }

    /**
     * Stop for good on this instance (disable / URL regeneration
     * creates a fresh client). A terminal reason (4001 / auth) is
     * preserved so the settings screen keeps explaining itself.
     */
    public void stop() {
        stopped = true;
        Session s = session;
        if (s != null) s.closeQuietly();
        Thread t = managerThread;
        if (t != null) t.interrupt();
        workers.shutdown();
        if (!terminal) {
            setState(State.DISCONNECTED, "");
        }
    }

    private void runLoop() {
        int attempt = 0;       // backoff ladder position
        int authFailures = 0;  // consecutive 404/401/403 upgrades
        boolean firstAttempt = true;
        while (!stopped && !terminal) {
            setState(firstAttempt ? State.CONNECTING
                            : State.RECONNECTING,
                    firstAttempt ? "" : reason);
            firstAttempt = false;
            long sessionStart = System.currentTimeMillis();
            sessionHandshaken = false;
            boolean handshaken = false;
            try {
                SessionEnd end = connectOnce(() -> {
                    // Handshake succeeded.
                });
                handshaken = end.handshaken;
                if (stopped) break;
                if (end.closeCode == CLOSE_REPLACED) {
                    terminal = true;
                    setState(State.DISCONNECTED,
                            "別の接続が優先されたため停止しました"
                            + "（同じ接続URLで新しい接続が始まりました）。"
                            + "再開するにはリモート接続を入れ直すか、"
                            + "接続URLを再生成してください");
                    break;
                }
                String why = end.reason;
                if (why == null || why.isEmpty()) {
                    why = end.closeCode > 0
                            ? "リレーから切断されました（コード "
                                    + end.closeCode + "）"
                            : "リレーとの接続が閉じられました";
                }
                setState(State.RECONNECTING, why);
            } catch (HandshakeException e) {
                if (stopped) break;
                if (e.isAuthFailure()) {
                    authFailures++;
                    if (authFailures >= maxAuthFailures) {
                        terminal = true;
                        setState(State.DISCONNECTED,
                                "接続ID／トークンがリレーに受け付け"
                                + "られませんでした（HTTP "
                                + e.status + "）。接続URLを再生成するか、"
                                + "リモート接続を入れ直してください");
                        break;
                    }
                    setState(State.RECONNECTING,
                            "認証に失敗しました（HTTP " + e.status
                            + "）。再試行中（" + authFailures + "/"
                            + maxAuthFailures + "）");
                    if (!sleepBackoff(authFailures - 1)) break;
                    continue;
                }
                setState(State.RECONNECTING,
                        "リレーに接続できません（HTTP " + e.status + "）");
            } catch (Exception e) {
                if (stopped) break;
                handshaken = sessionHandshaken;
                setState(State.RECONNECTING,
                        "リレーに接続できません（" + describe(e) + "）");
            }
            if (handshaken) {
                authFailures = 0;
                long lived = System.currentTimeMillis() - sessionStart;
                if (lived >= STABLE_SESSION_MS) {
                    attempt = 0;
                } else {
                    attempt++;
                }
            }
            if (!sleepBackoff(attempt)) break;
            if (!handshaken) attempt++;
        }
        if (!terminal && stopped) {
            setState(State.DISCONNECTED, "");
        }
    }

    /** Sleep one backoff step with ±20% jitter; false if stopped. */
    private boolean sleepBackoff(int ladderIndex) {
        long base = backoffMs[Math.min(
                Math.max(0, ladderIndex), backoffMs.length - 1)];
        long jitter = (long) (base * 0.2
                * (ThreadLocalRandom.current().nextDouble() * 2 - 1));
        try {
            Thread.sleep(Math.max(10, base + jitter));
        } catch (InterruptedException e) {
            return !stopped && !terminal;
        }
        return !stopped && !terminal;
    }

    private static String describe(Throwable e) {
        String name = e.getClass().getSimpleName();
        String message = e.getMessage();
        if (e instanceof java.net.UnknownHostException) {
            return "名前解決に失敗: " + message;
        }
        if (e instanceof java.net.ConnectException) {
            return "接続を拒否されました: " + message;
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return "タイムアウト: " + message;
        }
        return name + (message == null || message.isEmpty()
                ? "" : ": " + message);
    }

    private static final class HandshakeException extends IOException {
        final int status;
        HandshakeException(int status, String message) {
            super(message);
            this.status = status;
        }
        boolean isAuthFailure() {
            // The relay returns a uniform 404 for unregistered id /
            // token mismatch / malformed credential.
            return status == 404 || status == 401 || status == 403;
        }
    }

    private static final class SessionEnd {
        boolean handshaken;
        int closeCode = -1;
        String reason = "";
    }

    // ---------------------------------------------------- connection

    private SessionEnd connectOnce(Runnable onHandshake)
            throws IOException {
        URI uri = URI.create(baseUrl);
        String scheme = uri.getScheme() == null ? "https"
                : uri.getScheme().toLowerCase(java.util.Locale.US);
        boolean tls = "https".equals(scheme) || "wss".equals(scheme);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            throw new IOException("リレーURLが不正です: " + baseUrl);
        }
        int port = uri.getPort() >= 0 ? uri.getPort() : (tls ? 443 : 80);
        String prefix = uri.getPath() == null ? "" : uri.getPath();
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        String path = prefix + "/phone/" + connectionId;

        Socket socket = openSocket(host, port, tls);
        SessionEnd end = new SessionEnd();
        Session current = null;
        try {
            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            OutputStream out = socket.getOutputStream();
            InputStream rawIn = socket.getInputStream();
            String key = Base64.getEncoder().encodeToString(
                    randomBytes(16));
            StringBuilder request = new StringBuilder();
            request.append("GET ").append(path).append(" HTTP/1.1\r\n");
            request.append("Host: ").append(hostHeader(host, port, tls))
                    .append("\r\n");
            request.append("Upgrade: websocket\r\n");
            request.append("Connection: Upgrade\r\n");
            request.append("Sec-WebSocket-Key: ").append(key)
                    .append("\r\n");
            request.append("Sec-WebSocket-Version: 13\r\n");
            request.append("Authorization: Bearer ").append(token)
                    .append("\r\n");
            request.append("User-Agent: ").append(userAgent)
                    .append("\r\n\r\n");
            out.write(request.toString()
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
            Map<String, String> headers = new LinkedHashMap<>();
            int status = readHandshakeResponse(rawIn, headers);
            if (status != 101) {
                throw new HandshakeException(status,
                        "upgrade rejected: HTTP " + status);
            }
            String expectedAccept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest(
                            (key + WS_GUID)
                                    .getBytes(StandardCharsets.UTF_8)));
            String accept = headers.get("sec-websocket-accept");
            if (accept == null || !expectedAccept.equals(accept.trim())) {
                throw new IOException(
                        "Sec-WebSocket-Accept が一致しません");
            }
            socket.setSoTimeout(0);
            current = new Session(socket, out);
            session = current;
            end.handshaken = true;
            sessionHandshaken = true;
            setState(State.CONNECTED, "");
            onHandshake.run();
            current.startKeepalive();
            readLoop(current, new BufferedInputStream(rawIn), end);
            if (current.endReason != null && !current.endReason.isEmpty()) {
                end.reason = current.endReason;
            }
            return end;
        } catch (IOException e) {
            if (current != null && current.endReason != null
                    && !current.endReason.isEmpty() && !stopped) {
                // Watchdog / local close with a known reason: report
                // it as a clean session end so the loop reconnects
                // with that explanation instead of a socket error.
                end.handshaken = true;
                end.reason = current.endReason;
                return end;
            }
            throw e;
        } catch (Exception e) {
            throw new IOException(describe(e), e);
        } finally {
            if (current != null) current.closeQuietly();
            try { socket.close(); } catch (IOException ignored) {}
            if (session == current) session = null;
        }
    }

    private Socket openSocket(String host, int port, boolean tls)
            throws IOException {
        Socket plain = new Socket();
        plain.setTcpNoDelay(true);
        plain.connect(new InetSocketAddress(host, port),
                CONNECT_TIMEOUT_MS);
        if (!tls) return plain;
        SSLSocketFactory factory =
                (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(
                plain, host, port, true);
        SSLParameters params = ssl.getSSLParameters();
        // Hostname verification against the certificate.
        params.setEndpointIdentificationAlgorithm("HTTPS");
        try {
            List<javax.net.ssl.SNIServerName> names = new ArrayList<>();
            names.add(new SNIHostName(host));
            params.setServerNames(names);
        } catch (Exception ignored) {
            // IP-literal host: endpoint identification still applies.
        }
        ssl.setSSLParameters(params);
        ssl.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
        ssl.startHandshake();
        return ssl;
    }

    private static String hostHeader(String host, int port, boolean tls) {
        String shown = host.contains(":") ? "[" + host + "]" : host;
        boolean standard = tls ? port == 443 : port == 80;
        return standard ? shown : shown + ":" + port;
    }

    private static byte[] randomBytes(int count) {
        byte[] raw = new byte[count];
        new SecureRandom().nextBytes(raw);
        return raw;
    }

    /** Read the upgrade response head; returns the HTTP status. */
    private static int readHandshakeResponse(
            InputStream in, Map<String, String> headers)
            throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if (buf.size() > 64 * 1024) {
                throw new IOException("ハンドシェイク応答が大きすぎます");
            }
            if ((matched == 0 && b == '\r') || (matched == 1 && b == '\n')
                    || (matched == 2 && b == '\r')
                    || (matched == 3 && b == '\n')) {
                matched++;
                if (matched == 4) break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
        }
        if (buf.size() == 0) {
            throw new EOFException("リレーが応答せずに切断しました");
        }
        String[] lines = new String(buf.toByteArray(),
                StandardCharsets.UTF_8).split("\r\n");
        String[] statusLine = lines[0].split(" ");
        if (statusLine.length < 2) {
            throw new IOException("ハンドシェイク応答が不正です");
        }
        int status;
        try {
            status = Integer.parseInt(statusLine[1]);
        } catch (NumberFormatException e) {
            throw new IOException("ハンドシェイク応答が不正です");
        }
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.put(lines[i].substring(0, colon).trim()
                                .toLowerCase(java.util.Locale.US),
                        lines[i].substring(colon + 1).trim());
            }
        }
        return status;
    }

    // -------------------------------------------------------- frames

    private final class Session {
        final Socket socket;
        final OutputStream out;
        final Object writeLock = new Object();
        volatile boolean closed = false;
        volatile boolean closeSent = false;
        volatile long lastFrameMs = System.currentTimeMillis();
        volatile String endReason = null;

        Session(Socket socket, OutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        void startKeepalive() {
            Thread t = new Thread(() -> {
                while (!closed && !stopped) {
                    try {
                        Thread.sleep(pingIntervalMs);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (closed || stopped) return;
                    long silent = System.currentTimeMillis()
                            - lastFrameMs;
                    if (silent > pingIntervalMs * 2 + 15_000) {
                        endReason = "リレーから応答がありません"
                                + "（タイムアウト）";
                        closeQuietly();
                        return;
                    }
                    try {
                        sendFrame(0x9, new byte[0]);
                    } catch (IOException e) {
                        closeQuietly();
                        return;
                    }
                }
            }, "mcp-relay-ping");
            t.setDaemon(true);
            t.start();
        }

        /** Client frames are always masked (RFC 6455 §5.3). */
        void sendFrame(int opcode, byte[] payload) throws IOException {
            synchronized (writeLock) {
                ByteArrayOutputStream frame = new ByteArrayOutputStream(
                        payload.length + 14);
                frame.write(0x80 | opcode);
                int length = payload.length;
                if (length < 126) {
                    frame.write(0x80 | length);
                } else if (length <= 0xFFFF) {
                    frame.write(0x80 | 126);
                    frame.write((length >> 8) & 0xff);
                    frame.write(length & 0xff);
                } else {
                    frame.write(0x80 | 127);
                    long wide = length;
                    for (int i = 7; i >= 0; i--) {
                        frame.write((int) ((wide >> (8 * i)) & 0xff));
                    }
                }
                byte[] mask = randomBytes(4);
                frame.write(mask);
                for (int i = 0; i < payload.length; i++) {
                    frame.write(payload[i] ^ mask[i % 4]);
                }
                out.write(frame.toByteArray());
                out.flush();
            }
        }

        void sendText(String text) throws IOException {
            sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
        }

        void sendClose(int code) {
            if (closeSent) return;
            closeSent = true;
            try {
                sendFrame(0x8, new byte[]{
                        (byte) ((code >> 8) & 0xff),
                        (byte) (code & 0xff)});
            } catch (IOException ignored) {}
        }

        void closeQuietly() {
            closed = true;
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void readLoop(Session current, InputStream in,
                          SessionEnd end) throws IOException {
        ByteArrayOutputStream fragmented = null;
        int fragmentedOpcode = -1;
        while (!stopped && !current.closed) {
            int b0 = in.read();
            if (b0 < 0) {
                if (current.endReason == null) {
                    current.endReason = "リレーとの接続が閉じられました";
                }
                return;
            }
            int b1 = readByte(in);
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0f;
            boolean masked = (b1 & 0x80) != 0;
            long length = b1 & 0x7f;
            if (length == 126) {
                length = (readByte(in) << 8) | readByte(in);
            } else if (length == 127) {
                length = 0;
                for (int i = 0; i < 8; i++) {
                    length = (length << 8) | readByte(in);
                }
            }
            if (length < 0 || length > MAX_MESSAGE_BYTES) {
                throw new IOException("フレームが大きすぎます");
            }
            byte[] mask = masked ? readFully(in, 4) : null;
            byte[] payload = readFully(in, (int) length);
            if (mask != null) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i % 4];
                }
            }
            current.lastFrameMs = System.currentTimeMillis();
            switch (opcode) {
                case 0x9: // ping -> pong, same payload
                    if (payload.length > 125) {
                        throw new IOException("pingが大きすぎます");
                    }
                    current.sendFrame(0xA, payload);
                    break;
                case 0xA: // pong: keepalive proof, nothing to do
                    break;
                case 0x8: { // close
                    int code = payload.length >= 2
                            ? ((payload[0] & 0xff) << 8)
                                    | (payload[1] & 0xff)
                            : 1005;
                    String text = payload.length > 2
                            ? new String(payload, 2, payload.length - 2,
                                    StandardCharsets.UTF_8)
                            : "";
                    end.closeCode = code;
                    if (code != CLOSE_REPLACED && !text.isEmpty()) {
                        end.reason = "リレーから切断されました（コード "
                                + code + ": " + text + "）";
                    }
                    current.sendClose(code == 1005 ? 1000 : code);
                    return;
                }
                case 0x1:
                case 0x2:
                    if (fin) {
                        onMessage(current, opcode, payload);
                    } else {
                        fragmented = new ByteArrayOutputStream();
                        fragmented.write(payload);
                        fragmentedOpcode = opcode;
                    }
                    break;
                case 0x0: // continuation
                    if (fragmented == null) {
                        throw new IOException(
                                "断片フレームの順序が不正です");
                    }
                    fragmented.write(payload);
                    if (fragmented.size() > MAX_MESSAGE_BYTES) {
                        throw new IOException("メッセージが大きすぎます");
                    }
                    if (fin) {
                        onMessage(current, fragmentedOpcode,
                                fragmented.toByteArray());
                        fragmented = null;
                        fragmentedOpcode = -1;
                    }
                    break;
                default:
                    throw new IOException(
                            "未知のフレーム種別です: " + opcode);
            }
        }
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("フレームの途中で切断されました");
        return b;
    }

    private static byte[] readFully(InputStream in, int length)
            throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) {
                throw new EOFException("フレームの途中で切断されました");
            }
            off += n;
        }
        return data;
    }

    // ------------------------------------------------------ messages

    private void onMessage(Session current, int opcode, byte[] payload) {
        if (opcode != 0x1) return; // protocol is text JSON only
        String text = new String(payload, StandardCharsets.UTF_8);
        Map<String, Object> envelope;
        try {
            envelope = McpJson.asMap(
                    new ProjectStore.JsonParser(text).parse());
        } catch (Exception e) {
            return; // unparseable: nothing to answer to
        }
        if (envelope == null
                || !"request".equals(McpJson.str(envelope, "type", ""))) {
            return;
        }
        Object requestId = envelope.get("requestId");
        if (requestId == null) return;
        Object bodyValue = envelope.get("body");
        String client = McpJson.str(envelope, "client", "");
        lastRequestMs = System.currentTimeMillis();
        requestCount++;
        if (!client.isEmpty()) lastClient = client;
        if (!(bodyValue instanceof String)) {
            sendResponse(current, requestId, 400, null, null);
            return;
        }
        String body = (String) bodyValue;
        // Concurrent requests are expected (parallel tool calls);
        // requestId is the correlation key, order does not matter.
        try {
            workers.execute(() -> {
                int status;
                String responseBody;
                String sessionId = null;
                try {
                    McpServer.RpcResult result =
                            dispatcher.dispatch(body, client);
                    if (result == null) {
                        status = 500;
                        responseBody = internalErrorJson(
                                "dispatcher returned null");
                    } else if (result.body == null) {
                        status = 202;
                        responseBody = null;
                        sessionId = result.sessionId;
                    } else {
                        status = 200;
                        responseBody = result.body;
                        sessionId = result.sessionId;
                    }
                } catch (Exception e) {
                    status = 500;
                    responseBody = internalErrorJson(describe(e));
                }
                sendResponse(current, requestId, status, responseBody,
                        sessionId);
            });
        } catch (Exception e) {
            // Pool shut down mid-stop: the socket is going away too.
        }
    }

    private void sendResponse(Session current, Object requestId,
                              int status, String body, String sessionId) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("type", "response");
        response.put("requestId", requestId);
        response.put("status", status);
        response.put("body", body);
        if (sessionId != null && !sessionId.isEmpty()) {
            response.put("sessionId", sessionId);
        }
        try {
            current.sendText(McpJson.write(response));
        } catch (IOException ignored) {
            // Socket died while dispatching; reconnect handles it.
            current.closeQuietly();
        }
    }

    private static String internalErrorJson(String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", -32603);
        error.put("message", "internal error: " + message);
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("id", null);
        msg.put("error", error);
        return McpJson.write(msg);
    }
}
