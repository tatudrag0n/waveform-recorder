/**
 * JSON-RPC 2.0 / MCP dispatch. Pure string-in/string-out so it is unit
 * testable and transport-agnostic (relay WebSocket today).
 * Notifications return status 202 with null body (relay contract).
 */
import { TOOLS, type McpHost } from "./tools";

export interface RpcOutcome { status: number; body: string | null; sessionId?: string }

const err = (id: unknown, code: number, message: string) =>
  JSON.stringify({ jsonrpc: "2.0", id: id ?? null, error: { code, message } });
const ok = (id: unknown, result: unknown) =>
  JSON.stringify({ jsonrpc: "2.0", id: id ?? null, result });

export async function handleJsonRpc(body: string, host: McpHost): Promise<RpcOutcome> {
  let msg: unknown;
  try { msg = JSON.parse(body); } catch {
    return { status: 200, body: err(null, -32700, "Parse error") };
  }
  if (Array.isArray(msg)) {
    const outs: string[] = [];
    for (const m of msg) {
      const r = await handleOne(m, host);
      if (r.body) outs.push(r.body);
    }
    return outs.length
      ? { status: 200, body: `[${outs.join(",")}]` }
      : { status: 202, body: null };
  }
  return handleOne(msg, host);
}

async function handleOne(msg: unknown, host: McpHost): Promise<RpcOutcome> {
  const m = msg as { id?: unknown; method?: string; params?: Record<string, unknown> };
  const isNotification = m.id === undefined || m.id === null;
  switch (m.method) {
    case "initialize": {
      const requested = (m.params?.protocolVersion as string) || "2025-03-26";
      return {
        status: 200,
        sessionId: `utaite-desktop-${Date.now().toString(36)}`,
        body: ok(m.id, {
          protocolVersion: requested,
          capabilities: { tools: {} },
          serverInfo: { name: "utaite-wr25-desktop", version: "0.2.0" },
          instructions: "utAIte WR-25 (Windows) の歌唱スタジオ。録音開始と削除はできません。",
        }),
      };
    }
    case "ping":
      return { status: 200, body: ok(m.id, {}) };
    case "tools/list":
      return {
        status: 200,
        body: ok(m.id, {
          tools: TOOLS.map(({ name, description, inputSchema }) => ({ name, description, inputSchema })),
        }),
      };
    case "tools/call": {
      const name = m.params?.name as string;
      const args = (m.params?.arguments as Record<string, unknown>) ?? {};
      const tool = TOOLS.find((t) => t.name === name);
      if (!tool) return { status: 200, body: err(m.id, -32602, `Unknown tool: ${name}`) };
      try {
        const result = await tool.run(host, args);
        return {
          status: 200,
          body: ok(m.id, {
            content: [{ type: "text", text: JSON.stringify(result) }],
            structuredContent: result,
            isError: false,
          }),
        };
      } catch (e) {
        return {
          status: 200,
          body: ok(m.id, {
            content: [{ type: "text", text: e instanceof Error ? e.message : String(e) }],
            isError: true,
          }),
        };
      }
    }
    default:
      if (isNotification || (m.method ?? "").startsWith("notifications/")) {
        return { status: 202, body: null };
      }
      return { status: 200, body: err(m.id, -32601, `Method not found: ${m.method}`) };
  }
}
