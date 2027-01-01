// utAIte WR-25 remote MCP relay core logic.
//
// This module holds everything testable. src/index.js re-exports only the
// Worker handler and the Durable Object classes, because the Workers
// runtime rejects other named exports (constants, helper classes).
//
// Public, multi-tenant, zero-registration service: anyone's phone can use
// it without an account, login, or email. On first activation the app
// generates a connection id (32 hex = 128 bit) and token (48 hex = 192 bit)
// and registers them here simply by connecting.
//
// The phone holds one outbound WebSocket to this relay. MCP clients POST
// JSON-RPC to the relay; the relay forwards each request over the phone's
// WebSocket and returns the phone's reply as the HTTP response. The relay
// never stores or logs JSON-RPC bodies or plain tokens.
//
// Fixed protocol (agreed with the Android side; do not change casually):
//   Phone:  GET  /phone/<32-hex connection id>   (WebSocket upgrade,
//           Authorization: Bearer <48-hex token>)
//   Client: POST /mcp/<id>            (Authorization: Bearer <token>)
//           POST /mcp/<id>/<token>    (for clients that cannot set headers)
//   Relay -> phone (WS text):
//     {"type":"request","requestId":"<uuid>","body":"<JSON-RPC string>",
//      "client":"<User-Agent>"}
//   Phone -> relay (WS text):
//     {"type":"response","requestId":"...","status":200,
//      "body":"<JSON-RPC response string or null>","sessionId":"<optional>"}
//
// Auth model: the Durable Object for a connection id stores only the
// SHA-256 hex hash of the token. The first phone connection registers the
// hash; later phone/client requests must match it (timing-safe compare).
// Unregistered id, wrong token, and malformed id/token all return the
// identical 404 response so the existence of an id is not leaked.
//
// One more route lives beside the MCP relay: GET /yt/search (YouTube
// search relay, see ./youtube.js). It shares only the per-IP rate limiter
// (in its own, stricter bucket) and touches no connection state.

import {
  DEFAULT_YT_SEARCH_RATE_LIMIT_PER_MINUTE,
  YT_CORS_HEADERS,
  handleYouTubeSearch,
  ytErrorResponse,
} from "./youtube.js";

export const DEFAULT_TIMEOUT_MS = 180_000;
export const DEFAULT_RATE_LIMIT_PER_MINUTE = 120;
export const DEFAULT_IP_RATE_LIMIT_PER_MINUTE = 1200;
export const DEFAULT_MAX_CONCURRENT_PER_CONNECTION = 16;
// 16 MiB, lowered from the initially discussed 64 MiB: a request body is
// held as a JS string in the Durable Object (128 MB memory) and re-sent as
// one WebSocket message, and Cloudflare caps received WebSocket messages
// at 32 MiB. 16 MiB keeps body + envelope + response comfortably inside
// both limits. Base64 payloads (import_handoff) therefore carry roughly
// 12 MB of binary; larger transfers should use the direct LAN/Tailscale
// connection. See README.
export const DEFAULT_MAX_BODY_BYTES = 16 * 1024 * 1024;
export const RATE_WINDOW_MS = 60_000;
export const REPLACED_CLOSE_CODE = 4001;
export const IP_SHARD_COUNT = 16;

const ID_RE = /^[0-9a-f]{32}$/;
const TOKEN_RE = /^[0-9a-f]{48}$/;
const SHA256_HEX_RE = /^[0-9a-f]{64}$/;
const TOKEN_HASH_KEY = "tokenHash";

export const OFFLINE_MESSAGE =
  "utAIte phone is offline. Open utAIte on the phone and enable remote MCP connection.";

// ---------------------------------------------------------------------------
// Pure helpers (unit-tested in test/relay.test.js)
// ---------------------------------------------------------------------------

export function isValidConnectionId(value) {
  return typeof value === "string" && ID_RE.test(value);
}

export function isValidToken(value) {
  return typeof value === "string" && TOKEN_RE.test(value);
}

/**
 * Parse a request pathname.
 * Returns one of:
 *   { kind: "root" }
 *   { kind: "phone", id }
 *   { kind: "mcp", id, pathToken }   pathToken may be null
 *   { kind: "yt-search" }            exactly /yt/search
 *   { kind: "invalid" }              under /phone/ or /mcp/ but malformed
 *   null                             unknown path
 */
export function parsePath(pathname) {
  if (pathname === "/") return { kind: "root" };
  if (pathname === "/yt/search") return { kind: "yt-search" };

  let m = /^\/phone\/([^/]+)$/.exec(pathname);
  if (m) {
    return isValidConnectionId(m[1])
      ? { kind: "phone", id: m[1] }
      : { kind: "invalid" };
  }
  if (pathname === "/phone" || pathname.startsWith("/phone/")) {
    return { kind: "invalid" };
  }

  m = /^\/mcp\/([^/]+)(?:\/([^/]+))?$/.exec(pathname);
  if (m) {
    const [, id, pathToken] = m;
    if (!isValidConnectionId(id)) return { kind: "invalid" };
    if (pathToken !== undefined && !isValidToken(pathToken)) {
      return { kind: "invalid" };
    }
    return { kind: "mcp", id, pathToken: pathToken ?? null };
  }
  if (pathname === "/mcp" || pathname.startsWith("/mcp/")) {
    return { kind: "invalid" };
  }

  return null;
}

/** Extract the token from an Authorization header, or null. */
export function parseBearer(headerValue) {
  if (typeof headerValue !== "string") return null;
  const m = /^Bearer[ \t]+([^ \t]+)[ \t]*$/i.exec(headerValue);
  return m ? m[1] : null;
}

export async function sha256Hex(text) {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(text),
  );
  return [...new Uint8Array(digest)]
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

/** Constant-time comparison for equal-length hex strings. */
export function timingSafeEqualHex(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  let diff = a.length ^ b.length;
  const len = Math.max(a.length, b.length);
  for (let i = 0; i < len; i++) {
    diff |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  }
  return diff === 0;
}

/**
 * Sliding-window rate limiter, kept in Durable Object memory.
 * Memory (not storage) is deliberate: writing storage on every request
 * would burn the free-plan rows-written quota and add latency. The trade-off
 * is that the window resets if the object is evicted/hibernated and later
 * recreated; while requests are arriving frequently the object stays awake,
 * so bursts are still limited. See README.
 */
export class RateLimiter {
  constructor(limit = DEFAULT_RATE_LIMIT_PER_MINUTE, windowMs = RATE_WINDOW_MS) {
    this.limit = limit;
    this.windowMs = windowMs;
    this.timestamps = [];
    this.lastSeen = 0;
  }

  /** Returns { allowed, retryAfterMs }. */
  check(now = Date.now()) {
    this.lastSeen = now;
    const cutoff = now - this.windowMs;
    while (this.timestamps.length && this.timestamps[0] <= cutoff) {
      this.timestamps.shift();
    }
    if (this.timestamps.length >= this.limit) {
      return {
        allowed: false,
        retryAfterMs: Math.max(0, this.timestamps[0] + this.windowMs - now),
      };
    }
    this.timestamps.push(now);
    return { allowed: true, retryAfterMs: 0 };
  }

  isExpired(now = Date.now()) {
    return now - this.lastSeen > this.windowMs;
  }
}

/**
 * Pending forwarded requests, keyed by requestId, held in DO memory.
 * A pending entry means an MCP client's fetch() is being awaited inside
 * this object, and its timeout timer is scheduled; both keep the object
 * awake (it cannot hibernate mid-request), so the map cannot be lost to
 * hibernation while a request is in flight. It can only be lost if the
 * object crashes or is forcibly evicted, in which case the client
 * connection fails and the client may retry. See README.
 */
export class PendingRequests {
  constructor() {
    this.map = new Map();
  }

  get size() {
    return this.map.size;
  }

  /**
   * Register a request. Returns a promise resolving to either the phone's
   * response payload or { timeout: true } / { offline: true }.
   */
  register(requestId, timeoutMs) {
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.map.delete(requestId)) resolve({ timeout: true });
      }, timeoutMs);
      // Node only (unit tests); Workers timers have no unref.
      if (timer && typeof timer.unref === "function") timer.unref();
      this.map.set(requestId, { resolve, timer });
    });
  }

  /** Resolve from a phone response. Returns false for unknown ids. */
  resolve(requestId, payload) {
    const entry = this.map.get(requestId);
    if (!entry) return false;
    this.map.delete(requestId);
    clearTimeout(entry.timer);
    entry.resolve(payload);
    return true;
  }

  /** Drop a pending entry without resolving (e.g. send failure). */
  cancel(requestId) {
    const entry = this.map.get(requestId);
    if (!entry) return false;
    this.map.delete(requestId);
    clearTimeout(entry.timer);
    return true;
  }

  /** Fail every pending request (phone disconnected). */
  rejectAllOffline() {
    const entries = [...this.map.values()];
    this.map.clear();
    for (const entry of entries) {
      clearTimeout(entry.timer);
      entry.resolve({ offline: true });
    }
    return entries.length;
  }
}

export function jsonRpcErrorBody(code, message) {
  return JSON.stringify({
    jsonrpc: "2.0",
    id: null,
    error: { code, message },
  });
}

export function offlineBody() {
  return jsonRpcErrorBody(-32002, OFFLINE_MESSAGE);
}

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers":
    "Authorization, Content-Type, Mcp-Session-Id, MCP-Protocol-Version",
  "Access-Control-Expose-Headers": "Mcp-Session-Id",
  "Access-Control-Max-Age": "86400",
};

function jsonResponse(status, body, extraHeaders = {}) {
  return new Response(body, {
    status,
    headers: {
      "Content-Type": "application/json",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function rpcErrorResponse(status, code, message, extraHeaders = {}) {
  return jsonResponse(status, jsonRpcErrorBody(code, message), extraHeaders);
}

/**
 * Uniform 404 for unregistered id, wrong token, malformed id/token, and
 * unknown paths. Identical status and body in every case so that probing
 * cannot tell whether a connection id exists.
 */
function notFoundResponse() {
  return jsonResponse(404, JSON.stringify({ error: "not_found" }));
}

function relayErrorResponse() {
  return rpcErrorResponse(
    502,
    -32000,
    "utAIte relay error. Please retry; if it persists, check that the phone app is running and remote MCP is enabled.",
  );
}

function positiveIntOr(value, fallback) {
  const n = Number.parseInt(value, 10);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

export function configFromEnv(env = {}) {
  return {
    timeoutMs: positiveIntOr(env.RELAY_TIMEOUT_MS, DEFAULT_TIMEOUT_MS),
    rateLimitPerMinute: positiveIntOr(
      env.RELAY_RATE_LIMIT_PER_MINUTE,
      DEFAULT_RATE_LIMIT_PER_MINUTE,
    ),
    ipRateLimitPerMinute: positiveIntOr(
      env.RELAY_IP_RATE_LIMIT_PER_MINUTE,
      DEFAULT_IP_RATE_LIMIT_PER_MINUTE,
    ),
    ytSearchRateLimitPerMinute: positiveIntOr(
      env.RELAY_YT_SEARCH_RATE_LIMIT_PER_MINUTE,
      DEFAULT_YT_SEARCH_RATE_LIMIT_PER_MINUTE,
    ),
    maxConcurrentPerConnection: positiveIntOr(
      env.RELAY_MAX_CONCURRENT_PER_CONNECTION,
      DEFAULT_MAX_CONCURRENT_PER_CONNECTION,
    ),
    maxBodyBytes: positiveIntOr(
      env.RELAY_MAX_BODY_BYTES,
      DEFAULT_MAX_BODY_BYTES,
    ),
  };
}

/** Read a request body as text, enforcing a byte limit. Throws {status:413}. */
export async function readBodyWithLimit(request, maxBytes) {
  const contentLength = request.headers.get("content-length");
  if (contentLength !== null) {
    const declared = Number.parseInt(contentLength, 10);
    if (Number.isFinite(declared) && declared > maxBytes) {
      const err = new Error("request body too large");
      err.status = 413;
      throw err;
    }
  }
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > maxBytes) {
      try {
        await reader.cancel();
      } catch {
        // ignore
      }
      const err = new Error("request body too large");
      err.status = 413;
      throw err;
    }
    chunks.push(value);
  }
  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(merged);
}

// ---------------------------------------------------------------------------
// Worker entry point: routing + per-IP rate limiting. Per-connection state
// lives in the connection's Durable Object.
// ---------------------------------------------------------------------------

/**
 * Per-IP rate limit check via sharded IpRateLimiter Durable Objects.
 * Returns a 429 Response if limited, or null to proceed.
 *
 * Why a DO and not the Cache API: cache counters are per-colo and
 * read-modify-write races let parallel floods through; a DO gives one
 * authoritative counter per IP. The cost is one extra Durable Object
 * request per relay request, which halves the free-plan DO request
 * headroom (see capacity estimate in README). Sharding by IP hash over
 * IP_SHARD_COUNT objects avoids a single global bottleneck object.
 * The plain IP never leaves the Worker: only its SHA-256 hash is sent.
 *
 * Fail-open: if the binding is missing or the limiter errors, requests
 * proceed. Availability of the relay wins over the abuse limit; the
 * per-connection limit and the 128/192-bit id/token entropy still apply.
 *
 * Buckets: the default bucket guards the MCP relay (1200/min/IP). The
 * "yt-search" bucket guards YouTube search separately and much more
 * strictly (20/min/IP, see youtube.js), so search traffic can neither
 * exhaust the MCP budget nor be hidden inside it. `limitedResponse`
 * builds the caller-visible 429 (JSON-RPC form for MCP, the /yt/search
 * contract form for search).
 */
async function checkIpRateLimit(
  request,
  env,
  { bucket = "default", limitedResponse = null } = {},
) {
  if (!env.IP_LIMITER) return null;
  try {
    const ip = request.headers.get("cf-connecting-ip") || "unknown";
    const ipHash = await sha256Hex(ip);
    const shard = Number.parseInt(ipHash.slice(0, 2), 16) % IP_SHARD_COUNT;
    const stub = env.IP_LIMITER.get(env.IP_LIMITER.idFromName(`shard-${shard}`));
    const res = await stub.fetch("https://relay.internal/ip-check", {
      method: "POST",
      headers: { "x-relay-ip-hash": ipHash, "x-relay-rate-bucket": bucket },
    });
    if (res.status === 429) {
      const retryAfter = res.headers.get("retry-after") || "60";
      if (limitedResponse) return limitedResponse(retryAfter);
      return rpcErrorResponse(429, -32005, "Rate limit exceeded.", {
        "Retry-After": retryAfter,
      });
    }
    return null;
  } catch {
    return null; // fail open, see above
  }
}

export const fetchHandler = {
  async fetch(request, env) {
    const url = new URL(request.url);
    const route = parsePath(url.pathname);

    try {
      if (route === null || route.kind === "invalid") {
        return notFoundResponse();
      }
      if (route.kind === "root") {
        if (request.method !== "GET") {
          return jsonResponse(
            405,
            JSON.stringify({ error: "method_not_allowed" }),
            { Allow: "GET" },
          );
        }
        return jsonResponse(
          200,
          JSON.stringify({ ok: true, service: "utaite-relay" }),
        );
      }

      if (route.kind === "yt-search") {
        if (request.method === "OPTIONS") {
          // CORS preflight (desktop WebView); no credentials involved.
          return new Response(null, {
            status: 204,
            headers: { ...YT_CORS_HEADERS },
          });
        }
        if (request.method !== "GET") {
          return new Response(
            JSON.stringify({
              ok: false,
              error: "method_not_allowed",
              message: "GETで検索してください",
            }),
            {
              status: 405,
              headers: {
                "Content-Type": "application/json",
                "Cache-Control": "no-store",
                Allow: "GET, OPTIONS",
                ...YT_CORS_HEADERS,
              },
            },
          );
        }
        return await handleYouTubeSearch(request, env, {
          checkRateLimit: () =>
            checkIpRateLimit(request, env, {
              bucket: "yt-search",
              limitedResponse: (retryAfter) =>
                ytErrorResponse("rate_limited", {
                  "Retry-After": retryAfter,
                }),
            }),
        });
      }

      if (route.kind === "mcp") {
        if (request.method === "OPTIONS") {
          // CORS preflight carries no credentials; answer without auth.
          // Answered for any well-formed id, registered or not, so it
          // leaks nothing about existence.
          return new Response(null, {
            status: 204,
            headers: { ...CORS_HEADERS },
          });
        }
        if (request.method !== "POST") {
          return jsonResponse(
            405,
            JSON.stringify({ error: "method_not_allowed" }),
            { Allow: "POST, OPTIONS" },
          );
        }
      }

      if (route.kind === "phone") {
        if (request.method !== "GET") {
          return jsonResponse(
            405,
            JSON.stringify({ error: "method_not_allowed" }),
            { Allow: "GET" },
          );
        }
        if (
          (request.headers.get("upgrade") || "").toLowerCase() !== "websocket"
        ) {
          return jsonResponse(
            426,
            JSON.stringify({ error: "upgrade_required" }),
            { Upgrade: "websocket" },
          );
        }
      }

      const limited = await checkIpRateLimit(request, env);
      if (limited) return limited;

      const stub = env.RELAY.get(env.RELAY.idFromName(route.id));
      return await stub.fetch(request);
    } catch {
      // Relay-side failure: still answer in JSON-RPC error form for MCP
      // clients, and in the /yt/search contract form for search. (If the
      // free-plan quota itself is exhausted, the Worker does not run at
      // all and Cloudflare returns its own error; that case cannot be
      // shaped here. See README.)
      if (route && route.kind === "yt-search") {
        return ytErrorResponse("upstream");
      }
      return relayErrorResponse();
    }
  },
};

// ---------------------------------------------------------------------------
// Durable Object: one instance per connection id.
// ---------------------------------------------------------------------------

export class UtaiteRelay {
  constructor(state, env) {
    this.state = state;
    this.env = env || {};
    this.config = configFromEnv(this.env);
    this.pending = new PendingRequests();
    this.rateLimiter = new RateLimiter(this.config.rateLimitPerMinute);
    this.inFlight = 0;
  }

  async fetch(request) {
    try {
      const url = new URL(request.url);
      const route = parsePath(url.pathname);
      if (!route || route.kind === "invalid" || route.kind === "root") {
        return notFoundResponse();
      }
      if (route.kind === "phone") return await this.handlePhone(request);
      return await this.handleMcp(request, route);
    } catch {
      return relayErrorResponse();
    }
  }

  async handlePhone(request) {
    if ((request.headers.get("upgrade") || "").toLowerCase() !== "websocket") {
      return jsonResponse(426, JSON.stringify({ error: "upgrade_required" }), {
        Upgrade: "websocket",
      });
    }
    const token = parseBearer(request.headers.get("authorization"));
    if (!isValidToken(token)) return notFoundResponse();

    const hash = await sha256Hex(token);
    const stored = await this.state.storage.get(TOKEN_HASH_KEY);
    if (stored === undefined || stored === null) {
      // First phone connection for this id registers the token hash.
      await this.state.storage.put(TOKEN_HASH_KEY, hash);
    } else if (!timingSafeEqualHex(hash, stored)) {
      return notFoundResponse();
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    // Hibernation API: the object may be evicted from memory while the
    // socket stays open, so an idle phone connection costs no duration.
    this.state.acceptWebSocket(server);
    try {
      server.serializeAttachment({ connectedAt: Date.now() });
    } catch {
      // Attachment is only used to pick the newest socket; not fatal.
    }

    // Last connection wins: one phone per connection id. Close older ones.
    for (const ws of this.state.getWebSockets()) {
      if (ws !== server) {
        try {
          ws.close(REPLACED_CLOSE_CODE, "replaced by a newer connection");
        } catch {
          // Already closing/closed.
        }
      }
    }

    return new Response(null, { status: 101, webSocket: client });
  }

  async handleMcp(request, route) {
    // Path token (for header-less clients) takes precedence over Bearer.
    const token =
      route.pathToken ?? parseBearer(request.headers.get("authorization"));
    if (!isValidToken(token)) return notFoundResponse();

    const hash = await sha256Hex(token);
    const stored = await this.state.storage.get(TOKEN_HASH_KEY);
    if (
      stored === undefined ||
      stored === null ||
      !timingSafeEqualHex(hash, stored)
    ) {
      return notFoundResponse();
    }

    // Cheap size rejection before consuming rate-limit budget.
    const contentLength = request.headers.get("content-length");
    if (contentLength !== null) {
      const declared = Number.parseInt(contentLength, 10);
      if (Number.isFinite(declared) && declared > this.config.maxBodyBytes) {
        return this.tooLargeResponse();
      }
    }

    // Rate limit after auth, so unauthenticated traffic cannot exhaust a
    // legitimate user's budget. (Unauthenticated floods are bounded by
    // the per-IP limit in the Worker instead.)
    const rate = this.rateLimiter.check();
    if (!rate.allowed) {
      return rpcErrorResponse(429, -32005, "Rate limit exceeded.", {
        "Retry-After": String(Math.ceil(rate.retryAfterMs / 1000)),
      });
    }

    // Concurrency cap per connection, including body upload time, so one
    // connection cannot pin unbounded memory/timers in this object.
    if (this.inFlight >= this.config.maxConcurrentPerConnection) {
      return rpcErrorResponse(
        429,
        -32005,
        "Too many concurrent requests for this connection.",
        { "Retry-After": "5" },
      );
    }
    this.inFlight++;
    try {
      return await this.forwardToPhone(request);
    } finally {
      this.inFlight--;
    }
  }

  tooLargeResponse() {
    const mib = Math.round(this.config.maxBodyBytes / (1024 * 1024));
    return rpcErrorResponse(
      413,
      -32006,
      `Request body too large. The relay limit is ${mib} MiB; use the direct LAN/Tailscale connection for larger transfers.`,
    );
  }

  async forwardToPhone(request) {
    let body;
    try {
      body = await readBodyWithLimit(request, this.config.maxBodyBytes);
    } catch (err) {
      if (err && err.status === 413) return this.tooLargeResponse();
      return relayErrorResponse();
    }

    const phone = this.currentPhoneSocket();
    if (!phone) {
      return jsonResponse(503, offlineBody());
    }

    const requestId = crypto.randomUUID();
    const resultPromise = this.pending.register(
      requestId,
      this.config.timeoutMs,
    );
    try {
      phone.send(
        JSON.stringify({
          type: "request",
          requestId,
          body,
          client: request.headers.get("user-agent") || "",
        }),
      );
    } catch {
      this.pending.cancel(requestId);
      return jsonResponse(503, offlineBody());
    }

    const result = await resultPromise;

    if (result.timeout) {
      const seconds = Math.round(this.config.timeoutMs / 1000);
      return rpcErrorResponse(
        504,
        -32003,
        `utAIte phone did not respond within ${seconds} seconds.`,
      );
    }
    if (result.offline) {
      return jsonResponse(503, offlineBody());
    }

    const status =
      Number.isInteger(result.status) &&
      result.status >= 100 &&
      result.status <= 599
        ? result.status
        : 200;
    const headers = {};
    if (typeof result.sessionId === "string" && result.sessionId.length > 0) {
      headers["Mcp-Session-Id"] = result.sessionId;
    }
    if (status === 202 && (result.body === null || result.body === undefined)) {
      return jsonResponse(202, "", headers);
    }
    return jsonResponse(
      status,
      typeof result.body === "string" ? result.body : "",
      headers,
    );
  }

  currentPhoneSocket() {
    let newest = null;
    let newestAt = -1;
    for (const ws of this.state.getWebSockets()) {
      if (ws.readyState !== 1) continue; // 1 = OPEN
      let connectedAt = 0;
      try {
        const attachment = ws.deserializeAttachment();
        if (attachment && typeof attachment.connectedAt === "number") {
          connectedAt = attachment.connectedAt;
        }
      } catch {
        // No attachment (e.g. socket from before a code update).
      }
      if (connectedAt >= newestAt) {
        newest = ws;
        newestAt = connectedAt;
      }
    }
    return newest;
  }

  // Hibernation API handlers. These run on a possibly fresh instance after
  // hibernation; pending requests cannot exist then (see PendingRequests),
  // so resolving an unknown requestId is a harmless no-op.

  async webSocketMessage(ws, message) {
    if (typeof message !== "string") return;
    let parsed;
    try {
      parsed = JSON.parse(message);
    } catch {
      return;
    }
    if (!parsed || parsed.type !== "response") return;
    if (typeof parsed.requestId !== "string") return;
    this.pending.resolve(parsed.requestId, {
      status: parsed.status,
      body: typeof parsed.body === "string" ? parsed.body : null,
      sessionId:
        typeof parsed.sessionId === "string" ? parsed.sessionId : undefined,
    });
  }

  async webSocketClose(ws, code, reason, wasClean) {
    this.failPendingIfPhoneGone(ws);
    try {
      ws.close(code, reason);
    } catch {
      // Already closed.
    }
  }

  async webSocketError(ws) {
    this.failPendingIfPhoneGone(ws);
  }

  failPendingIfPhoneGone(closingWs) {
    const remaining = this.state
      .getWebSockets()
      .filter((ws) => ws !== closingWs && ws.readyState === 1);
    if (remaining.length === 0) {
      // The phone went away mid-request; fail fast instead of waiting
      // for the full timeout. (Replacement closes keep a socket, so
      // in-flight requests are not failed by a reconnect.)
      this.pending.rejectAllOffline();
    }
  }
}

// ---------------------------------------------------------------------------
// Durable Object: per-IP rate limiter shards (see checkIpRateLimit).
// State is memory-only: counters reset if the shard is evicted, which is
// acceptable for abuse mitigation and avoids storage writes entirely.
// ---------------------------------------------------------------------------

export class IpRateLimiter {
  constructor(state, env) {
    this.state = state;
    this.config = configFromEnv(env || {});
    this.limiters = new Map(); // ipHash -> RateLimiter
  }

  async fetch(request) {
    const ipHash = request.headers.get("x-relay-ip-hash");
    if (!ipHash || !SHA256_HEX_RE.test(ipHash)) {
      return jsonResponse(400, JSON.stringify({ error: "bad_request" }));
    }
    // Separate counter per bucket (see checkIpRateLimit): YouTube search
    // gets its own strict limit and cannot consume the MCP budget.
    // Unknown bucket values fall back to the default bucket. The header
    // is only ever set by the Worker on this internal request.
    const bucket =
      request.headers.get("x-relay-rate-bucket") === "yt-search"
        ? "yt-search"
        : "default";
    const key = `${bucket}:${ipHash}`;
    let limiter = this.limiters.get(key);
    if (!limiter) {
      limiter = new RateLimiter(
        bucket === "yt-search"
          ? this.config.ytSearchRateLimitPerMinute
          : this.config.ipRateLimitPerMinute,
      );
      this.limiters.set(key, limiter);
    }
    const rate = limiter.check();
    if (this.limiters.size > 5000) this.prune();
    if (!rate.allowed) {
      return jsonResponse(429, JSON.stringify({ error: "rate_limited" }), {
        "Retry-After": String(Math.ceil(rate.retryAfterMs / 1000)),
      });
    }
    return jsonResponse(200, JSON.stringify({ ok: true }));
  }

  prune(now = Date.now()) {
    for (const [ipHash, limiter] of this.limiters) {
      if (limiter.isExpired(now)) this.limiters.delete(ipHash);
    }
  }
}
