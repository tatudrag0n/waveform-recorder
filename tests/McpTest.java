import com.mct.waverec.Harmony;
import com.mct.waverec.McpJson;
import com.mct.waverec.McpServer;
import com.mct.waverec.McpTools;
import com.mct.waverec.Mixer;
import com.mct.waverec.ProjectStore;
import com.mct.waverec.TrackRole;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP protocol + tool-operation checks. Runs a real McpServer on a
 * loopback socket and speaks HTTP/JSON-RPC to it, exactly like an
 * MCP client would.
 */
public class McpTest {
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

    private static final class FakeHandler implements McpServer.ToolHandler {
        final List<Mixer.Track> tracks = new ArrayList<>();
        @Override public List<McpServer.Tool> tools() {
            return McpTools.definitions();
        }
        @Override public Object callTool(String name,
                                         Map<String, Object> args)
                throws Exception {
            switch (name) {
                case "get_status": {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("app", "utAIte WR-25");
                    m.put("trackCount", tracks.size());
                    return m;
                }
                case "list_tracks": {
                    List<Object> list = new ArrayList<>();
                    for (int i = 0; i < tracks.size(); i++) {
                        list.add(McpTools.trackSummary(
                                i, tracks.get(i), 48000));
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("tracks", list);
                    return m;
                }
                case "get_track_analysis": {
                    int i = (int) McpJson.num(args, "trackIndex", -1);
                    if (i < 0 || i >= tracks.size()) {
                        throw new Exception("trackIndex out of range");
                    }
                    return McpTools.analyzeTrack(tracks.get(i), 48000);
                }
                case "set_track_mixer": {
                    int i = (int) McpJson.num(args, "trackIndex", -1);
                    List<String> changed = McpTools.applyTrackParams(
                            tracks.get(i), args);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("changed", new ArrayList<Object>(changed));
                    return m;
                }
                default:
                    throw new Exception("not implemented in test: " + name);
            }
        }
    }

    private static final class Response {
        int status;
        String headers;
        String body;
    }

    /**
     * HTTP via curl subprocess: Java-to-Java loopback sockets do
     * not pass in this sandbox (verified: curl works, Socket
     * times out), and curl is also what a real client check uses.
     */
    private static Response http(int port, String method, String path,
                                 String token, String body) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("curl");
        cmd.add("-s");
        cmd.add("-i");
        cmd.add("--noproxy");
        cmd.add("*");
        cmd.add("--max-time");
        cmd.add("20");
        cmd.add("-X");
        cmd.add(method);
        cmd.add("-H");
        cmd.add("Content-Type: application/json");
        cmd.add("-H");
        cmd.add("Accept: application/json, text/event-stream");
        cmd.add("-H");
        cmd.add("User-Agent: McpTest/1.0");
        if (token != null) {
            cmd.add("-H");
            cmd.add("Authorization: Bearer " + token);
        }
        if (body != null) {
            cmd.add("--data-binary");
            cmd.add("@-");
        }
        cmd.add("http://127.0.0.1:" + port + path);
        Process process = new ProcessBuilder(cmd)
                .redirectErrorStream(false)
                .start();
        if (body != null) {
            try (OutputStream out = process.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
        } else {
            process.getOutputStream().close();
        }
        byte[] all = process.getInputStream().readAllBytes();
        if (!process.waitFor(25, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new Exception("curl timed out");
        }
        String text = new String(all, StandardCharsets.UTF_8);
        Response r = new Response();
        int split = text.indexOf("\r\n\r\n");
        r.headers = split >= 0 ? text.substring(0, split) : text;
        r.body = split >= 0 ? text.substring(split + 4) : "";
        r.status = Integer.parseInt(r.headers.split(" ")[1]);
        return r;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String text) {
        return (Map<String, Object>) new ProjectStore.JsonParser(text)
                .parse();
    }

    private static short[] tone(double freq, double seconds, int sampleRate) {
        short[] pcm = new short[(int) (seconds * sampleRate)];
        for (int i = 0; i < pcm.length; i++) {
            double env = Math.min(1, Math.min(i, pcm.length - i) / 2000.0);
            pcm[i] = (short) (Math.sin(2 * Math.PI * freq * i / sampleRate)
                    * 0.5 * env * 32767);
        }
        return pcm;
    }

    private static Process startServerProcess(String token)
            throws Exception {
        String java = System.getProperty("java.home") + "/bin/java";
        Process process = new ProcessBuilder(java, "-cp",
                System.getProperty("java.class.path"),
                "McpTest", "serve", token)
                .redirectErrorStream(true)
                .start();
        return process;
    }

    private static Process readerProcess;
    private static java.io.BufferedReader processReader;

    private static String readLine(Process process) throws Exception {
        if (readerProcess != process) {
            readerProcess = process;
            processReader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(
                            process.getInputStream(),
                            StandardCharsets.UTF_8));
        }
        return processReader.readLine();
    }

    private static int readPort(Process process) throws Exception {
        String line = readLine(process);
        if (line == null || !line.startsWith("PORT ")) {
            throw new Exception("server process did not start: " + line);
        }
        return Integer.parseInt(line.substring(5).trim());
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && "serve".equals(args[0])) {
            // Server mode: same handler/track setup, real socket.
            FakeHandler handler = new FakeHandler();
            Mixer.Track vocal = new Mixer.Track("ボーカル",
                    tone(261.63, 1.5, 48000)); // C4
            vocal.role = TrackRole.VOCAL;
            handler.tracks.add(vocal);
            McpServer server = new McpServer(
                    handler, "utaite-wr25", "2.11.2");
            server.setToken(args[1]);
            if (args.length >= 3 && "dual".equals(args[2])) {
                // Dual listen on two ephemeral ports + pairing.
                server.startDual(0, 0, 1);
                server.setUrlSupplier(() -> {
                    List<String> urls = new ArrayList<>();
                    for (int bound : server.ports()) {
                        urls.add("http://127.0.0.1:" + bound + "/mcp");
                    }
                    return urls;
                });
                System.out.println("PORT " + server.port());
                System.out.println("PORT2 " + server.ports().get(1));
                System.out.println("CODE " + server.ensurePairingCode());
            } else {
                server.start(0);
                System.out.println("PORT " + server.port());
            }
            System.out.flush();
            Thread.sleep(300_000);
            return;
        }
        String token = McpServer.newToken();
        check("token is 32 hex chars",
                token.length() == 32 && token.matches("[0-9a-f]+"));

        // Port fallback: requested port taken -> next free port;
        // attempts exhausted -> BindException surfaces to caller.
        try (java.net.ServerSocket blocker = new java.net.ServerSocket(0)) {
            int taken = blocker.getLocalPort();
            McpServer fallback = new McpServer(
                    new FakeHandler(), "utaite-wr25", "2.11.1");
            int actual = fallback.startWithFallback(taken, 10);
            check("port fallback binds next free port",
                    actual != taken && fallback.isRunning()
                            && fallback.port() == actual);
            fallback.stop();
            check("port fallback stop releases socket",
                    !fallback.isRunning());
            boolean threw = false;
            try {
                new McpServer(new FakeHandler(), "utaite-wr25", "2.11.1")
                        .startWithFallback(taken, 1);
            } catch (java.net.BindException e) {
                threw = true;
            }
            check("port fallback exhausted throws BindException", threw);
        }

        Process serverProcess = startServerProcess(token);
        int port = readPort(serverProcess);
        check("server bound to ephemeral port", port > 0);

        // Auth: missing and wrong tokens are 401.
        Response noAuth = http(port, "POST", "/mcp", null,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");
        check("no token -> 401", noAuth.status == 401);
        Response badAuth = http(port, "POST", "/mcp", "wrong-token",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");
        check("wrong token -> 401", badAuth.status == 401);

        // Wrong path / method.
        check("wrong path -> 404",
                http(port, "POST", "/other", token, "{}").status == 404);
        check("GET /mcp -> 405",
                http(port, "GET", "/mcp", token, null).status == 405);

        // initialize
        Response init = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                + "\"params\":{\"protocolVersion\":\"2025-03-26\","
                + "\"capabilities\":{},\"clientInfo\":"
                + "{\"name\":\"McpTest\",\"version\":\"1.0\"}}}");
        check("initialize 200", init.status == 200);
        Map<String, Object> initJson = json(init.body);
        Map<String, Object> initResult = McpJson.asMap(initJson.get("result"));
        check("initialize echoes protocol version",
                "2025-03-26".equals(initResult.get("protocolVersion")));
        Map<String, Object> serverInfo =
                McpJson.asMap(initResult.get("serverInfo"));
        check("serverInfo name", "utaite-wr25".equals(serverInfo.get("name")));
        check("session id header issued",
                init.headers.toLowerCase().contains("mcp-session-id:"));

        // notification -> 202, no body
        Response notif = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\","
                + "\"method\":\"notifications/initialized\"}");
        check("notification -> 202 empty",
                notif.status == 202 && notif.body.isEmpty());

        // ping
        Response ping = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
        check("ping result", json(ping.body).containsKey("result"));

        // tools/list: catalogue completeness + schemas parse
        Response list = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}");
        Map<String, Object> listResult =
                McpJson.asMap(json(list.body).get("result"));
        List<?> tools = (List<?>) listResult.get("tools");
        check("14 tools listed", tools.size() == 14);
        List<String> names = new ArrayList<>();
        boolean schemasOk = true;
        for (Object entry : tools) {
            Map<String, Object> tool = McpJson.asMap(entry);
            names.add((String) tool.get("name"));
            Map<String, Object> schema =
                    McpJson.asMap(tool.get("inputSchema"));
            if (schema == null || !"object".equals(schema.get("type"))) {
                schemasOk = false;
            }
            if (tool.get("description") == null) schemasOk = false;
        }
        check("tool schemas are objects with descriptions", schemasOk);
        for (String expected : new String[]{"get_status", "list_projects",
                "list_tracks", "get_track_analysis", "auto_mix",
                "pitch_correct", "create_harmony_voices", "set_track_mixer",
                "export_audio", "export_stems", "export_midi_notes",
                "export_handoff", "import_handoff", "render_video"}) {
            check("tool present: " + expected, names.contains(expected));
        }
        check("no record/delete tools",
                !names.contains("start_recording")
                        && !names.contains("delete_project")
                        && !names.contains("delete_track"));

        // tools/call get_status
        Response status = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"get_status\",\"arguments\":{}}}");
        Map<String, Object> statusResult =
                McpJson.asMap(json(status.body).get("result"));
        check("get_status not error",
                Boolean.FALSE.equals(statusResult.get("isError")));
        Map<String, Object> structured =
                McpJson.asMap(statusResult.get("structuredContent"));
        check("get_status trackCount",
                ((Number) structured.get("trackCount")).intValue() == 1);

        // tools/call analysis on the synthetic vocal
        Response analysis = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"get_track_analysis\","
                + "\"arguments\":{\"trackIndex\":0}}}");
        Map<String, Object> analysisResult = McpJson.asMap(
                McpJson.asMap(json(analysis.body).get("result"))
                        .get("structuredContent"));
        check("analysis duration ~1.5s",
                Math.abs(((Number) analysisResult.get("durationSec"))
                        .doubleValue() - 1.5) < 0.05);
        check("analysis rms present", analysisResult.get("rmsDbfs") != null);
        check("analysis lufs present", analysisResult.get("lufs") != null);
        Map<String, Object> pitch =
                McpJson.asMap(analysisResult.get("pitch"));
        check("analysis pitch present", pitch != null);
        if (pitch != null) {
            check("analysis found notes",
                    ((Number) pitch.get("noteCount")).intValue() >= 1);
        }

        // set_track_mixer clamps and reports changes
        Response setParams = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"set_track_mixer\",\"arguments\":"
                + "{\"trackIndex\":0,\"gainDb\":99,\"pan\":-2,"
                + "\"reverb\":0.4,\"mute\":true}}}");
        Map<String, Object> setResult = McpJson.asMap(
                McpJson.asMap(json(setParams.body).get("result"))
                        .get("structuredContent"));
        List<?> changed = (List<?>) setResult.get("changed");
        check("set_track_mixer changed 4 fields", changed.size() == 4);
        Response tracksAfter = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":60,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"list_tracks\",\"arguments\":{}}}");
        Map<String, Object> track0 = McpJson.asMap(
                ((List<?>) McpJson.asMap(McpJson.asMap(
                        json(tracksAfter.body).get("result"))
                        .get("structuredContent")).get("tracks")).get(0));
        check("gainDb clamped to 12",
                ((Number) track0.get("gainDb")).doubleValue() == 12);
        check("pan clamped to -1",
                ((Number) track0.get("pan")).doubleValue() == -1);
        check("reverb applied",
                Math.abs(((Number) track0.get("reverb")).doubleValue()
                        - 0.4) < 1e-9);
        check("mute applied", Boolean.TRUE.equals(track0.get("mute")));

        // unknown tool -> JSON-RPC error
        Response unknown = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"nope\",\"arguments\":{}}}");
        Map<String, Object> unknownError =
                McpJson.asMap(json(unknown.body).get("error"));
        check("unknown tool error code -32602",
                unknownError != null
                        && ((Number) unknownError.get("code")).intValue()
                                == -32602);

        // tool exception -> isError result, server stays up
        Response badIndex = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"get_track_analysis\","
                + "\"arguments\":{\"trackIndex\":9}}}");
        Map<String, Object> badResult =
                McpJson.asMap(json(badIndex.body).get("result"));
        check("tool error isError", Boolean.TRUE.equals(
                badResult.get("isError")));

        // unknown method / malformed JSON
        Response badMethod = http(port, "POST", "/mcp", token,
                "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"resources/list\"}");
        check("unknown method -32601",
                ((Number) McpJson.asMap(json(badMethod.body).get("error"))
                        .get("code")).intValue() == -32601);
        Response malformed = http(port, "POST", "/mcp", token, "{not json");
        check("malformed JSON -32700",
                ((Number) McpJson.asMap(json(malformed.body).get("error"))
                        .get("code")).intValue() == -32700);

        // token rotation: a server started with the new token
        // rejects the old one and accepts the new one.
        String newToken = McpServer.newToken();
        Process rotated = startServerProcess(newToken);
        int rotatedPort = readPort(rotated);
        check("old token rejected after rotation",
                http(rotatedPort, "POST", "/mcp", token,
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
                        .status == 401);
        check("new token accepted",
                http(rotatedPort, "POST", "/mcp", newToken,
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
                        .status == 200);
        rotated.destroyForcibly();

        // harmony preset mapping (pure op)
        check("chorus4 voices", McpTools.harmonyVoices("chorus4").size() == 4);
        check("full voices", McpTools.harmonyVoices("full").size() == 4);
        check("sandwich voices",
                McpTools.harmonyVoices("sandwich").size() == 2);
        check("bad preset empty", McpTools.harmonyVoices("nope").isEmpty());
        List<Harmony.Voice> upper = McpTools.harmonyVoices("upper3");
        check("upper3 is +4 semitones",
                upper.size() == 1 && upper.get(0).semitones == 4);

        // JSON writer round-trip with Japanese + escapes
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("名前", "ボーカル \"A\"\n改行");
        sample.put("値", 1.25);
        sample.put("真偽", true);
        sample.put("空", null);
        Map<String, Object> back = json(McpJson.write(sample));
        check("json round-trip Japanese",
                "ボーカル \"A\"\n改行".equals(back.get("名前")));
        check("json round-trip number",
                Math.abs(((Number) back.get("値")).doubleValue() - 1.25)
                        < 1e-9);

        serverProcess.destroyForcibly();
        check("server process stopped",
                serverProcess.waitFor(10,
                        java.util.concurrent.TimeUnit.SECONDS));

        // ---- pairing logic (in-process, no socket) ----
        McpServer pairUnit = new McpServer(
                new FakeHandler(), "utaite-wr25", "2.11.2");
        pairUnit.setToken("unit-token");
        String unitCode = pairUnit.issuePairingCode();
        check("pairing code is 6 digits",
                unitCode.matches("[0-9]{6}"));
        check("pairing wrong code rejected",
                pairUnit.redeemPairingCode("xxxxxx") == null);
        check("pairing correct code returns token",
                "unit-token".equals(pairUnit.redeemPairingCode(unitCode)));
        // Single-use: the same code must not redeem twice. (The
        // reissued code could theoretically collide at 1e-6; retry
        // the whole cycle a few times before failing.)
        boolean singleUse = pairUnit.redeemPairingCode(unitCode) == null;
        for (int i = 0; i < 3 && !singleUse; i++) {
            String c = pairUnit.issuePairingCode();
            pairUnit.redeemPairingCode(c);
            singleUse = pairUnit.redeemPairingCode(c) == null;
        }
        check("pairing code is single-use", singleUse);
        // Expiry.
        String shortCode = pairUnit.issuePairingCode(1);
        Thread.sleep(30);
        check("pairing expired code rejected",
                pairUnit.redeemPairingCode(shortCode) == null);
        // Attempt limit: 5 wrong guesses kill the code.
        String limitedCode = pairUnit.issuePairingCode();
        String wrong = "000000".equals(limitedCode) ? "000001" : "000000";
        for (int i = 0; i < McpServer.PAIRING_MAX_ATTEMPTS; i++) {
            pairUnit.redeemPairingCode(wrong);
        }
        check("pairing code dies after 5 wrong guesses",
                pairUnit.redeemPairingCode(limitedCode) == null);
        check("pairing remaining time reported",
                pairUnit.pairingRemainingMs() > 0);
        check("ensurePairingCode empty while stopped",
                pairUnit.ensurePairingCode().isEmpty());

        // ---- dual listen + /pair over real HTTP ----
        String dualToken = McpServer.newToken();
        Process dual = new ProcessBuilder(
                System.getProperty("java.home") + "/bin/java", "-cp",
                System.getProperty("java.class.path"),
                "McpTest", "serve", dualToken, "dual")
                .redirectErrorStream(true).start();
        int dualPort = readPort(dual);
        String port2Line = readLine(dual);
        String codeLine = readLine(dual);
        int dualPort2 = Integer.parseInt(port2Line.substring(6).trim());
        String pairCode = codeLine.substring(5).trim();
        check("dual listen binds two ports",
                dualPort > 0 && dualPort2 > 0 && dualPort != dualPort2);
        check("second port answers ping",
                http(dualPort2, "POST", "/mcp", dualToken,
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")
                        .status == 200);
        String wrongPair = "000000".equals(pairCode) ? "000001" : "000000";
        check("pair wrong code -> 401",
                http(dualPort, "POST", "/pair", null,
                        "{\"code\":\"" + wrongPair + "\"}").status == 401);
        Response paired = http(dualPort2, "POST", "/pair", null,
                "{\"code\":\"" + pairCode + "\"}");
        check("pair correct code -> 200", paired.status == 200);
        Map<String, Object> pairJson = json(paired.body);
        check("pair returns token",
                dualToken.equals(pairJson.get("token")));
        List<?> pairUrls = (List<?>) pairJson.get("urls");
        check("pair returns both urls",
                pairUrls != null && pairUrls.size() == 2);
        check("pair code cannot be reused",
                http(dualPort, "POST", "/pair", null,
                        "{\"code\":\"" + pairCode + "\"}").status == 401);
        check("GET /pair -> 405",
                http(dualPort, "GET", "/pair", null, null).status == 405);
        dual.destroyForcibly();

        // ---- one-tap connection prompt / config JSON ----
        String prompt = McpTools.connectionPrompt(
                "http://192.168.1.23:8765/mcp",
                "http://100.79.108.104:38765/mcp", "tok123");
        check("prompt has LAN url", prompt.contains("192.168.1.23:8765"));
        check("prompt has Tailscale url",
                prompt.contains("100.79.108.104:38765"));
        check("prompt has bearer token",
                prompt.contains("Bearer tok123"));
        check("prompt has config json", prompt.contains("mcpServers"));
        check("prompt has curl check", prompt.contains("curl -s -X POST"));
        check("prompt lists tools",
                prompt.contains("get_status")
                        && prompt.contains("render_video"));
        check("prompt says no recording/delete",
                prompt.contains("録音開始と削除はMCPからできません"));
        check("prompt asks for get_status report",
                prompt.contains("get_statusを呼んで"));
        String lanOnly = McpTools.connectionPrompt(
                "http://192.168.1.23:8765/mcp", null, "tok123");
        check("prompt without tailscale omits it",
                !lanOnly.contains("Tailscale:"));
        check("config json shape",
                McpTools.configJson("http://x:8765/mcp", "t")
                        .contains("\"Authorization\":\"Bearer t\""));

        System.out.println("McpTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
