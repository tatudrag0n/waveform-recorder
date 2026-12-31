/**
 * Remote MCP relay client (phone role).
 *
 * Protocol (relay/README.md): connect out to
 *   wss://utaite.mct-official.com/phone/<connectionId>
 * with `Authorization: Bearer <token>`, receive
 *   {"type":"request","requestId","body","client"}
 * and reply
 *   {"type":"response","requestId","status","body","sessionId"}.
 *
 * Transport note: the browser WebSocket API cannot set an Authorization
 * header, and the relay requires it for the phone role. In Tauri we use
 * @tauri-apps/plugin-websocket (Rust side, headers supported) — the Tauri
 * shell must register that plugin. In a plain browser the connection
 * cannot be established; the UI says so instead of failing silently.
 */
import { isTauri } from "../app/files";
import { handleJsonRpc } from "./rpc";
import type { McpHost } from "./tools";

export const RELAY_BASE = "https://utaite.mct-official.com";
const ID_KEY = "utaite-relay-id";
const TOKEN_KEY = "utaite-relay-token";
const ENABLED_KEY = "utaite-relay-enabled";

const hex = (bytes: number) =>
  Array.from(crypto.getRandomValues(new Uint8Array(bytes)), (b) =>
    b.toString(16).padStart(2, "0")).join("");

export interface RelayCredentials { id: string; token: string }

export function loadCredentials(): RelayCredentials {
  let id = localStorage.getItem(ID_KEY);
  let token = localStorage.getItem(TOKEN_KEY);
  if (!id || !/^[0-9a-f]{32}$/.test(id) || !token || !/^[0-9a-f]{48}$/.test(token)) {
    id = hex(16); token = hex(24); // 128bit id / 192bit token
    localStorage.setItem(ID_KEY, id);
    localStorage.setItem(TOKEN_KEY, token);
  }
  return { id, token };
}

/** Regenerating changes BOTH id and token (relay registers hash per id). */
export function regenerateCredentials(): RelayCredentials {
  const creds = { id: hex(16), token: hex(24) };
  localStorage.setItem(ID_KEY, creds.id);
  localStorage.setItem(TOKEN_KEY, creds.token);
  return creds;
}

export const relayEnabled = () => localStorage.getItem(ENABLED_KEY) === "1";
export const setRelayEnabled = (on: boolean) =>
  localStorage.setItem(ENABLED_KEY, on ? "1" : "0");

export const mcpUrlWithToken = (c: RelayCredentials) => `${RELAY_BASE}/mcp/${c.id}/${c.token}`;
export const mcpUrlHeaderAuth = (c: RelayCredentials) => `${RELAY_BASE}/mcp/${c.id}`;

/** Paste-ready prompt for ChatGPT / Claude. Contains the token — warn in UI. */
export function connectionPrompt(c: RelayCredentials): string {
  return [
    "utAIte WR-25のMCPサーバーに接続してください。utAIteは歌唱の録音・ピッチ編集・ハモリ生成・ミックス・音声/動画書き出しを担当するアプリで、これはWindows版です。",
    "",
    "接続URL（トークン入り）:",
    mcpUrlWithToken(c),
    "",
    "ヘッダー認証できるクライアント（Claude Code / Cursor等）はこちら:",
    `${mcpUrlHeaderAuth(c)} に Authorization: Bearer ${c.token}`,
    "",
    "方式: Streamable HTTP（POST、JSON-RPC 2.0）",
    "",
    "MCP設定JSONの例（Claude Code / Cursor）:",
    JSON.stringify({ mcpServers: { utaite: { type: "http", url: mcpUrlHeaderAuth(c), headers: { Authorization: `Bearer ${c.token}` } } } }),
    "",
    "ChatGPTの場合: 開発者モードを有効化し、設定→コネクタ→カスタムコネクタ追加で上のトークン入りURLを貼り、認証は「なし」を選んでください。",
    "",
    "使えるツール（14件）: get_status（状態）, list_projects（プロジェクト一覧）, list_tracks（トラック一覧）, get_track_analysis（解析）, auto_mix（おまかせミックス）, pitch_correct（ピッチ補正）, create_harmony_voices（ハモリ生成）, set_track_mixer（音量/パン/FX）, export_audio（音声書き出し・base64返却）, export_stems（ステムzip）, export_midi_notes（MIDI）, export_handoff / import_handoff（受け渡し）, render_video（動画書き出し）。",
    "録音開始と削除はMCPからできません（録音は本人がアプリで開始します）。",
    "",
    "接続できたらget_statusを呼んで、現在のプロジェクトとトラック数を確認し、結果を報告してください。",
  ].join("\n");
}

export type RelayStatus =
  | { state: "off" }
  | { state: "connecting" }
  | { state: "connected" }
  | { state: "unavailable"; reason: string }
  | { state: "replaced" }
  | { state: "error"; reason: string };

interface Transport {
  send(text: string): Promise<void>;
  disconnect(): Promise<void>;
}

export class RelayClient {
  private transport: Transport | null = null;
  private stopped = true;
  private retryMs = 1000;
  private retryTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(
    private host: McpHost,
    private onStatus: (s: RelayStatus) => void,
  ) {}

  async start(creds: RelayCredentials): Promise<void> {
    this.stop();
    this.stopped = false;
    if (!isTauri()) {
      this.onStatus({
        state: "unavailable",
        reason: "ブラウザのWebSocketはAuthorizationヘッダーを付けられないため、リレー接続はTauri版でのみ有効です",
      });
      return;
    }
    await this.connect(creds);
  }

  stop(): void {
    this.stopped = true;
    if (this.retryTimer) clearTimeout(this.retryTimer);
    this.retryTimer = null;
    void this.transport?.disconnect().catch(() => {});
    this.transport = null;
    this.onStatus({ state: "off" });
  }

  private async connect(creds: RelayCredentials): Promise<void> {
    if (this.stopped) return;
    this.onStatus({ state: "connecting" });
    try {
      const { default: TauriWebSocket } = await import("@tauri-apps/plugin-websocket");
      const ws = await TauriWebSocket.connect(
        `wss://utaite.mct-official.com/phone/${creds.id}`,
        { headers: { Authorization: `Bearer ${creds.token}` } },
      );
      if (this.stopped) { await ws.disconnect().catch(() => {}); return; }
      this.transport = {
        send: (text) => ws.send(text),
        disconnect: () => ws.disconnect(),
      };
      this.retryMs = 1000;
      this.onStatus({ state: "connected" });
      ws.addListener((msg) => {
        if (msg.type === "Text") void this.onMessage(msg.data);
        else if (msg.type === "Close") {
          const code = msg.data?.code ?? 0;
          this.transport = null;
          if (code === 4001) {
            // Last connection wins: another app instance took over.
            this.stopped = true;
            this.onStatus({ state: "replaced" });
          } else if (!this.stopped) {
            this.scheduleRetry(creds);
          }
        }
      });
    } catch (e) {
      if (this.stopped) return;
      this.onStatus({ state: "error", reason: e instanceof Error ? e.message : String(e) });
      this.scheduleRetry(creds);
    }
  }

  private scheduleRetry(creds: RelayCredentials): void {
    if (this.stopped) return;
    this.retryTimer = setTimeout(() => void this.connect(creds), this.retryMs);
    this.retryMs = Math.min(30000, this.retryMs * 2);
  }

  private async onMessage(text: string): Promise<void> {
    let req: { type?: string; requestId?: string; body?: string };
    try { req = JSON.parse(text); } catch { return; }
    if (req.type !== "request" || !req.requestId || typeof req.body !== "string") return;
    const outcome = await handleJsonRpc(req.body, this.host);
    await this.transport?.send(JSON.stringify({
      type: "response",
      requestId: req.requestId,
      status: outcome.status,
      body: outcome.body,
      ...(outcome.sessionId ? { sessionId: outcome.sessionId } : {}),
    })).catch(() => {});
  }
}
