// Unit tests for the relay core logic with a mock Durable Object
// environment. Zero dependencies: run with `npm test` (node --test).
//
// Node's Response rejects status 101 and there is no WebSocketPair, so both
// are stubbed here. The real wire behaviour is verified separately against
// `wrangler dev` by test/e2e-local.mjs.

import { test } from "node:test";
import assert from "node:assert/strict";

// --- Mock Cloudflare globals ------------------------------------------------

class MockWebSocket {
  constructor() {
    this.readyState = 1; // OPEN
    this.sent = [];
    this.closedWith = null;
    this.attachment = null;
  }
  send(data) {
    if (this.readyState !== 1) throw new Error("socket not open");
    this.sent.push(data);
  }
  close(code, reason) {
    this.closedWith = { code, reason };
    this.readyState = 3; // CLOSED
  }
  serializeAttachment(value) {
    this.attachment = value;
  }
  deserializeAttachment() {
    return this.attachment;
  }
}

class MockWebSocketPair {
  constructor() {
    this[0] = new MockWebSocket(); // client
    this[1] = new MockWebSocket(); // server
  }
}
globalThis.WebSocketPair = MockWebSocketPair;

const RealResponse = globalThis.Response;
class MockResponse extends RealResponse {
  constructor(body, init = {}) {
    if (init.status === 101) {
      super(null, { status: 200 });
      this.mockStatus = 101;
      this.webSocket = init.webSocket;
    } else {
      super(body, init);
      this.mockStatus = init.status ?? 200;
    }
  }
  get status() {
    return this.mockStatus;
  }
}
globalThis.Response = MockResponse;

// Import after globals are stubbed (the module itself only uses them at
// request time, but keep the order obvious).
const {
  parsePath,
  parseBearer,
  sha256Hex,
  timingSafeEqualHex,
  RateLimiter,
  PendingRequests,
  offlineBody,
  configFromEnv,
  UtaiteRelay,
  IpRateLimiter,
  fetchHandler: worker,
} = await import("../src/core.js");

// --- Fixtures ----------------------------------------------------------------

const ID = "0123456789abcdef0123456789abcdef"; // 32 hex
const ID2 = "fedcba9876543210fedcba9876543210";
const TOKEN = "a".repeat(48);
const OTHER_TOKEN = "b".repeat(48);

function mockState() {
  const store = new Map();
  const sockets = [];
  return {
    store,
    sockets,
    storage: {
      async get(key) {
        return store.get(key);
      },
      async put(key, value) {
        store.set(key, value);
      },
    },
    acceptWebSocket(ws) {
      sockets.push(ws);
    },
    getWebSockets() {
      return [...sockets];
    },
  };
}

function phoneRequest(id = ID, token = TOKEN) {
  return new Request(`https://relay.example/phone/${id}`, {
    headers: {
      Upgrade: "websocket",
      Authorization: `Bearer ${token}`,
    },
  });
}

function mcpRequest({
  id = ID,
  token = TOKEN,
  pathToken = null,
  body = '{"jsonrpc":"2.0","id":1,"method":"tools/list"}',
  userAgent = "test-client/1.0",
} = {}) {
  const path = pathToken ? `/mcp/${id}/${pathToken}` : `/mcp/${id}`;
  const headers = { "Content-Type": "application/json", "User-Agent": userAgent };
  if (!pathToken && token) headers.Authorization = `Bearer ${token}`;
  return new Request(`https://relay.example${path}`, {
    method: "POST",
    headers,
    body,
  });
}

/** Connect a mock phone; returns the server-side socket. */
async function connectPhone(relay, state, token = TOKEN) {
  const before = state.sockets.length;
  const res = await relay.fetch(phoneRequest(ID, token));
  assert.equal(res.status, 101);
  assert.equal(state.sockets.length, before + 1);
  return state.sockets[state.sockets.length - 1];
}

/** Start an MCP request and answer it from the mock phone. */
async function mcpRoundTrip(relay, phone, request, phoneReply) {
  const sentBefore = phone.sent.length;
  const responsePromise = relay.fetch(request);
  // Let handleMcp run until it has sent to the phone.
  const deadline = Date.now() + 5000;
  while (phone.sent.length === sentBefore && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.equal(phone.sent.length, sentBefore + 1, "request forwarded to phone");
  const forwarded = JSON.parse(phone.sent[phone.sent.length - 1]);
  await relay.webSocketMessage(
    phone,
    JSON.stringify({ type: "response", requestId: forwarded.requestId, ...phoneReply }),
  );
  return { response: await responsePromise, forwarded };
}

// --- Pure helpers -------------------------------------------------------------

test("parsePath: root, phone, mcp, mcp with path token", () => {
  assert.deepEqual(parsePath("/"), { kind: "root" });
  assert.deepEqual(parsePath(`/phone/${ID}`), { kind: "phone", id: ID });
  assert.deepEqual(parsePath(`/mcp/${ID}`), {
    kind: "mcp",
    id: ID,
    pathToken: null,
  });
  assert.deepEqual(parsePath(`/mcp/${ID}/${TOKEN}`), {
    kind: "mcp",
    id: ID,
    pathToken: TOKEN,
  });
});

test("parsePath: malformed ids/tokens are invalid, unknown paths are null", () => {
  assert.equal(parsePath("/phone/short").kind, "invalid");
  assert.equal(parsePath(`/phone/${ID.toUpperCase()}`).kind, "invalid");
  assert.equal(parsePath(`/phone/${ID}/extra`).kind, "invalid");
  assert.equal(parsePath("/mcp").kind, "invalid");
  assert.equal(parsePath(`/mcp/${ID}/not-a-token`).kind, "invalid");
  assert.equal(parsePath(`/mcp/${ID}/${TOKEN}/extra`).kind, "invalid");
  assert.equal(parsePath("/other"), null);
  assert.equal(parsePath(`/phonex/${ID}`), null);
});

test("parseBearer", () => {
  assert.equal(parseBearer(`Bearer ${TOKEN}`), TOKEN);
  assert.equal(parseBearer(`bearer ${TOKEN}`), TOKEN);
  assert.equal(parseBearer(TOKEN), null);
  assert.equal(parseBearer("Bearer"), null);
  assert.equal(parseBearer(null), null);
  assert.equal(parseBearer(undefined), null);
});

test("sha256Hex matches the known SHA-256 of 'abc'", async () => {
  assert.equal(
    await sha256Hex("abc"),
    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
  );
});

test("timingSafeEqualHex", () => {
  assert.equal(timingSafeEqualHex("abcd", "abcd"), true);
  assert.equal(timingSafeEqualHex("abcd", "abce"), false);
  assert.equal(timingSafeEqualHex("abcd", "abcde"), false);
  assert.equal(timingSafeEqualHex("abcd", null), false);
  assert.equal(timingSafeEqualHex(null, null), false);
});

test("RateLimiter: 120 per minute by default, 121st denied, window slides", () => {
  const limiter = new RateLimiter();
  const t0 = 1_000_000;
  for (let i = 0; i < 120; i++) {
    assert.equal(limiter.check(t0 + i).allowed, true, `request ${i + 1}`);
  }
  const denied = limiter.check(t0 + 120);
  assert.equal(denied.allowed, false);
  assert.ok(denied.retryAfterMs > 0);
  // After the oldest entries leave the 60s window, requests pass again.
  assert.equal(limiter.check(t0 + 60_001).allowed, true);
});

test("PendingRequests: resolve, unknown id, timeout, rejectAllOffline", async () => {
  const pending = new PendingRequests();

  const p1 = pending.register("r1", 5_000);
  assert.equal(pending.resolve("r1", { status: 200, body: "{}" }), true);
  assert.deepEqual(await p1, { status: 200, body: "{}" });
  assert.equal(pending.resolve("r1", { status: 200 }), false);
  assert.equal(pending.resolve("nope", { status: 200 }), false);

  const p2 = pending.register("r2", 20);
  assert.deepEqual(await p2, { timeout: true });

  const p3 = pending.register("r3", 5_000);
  const p4 = pending.register("r4", 5_000);
  assert.equal(pending.rejectAllOffline(), 2);
  assert.deepEqual(await p3, { offline: true });
  assert.deepEqual(await p4, { offline: true });
  assert.equal(pending.size, 0);
});

test("offlineBody is the exact fixed JSON-RPC error", () => {
  assert.equal(
    offlineBody(),
    '{"jsonrpc":"2.0","id":null,"error":{"code":-32002,"message":' +
      '"utAIte phone is offline. Open utAIte on the phone and enable ' +
      'remote MCP connection."}}',
  );
});

test("configFromEnv defaults and overrides", () => {
  assert.deepEqual(configFromEnv({}), {
    timeoutMs: 180_000,
    rateLimitPerMinute: 120,
    ipRateLimitPerMinute: 1200,
    ytSearchRateLimitPerMinute: 20,
    maxConcurrentPerConnection: 16,
    maxBodyBytes: 16 * 1024 * 1024,
  });
  assert.deepEqual(
    configFromEnv({
      RELAY_TIMEOUT_MS: "800",
      RELAY_RATE_LIMIT_PER_MINUTE: "3",
      RELAY_MAX_BODY_BYTES: "10",
    }),
    {
      timeoutMs: 800,
      rateLimitPerMinute: 3,
      ipRateLimitPerMinute: 1200,
      ytSearchRateLimitPerMinute: 20,
      maxConcurrentPerConnection: 16,
      maxBodyBytes: 10,
    },
  );
  assert.equal(configFromEnv({ RELAY_TIMEOUT_MS: "junk" }).timeoutMs, 180_000);
});

// --- Durable Object behaviour -------------------------------------------------

test("phone: first connection registers only the token hash", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  await connectPhone(relay, state);
  assert.deepEqual([...state.store.keys()], ["tokenHash"]);
  assert.equal(state.store.get("tokenHash"), await sha256Hex(TOKEN));
  assert.ok(!JSON.stringify([...state.store.values()]).includes(TOKEN));
});

test("phone: wrong token, bad format, and no auth are all uniform 404", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  await connectPhone(relay, state);

  const wrong = await relay.fetch(phoneRequest(ID, OTHER_TOKEN));
  assert.equal(wrong.status, 404);

  const badFormat = await relay.fetch(phoneRequest(ID, "xyz"));
  assert.equal(badFormat.status, 404);

  const noAuth = await relay.fetch(
    new Request(`https://relay.example/phone/${ID}`, {
      headers: { Upgrade: "websocket" },
    }),
  );
  assert.equal(noAuth.status, 404);
});

test("phone: second connection wins, old socket closed with 4001", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const first = await connectPhone(relay, state);
  const second = await connectPhone(relay, state);
  assert.equal(first.closedWith.code, 4001);
  assert.equal(second.closedWith, null);
  assert.equal(relay.currentPhoneSocket(), second);
});

test("mcp: unregistered id, wrong token, and no token are uniform 404", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});

  const unregistered = await relay.fetch(mcpRequest());
  assert.equal(unregistered.status, 404);

  await connectPhone(relay, state);
  const wrong = await relay.fetch(mcpRequest({ token: OTHER_TOKEN }));
  assert.equal(wrong.status, 404);

  const noToken = await relay.fetch(mcpRequest({ token: null }));
  assert.equal(noToken.status, 404);
});

test("mcp: forwards body and User-Agent, returns phone reply and session id", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);

  const rpc = '{"jsonrpc":"2.0","id":7,"method":"initialize","params":{}}';
  const { response, forwarded } = await mcpRoundTrip(
    relay,
    phone,
    mcpRequest({ body: rpc, userAgent: "ChatGPT/1.0" }),
    { status: 200, body: '{"jsonrpc":"2.0","id":7,"result":{}}', sessionId: "sess-1" },
  );

  assert.equal(forwarded.type, "request");
  assert.match(forwarded.requestId, /^[0-9a-f-]{36}$/);
  assert.equal(forwarded.body, rpc);
  assert.equal(forwarded.client, "ChatGPT/1.0");

  assert.equal(response.status, 200);
  assert.equal(response.headers.get("content-type"), "application/json");
  assert.equal(response.headers.get("mcp-session-id"), "sess-1");
  assert.equal(await response.text(), '{"jsonrpc":"2.0","id":7,"result":{}}');
});

test("mcp: path-token auth works without a header", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);

  const { response } = await mcpRoundTrip(
    relay,
    phone,
    mcpRequest({ pathToken: TOKEN }),
    { status: 200, body: '{"ok":true}' },
  );
  assert.equal(response.status, 200);
  assert.equal(await response.text(), '{"ok":true}');
  assert.equal(response.headers.get("mcp-session-id"), null);
});

test("mcp: 202 with null body becomes an empty 202 response", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);

  const { response } = await mcpRoundTrip(relay, phone, mcpRequest(), {
    status: 202,
    body: null,
  });
  assert.equal(response.status, 202);
  assert.equal(await response.text(), "");
});

test("mcp: phone offline is 503 with the fixed error body", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);
  phone.close(1000, "gone");

  const response = await relay.fetch(mcpRequest());
  assert.equal(response.status, 503);
  assert.equal(await response.text(), offlineBody());
});

test("mcp: no phone reply within the timeout is 504 JSON-RPC error", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, { RELAY_TIMEOUT_MS: "50" });
  await connectPhone(relay, state);

  const response = await relay.fetch(mcpRequest());
  assert.equal(response.status, 504);
  const parsed = JSON.parse(await response.text());
  assert.equal(parsed.jsonrpc, "2.0");
  assert.equal(parsed.id, null);
  assert.equal(typeof parsed.error.code, "number");
});

test("mcp: phone disconnecting mid-request fails fast with 503", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);

  const responsePromise = relay.fetch(mcpRequest());
  const deadline = Date.now() + 5000;
  while (phone.sent.length === 0 && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.equal(phone.sent.length, 1);
  phone.readyState = 3;
  await relay.webSocketClose(phone, 1006, "lost", false);

  const response = await responsePromise;
  assert.equal(response.status, 503);
  assert.equal(await response.text(), offlineBody());
});

test("mcp: rate limit returns 429 with Retry-After", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, { RELAY_RATE_LIMIT_PER_MINUTE: "2" });
  const phone = await connectPhone(relay, state);

  for (let i = 0; i < 2; i++) {
    const { response } = await mcpRoundTrip(relay, phone, mcpRequest(), {
      status: 200,
      body: "{}",
    });
    assert.equal(response.status, 200);
  }
  const limited = await relay.fetch(mcpRequest());
  assert.equal(limited.status, 429);
  assert.ok(Number(limited.headers.get("retry-after")) >= 1);
});

test("mcp: oversized body is 413 (declared length and streamed)", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, { RELAY_MAX_BODY_BYTES: "16" });
  await connectPhone(relay, state);

  const declared = await relay.fetch(
    mcpRequest({ body: "x".repeat(100) }),
  );
  assert.equal(declared.status, 413);

  // Chunked body without Content-Length.
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(new TextEncoder().encode("x".repeat(50)));
      controller.close();
    },
  });
  const streamed = await relay.fetch(
    new Request(`https://relay.example/mcp/${ID}`, {
      method: "POST",
      headers: { Authorization: `Bearer ${TOKEN}` },
      body: stream,
      duplex: "half",
    }),
  );
  assert.equal(streamed.status, 413);
});

test("webSocketMessage ignores junk and unknown request ids", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  const phone = await connectPhone(relay, state);
  await relay.webSocketMessage(phone, "not json");
  await relay.webSocketMessage(phone, JSON.stringify({ type: "ping" }));
  await relay.webSocketMessage(
    phone,
    JSON.stringify({ type: "response", requestId: "unknown", status: 200, body: "{}" }),
  );
  assert.equal(relay.pending.size, 0);
});

// --- Worker routing -------------------------------------------------------------

function mockEnv(vars = {}) {
  const objects = new Map();
  const ipObjects = new Map();
  const names = [];
  return {
    names,
    ...vars,
    RELAY: {
      idFromName(name) {
        names.push(name);
        return name;
      },
      get(id) {
        if (!objects.has(id)) {
          objects.set(id, new UtaiteRelay(mockState(), vars));
        }
        const relay = objects.get(id);
        return { fetch: (req) => relay.fetch(req) };
      },
    },
    IP_LIMITER: {
      idFromName(name) {
        return name;
      },
      get(id) {
        if (!ipObjects.has(id)) {
          ipObjects.set(id, new IpRateLimiter(mockState(), vars));
        }
        const limiter = ipObjects.get(id);
        return {
          fetch: (input, init) =>
            limiter.fetch(
              input instanceof Request && !init
                ? input
                : new Request(input, init),
            ),
        };
      },
    },
  };
}

test("worker: GET / is the health response", async () => {
  const res = await worker.fetch(new Request("https://relay.example/"), mockEnv());
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), { ok: true, service: "utaite-relay" });
});

test("worker: GET /mcp/... is 405, OPTIONS is a CORS preflight", async () => {
  const env = mockEnv();
  const get = await worker.fetch(
    new Request(`https://relay.example/mcp/${ID}`),
    env,
  );
  assert.equal(get.status, 405);
  assert.match(get.headers.get("allow"), /POST/);

  const options = await worker.fetch(
    new Request(`https://relay.example/mcp/${ID}`, {
      method: "OPTIONS",
      headers: {
        Origin: "https://chatgpt.com",
        "Access-Control-Request-Method": "POST",
        "Access-Control-Request-Headers": "authorization, content-type",
      },
    }),
    env,
  );
  assert.equal(options.status, 204);
  assert.equal(options.headers.get("access-control-allow-origin"), "*");
  assert.match(options.headers.get("access-control-allow-headers"), /Authorization/);
});

test("worker: routes phone and mcp to the DO named by connection id", async () => {
  const env = mockEnv();
  const phoneRes = await worker.fetch(phoneRequest(ID2), env);
  assert.equal(phoneRes.status, 101);
  assert.deepEqual(env.names, [ID2]);

  const mcpPromise = worker.fetch(mcpRequest({ id: ID2 }), env);
  // The mock phone never replies, so the request stays pending;
  // offline/404 would mean wrong routing. Routing happens after the
  // async IP-limit check, so wait for the second idFromName call.
  const deadline = Date.now() + 5000;
  while (env.names.length < 2 && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.deepEqual(env.names, [ID2, ID2]);
  const raced = await Promise.race([
    mcpPromise.then((r) => r.status),
    new Promise((r) => setTimeout(() => r("pending"), 100)),
  ]);
  assert.equal(raced, "pending");
});

test("worker: unknown path and malformed id are uniform 404, phone without upgrade 426", async () => {
  const env = mockEnv();
  assert.equal(
    (await worker.fetch(new Request("https://relay.example/nope"), env)).status,
    404,
  );
  assert.equal(
    (await worker.fetch(new Request("https://relay.example/mcp/short"), env)).status,
    404,
  );
  assert.equal(
    (
      await worker.fetch(
        new Request(`https://relay.example/phone/${ID}`, {
          headers: { Authorization: `Bearer ${TOKEN}` },
        }),
        env,
      )
    ).status,
    426,
  );
});

test("uniform 404: bodies are identical for unregistered, wrong token, malformed", async () => {
  const env = mockEnv();
  const bodies = [];
  // Unregistered id (well-formed).
  bodies.push(
    await (await worker.fetch(mcpRequest(), env)).text(),
  );
  // Malformed id.
  bodies.push(
    await (
      await worker.fetch(
        new Request("https://relay.example/mcp/short", { method: "POST", body: "{}" }),
        env,
      )
    ).text(),
  );
  // Unknown path.
  bodies.push(
    await (await worker.fetch(new Request("https://relay.example/nope"), env)).text(),
  );
  assert.ok(bodies.every((b) => b === bodies[0]), bodies.join(" | "));

  // Wrong token against a registered id: same body again.
  const state = mockState();
  const relay = new UtaiteRelay(state, {});
  await connectPhone(relay, state);
  const wrong = await relay.fetch(mcpRequest({ token: OTHER_TOKEN }));
  assert.equal(wrong.status, 404);
  assert.equal(await wrong.text(), bodies[0]);
});

test("mcp: concurrent requests per connection are capped with 429", async () => {
  const state = mockState();
  const relay = new UtaiteRelay(state, {
    RELAY_MAX_CONCURRENT_PER_CONNECTION: "2",
  });
  const phone = await connectPhone(relay, state);

  const p1 = relay.fetch(mcpRequest());
  const p2 = relay.fetch(mcpRequest());
  const deadline = Date.now() + 5000;
  while (phone.sent.length < 2 && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 5));
  }
  assert.equal(phone.sent.length, 2);

  const third = await relay.fetch(mcpRequest());
  assert.equal(third.status, 429);

  // Drain the two pending requests.
  for (const sent of phone.sent) {
    const { requestId } = JSON.parse(sent);
    await relay.webSocketMessage(
      phone,
      JSON.stringify({ type: "response", requestId, status: 200, body: "{}" }),
    );
  }
  assert.equal((await p1).status, 200);
  assert.equal((await p2).status, 200);
  assert.equal(relay.inFlight, 0);
});

test("IpRateLimiter: per-IP-hash limit, other IPs unaffected", async () => {
  const limiter = new IpRateLimiter(mockState(), {
    RELAY_IP_RATE_LIMIT_PER_MINUTE: "2",
  });
  const hashA = "a".repeat(64);
  const hashB = "b".repeat(64);
  const req = (h) =>
    new Request("https://relay.internal/ip-check", {
      method: "POST",
      headers: { "x-relay-ip-hash": h },
    });
  assert.equal((await limiter.fetch(req(hashA))).status, 200);
  assert.equal((await limiter.fetch(req(hashA))).status, 200);
  const limited = await limiter.fetch(req(hashA));
  assert.equal(limited.status, 429);
  assert.ok(Number(limited.headers.get("retry-after")) >= 1);
  assert.equal((await limiter.fetch(req(hashB))).status, 200);
  assert.equal((await limiter.fetch(req("not-a-hash"))).status, 400);
});

test("worker: per-IP limit applies across connection ids", async () => {
  const env = mockEnv({ RELAY_IP_RATE_LIMIT_PER_MINUTE: "2" });
  const withIp = (req) => {
    req.headers.set("cf-connecting-ip", "203.0.113.7");
    return req;
  };
  // Two requests from one IP (different ids, both unregistered -> 404,
  // but they still consume IP budget).
  assert.equal((await worker.fetch(withIp(mcpRequest()), env)).status, 404);
  assert.equal(
    (await worker.fetch(withIp(mcpRequest({ id: ID2 })), env)).status,
    404,
  );
  const third = await worker.fetch(withIp(mcpRequest()), env);
  assert.equal(third.status, 429);
  const parsed = JSON.parse(await third.text());
  assert.equal(parsed.jsonrpc, "2.0");

  // A different IP is not limited.
  const other = mcpRequest();
  other.headers.set("cf-connecting-ip", "198.51.100.9");
  assert.equal((await worker.fetch(other, env)).status, 404);
});

test("src/index.js exports only the handler and DO classes (workerd rule)", async () => {
  const mod = await import("../src/index.js");
  assert.deepEqual(Object.keys(mod).sort(), [
    "IpRateLimiter",
    "UtaiteRelay",
    "default",
  ]);
  assert.equal(typeof mod.default.fetch, "function");
});
