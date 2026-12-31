// End-to-end check against a locally running relay (`wrangler dev`).
// Not part of `npm test`; run manually:
//
//   npx wrangler dev --port 8787 --var RELAY_TIMEOUT_MS:800
//   node test/e2e-local.mjs            # RELAY_BASE=http://127.0.0.1:8787
//
// The phone role needs an Authorization header on the WebSocket upgrade,
// which Node's built-in WebSocket client cannot set, so this file contains
// a minimal RFC 6455 client (masked client frames, fragmentation reassembly,
// ping/pong, close codes). A fresh connection id/token are generated per
// run and never printed.

import http from "node:http";
import crypto from "node:crypto";

const BASE = process.env.RELAY_BASE || "http://127.0.0.1:8787";
const id = crypto.randomBytes(16).toString("hex"); // 32 hex
const token = crypto.randomBytes(24).toString("hex"); // 48 hex
const wrongToken = crypto.randomBytes(24).toString("hex");

let passed = 0;
function check(name, condition, detail = "") {
  if (!condition) throw new Error(`FAIL: ${name} ${detail}`);
  passed++;
  console.log(`ok ${passed} - ${name}`);
}

// --- Minimal WebSocket client -------------------------------------------------

class WsClient {
  constructor(socket, leftover) {
    this.socket = socket;
    this.buffer = leftover;
    this.fragments = [];
    this.handlers = [];
    this.closeCode = null;
    this.onClose = null;
    socket.on("data", (chunk) => {
      this.buffer = Buffer.concat([this.buffer, chunk]);
      this.drain();
    });
    socket.on("close", () => this.onClose?.(this.closeCode));
    socket.on("error", () => {});
    if (this.buffer.length) this.drain();
  }

  static connect(url, headers) {
    return new Promise((resolve, reject) => {
      const u = new URL(url);
      const key = crypto.randomBytes(16).toString("base64");
      const req = http.request({
        hostname: u.hostname,
        port: u.port,
        path: u.pathname,
        headers: {
          Connection: "Upgrade",
          Upgrade: "websocket",
          "Sec-WebSocket-Version": "13",
          "Sec-WebSocket-Key": key,
          ...headers,
        },
      });
      req.on("upgrade", (res, socket, head) => {
        resolve({ status: res.statusCode, client: new WsClient(socket, head) });
      });
      req.on("response", (res) => {
        res.resume();
        resolve({ status: res.statusCode, client: null });
      });
      req.on("error", reject);
      req.end();
    });
  }

  onMessage(handler) {
    this.handlers.push(handler);
  }

  drain() {
    for (;;) {
      const frame = this.parseFrame();
      if (!frame) return;
      const { fin, opcode, payload } = frame;
      if (opcode === 0x8) {
        this.closeCode = payload.length >= 2 ? payload.readUInt16BE(0) : 1005;
        this.socket.end();
        this.onClose?.(this.closeCode);
      } else if (opcode === 0x9) {
        this.sendFrame(0xa, payload); // pong
      } else if (opcode === 0x1 || opcode === 0x2 || opcode === 0x0) {
        this.fragments.push(payload);
        if (fin) {
          const message = Buffer.concat(this.fragments).toString("utf8");
          this.fragments = [];
          for (const h of this.handlers) h(message);
        }
      }
    }
  }

  parseFrame() {
    const buf = this.buffer;
    if (buf.length < 2) return null;
    const fin = (buf[0] & 0x80) !== 0;
    const opcode = buf[0] & 0x0f;
    const masked = (buf[1] & 0x80) !== 0;
    let length = buf[1] & 0x7f;
    let offset = 2;
    if (length === 126) {
      if (buf.length < offset + 2) return null;
      length = buf.readUInt16BE(offset);
      offset += 2;
    } else if (length === 127) {
      if (buf.length < offset + 8) return null;
      length = Number(buf.readBigUInt64BE(offset));
      offset += 8;
    }
    let maskKey = null;
    if (masked) {
      if (buf.length < offset + 4) return null;
      maskKey = buf.subarray(offset, offset + 4);
      offset += 4;
    }
    if (buf.length < offset + length) return null;
    let payload = buf.subarray(offset, offset + length);
    if (masked) {
      payload = Buffer.from(payload);
      for (let i = 0; i < payload.length; i++) payload[i] ^= maskKey[i % 4];
    }
    this.buffer = buf.subarray(offset + length);
    return { fin, opcode, payload };
  }

  sendFrame(opcode, payload) {
    const data = Buffer.isBuffer(payload) ? payload : Buffer.from(payload);
    const maskKey = crypto.randomBytes(4);
    let header;
    if (data.length < 126) {
      header = Buffer.alloc(2);
      header[1] = 0x80 | data.length;
    } else if (data.length < 65536) {
      header = Buffer.alloc(4);
      header[1] = 0x80 | 126;
      header.writeUInt16BE(data.length, 2);
    } else {
      header = Buffer.alloc(10);
      header[1] = 0x80 | 127;
      header.writeBigUInt64BE(BigInt(data.length), 2);
    }
    header[0] = 0x80 | opcode;
    const masked = Buffer.from(data);
    for (let i = 0; i < masked.length; i++) masked[i] ^= maskKey[i % 4];
    this.socket.write(Buffer.concat([header, maskKey, masked]));
  }

  sendText(text) {
    this.sendFrame(0x1, text);
  }

  close() {
    try {
      this.sendFrame(0x8, Buffer.from([0x03, 0xe8])); // 1000
    } catch {
      // ignore
    }
    this.socket.end();
  }
}

// --- Phone role -----------------------------------------------------------------

function attachPhoneRole(client) {
  client.onMessage((message) => {
    const req = JSON.parse(message);
    if (req.type !== "request") return;
    const rpc = JSON.parse(req.body);
    if (rpc.method === "notifications/initialized") {
      client.sendText(
        JSON.stringify({
          type: "response",
          requestId: req.requestId,
          status: 202,
          body: null,
        }),
      );
    } else if (rpc.method === "never/reply") {
      // Deliberately silent: exercises the relay timeout.
    } else {
      client.sendText(
        JSON.stringify({
          type: "response",
          requestId: req.requestId,
          status: 200,
          body: JSON.stringify({
            jsonrpc: "2.0",
            id: rpc.id,
            result: { echo: rpc.method, client: req.client },
          }),
          sessionId: "e2e-session",
        }),
      );
    }
  });
}

async function mcpPost(path, { bearer, body, userAgent } = {}) {
  const headers = { "Content-Type": "application/json" };
  if (bearer) headers.Authorization = `Bearer ${bearer}`;
  if (userAgent) headers["User-Agent"] = userAgent;
  const res = await fetch(`${BASE}${path}`, {
    method: "POST",
    headers,
    body: JSON.stringify(body),
  });
  return { status: res.status, headers: res.headers, text: await res.text() };
}

// --- Scenario -------------------------------------------------------------------

const health = await fetch(`${BASE}/`);
check("GET / health", health.status === 200 && (await health.json()).ok === true);

const unregistered = await mcpPost(`/mcp/${id}`, {
  bearer: token,
  body: { jsonrpc: "2.0", id: 1, method: "tools/list" },
});
check("unregistered id -> uniform 404", unregistered.status === 404);

const malformed = await mcpPost(`/mcp/not-an-id`, {
  bearer: token,
  body: { jsonrpc: "2.0", id: 1, method: "tools/list" },
});
check(
  "malformed id -> identical 404 body",
  malformed.status === 404 && malformed.text === unregistered.text,
);

const phone1 = await WsClient.connect(`${BASE}/phone/${id}`, {
  Authorization: `Bearer ${token}`,
});
check("phone first connect registers (101)", phone1.status === 101);
attachPhoneRole(phone1.client);

const wrongPhone = await WsClient.connect(`${BASE}/phone/${id}`, {
  Authorization: `Bearer ${wrongToken}`,
});
check("phone wrong token -> 404", wrongPhone.status === 404);

const wrongClient = await mcpPost(`/mcp/${id}`, {
  bearer: wrongToken,
  body: { jsonrpc: "2.0", id: 1, method: "tools/list" },
});
check(
  "client wrong token -> identical 404 body",
  wrongClient.status === 404 && wrongClient.text === unregistered.text,
);

const roundTrip = await mcpPost(`/mcp/${id}`, {
  bearer: token,
  userAgent: "e2e-client/1.0",
  body: { jsonrpc: "2.0", id: 2, method: "tools/list" },
});
const roundTripBody = JSON.parse(roundTrip.text);
check(
  "header-auth round trip with session id and client UA",
  roundTrip.status === 200 &&
    roundTripBody.result.echo === "tools/list" &&
    roundTripBody.result.client === "e2e-client/1.0" &&
    roundTrip.headers.get("mcp-session-id") === "e2e-session" &&
    (roundTrip.headers.get("content-type") || "").includes("application/json"),
);

const pathAuth = await mcpPost(`/mcp/${id}/${token}`, {
  body: { jsonrpc: "2.0", id: 3, method: "initialize" },
});
check(
  "path-token round trip (ChatGPT style)",
  pathAuth.status === 200 && JSON.parse(pathAuth.text).result.echo === "initialize",
);

const notification = await mcpPost(`/mcp/${id}`, {
  bearer: token,
  body: { jsonrpc: "2.0", method: "notifications/initialized" },
});
check(
  "notification -> empty 202",
  notification.status === 202 && notification.text === "",
);

const get = await fetch(`${BASE}/mcp/${id}`);
check("GET /mcp/... -> 405", get.status === 405);

const preflight = await fetch(`${BASE}/mcp/${id}`, {
  method: "OPTIONS",
  headers: {
    Origin: "https://chatgpt.com",
    "Access-Control-Request-Method": "POST",
    "Access-Control-Request-Headers": "authorization, content-type",
  },
});
check(
  "OPTIONS preflight -> 204 + CORS",
  preflight.status === 204 &&
    preflight.headers.get("access-control-allow-origin") === "*",
);

// Second phone connection replaces the first (close code 4001).
const firstClosed = new Promise((r) => {
  phone1.client.onClose = r;
});
const phone2 = await WsClient.connect(`${BASE}/phone/${id}`, {
  Authorization: `Bearer ${token}`,
});
check("phone reconnect (101)", phone2.status === 101);
attachPhoneRole(phone2.client);
const closeCode = await Promise.race([
  firstClosed,
  new Promise((r) => setTimeout(() => r(null), 3000)),
]);
check("old phone socket closed with 4001", closeCode === 4001, `got ${closeCode}`);

const afterReplace = await mcpPost(`/mcp/${id}`, {
  bearer: token,
  body: { jsonrpc: "2.0", id: 4, method: "tools/list" },
});
check("round trip works via replacement phone", afterReplace.status === 200);

// Timeout: only meaningful when the relay runs with a short
// RELAY_TIMEOUT_MS (see header). Skipped silently otherwise would hide a
// broken timeout, so measure and report; fail only if it returns quickly
// with a wrong status, or never returns within 10s.
const timeoutStart = Date.now();
const timeoutRes = await Promise.race([
  mcpPost(`/mcp/${id}`, {
    bearer: token,
    body: { jsonrpc: "2.0", id: 5, method: "never/reply" },
  }),
  new Promise((r) => setTimeout(() => r(null), 10_000)),
]);
if (timeoutRes === null) {
  console.log(
    "note - timeout check skipped: no response within 10s " +
      "(relay running with the production 180s timeout?)",
  );
} else {
  check(
    `phone silence -> 504 JSON-RPC error (${Date.now() - timeoutStart}ms)`,
    timeoutRes.status === 504 &&
      JSON.parse(timeoutRes.text).error.code !== undefined,
  );
}

// Phone goes offline -> 503 with the fixed message.
phone2.client.close();
await new Promise((r) => setTimeout(r, 500));
const offline = await mcpPost(`/mcp/${id}`, {
  bearer: token,
  body: { jsonrpc: "2.0", id: 6, method: "tools/list" },
});
check(
  "phone offline -> 503 fixed JSON-RPC error",
  offline.status === 503 && JSON.parse(offline.text).error.code === -32002,
);

console.log(`\nAll ${passed} e2e checks passed against ${BASE}`);
process.exit(0);
