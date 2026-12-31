import com.mct.waverec.McpJson;
import com.mct.waverec.McpRelayClient;
import com.mct.waverec.McpServer;
import com.mct.waverec.McpTools;
import com.mct.waverec.Mixer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remote relay client checks against a mock relay.
 *
 * The mock is a minimal RFC 6455 WebSocket server in Python,
 * launched as a subprocess. This VM blackholes Java's default
 * IPv6-mapped loopback sockets (connect succeeds, data never
 * arrives; verified against a Python listener, and the reason
 * McpTest uses curl), so tests/run.sh runs this class with
 * -Djava.net.preferIPv4Stack=true and the round-trip below is
 * real TCP between the Java client and the Python mock. Scenarios: handshake auth header/path,
 * request/response correlation through the real McpServer
 * dispatch (14 tools, initialize session id, notification 202),
 * fragmented frames with interleaved ping, ping/pong both ways,
 * 64-bit frame lengths, concurrent requests, drop + reconnect,
 * close 4001 (replaced: stop, no reconnect fight), uniform-404
 * auth failure (few retries, then stop), 404-then-success race
 * recovery, and wss rejecting an untrusted certificate.
 */
public class McpRelayTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static final String ID =
            "0123456789abcdef0123456789abcdef";
    private static final String TOKEN =
            "0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final long[] FAST_BACKOFF = {100, 200, 400, 800};

    // ------------------------------------------------------ mock relay

    private static final String MOCK_PY = """
            import base64, hashlib, json, socket, ssl, sys, threading

            MODE = sys.argv[1]
            EXPECT_ID = sys.argv[2]
            EXPECT_TOKEN = sys.argv[3]
            GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11'
            lock = threading.Lock()

            def emit(line):
                with lock:
                    print(line, flush=True)

            def recv_exact(conn, n):
                data = b''
                while len(data) < n:
                    chunk = conn.recv(n - len(data))
                    if not chunk:
                        raise EOFError('eof')
                    data += chunk
                return data

            def read_headers(conn):
                buf = b''
                while b'\\r\\n\\r\\n' not in buf:
                    chunk = conn.recv(1)
                    if not chunk:
                        raise EOFError('eof in headers')
                    buf += chunk
                    if len(buf) > 65536:
                        raise ValueError('headers too large')
                lines = buf.decode('utf-8').split('\\r\\n')
                method, path = lines[0].split(' ')[0], lines[0].split(' ')[1]
                headers = {}
                for line in lines[1:]:
                    if ':' in line:
                        k, v = line.split(':', 1)
                        headers[k.strip().lower()] = v.strip()
                return method, path, headers

            def respond(conn, status, extra=''):
                conn.sendall(('HTTP/1.1 %d X\\r\\nContent-Length: 0\\r\\n'
                              'Connection: close\\r\\n%s\\r\\n'
                              % (status, extra)).encode())

            def handshake(conn):
                method, path, headers = read_headers(conn)
                auth_ok = headers.get('authorization') == \\
                    'Bearer ' + EXPECT_TOKEN
                path_ok = path == '/phone/' + EXPECT_ID
                emit('HANDSHAKE path=%s auth=%s upgrade=%s' % (
                    path, 'ok' if auth_ok else 'bad',
                    headers.get('upgrade', '')))
                accept = base64.b64encode(hashlib.sha1(
                    (headers['sec-websocket-key'] + GUID)
                    .encode()).digest()).decode()
                conn.sendall(('HTTP/1.1 101 Switching Protocols\\r\\n'
                              'Upgrade: websocket\\r\\n'
                              'Connection: Upgrade\\r\\n'
                              'Sec-WebSocket-Accept: %s\\r\\n\\r\\n'
                              % accept).encode())
                return auth_ok and path_ok

            def send_frame(conn, opcode, payload, fin=True):
                if isinstance(payload, str):
                    payload = payload.encode()
                head = bytes([(0x80 if fin else 0) | opcode])
                n = len(payload)
                if n < 126:
                    head += bytes([n])
                elif n <= 0xFFFF:
                    head += bytes([126]) + n.to_bytes(2, 'big')
                else:
                    head += bytes([127]) + n.to_bytes(8, 'big')
                conn.sendall(head + payload)

            def read_frame(conn):
                b0, b1 = recv_exact(conn, 2)
                fin = bool(b0 & 0x80)
                opcode = b0 & 0x0F
                masked = bool(b1 & 0x80)
                length = b1 & 0x7F
                if length == 126:
                    length = int.from_bytes(recv_exact(conn, 2), 'big')
                elif length == 127:
                    length = int.from_bytes(recv_exact(conn, 8), 'big')
                mask = recv_exact(conn, 4) if masked else None
                payload = recv_exact(conn, length) if length else b''
                if mask:
                    payload = bytes(c ^ mask[i % 4]
                                    for i, c in enumerate(payload))
                return fin, opcode, masked, payload

            def send_request(conn, rid, body):
                send_frame(conn, 0x1, json.dumps({
                    'type': 'request', 'requestId': rid,
                    'body': body, 'client': 'MockRelay/1.0'}))

            def read_response(conn, want_id, stats):
                while True:
                    fin, opcode, masked, payload = read_frame(conn)
                    if opcode == 0x9:
                        stats['client_pings'] += 1
                        send_frame(conn, 0xA, payload)
                    elif opcode == 0xA:
                        stats['pongs'].append(payload)
                    elif opcode == 0x1:
                        msg = json.loads(payload.decode())
                        if msg.get('requestId') == want_id:
                            return msg, masked, len(payload)
                    elif opcode == 0x8:
                        raise EOFError('close frame')

            def rpc(rid, method, params=None):
                msg = {'jsonrpc': '2.0', 'method': method}
                if rid is not None:
                    msg['id'] = rid
                if params is not None:
                    msg['params'] = params
                return json.dumps(msg)

            def new_stats():
                return {'client_pings': 0, 'pongs': []}

            def mode_serve(listener):
                conn, _ = listener.accept()
                handshake(conn)
                stats = new_stats()
                # server ping -> client pong (masked, same payload)
                send_frame(conn, 0x9, b'hb1')
                while True:
                    fin, opcode, masked, payload = read_frame(conn)
                    if opcode == 0xA:
                        emit('PONG %s masked=%d' % (
                            payload.decode(), 1 if masked else 0))
                        break
                    if opcode == 0x9:
                        stats['client_pings'] += 1
                        send_frame(conn, 0xA, payload)
                # fragmented request with interleaved ping
                envelope = json.dumps({
                    'type': 'request', 'requestId': 'req-1',
                    'body': rpc(1, 'tools/list'),
                    'client': 'MockRelay/1.0'}).encode()
                half = len(envelope) // 2
                send_frame(conn, 0x1, envelope[:half], fin=False)
                send_frame(conn, 0x9, b'hb2')
                send_frame(conn, 0x0, envelope[half:], fin=True)
                resp, masked, _ = read_response(conn, 'req-1', stats)
                tools = json.loads(resp['body'])['result']['tools']
                emit('RESP1 status=%s tools=%d masked=%d pong2=%d' % (
                    resp['status'], len(tools), 1 if masked else 0,
                    1 if b'hb2' in stats['pongs'] else 0))
                # initialize -> session id carried in the envelope
                send_request(conn, 'req-2', rpc(2, 'initialize', {
                    'protocolVersion': '2025-03-26', 'capabilities': {},
                    'clientInfo': {'name': 'MockRelay',
                                   'version': '1.0'}}))
                resp, masked, _ = read_response(conn, 'req-2', stats)
                emit('RESP2 status=%s session=%d' % (
                    resp['status'], 1 if resp.get('sessionId') else 0))
                # notification -> 202, body null
                send_request(conn, 'req-3',
                             rpc(None, 'notifications/initialized'))
                resp, masked, _ = read_response(conn, 'req-3', stats)
                emit('RESP3 status=%s bodynull=%d' % (
                    resp['status'], 1 if resp.get('body') is None else 0))
                # big response -> client must use 64-bit length
                send_request(conn, 'req-6', rpc(6, 'tools/call', {
                    'name': 'get_status', 'arguments': {'big': True}}))
                resp, masked, frame_len = read_response(
                    conn, 'req-6', stats)
                emit('RESP6 status=%s big=%d' % (
                    resp['status'], 1 if frame_len > 65535 else 0))
                # client keepalive ping (short interval in tests)
                conn.settimeout(5)
                while stats['client_pings'] == 0:
                    fin, opcode, masked, payload = read_frame(conn)
                    if opcode == 0x9:
                        stats['client_pings'] += 1
                        send_frame(conn, 0xA, payload)
                emit('CLIENT_PING ok')
                emit('SERVE_DONE')
                drain(conn)

            def drain(conn):
                try:
                    conn.settimeout(30)
                    while True:
                        read_frame(conn)
                except Exception:
                    pass

            def mode_concurrency(listener):
                conn, _ = listener.accept()
                handshake(conn)
                stats = new_stats()
                send_request(conn, 'req-slow', rpc(101, 'ping'))
                send_request(conn, 'req-fast', rpc(102, 'ping'))
                order = []
                while len(order) < 2:
                    fin, opcode, masked, payload = read_frame(conn)
                    if opcode == 0x9:
                        send_frame(conn, 0xA, payload)
                    elif opcode == 0x1:
                        order.append(json.loads(payload.decode())
                                     ['requestId'])
                emit('ORDER ' + ','.join(order))
                drain(conn)

            def mode_drop(listener):
                conn, _ = listener.accept()
                handshake(conn)
                stats = new_stats()
                send_request(conn, 'req-a', rpc(1, 'ping'))
                resp, masked, _ = read_response(conn, 'req-a', stats)
                emit('RESPA status=%s' % resp['status'])
                conn.close()  # abrupt drop, no close frame
                conn2, _ = listener.accept()
                handshake(conn2)
                send_request(conn2, 'req-b', rpc(2, 'ping'))
                resp, masked, _ = read_response(conn2, 'req-b', stats)
                emit('RECONNECTED status=%s' % resp['status'])
                drain(conn2)

            def mode_replaced(listener):
                while True:
                    conn, _ = listener.accept()
                    try:
                        handshake(conn)
                        send_frame(conn, 0x8, (4001).to_bytes(2, 'big'))
                    except Exception:
                        pass
                    conn.close()

            def mode_auth(listener, fail_first):
                attempts = 0
                while True:
                    conn, _ = listener.accept()
                    attempts += 1
                    try:
                        if fail_first is None or attempts <= fail_first:
                            read_headers(conn)
                            emit('ATTEMPT %d' % attempts)
                            respond(conn, 404)
                            conn.close()
                            continue
                        handshake(conn)
                        stats = new_stats()
                        send_request(conn, 'req-f', rpc(1, 'ping'))
                        resp, masked, _ = read_response(
                            conn, 'req-f', stats)
                        emit('FLAKY_OK status=%s' % resp['status'])
                        drain(conn)
                    except Exception:
                        try:
                            conn.close()
                        except Exception:
                            pass

            def mode_tls(listener):
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                ctx.load_cert_chain(sys.argv[4], sys.argv[5])
                while True:
                    conn, _ = listener.accept()
                    emit('TLS_ATTEMPT')
                    try:
                        wrapped = ctx.wrap_socket(conn, server_side=True)
                        wrapped.close()
                    except Exception:
                        emit('TLS_FAIL')
                        try:
                            conn.close()
                        except Exception:
                            pass

            listener = socket.socket()
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            listener.bind(('127.0.0.1', 0))
            listener.listen(8)
            emit('PORT %d' % listener.getsockname()[1])
            if MODE == 'serve':
                mode_serve(listener)
            elif MODE == 'concurrency':
                mode_concurrency(listener)
            elif MODE == 'drop':
                mode_drop(listener)
            elif MODE == 'replaced':
                mode_replaced(listener)
            elif MODE == 'auth404':
                mode_auth(listener, None)
            elif MODE == 'flaky404':
                mode_auth(listener, 2)
            elif MODE == 'tls':
                mode_tls(listener)
            """;

    private static final class Mock {
        Process process;
        int port;
        final List<String> events =
                Collections.synchronizedList(new ArrayList<>());

        String waitEvent(String prefix, long timeoutMs)
                throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                synchronized (events) {
                    for (String event : events) {
                        if (event.startsWith(prefix)) return event;
                    }
                }
                Thread.sleep(25);
            }
            return null;
        }

        int countEvents(String prefix) {
            int count = 0;
            synchronized (events) {
                for (String event : events) {
                    if (event.startsWith(prefix)) count++;
                }
            }
            return count;
        }

        void destroy() {
            if (process != null) process.destroyForcibly();
        }
    }

    private static Mock startMock(String mode, String... extra)
            throws Exception {
        Path script = Files.createTempFile("mock-relay-", ".py");
        Files.writeString(script, MOCK_PY, StandardCharsets.UTF_8);
        List<String> cmd = new ArrayList<>();
        cmd.add("python3");
        cmd.add("-u");
        cmd.add(script.toString());
        cmd.add(mode);
        cmd.add(ID);
        cmd.add(TOKEN);
        Collections.addAll(cmd, extra);
        Mock mock = new Mock();
        mock.process = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(mock.process.getInputStream(),
                        StandardCharsets.UTF_8));
        Thread pump = new Thread(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    mock.events.add(line);
                }
            } catch (Exception ignored) {}
        }, "mock-relay-reader");
        pump.setDaemon(true);
        pump.start();
        String portLine = mock.waitEvent("PORT ", 10_000);
        if (portLine == null) {
            throw new Exception("mock relay did not start: "
                    + mock.events);
        }
        mock.port = Integer.parseInt(portLine.substring(5).trim());
        return mock;
    }

    // -------------------------------------------------------- helpers

    private static final class FakeHandler
            implements McpServer.ToolHandler {
        @Override public List<McpServer.Tool> tools() {
            return McpTools.definitions();
        }
        @Override public Object callTool(String name,
                                         Map<String, Object> args)
                throws Exception {
            if ("get_status".equals(name)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("app", "utAIte WR-25");
                if (McpJson.bool(args, "big", false)) {
                    m.put("padding", "x".repeat(70_000));
                }
                return m;
            }
            throw new Exception("not implemented in test: " + name);
        }
    }

    private static McpRelayClient newClient(
            String baseUrl, McpRelayClient.Dispatcher dispatcher,
            List<String> transitions, int maxAuthFailures) {
        return new McpRelayClient(baseUrl, ID, TOKEN,
                "McpRelayTest/1.0", dispatcher,
                (state, reason) -> transitions.add(state.name()),
                300, FAST_BACKOFF, maxAuthFailures);
    }

    private static boolean waitState(McpRelayClient client,
                                     McpRelayClient.State state,
                                     long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (client.state() == state) return true;
            Thread.sleep(25);
        }
        return client.state() == state;
    }

    private static boolean waitTerminal(McpRelayClient client,
                                        long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (client.isTerminal()) return true;
            Thread.sleep(25);
        }
        return client.isTerminal();
    }

    // ------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        // ---- identity / URL helpers (no network) ----
        String id1 = McpRelayClient.newConnectionId();
        String id2 = McpRelayClient.newConnectionId();
        check("connection id is 32 hex",
                McpRelayClient.isValidConnectionId(id1));
        check("connection ids differ", !id1.equals(id2));
        String token = McpRelayClient.newRemoteToken();
        check("remote token is 48 hex",
                McpRelayClient.isValidRemoteToken(token));
        check("short id rejected",
                !McpRelayClient.isValidConnectionId("abc"));
        check("uppercase token rejected",
                !McpRelayClient.isValidRemoteToken(
                        token.toUpperCase(java.util.Locale.US)));
        check("client url shape",
                McpRelayClient.clientUrl(ID, TOKEN).equals(
                        "https://utaite.mct-official.com/mcp/"
                                + ID + "/" + TOKEN));
        check("header url shape",
                McpRelayClient.clientHeaderUrl(ID).equals(
                        "https://utaite.mct-official.com/mcp/" + ID));
        boolean rejected = false;
        try {
            new McpRelayClient("http://127.0.0.1:1", "bad", TOKEN,
                    null, (body, client) -> null, null);
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        check("client rejects malformed id", rejected);

        // ---- connection prompt: remote primary, LAN secondary ----
        String prompt = McpTools.connectionPrompt(
                McpRelayClient.clientUrl(ID, TOKEN),
                McpRelayClient.clientHeaderUrl(ID), TOKEN,
                "http://192.168.1.23:8765/mcp",
                "http://100.79.108.104:38765/mcp", "lantok");
        check("prompt leads with remote url",
                prompt.indexOf("/mcp/" + ID + "/" + TOKEN)
                        < prompt.indexOf("192.168.1.23"));
        check("prompt has header form",
                prompt.contains("ヘッダー認証形式")
                        && prompt.contains("/mcp/" + ID + "\n"));
        check("prompt has ChatGPT steps",
                prompt.contains("設定→コネクタ→カスタムコネクタ追加"));
        check("prompt says no account",
                prompt.contains("アカウント登録は不要"));
        check("prompt marks LAN secondary",
                prompt.contains("副・同じネットワーク内"));
        check("prompt config uses header url",
                prompt.contains("\"url\":\"https://utaite"
                        + ".mct-official.com/mcp/" + ID + "\""));
        check("prompt curl uses token url",
                prompt.contains("curl -s -X POST https://utaite"
                        + ".mct-official.com/mcp/" + ID + "/"));

        // ---- serve: real dispatch, no LAN listener ----
        {
            Mock mock = startMock("serve");
            McpServer server = new McpServer(new FakeHandler(),
                    "utaite-wr25", "2.12.0");
            check("dispatch server not listening (remote-only)",
                    !server.isRunning());
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> server.dispatch(body),
                    transitions, 5);
            client.start();
            check("serve: connected",
                    waitState(client, McpRelayClient.State.CONNECTED,
                            10_000));
            String handshake = mock.waitEvent("HANDSHAKE", 10_000);
            check("serve: handshake path + auth header",
                    handshake != null
                            && handshake.contains("path=/phone/" + ID)
                            && handshake.contains("auth=ok")
                            && handshake.contains("upgrade=websocket"));
            String pong = mock.waitEvent("PONG", 10_000);
            check("serve: ping answered with masked pong",
                    pong != null && pong.contains("PONG hb1")
                            && pong.contains("masked=1"));
            String resp1 = mock.waitEvent("RESP1", 10_000);
            check("serve: fragmented tools/list -> 14 tools",
                    resp1 != null && resp1.contains("status=200")
                            && resp1.contains("tools=14")
                            && resp1.contains("masked=1")
                            && resp1.contains("pong2=1"));
            String resp2 = mock.waitEvent("RESP2", 10_000);
            check("serve: initialize carries session id",
                    resp2 != null && resp2.contains("status=200")
                            && resp2.contains("session=1"));
            String resp3 = mock.waitEvent("RESP3", 10_000);
            check("serve: notification -> 202 body null",
                    resp3 != null && resp3.contains("status=202")
                            && resp3.contains("bodynull=1"));
            String resp6 = mock.waitEvent("RESP6", 10_000);
            check("serve: big response uses 64-bit frame length",
                    resp6 != null && resp6.contains("status=200")
                            && resp6.contains("big=1"));
            check("serve: client keepalive ping sent",
                    mock.waitEvent("CLIENT_PING", 10_000) != null);
            check("serve: request count + last client tracked",
                    client.requestCount() >= 4
                            && "MockRelay/1.0".equals(
                                    client.lastClient())
                            && client.lastRequestMs() > 0);
            check("serve: CONNECTED transition reported",
                    transitions.contains("CONNECTED"));
            client.stop();
            check("serve: stop -> DISCONNECTED",
                    client.state()
                            == McpRelayClient.State.DISCONNECTED);
            mock.destroy();
        }

        // ---- concurrency: slow request must not block fast one ----
        {
            Mock mock = startMock("concurrency");
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> {
                        if (body.contains("101")) Thread.sleep(700);
                        return new McpServer.RpcResult(
                                "{\"jsonrpc\":\"2.0\",\"result\":{}}",
                                null);
                    },
                    transitions, 5);
            client.start();
            String order = mock.waitEvent("ORDER", 10_000);
            check("concurrency: fast overtakes slow, ids correlate",
                    order != null
                            && order.contains("req-fast,req-slow"));
            client.stop();
            mock.destroy();
        }

        // ---- drop + reconnect ----
        {
            Mock mock = startMock("drop");
            McpServer server = new McpServer(new FakeHandler(),
                    "utaite-wr25", "2.12.0");
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> server.dispatch(body),
                    transitions, 5);
            client.start();
            check("drop: reconnected after abrupt close",
                    mock.waitEvent("RECONNECTED", 15_000) != null);
            check("drop: state CONNECTED again",
                    waitState(client, McpRelayClient.State.CONNECTED,
                            5_000));
            check("drop: RECONNECTING was reported",
                    transitions.contains("RECONNECTING"));
            check("drop: both requests counted",
                    client.requestCount() >= 2);
            client.stop();
            mock.destroy();
        }

        // ---- replaced (4001): stop, never fight for the URL ----
        {
            Mock mock = startMock("replaced");
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> new McpServer.RpcResult(
                            "{}", null),
                    transitions, 5);
            client.start();
            check("4001: terminal stop",
                    waitTerminal(client, 10_000));
            check("4001: state DISCONNECTED with reason",
                    client.state()
                            == McpRelayClient.State.DISCONNECTED
                            && client.reason().contains("別の接続"));
            Thread.sleep(1_500);
            check("4001: no reconnect attempts",
                    mock.countEvents("HANDSHAKE") == 1);
            client.stop();
            mock.destroy();
        }

        // ---- uniform 404 auth failure: few retries, then stop ----
        {
            Mock mock = startMock("auth404");
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> new McpServer.RpcResult(
                            "{}", null),
                    transitions, 3);
            client.start();
            check("404: terminal after bounded retries",
                    waitTerminal(client, 15_000));
            check("404: exactly 3 attempts",
                    mock.countEvents("ATTEMPT") == 3);
            check("404: reason explains + suggests regeneration",
                    client.reason().contains("404")
                            && client.reason().contains("再生成"));
            Thread.sleep(1_200);
            check("404: no further attempts after stop",
                    mock.countEvents("ATTEMPT") == 3);
            client.stop();
            mock.destroy();
        }

        // ---- 404 race then success (fresh registration) ----
        {
            Mock mock = startMock("flaky404");
            McpServer server = new McpServer(new FakeHandler(),
                    "utaite-wr25", "2.12.0");
            List<String> transitions =
                    Collections.synchronizedList(new ArrayList<>());
            McpRelayClient client = newClient(
                    "http://127.0.0.1:" + mock.port,
                    (body, clientName) -> server.dispatch(body),
                    transitions, 5);
            client.start();
            check("flaky404: recovers and serves",
                    mock.waitEvent("FLAKY_OK", 15_000) != null);
            check("flaky404: two 404s before success",
                    mock.countEvents("ATTEMPT") == 2);
            check("flaky404: CONNECTED",
                    waitState(client, McpRelayClient.State.CONNECTED,
                            5_000));
            client.stop();
            mock.destroy();
        }

        // ---- wss: untrusted certificate is rejected ----
        {
            Path dir = Files.createTempDirectory("relay-tls-");
            Path cert = dir.resolve("cert.pem");
            Path key = dir.resolve("key.pem");
            boolean opensslOk = false;
            try {
                Process openssl = new ProcessBuilder("openssl", "req",
                        "-x509", "-newkey", "rsa:2048",
                        "-keyout", key.toString(),
                        "-out", cert.toString(),
                        "-days", "1", "-nodes",
                        "-subj", "/CN=127.0.0.1",
                        "-addext", "subjectAltName=IP:127.0.0.1")
                        .redirectErrorStream(true)
                        .start();
                openssl.getInputStream().readAllBytes();
                opensslOk = openssl.waitFor() == 0
                        && Files.exists(cert) && Files.exists(key);
            } catch (Exception ignored) {}
            if (!opensslOk) {
                System.out.println(
                        "SKIP wss check: openssl unavailable");
            } else {
                Mock mock = startMock("tls", cert.toString(),
                        key.toString());
                List<String> transitions =
                        Collections.synchronizedList(new ArrayList<>());
                McpRelayClient client = newClient(
                        "https://127.0.0.1:" + mock.port,
                        (body, clientName) -> new McpServer.RpcResult(
                                "{}", null),
                        transitions, 5);
                client.start();
                check("wss: TLS attempted",
                        mock.waitEvent("TLS_ATTEMPT", 10_000) != null);
                // Cert rejection can be slow (path building /
                // revocation checks); wait past the client's own
                // handshake timeout before judging.
                waitState(client, McpRelayClient.State.RECONNECTING,
                        25_000);
                check("wss: untrusted cert never connects",
                        client.state()
                                != McpRelayClient.State.CONNECTED
                                && !transitions.contains("CONNECTED"));
                if (client.reason().isEmpty()) {
                    System.out.println("wss diag: state="
                            + client.state() + " transitions="
                            + transitions + " events=" + mock.events);
                }
                check("wss: failure reason is surfaced",
                        !client.reason().isEmpty());
                client.stop();
                mock.destroy();
            }
        }

        System.out.println("McpRelayTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
