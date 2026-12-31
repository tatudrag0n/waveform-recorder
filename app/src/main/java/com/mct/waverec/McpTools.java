package com.mct.waverec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool catalogue and the pure (Android-free) operations behind
 * it, so desktop JVM tests can verify analysis / parameter edits /
 * pitch correction / harmony rendering without a device.
 * MainActivity wires these to live project state and file export.
 *
 * Tool names follow the HanautAI MCP naming where the same concept
 * exists (auto_mix, create_harmony_voices, export_midi_notes...).
 * Recording start and destructive operations are deliberately
 * absent: a remote client must never open the microphone or delete
 * the user's work.
 */
public final class McpTools {

    private McpTools() {}

    private static String schema(String properties, String required) {
        return "{\"type\":\"object\",\"properties\":{" + properties + "}"
                + (required.isEmpty() ? "" : ",\"required\":[" + required + "]")
                + ",\"additionalProperties\":false}";
    }

    private static final String TRACK_INDEX =
            "\"trackIndex\":{\"type\":\"integer\",\"minimum\":0,"
            + "\"description\":\"0-based track index from list_tracks\"}";

    public static List<McpServer.Tool> definitions() {
        List<McpServer.Tool> tools = new ArrayList<>();
        tools.add(new McpServer.Tool("get_status",
                "App name/version, current project, track count, "
                + "playback/recording state, trim and master summary.",
                schema("", "")));
        tools.add(new McpServer.Tool("list_projects",
                "Saved projects on the device (id, name, track count, "
                + "size, updated time). Read-only; opening a project "
                + "is done by the user in the app.",
                schema("", "")));
        tools.add(new McpServer.Tool("list_tracks",
                "Tracks in the current project with role, length, "
                + "gain/pan, mute/solo and FX amounts.",
                schema("", "")));
        tools.add(new McpServer.Tool("get_track_analysis",
                "Analyse one track: duration, RMS/peak dBFS, integrated "
                + "LUFS of the track alone, pitch summary (note count, "
                + "mean deviation in cents, range) and detected key.",
                schema(TRACK_INDEX, "\"trackIndex\"")));
        tools.add(new McpServer.Tool("auto_mix",
                "Run おまかせミックス: role-aware gain staging, pan, EQ, "
                + "comp, de-esser, saturation, doubler, reverb/delay "
                + "presets plus glue/limiter/loudness master. Does not "
                + "change the recorded audio itself.",
                schema("", "")));
        tools.add(new McpServer.Tool("pitch_correct",
                "Apply scale-snapped pitch correction to a vocal/harmony "
                + "track (non-destructive: the original is kept for A/B "
                + "in the app). strength 0..1 (default 0.75), "
                + "flexTune 0..1 (default 0.5).",
                schema(TRACK_INDEX
                        + ",\"strength\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1}"
                        + ",\"flexTune\":{\"type\":\"number\",\"minimum\":0,\"maximum\":1}",
                        "\"trackIndex\"")));
        tools.add(new McpServer.Tool("create_harmony_voices",
                "Generate harmony lane(s) from a vocal track. preset: "
                + "upper3, lower3, upper5, lower5, sandwich (上下), "
                + "full (4声), octave, chorus2, chorus4. Optional "
                + "chord (e.g. \"Am\") snaps voices to chord tones. "
                + "Voices that do not fit in free lanes are summed "
                + "into one lane.",
                schema(TRACK_INDEX
                        + ",\"preset\":{\"type\":\"string\",\"enum\":[\"upper3\",\"lower3\",\"upper5\",\"lower5\",\"sandwich\",\"full\",\"octave\",\"chorus2\",\"chorus4\"]}"
                        + ",\"chord\":{\"type\":\"string\"}",
                        "\"trackIndex\"")));
        tools.add(new McpServer.Tool("set_track_mixer",
                "Set track mixer/FX parameters. Only given fields "
                + "change. gainDb -30..12, pan -1..1, eqLowDb/"
                + "eqMidDb/eqHighDb -15..15, comp/reverb/delay/deess/"
                + "saturation/doubler 0..1, mute/solo booleans, "
                + "role vocal|harmony|instrument|bass|drums.",
                schema(TRACK_INDEX
                        + ",\"gainDb\":{\"type\":\"number\"}"
                        + ",\"pan\":{\"type\":\"number\"}"
                        + ",\"mute\":{\"type\":\"boolean\"}"
                        + ",\"solo\":{\"type\":\"boolean\"}"
                        + ",\"eqLowDb\":{\"type\":\"number\"}"
                        + ",\"eqMidDb\":{\"type\":\"number\"}"
                        + ",\"eqHighDb\":{\"type\":\"number\"}"
                        + ",\"comp\":{\"type\":\"number\"}"
                        + ",\"reverb\":{\"type\":\"number\"}"
                        + ",\"delay\":{\"type\":\"number\"}"
                        + ",\"deess\":{\"type\":\"number\"}"
                        + ",\"saturation\":{\"type\":\"number\"}"
                        + ",\"doubler\":{\"type\":\"number\"}"
                        + ",\"offsetMs\":{\"type\":\"integer\"}"
                        + ",\"role\":{\"type\":\"string\",\"enum\":[\"vocal\",\"harmony\",\"instrument\",\"bass\",\"drums\"]}",
                        "\"trackIndex\"")));
        tools.add(new McpServer.Tool("export_audio",
                "Render the mix (trim applied) and save it on the "
                + "device (Music/utAIte). format wav|m4a|flac|mp3 "
                + "(device encoder permitting), normalize=true applies "
                + "loudness normalisation to targetLufs (default -8.5) "
                + "with a -1 dBTP ceiling. Returns the saved location.",
                schema("\"format\":{\"type\":\"string\",\"enum\":[\"wav\",\"m4a\",\"flac\",\"mp3\"]}"
                        + ",\"normalize\":{\"type\":\"boolean\"}"
                        + ",\"targetLufs\":{\"type\":\"number\"}", "")));
        tools.add(new McpServer.Tool("export_stems",
                "Export every track as its own file in one zip "
                + "(Downloads/utAIte). format as export_audio.",
                schema("\"format\":{\"type\":\"string\",\"enum\":[\"wav\",\"m4a\",\"flac\",\"mp3\"]}",
                        "")));
        tools.add(new McpServer.Tool("export_midi_notes",
                "Audio-to-MIDI for one track: detected notes as a "
                + "Standard MIDI File in Downloads/utAIte.",
                schema(TRACK_INDEX, "\"trackIndex\"")));
        tools.add(new McpServer.Tool("export_handoff",
                "Export the utAIte/HanautAI handoff zip "
                + "(project.json + track WAVs) to Downloads/utAIte. "
                + "includeBase64=true also returns the zip as base64 "
                + "so the client can take it away directly.",
                schema("\"includeBase64\":{\"type\":\"boolean\"}", "")));
        tools.add(new McpServer.Tool("import_handoff",
                "Open a handoff zip as the current project (replaces "
                + "the open project; saved projects are untouched). "
                + "Pass zipBase64 with the zip contents base64-encoded.",
                schema("\"zipBase64\":{\"type\":\"string\"}",
                        "\"zipBase64\"")));
        tools.add(new McpServer.Tool("render_video",
                "Render the utaite video (Movies/utAIte) with the "
                + "project lyrics/character. style character|waveform|"
                + "tracks|karaoke|lyrics|jacket, aspect 9:16|1:1|16:9, "
                + "format "
                + "mp4|webm. Returns the saved location. Rendering a "
                + "long song takes a while.",
                schema("\"style\":{\"type\":\"string\",\"enum\":[\"character\",\"waveform\",\"tracks\",\"karaoke\",\"lyrics\",\"jacket\"]}"
                        + ",\"aspect\":{\"type\":\"string\",\"enum\":[\"9:16\",\"1:1\",\"16:9\"]}"
                        + ",\"format\":{\"type\":\"string\",\"enum\":[\"mp4\",\"webm\"]}",
                        "")));
        return tools;
    }

    // ------------------------------------------------------ pure ops

    public static Map<String, Object> trackSummary(int index,
                                                   Mixer.Track t,
                                                   int sampleRate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", index);
        m.put("name", t.name);
        m.put("role", t.role);
        m.put("roleLabel", TrackRole.label(t.role));
        m.put("durationSec", McpJson.round2(
                (t.pcm == null ? 0 : t.pcm.length) / (double) sampleRate));
        m.put("offsetMs", t.offsetMs);
        m.put("gainDb", McpJson.round2(t.gainDb));
        m.put("pan", McpJson.round2(t.pan));
        m.put("mute", t.mute);
        m.put("solo", t.solo);
        m.put("eqLowDb", McpJson.round2(t.eqLowDb));
        m.put("eqMidDb", McpJson.round2(t.eqMidDb));
        m.put("eqHighDb", McpJson.round2(t.eqHighDb));
        m.put("comp", McpJson.round2(t.comp));
        m.put("reverb", McpJson.round2(t.reverb));
        m.put("delay", McpJson.round2(t.delay));
        m.put("deess", McpJson.round2(t.deess));
        m.put("saturation", McpJson.round2(t.saturation));
        m.put("doubler", McpJson.round2(t.doubler));
        m.put("takeCount", t.takes.size());
        return m;
    }

    /** Analysis for get_track_analysis. Runs pitch analysis (slow). */
    public static Map<String, Object> analyzeTrack(Mixer.Track t,
                                                   int sampleRate) {
        Map<String, Object> m = new LinkedHashMap<>();
        short[] pcm = t.pcm == null ? new short[0] : t.pcm;
        m.put("name", t.name);
        m.put("role", t.role);
        m.put("durationSec", McpJson.round2(pcm.length / (double) sampleRate));
        double sumSq = 0;
        int peak = 0;
        for (short s : pcm) {
            double v = s / 32768.0;
            sumSq += v * v;
            peak = Math.max(peak, Math.abs((int) s));
        }
        double rms = pcm.length == 0 ? 0 : Math.sqrt(sumSq / pcm.length);
        m.put("rmsDbfs", rms > 0
                ? McpJson.round2(20 * Math.log10(rms)) : null);
        m.put("peakDbfs", peak > 0
                ? McpJson.round2(20 * Math.log10(peak / 32768.0)) : null);
        // Integrated loudness of the track rendered alone (stereo).
        List<Mixer.Track> solo = new ArrayList<>();
        Mixer.Track copy = new Mixer.Track(t.name, pcm);
        copy.gainDb = t.gainDb;
        copy.pan = t.pan;
        solo.add(copy);
        Mixer.Master master = new Mixer.Master();
        master.normalize = false;
        float[] rendered = Mixer.render(solo, sampleRate, master);
        double lufs = rendered.length == 0
                ? Double.NaN : Mixer.measureLufs(rendered, sampleRate);
        m.put("lufs", Double.isNaN(lufs) || Double.isInfinite(lufs)
                ? null : McpJson.round2(lufs));
        if (TrackRole.isVocalLike(t.role) && pcm.length > sampleRate / 4) {
            PitchEdit.Analysis a = PitchEdit.analyze(
                    pcm, sampleRate, 0, MusicTheory.Scale.MAJOR);
            MusicTheory.KeyResult key = MusicTheory.detectKey(a.blobs);
            PitchEdit.resnap(a, key.keyRoot, key.scale);
            Map<String, Object> pitch = new LinkedHashMap<>();
            pitch.put("noteCount", a.blobs.size());
            pitch.put("meanDeviationCents",
                    McpJson.round2(a.meanDeviationCents()));
            double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
            for (PitchEdit.Blob b : a.blobs) {
                lo = Math.min(lo, b.rawMidi);
                hi = Math.max(hi, b.rawMidi);
            }
            if (!a.blobs.isEmpty()) {
                pitch.put("lowestMidi", McpJson.round2(lo));
                pitch.put("highestMidi", McpJson.round2(hi));
            }
            Map<String, Object> keyMap = new LinkedHashMap<>();
            keyMap.put("label", key.label());
            keyMap.put("keyRoot", key.keyRoot);
            keyMap.put("scale", key.scale == MusicTheory.Scale.MINOR
                    ? "minor" : "major");
            keyMap.put("confidence", McpJson.round2(key.confidence));
            pitch.put("detectedKey", keyMap);
            m.put("pitch", pitch);
        } else {
            m.put("pitch", null);
        }
        return m;
    }

    /** Apply set_track_mixer fields; returns the changed field names. */
    public static List<String> applyTrackParams(Mixer.Track t,
                                                Map<String, Object> args) {
        List<String> changed = new ArrayList<>();
        if (McpJson.has(args, "gainDb")) {
            t.gainDb = McpJson.clamp(McpJson.num(args, "gainDb", t.gainDb),
                    -30, 12);
            changed.add("gainDb");
        }
        if (McpJson.has(args, "pan")) {
            t.pan = McpJson.clamp(McpJson.num(args, "pan", t.pan), -1, 1);
            changed.add("pan");
        }
        if (McpJson.has(args, "mute")) {
            t.mute = McpJson.bool(args, "mute", t.mute);
            changed.add("mute");
        }
        if (McpJson.has(args, "solo")) {
            t.solo = McpJson.bool(args, "solo", t.solo);
            changed.add("solo");
        }
        if (McpJson.has(args, "eqLowDb")) {
            t.eqLowDb = McpJson.clamp(McpJson.num(args, "eqLowDb", 0),
                    -15, 15);
            changed.add("eqLowDb");
        }
        if (McpJson.has(args, "eqMidDb")) {
            t.eqMidDb = McpJson.clamp(McpJson.num(args, "eqMidDb", 0),
                    -15, 15);
            changed.add("eqMidDb");
        }
        if (McpJson.has(args, "eqHighDb")) {
            t.eqHighDb = McpJson.clamp(McpJson.num(args, "eqHighDb", 0),
                    -15, 15);
            changed.add("eqHighDb");
        }
        if (McpJson.has(args, "comp")) {
            t.comp = McpJson.clamp(McpJson.num(args, "comp", 0), 0, 1);
            changed.add("comp");
        }
        if (McpJson.has(args, "reverb")) {
            t.reverb = McpJson.clamp(McpJson.num(args, "reverb", 0), 0, 1);
            changed.add("reverb");
        }
        if (McpJson.has(args, "delay")) {
            t.delay = McpJson.clamp(McpJson.num(args, "delay", 0), 0, 1);
            changed.add("delay");
        }
        if (McpJson.has(args, "deess")) {
            t.deess = McpJson.clamp(McpJson.num(args, "deess", 0), 0, 1);
            changed.add("deess");
        }
        if (McpJson.has(args, "saturation")) {
            t.saturation = McpJson.clamp(
                    McpJson.num(args, "saturation", 0), 0, 1);
            changed.add("saturation");
        }
        if (McpJson.has(args, "doubler")) {
            t.doubler = McpJson.clamp(McpJson.num(args, "doubler", 0), 0, 1);
            changed.add("doubler");
        }
        if (McpJson.has(args, "offsetMs")) {
            t.offsetMs = (int) McpJson.clamp(
                    McpJson.num(args, "offsetMs", 0), -5000, 60000);
            changed.add("offsetMs");
        }
        if (McpJson.has(args, "role")) {
            String role = McpJson.str(args, "role", t.role);
            for (String known : TrackRole.ALL) {
                if (known.equals(role)) {
                    t.role = role;
                    changed.add("role");
                    break;
                }
            }
        }
        return changed;
    }

    /** MCP client config JSON (Claude Code / Cursor shape). */
    public static String configJson(String url, String token) {
        return "{\"mcpServers\":{\"utaite\":{\"type\":\"http\","
                + "\"url\":\"" + url + "\",\"headers\":"
                + "{\"Authorization\":\"Bearer " + token + "\"}}}}";
    }

    /**
     * One-tap connection prompt (LAN-only form, kept for callers
     * without a remote URL): the user copies this from the settings
     * screen and pastes it into any AI agent; everything the agent
     * needs (URLs, token, config example, curl check, tool
     * catalogue) is inside, so the user explains nothing.
     */
    public static String connectionPrompt(String lanUrl,
                                          String tailscaleUrl,
                                          String token) {
        return connectionPrompt(null, null, null,
                lanUrl, tailscaleUrl, token);
    }

    /**
     * One-tap connection prompt with the remote relay URL as the
     * primary route (works from anywhere, no account, nothing to
     * configure beyond pasting) and LAN / Tailscale as secondary
     * routes for same-network use. Any URL may be null when that
     * route is unavailable; remoteToken is the relay token (also
     * embedded in remoteUrl), lanToken the LAN Bearer token.
     */
    public static String connectionPrompt(String remoteUrl,
                                          String remoteHeaderUrl,
                                          String remoteToken,
                                          String lanUrl,
                                          String tailscaleUrl,
                                          String lanToken) {
        StringBuilder sb = new StringBuilder();
        sb.append("utAIte WR-25のMCPサーバーに接続してください。")
                .append("utAIteはAndroidスマホ上の歌唱アプリで、")
                .append("録音・ピッチ編集・ハモリ生成・ミックス・")
                .append("音声/動画書き出しを担当します。")
                .append("アカウント登録は不要です。\n\n");
        String configUrl;
        String configToken;
        String curlUrl;
        String curlAuth;
        if (remoteUrl != null) {
            sb.append("接続URL（リモート・主）:\n")
                    .append(remoteUrl).append("\n")
                    .append("このURLにはトークンが含まれています。")
                    .append("そのまま貼るだけで接続できます。")
                    .append("第三者に共有しないでください。\n\n");
            sb.append("ChatGPTの場合: 開発者モードを有効化してから")
                    .append("設定→コネクタ→カスタムコネクタ追加→")
                    .append("上のURLを貼り付けてください。\n\n");
            if (remoteHeaderUrl != null && remoteToken != null) {
                sb.append("ヘッダー認証形式（Claude Code / Cursor等）:\n")
                        .append("- URL: ").append(remoteHeaderUrl)
                        .append("\n- 認証: Authorization: Bearer ")
                        .append(remoteToken).append("\n\n");
            }
            configUrl = remoteHeaderUrl != null
                    ? remoteHeaderUrl : remoteUrl;
            configToken = remoteToken;
            curlUrl = remoteUrl;
            curlAuth = "";
        } else {
            configUrl = lanUrl != null ? lanUrl : tailscaleUrl;
            configToken = lanToken;
            curlUrl = configUrl;
            curlAuth = " -H 'Authorization: Bearer " + lanToken + "'";
        }
        if (lanUrl != null || tailscaleUrl != null) {
            sb.append(remoteUrl != null
                    ? "接続URL候補（副・同じネットワーク内）:\n"
                    : "接続URL候補（届く方を使ってください）:\n");
            if (lanUrl != null) {
                sb.append("- LAN（同じWi-Fi）: ").append(lanUrl)
                        .append('\n');
            }
            if (tailscaleUrl != null) {
                sb.append("- Tailscale: ").append(tailscaleUrl)
                        .append('\n');
            }
            sb.append("\n認証: Authorization: Bearer ")
                    .append(lanToken).append('\n');
        }
        sb.append("方式: Streamable HTTP（POST、JSON-RPC 2.0）\n\n");
        sb.append("MCP設定JSONの例（Claude Code / Cursor）:\n")
                .append(configJson(configUrl, configToken))
                .append("\n\n");
        sb.append("curlでの疎通確認:\n")
                .append("curl -s -X POST ").append(curlUrl)
                .append(curlAuth)
                .append(" -H 'Content-Type: application/json'")
                .append(" -d '{\"jsonrpc\":\"2.0\",\"id\":1,")
                .append("\"method\":\"tools/call\",\"params\":")
                .append("{\"name\":\"get_status\",\"arguments\":{}}}'\n\n");
        sb.append("使えるツール（14件）: get_status（状態）, ")
                .append("list_projects（プロジェクト一覧）, ")
                .append("list_tracks（トラック一覧）, ")
                .append("get_track_analysis（解析）, ")
                .append("auto_mix（おまかせミックス）, ")
                .append("pitch_correct（ピッチ補正）, ")
                .append("create_harmony_voices（ハモリ生成）, ")
                .append("set_track_mixer（音量/パン/FX）, ")
                .append("export_audio（音声書き出し）, ")
                .append("export_stems（ステム）, ")
                .append("export_midi_notes（MIDI）, ")
                .append("export_handoff / import_handoff（受け渡し）, ")
                .append("render_video（動画書き出し）。\n")
                .append("リレー経由は1リクエスト16MiBまでです")
                .append("（大きい受け渡しはLAN接続か分割を）。")
                .append("録音開始と削除はMCPからできません")
                .append("（録音は本人がアプリで開始します）。\n\n");
        sb.append("接続できたらget_statusを呼んで、現在のプロジェクトと")
                .append("トラック数を確認し、結果を報告してください。");
        return sb.toString();
    }

    /** Voices for a harmony preset id (incl. chorus2/chorus4). */
    public static List<Harmony.Voice> harmonyVoices(String preset) {
        if ("chorus2".equals(preset)) return Harmony.chorusVoices(2);
        if ("chorus4".equals(preset)) return Harmony.chorusVoices(4);
        return Harmony.preset(preset == null ? "sandwich" : preset);
    }
}
