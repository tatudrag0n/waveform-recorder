import { useEffect, useRef, useState } from "react";
import { THEMES, type ThemeDef } from "../app/themes";
import { fmtTime, projectDuration, type AppProject, type Lane } from "../app/model";
import { AUTOMATION_RANGES } from "../dsp/automation";
import { defaultCleanup } from "../dsp/cleanup";
import type { AutomationParam } from "../types/studio";
import type { RelayCredentials, RelayStatus } from "../mcp/relay";
import { connectionPrompt, mcpUrlHeaderAuth, mcpUrlWithToken } from "../mcp/relay";
import { Group, Key, Slider, Toggle } from "./ui";

/* ---------------- Track panel: FX / cleanup / automation / takes ---------------- */

export function TrackPanel(props: {
  lane: Lane | null;
  duration: number;
  selection: { start: number; end: number } | null;
  onChange: (lane: Lane, label?: string) => void;
  onAdoptTake: (takeId: string) => void;
  onCompTake: (takeId: string) => void;
  onDeleteTake: (takeId: string) => void;
}) {
  const [autoParam, setAutoParam] = useState<AutomationParam>("volumeDb");
  const lane = props.lane;
  if (!lane) return <div className="panel-body"><p className="note">トラックを選んでください</p></div>;
  const fx = lane.fx;
  const patchFx = (patch: Partial<Lane["fx"]>) =>
    props.onChange({ ...lane, fx: { ...fx, ...patch } });
  const cleanup = lane.cleanup ?? defaultCleanup();
  const patchCleanup = (patch: Partial<typeof cleanup>) =>
    props.onChange({ ...lane, cleanup: { ...cleanup, ...patch } });

  return (
    <div className="panel-body">
      <Group title={`EQ — ${lane.name}`}>
        <Toggle label="EQ有効" on={fx.eq.enabled}
          onChange={(on) => patchFx({ eq: { ...fx.eq, enabled: on } })} />
        <Slider label="低域" value={fx.eq.lowGain} min={-15} max={15} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => patchFx({ eq: { ...fx.eq, enabled: true, lowGain: v } })} />
        <Slider label="中域" value={fx.eq.midGain} min={-15} max={15} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => patchFx({ eq: { ...fx.eq, enabled: true, midGain: v } })} />
        <Slider label="高域" value={fx.eq.highGain} min={-15} max={15} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => patchFx({ eq: { ...fx.eq, enabled: true, highGain: v } })} />
        <Toggle label="ローカット" on={fx.eq.hpfEnabled}
          onChange={(on) => patchFx({ eq: { ...fx.eq, enabled: true, hpfEnabled: on } })} />
      </Group>
      <Group title="コンプ / ディエッサー">
        <Toggle label="コンプ有効" on={fx.comp.enabled}
          onChange={(on) => patchFx({ comp: { ...fx.comp, enabled: on } })} />
        <Slider label="しきい値" value={fx.comp.threshold} min={-50} max={0} step={0.5} format={(v) => `${v.toFixed(0)}dB`}
          onChange={(v) => patchFx({ comp: { ...fx.comp, enabled: true, threshold: v } })} />
        <Slider label="レシオ" value={fx.comp.ratio} min={1} max={20} step={0.1} format={(v) => `${v.toFixed(1)}:1`}
          onChange={(v) => patchFx({ comp: { ...fx.comp, enabled: true, ratio: v } })} />
        <Slider label="メイク" value={fx.comp.makeupDb} min={-6} max={24} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => patchFx({ comp: { ...fx.comp, enabled: true, makeupDb: v } })} />
        <Slider label="歯擦音" value={fx.comp.deEsserAmount} min={0} max={1}
          format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchFx({ comp: { ...fx.comp, enabled: true, deEsserAmount: v } })} />
      </Group>
      <Group title="サチュレーション / ダブラー">
        <Slider label="歪み量" value={fx.sat.drive} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchFx({ sat: { ...fx.sat, enabled: v > 0.01, drive: v, mix: Math.min(1, v + 0.2) } })} />
        <Slider label="ダブラー" value={fx.mod.mix} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchFx({ mod: { ...fx.mod, enabled: v > 0.01, mode: "doubler", mix: v } })} />
      </Group>
      <Group title="空間系センド">
        <Slider label="リバーブ" value={lane.sendReverb} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => props.onChange({ ...lane, sendReverb: v })} />
        <Slider label="ディレイ" value={lane.sendDelay} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => props.onChange({ ...lane, sendDelay: v })} />
      </Group>
      <Group title="クリーンアップ">
        <Toggle label="有効" on={cleanup.enabled} onChange={(on) => patchCleanup({ enabled: on })} />
        <Slider label="ゲート" value={cleanup.gateThresholdDb} min={-80} max={-20} step={1} format={(v) => `${v.toFixed(0)}dB`}
          onChange={(v) => patchCleanup({ enabled: true, gateThresholdDb: v })} />
        <Slider label="ブレス" value={cleanup.breathReduction} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchCleanup({ enabled: true, breathReduction: v })} />
        <Slider label="ノイズ" value={cleanup.noiseReduction} min={0} max={1} format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchCleanup({ enabled: true, noiseReduction: v })} />
        <Toggle label="無音区間を切る" on={cleanup.silenceGate}
          onChange={(on) => patchCleanup({ enabled: true, silenceGate: on })} />
      </Group>
      <Group title="オートメーション">
        <div className="btn-row">
          {([["volumeDb", "音量"], ["pan", "パン"], ["sendReverb", "リバーブ"], ["sendDelay", "ディレイ"]] as [AutomationParam, string][])
            .map(([p, label]) => (
              <Key key={p} small variant={autoParam === p ? "accent-on" : ""}
                onClick={() => setAutoParam(p)}>{label}</Key>
            ))}
        </div>
        <AutomationEditor lane={lane} param={autoParam} duration={Math.max(4, props.duration)}
          onChange={props.onChange} />
        <p className="note">クリックで点追加、ドラッグで移動、右クリックで削除。再生と書き出しに反映されます。</p>
      </Group>
      <Group title={`テイク（${lane.takes.length}）`}>
        {lane.takes.length === 0 && <p className="note">録音するとテイクがここに溜まります。</p>}
        {lane.takes.map((t) => (
          <div className="take-row" key={t.id}>
            <span className="nm">{t.name}（{fmtTime(t.channels[0].length / t.sampleRate)}）</span>
            <Key small onClick={() => props.onAdoptTake(t.id)} title="このテイクを本編にする">採用</Key>
            <Key small disabled={!props.selection} onClick={() => props.onCompTake(t.id)}
              title="選択範囲だけこのテイクへ差し替える（コンピング）">範囲差替</Key>
            <Key small onClick={() => props.onDeleteTake(t.id)}>消す</Key>
          </div>
        ))}
        {!props.selection && lane.takes.length > 0 &&
          <p className="note">LCD波形をドラッグして範囲を選ぶと「範囲差替」が使えます。</p>}
      </Group>
    </div>
  );
}

function AutomationEditor(props: {
  lane: Lane; param: AutomationParam; duration: number;
  onChange: (lane: Lane, label?: string) => void;
}) {
  const ref = useRef<HTMLCanvasElement>(null);
  const dragIdx = useRef<number | null>(null);
  const range = AUTOMATION_RANGES[props.param];
  const points = props.lane.automation?.[props.param] ?? [];
  const W = 308, H = 92;

  useEffect(() => {
    const canvas = ref.current; if (!canvas) return;
    const g = canvas.getContext("2d")!;
    g.fillStyle = "#141417"; g.fillRect(0, 0, W, H);
    g.strokeStyle = "rgba(255,255,255,.14)";
    g.beginPath(); g.moveTo(0, H / 2); g.lineTo(W, H / 2); g.stroke();
    const x = (t: number) => (t / props.duration) * W;
    const y = (v: number) => H - ((v - range.min) / (range.max - range.min)) * H;
    g.strokeStyle = "#A78BFA"; g.lineWidth = 2; g.beginPath();
    const sorted = [...points].sort((a, b) => a.time - b.time);
    if (sorted.length === 0) {
      const fallback = props.param === "volumeDb" ? props.lane.volumeDb
        : props.param === "pan" ? props.lane.pan
        : props.param === "sendReverb" ? props.lane.sendReverb : props.lane.sendDelay;
      g.moveTo(0, y(fallback)); g.lineTo(W, y(fallback));
    } else {
      g.moveTo(0, y(sorted[0].value));
      for (const p of sorted) g.lineTo(x(p.time), y(p.value));
      g.lineTo(W, y(sorted[sorted.length - 1].value));
    }
    g.stroke();
    g.fillStyle = "#FFCC02";
    for (const p of sorted) { g.beginPath(); g.arc(x(p.time), y(p.value), 4.5, 0, Math.PI * 2); g.fill(); }
  });

  const toPoint = (e: React.PointerEvent) => {
    const r = ref.current!.getBoundingClientRect();
    const time = Math.max(0, Math.min(props.duration, ((e.clientX - r.left) / r.width) * props.duration));
    const value = range.min + (1 - (e.clientY - r.top) / r.height) * (range.max - range.min);
    return { time, value: Math.max(range.min, Math.min(range.max, value)) };
  };
  const setPoints = (pts: { time: number; value: number }[]) =>
    props.onChange({
      ...props.lane,
      automation: { ...props.lane.automation, [props.param]: pts },
    }, "オートメーション");

  return (
    <canvas ref={ref} width={W} height={H}
      style={{ width: "100%", height: H, borderRadius: 3, cursor: "crosshair", marginTop: 6 }}
      onPointerDown={(e) => {
        const p = toPoint(e);
        const sorted = [...points].sort((a, b) => a.time - b.time);
        const near = sorted.findIndex((q) => Math.abs(q.time - p.time) < props.duration * 0.02);
        if (e.button === 2) {
          if (near >= 0) setPoints(sorted.filter((_, i) => i !== near));
          return;
        }
        (e.target as HTMLElement).setPointerCapture(e.pointerId);
        if (near >= 0) { dragIdx.current = near; sorted[near] = p; }
        else { sorted.push(p); sorted.sort((a, b) => a.time - b.time); dragIdx.current = sorted.indexOf(p); }
        setPoints(sorted);
      }}
      onPointerMove={(e) => {
        if (dragIdx.current == null) return;
        const sorted = [...points].sort((a, b) => a.time - b.time);
        if (!sorted[dragIdx.current]) return;
        sorted[dragIdx.current] = toPoint(e);
        setPoints(sorted);
      }}
      onPointerUp={() => { dragIdx.current = null; }}
      onContextMenu={(e) => e.preventDefault()}
    />
  );
}

/* ---------------- Export panel ---------------- */

export function ExportPanel(props: {
  project: AppProject;
  busy: string | null;
  onMasterChange: (patch: Partial<AppProject["master"]>, label?: string) => void;
  onExport: (kind: "wav" | "mp3" | "stems" | "midi" | "handoff" | "video",
    opts: { normalize: boolean; videoStyle: "waveform" | "tracks"; aspect: "9:16" | "16:9" | "1:1" }) => void;
  onReferenceMatch: () => void;
  onProfileMaster: (profileId: string) => void;
}) {
  const [normalize, setNormalize] = useState(true);
  const [videoStyle, setVideoStyle] = useState<"waveform" | "tracks">("waveform");
  const [aspect, setAspect] = useState<"9:16" | "16:9" | "1:1">("9:16");
  const m = props.project.master;
  const opts = { normalize, videoStyle, aspect };
  const dis = !!props.busy;
  return (
    <div className="panel-body">
      <Group title="マスター">
        <Slider label="目標" value={m.targetLufs ?? -8.5} min={-20} max={-5} step={0.1}
          format={(v) => `${v.toFixed(1)} LUFS`}
          onChange={(v) => props.onMasterChange({ targetLufs: v })} />
        <Toggle label="ラウドネス正規化" on={normalize} onChange={setNormalize} />
        <Toggle label="リミッター" on={m.limiterEnabled}
          onChange={(on) => props.onMasterChange({ limiterEnabled: on })} />
        <Toggle label="グルーコンプ" on={m.glueEnabled}
          onChange={(on) => props.onMasterChange({ glueEnabled: on })} />
        <Slider label="低域EQ" value={m.eqLowDb} min={-6} max={6} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => props.onMasterChange({ eqLowDb: v })} />
        <Slider label="高域EQ" value={m.eqHighDb} min={-6} max={6} step={0.1} format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => props.onMasterChange({ eqHighDb: v })} />
        <div className="btn-row" style={{ marginTop: 6 }}>
          <Key small disabled={dis} onClick={props.onReferenceMatch}>リファレンスに寄せる</Key>
          <Key small disabled={dis} onClick={() => props.onProfileMaster("loud")}>投稿向け -8.5</Key>
          <Key small disabled={dis} onClick={() => props.onProfileMaster("streaming")}>配信 -14</Key>
          <Key small disabled={dis} onClick={() => props.onProfileMaster("natural")}>自然 -16</Key>
        </div>
        <p className="note">正規化は真ピーク-1dBTPを上限に目標LUFSへ寄せます。</p>
      </Group>
      <Group title="音声書き出し">
        <div className="btn-row">
          <Key variant="primary" disabled={dis} onClick={() => props.onExport("wav", opts)}>WAV</Key>
          <Key disabled={dis} onClick={() => props.onExport("mp3", opts)}>MP3</Key>
          <Key disabled={dis} onClick={() => props.onExport("stems", opts)}>ステムzip</Key>
          <Key disabled={dis} onClick={() => props.onExport("midi", opts)}>MIDI</Key>
        </div>
        <p className="note">MIDIは選択中トラックの音符を書き出します。</p>
      </Group>
      <Group title="受け渡し（HanautAI）">
        <div className="btn-row">
          <Key disabled={dis} onClick={() => props.onExport("handoff", opts)}>受け渡しzipを書き出す</Key>
        </div>
        <p className="note">project.json＋tracks/*.wav のzip。読み込みはプロジェクトパネルから。</p>
      </Group>
      <Group title="動画書き出し">
        <div className="btn-row">
          <Key small variant={videoStyle === "waveform" ? "accent-on" : ""} onClick={() => setVideoStyle("waveform")}>波形</Key>
          <Key small variant={videoStyle === "tracks" ? "accent-on" : ""} onClick={() => setVideoStyle("tracks")}>トラック映像</Key>
          {(["9:16", "16:9", "1:1"] as const).map((a) => (
            <Key key={a} small variant={aspect === a ? "accent-on" : ""} onClick={() => setAspect(a)}>{a}</Key>
          ))}
        </div>
        <div className="btn-row" style={{ marginTop: 6 }}>
          <Key variant="primary" disabled={dis} onClick={() => props.onExport("video", opts)}>動画を書き出す</Key>
        </div>
        <p className="note">Canvas＋MediaRecorderの実時間レンダリングです（曲の長さだけかかります）。形式は環境依存で、mp4が使える環境ではmp4、通常はwebmになります。</p>
      </Group>
      {props.busy && <p className="note">{props.busy}</p>}
    </div>
  );
}

/* ---------------- Project panel ---------------- */

export function ProjectPanel(props: {
  project: AppProject;
  saved: { id: string; name: string; updatedAt: number }[];
  onSave: () => void;
  onNew: () => void;
  onOpen: (id: string) => void;
  onDeleteSaved: (id: string) => void;
  onImportHandoff: () => void;
  onImportAudio: () => void;
}) {
  return (
    <div className="panel-body">
      <Group title="現在のプロジェクト">
        <p className="note">
          {props.project.name} / {props.project.tracks.length}トラック / {fmtTime(projectDuration(props.project))} / BPM {props.project.bpm}
        </p>
        <div className="btn-row" style={{ marginTop: 6 }}>
          <Key variant="primary" onClick={props.onSave}>保存</Key>
          <Key onClick={props.onNew}>新規</Key>
          <Key onClick={props.onImportAudio}>伴奏を取り込む</Key>
          <Key onClick={props.onImportHandoff}>受け渡しzipを開く</Key>
        </div>
        <p className="note">自動保存が常時走っています（この端末内）。保存ボタンは名前付きで残します。</p>
      </Group>
      <Group title="最近のプロジェクト">
        {props.saved.length === 0 && <p className="note">まだありません。</p>}
        {props.saved.map((s) => (
          <div className="proj-row" key={s.id}>
            <span className="nm">{s.name}</span>
            <span className="note">{new Date(s.updatedAt).toLocaleDateString("ja-JP")}</span>
            <Key small onClick={() => props.onOpen(s.id)}>開く</Key>
            <Key small onClick={() => props.onDeleteSaved(s.id)}>消す</Key>
          </div>
        ))}
      </Group>
    </div>
  );
}

/* ---------------- Settings panel: theme + MCP ---------------- */

export function SettingsPanel(props: {
  theme: ThemeDef;
  onTheme: (t: ThemeDef) => void;
  creds: RelayCredentials;
  relayOn: boolean;
  relayStatus: RelayStatus;
  onRelayToggle: (on: boolean) => void;
  onRegenerate: () => void;
  notify: (msg: string) => void;
}) {
  const copy = async (text: string, label: string) => {
    try { await navigator.clipboard.writeText(text); props.notify(`${label}をコピーしました`); }
    catch { props.notify("コピーできませんでした。手動で選択してください"); }
  };
  const statusText = {
    off: "停止中", connecting: "接続中…", connected: "接続中（AIから操作できます）",
    unavailable: props.relayStatus.state === "unavailable" ? props.relayStatus.reason : "",
    replaced: "別の端末・アプリが同じURLで接続したため停止しました",
    error: props.relayStatus.state === "error" ? `接続エラー: ${props.relayStatus.reason}（自動再接続中）` : "",
  }[props.relayStatus.state];
  return (
    <div className="panel-body">
      <Group title="本体カラー">
        <div className="theme-grid">
          {THEMES.map((t) => (
            <button key={t.name} className={`theme-chip ${props.theme.name === t.name ? "sel" : ""}`}
              style={{ background: t.chassis, color: t.text }}
              onClick={() => props.onTheme(t)}>{t.name}</button>
          ))}
        </div>
        <p className="note">筐体・キー・シルク・ベゼルまで丸ごと色が変わります。</p>
      </Group>
      <Group title="MCPリモート接続（AI連携）">
        <Toggle label="リモート接続を有効にする" on={props.relayOn} onChange={props.onRelayToggle} />
        <p className="note" style={{ marginTop: 4 }}>状態: {statusText}</p>
        <p className="silk" style={{ marginTop: 8 }}>接続URL（トークン入り）</p>
        <div className="mono-box">{mcpUrlWithToken(props.creds)}</div>
        <p className="silk" style={{ marginTop: 8 }}>ヘッダー認証用URL</p>
        <div className="mono-box">{mcpUrlHeaderAuth(props.creds)}</div>
        <div className="btn-row" style={{ marginTop: 8 }}>
          <Key variant="primary" onClick={() => void copy(connectionPrompt(props.creds), "接続用プロンプト")}>
            接続用プロンプトをコピー
          </Key>
          <Key onClick={() => void copy(mcpUrlWithToken(props.creds), "接続URL")}>URLだけコピー</Key>
          <Key onClick={props.onRegenerate}>接続URL再生成</Key>
        </div>
        <p className="warn" style={{ marginTop: 8 }}>
          プロンプトとURLにはトークンが含まれます。知っている人は誰でもこのプロジェクトを操作・書き出しできるので、共有しないでください。漏れたら再生成で旧URLを無効化できます。
        </p>
        <p className="note">
          ChatGPT: 開発者モード→コネクタ→カスタムコネクタにURLを貼り認証「なし」。
          Claude Code / Cursor: プロンプトをそのまま貼るか設定JSONを使ってください。
          録音開始と削除はMCPからできません。
        </p>
      </Group>
    </div>
  );
}
