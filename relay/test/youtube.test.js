// Unit tests for the YouTube search relay endpoint (GET /yt/search).
// Upstream Google calls are always mocked: no real API key, no network.
// Run with `npm test` (node --test).

import { test } from "node:test";
import assert from "node:assert/strict";

import {
  decodeHtmlEntities,
  handleYouTubeSearch,
  isQuotaExceededError,
  normalizeQuery,
  parseIso8601DurationSec,
} from "../src/youtube.js";
import { IpRateLimiter, fetchHandler as worker, parsePath } from "../src/core.js";

const API_KEY = "test-api-key-not-real";

function searchRequest(qs) {
  return new Request(`https://relay.example/yt/search?${qs}`);
}

function snippetItem(videoId, title = `title ${videoId}`, extra = {}) {
  return {
    id: { kind: "youtube#video", videoId },
    snippet: {
      title,
      channelTitle: `channel ${videoId}`,
      thumbnails: {
        default: { url: `https://img.example/${videoId}/default.jpg` },
        medium: { url: `https://img.example/${videoId}/medium.jpg` },
        high: { url: `https://img.example/${videoId}/high.jpg` },
      },
      ...extra,
    },
  };
}

function videoItem(videoId, duration, embeddable = true) {
  return {
    id: videoId,
    contentDetails: { duration },
    status: { embeddable },
  };
}

function jsonResponse(status, body) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

/**
 * Mock fetch routing /youtube/v3/search and /youtube/v3/videos to the
 * given handlers (body object, {status, body}, or a function of the URL).
 * Records every upstream URL in `calls`.
 */
function mockYouTubeFetch({ search, videos } = {}) {
  const calls = [];
  const fetchImpl = async (input) => {
    const url = new URL(input);
    calls.push(url);
    const handler = url.pathname.endsWith("/search")
      ? search
      : url.pathname.endsWith("/videos")
        ? videos
        : null;
    if (!handler) throw new Error(`unexpected upstream path ${url.pathname}`);
    const result =
      typeof handler === "function" ? await handler(url) : handler;
    if (result instanceof Response) return result;
    if (result && typeof result === "object" && "status" in result) {
      return jsonResponse(result.status, result.body);
    }
    return jsonResponse(200, result);
  };
  return { fetchImpl, calls };
}

function quotaBody(reason = "quotaExceeded") {
  return {
    error: {
      code: 403,
      message: "quota",
      errors: [{ domain: "youtube.quota", reason, message: "quota" }],
    },
  };
}

// --- Pure helpers -------------------------------------------------------------

test("normalizeQuery: trim, collapse whitespace, lowercase, NFKC", () => {
  assert.equal(normalizeQuery("  YOASOBI   夜に駆ける "), "yoasobi 夜に駆ける");
  assert.equal(normalizeQuery("ＹＯＡＳＯＢＩ"), "yoasobi");
  assert.equal(normalizeQuery("a\t\n b"), "a b");
  assert.equal(normalizeQuery(""), "");
  assert.equal(normalizeQuery(null), "");
  assert.equal(normalizeQuery(undefined), "");
});

test("parseIso8601DurationSec", () => {
  assert.equal(parseIso8601DurationSec("PT45S"), 45);
  assert.equal(parseIso8601DurationSec("PT3M45S"), 225);
  assert.equal(parseIso8601DurationSec("PT1H2M3S"), 3723);
  assert.equal(parseIso8601DurationSec("P1DT2H"), 93600);
  assert.equal(parseIso8601DurationSec("P1W"), 604800);
  assert.equal(parseIso8601DurationSec("PT0S"), 0);
  assert.equal(parseIso8601DurationSec("P0D"), 0);
  assert.equal(parseIso8601DurationSec("PT1M30.5S"), 91);
  assert.equal(parseIso8601DurationSec(""), null);
  assert.equal(parseIso8601DurationSec("P"), null);
  assert.equal(parseIso8601DurationSec("PT"), null);
  assert.equal(parseIso8601DurationSec("3:45"), null);
  assert.equal(parseIso8601DurationSec(null), null);
  assert.equal(parseIso8601DurationSec(undefined), null);
});

test("decodeHtmlEntities", () => {
  assert.equal(decodeHtmlEntities("A &amp; B &quot;C&quot; &#39;D&#39;"), "A & B \"C\" 'D'");
  assert.equal(decodeHtmlEntities("&#x591c;"), "夜");
  assert.equal(decodeHtmlEntities("plain"), "plain");
  assert.equal(decodeHtmlEntities(null), "");
});

test("isQuotaExceededError", () => {
  assert.equal(isQuotaExceededError(403, quotaBody()), true);
  assert.equal(isQuotaExceededError(403, quotaBody("dailyLimitExceeded")), true);
  assert.equal(isQuotaExceededError(403, quotaBody("keyInvalid")), false);
  assert.equal(isQuotaExceededError(500, quotaBody()), false);
  assert.equal(isQuotaExceededError(403, null), false);
  assert.equal(isQuotaExceededError(403, {}), false);
});

test("parsePath: /yt/search only, neighbours stay unknown", () => {
  assert.deepEqual(parsePath("/yt/search"), { kind: "yt-search" });
  assert.equal(parsePath("/yt"), null);
  assert.equal(parsePath("/yt/search/"), null);
  assert.equal(parsePath("/yt/other"), null);
});

// --- Contract: validation and configuration -----------------------------------

test("bad_query: missing, empty, whitespace-only, and >200 chars", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch();
  for (const qs of ["", "q=", "q=%20%20%20", `q=${"あ".repeat(201)}`]) {
    const res = await handleYouTubeSearch(searchRequest(qs), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
    assert.equal(res.status, 400, qs);
    assert.deepEqual(await res.json(), {
      ok: false,
      error: "bad_query",
      message: "曲名を入れてください",
    });
  }
  assert.equal(calls.length, 0, "no upstream call for a bad query");
});

test("exactly 200 chars is accepted", async () => {
  const { fetchImpl } = mockYouTubeFetch({
    search: { items: [] },
  });
  const res = await handleYouTubeSearch(
    searchRequest(`q=${"a".repeat(200)}`),
    { YOUTUBE_API_KEY: API_KEY },
    { fetchImpl, cache: null },
  );
  assert.equal(res.status, 200);
});

test("no API key secret is 503 search_not_configured, no upstream call", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch();
  for (const env of [{}, { YOUTUBE_API_KEY: "" }, { YOUTUBE_API_KEY: "  " }]) {
    const res = await handleYouTubeSearch(searchRequest("q=test"), env, { fetchImpl, cache: null });
    assert.equal(res.status, 503);
    assert.deepEqual(await res.json(), {
      ok: false,
      error: "search_not_configured",
      message: "検索はまだ使えません。動画URLを貼ってください",
    });
    assert.equal(res.headers.get("access-control-allow-origin"), "*");
  }
  assert.equal(calls.length, 0);
});

// --- Contract: successful search ----------------------------------------------

test("search success: params, duration conversion, embeddable filter, thumbnails", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch({
    search: {
      nextPageToken: "NEXT123",
      items: [
        snippetItem("vid1", "Song &amp; Dance"),
        snippetItem("vid2"),
        snippetItem("vid3"),
        snippetItem("vid4"),
        { id: { kind: "youtube#channel" }, snippet: { title: "no video id" } },
      ],
    },
    videos: {
      items: [
        videoItem("vid1", "PT3M45S"),
        videoItem("vid2", "PT1H2M3S", false), // not embeddable: excluded
        videoItem("vid3", "not-a-duration"),
        // vid4 missing from videos.list (deleted/private): excluded
      ],
    },
  });

  const res = await handleYouTubeSearch(
    searchRequest(`q=${encodeURIComponent("  Test  SONG ")}&pageToken=PAGE1`),
    { YOUTUBE_API_KEY: API_KEY },
    { fetchImpl, cache: null },
  );
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("access-control-allow-origin"), "*");
  assert.match(res.headers.get("access-control-allow-methods"), /GET/);
  assert.deepEqual(await res.json(), {
    ok: true,
    cached: false,
    nextPageToken: "NEXT123",
    items: [
      {
        videoId: "vid1",
        title: "Song & Dance",
        channelTitle: "channel vid1",
        thumbnailUrl: "https://img.example/vid1/medium.jpg",
        durationSec: 225,
      },
      {
        videoId: "vid3",
        title: "title vid3",
        channelTitle: "channel vid3",
        thumbnailUrl: "https://img.example/vid3/medium.jpg",
        durationSec: null,
      },
    ],
  });

  assert.equal(calls.length, 2);
  const [searchUrl, videosUrl] = calls;
  assert.equal(searchUrl.origin + searchUrl.pathname, "https://www.googleapis.com/youtube/v3/search");
  assert.equal(searchUrl.searchParams.get("part"), "snippet");
  assert.equal(searchUrl.searchParams.get("type"), "video");
  assert.equal(searchUrl.searchParams.get("videoEmbeddable"), "true");
  assert.equal(searchUrl.searchParams.get("maxResults"), "12");
  assert.equal(searchUrl.searchParams.get("relevanceLanguage"), "ja");
  assert.equal(searchUrl.searchParams.get("regionCode"), "JP");
  assert.equal(searchUrl.searchParams.get("safeSearch"), "moderate");
  assert.equal(searchUrl.searchParams.get("q"), "test song");
  assert.equal(searchUrl.searchParams.get("pageToken"), "PAGE1");
  assert.equal(searchUrl.searchParams.get("key"), API_KEY);
  assert.equal(videosUrl.origin + videosUrl.pathname, "https://www.googleapis.com/youtube/v3/videos");
  assert.equal(videosUrl.searchParams.get("part"), "contentDetails,status");
  assert.equal(videosUrl.searchParams.get("id"), "vid1,vid2,vid3,vid4");
});

test("thumbnail falls back medium -> high -> default -> empty string", async () => {
  const { fetchImpl } = mockYouTubeFetch({
    search: {
      items: [
        snippetItem("a", "a", { thumbnails: { high: { url: "https://img.example/a/high.jpg" }, default: { url: "https://img.example/a/default.jpg" } } }),
        snippetItem("b", "b", { thumbnails: {} }),
      ],
    },
    videos: { items: [videoItem("a", "PT10S"), videoItem("b", "PT20S")] },
  });
  const res = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
  const body = await res.json();
  assert.equal(body.items[0].thumbnailUrl, "https://img.example/a/high.jpg");
  assert.equal(body.items[1].thumbnailUrl, "");
  assert.equal(body.nextPageToken, null);
});

test("empty search result skips videos.list and returns null nextPageToken", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch({ search: { items: [] } });
  const res = await handleYouTubeSearch(searchRequest("q=zzzz"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), {
    ok: true,
    cached: false,
    nextPageToken: null,
    items: [],
  });
  assert.equal(calls.length, 1, "only search.list was called");
});

// --- Contract: upstream failures ----------------------------------------------

test("quota exceeded on search.list is 429 quota_exceeded", async () => {
  for (const reason of ["quotaExceeded", "dailyLimitExceeded"]) {
    const { fetchImpl } = mockYouTubeFetch({
      search: { status: 403, body: quotaBody(reason) },
    });
    const res = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
    assert.equal(res.status, 429, reason);
    assert.deepEqual(await res.json(), {
      ok: false,
      error: "quota_exceeded",
      message: "今日の検索枠を使い切りました。動画URLを貼ってください",
    });
  }
});

test("quota exceeded on videos.list is also 429 quota_exceeded", async () => {
  const { fetchImpl } = mockYouTubeFetch({
    search: { items: [snippetItem("vid1")] },
    videos: { status: 403, body: quotaBody() },
  });
  const res = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
  assert.equal(res.status, 429);
  assert.equal((await res.json()).error, "quota_exceeded");
});

test("other upstream failures are 502 upstream and leak no key", async () => {
  const cases = [
    // search 500
    mockYouTubeFetch({ search: { status: 500, body: { error: { message: "boom" } } } }),
    // search 403 but not quota (e.g. invalid key)
    mockYouTubeFetch({ search: { status: 403, body: quotaBody("keyInvalid") } }),
    // videos 500
    mockYouTubeFetch({
      search: { items: [snippetItem("vid1")] },
      videos: { status: 500, body: {} },
    }),
    // network failure
    {
      fetchImpl: async () => {
        throw new Error("network down");
      },
      calls: [],
    },
    // non-JSON upstream body
    {
      fetchImpl: async () => new Response("<html>nope</html>", { status: 200 }),
      calls: [],
    },
  ];
  for (const { fetchImpl } of cases) {
    const res = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl, cache: null });
    assert.equal(res.status, 502);
    const text = await res.text();
    assert.deepEqual(JSON.parse(text), {
      ok: false,
      error: "upstream",
      message: "検索に失敗しました。動画URLを貼る方法も使えます",
    });
    assert.ok(!text.includes(API_KEY));
  }
});

// --- Cache ----------------------------------------------------------------------

function mockCache() {
  const store = new Map();
  return {
    store,
    async match(key) {
      const stored = store.get(typeof key === "string" ? key : key.url);
      return stored ? stored.clone() : undefined;
    },
    async put(key, response) {
      store.set(typeof key === "string" ? key : key.url, response);
    },
  };
}

test("cache: second identical (normalized) query is cached:true, no upstream", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch({
    search: { items: [snippetItem("vid1")] },
    videos: { items: [videoItem("vid1", "PT60S")] },
  });
  const cache = mockCache();
  const env = { YOUTUBE_API_KEY: API_KEY };

  const first = await handleYouTubeSearch(searchRequest("q=Test%20Song"), env, { fetchImpl, cache });
  assert.equal((await first.json()).cached, false);
  assert.equal(calls.length, 2);

  // Stored with a 6-hour TTL, keyed without the API key.
  assert.equal(cache.store.size, 1);
  const [[key, stored]] = [...cache.store.entries()];
  assert.ok(!key.includes(API_KEY));
  assert.match(stored.headers.get("cache-control"), /max-age=21600/);

  const second = await handleYouTubeSearch(searchRequest("q=%20test%20%20song%20"), env, { fetchImpl, cache });
  const body = await second.json();
  assert.equal(body.cached, true);
  assert.equal(body.items[0].videoId, "vid1");
  assert.equal(calls.length, 2, "cache hit spent no quota");

  // A different pageToken is a different cache entry.
  const paged = await handleYouTubeSearch(searchRequest("q=test%20song&pageToken=P2"), env, { fetchImpl, cache });
  assert.equal((await paged.json()).cached, false);
  assert.equal(calls.length, 4);
});

test("cache: errors are not cached; broken cache never fails search", async () => {
  const quota = mockYouTubeFetch({ search: { status: 403, body: quotaBody() } });
  const cache = mockCache();
  const res = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl: quota.fetchImpl, cache });
  assert.equal(res.status, 429);
  assert.equal(cache.store.size, 0);

  const ok = mockYouTubeFetch({ search: { items: [] } });
  const brokenCache = {
    async match() {
      throw new Error("cache down");
    },
    async put() {
      throw new Error("cache down");
    },
  };
  const res2 = await handleYouTubeSearch(searchRequest("q=x"), { YOUTUBE_API_KEY: API_KEY }, { fetchImpl: ok.fetchImpl, cache: brokenCache });
  assert.equal(res2.status, 200);
});

test("no caches global (Node): handler passes through uncached", async () => {
  assert.equal(typeof globalThis.caches, "undefined");
  const { fetchImpl, calls } = mockYouTubeFetch({ search: { items: [] } });
  const env = { YOUTUBE_API_KEY: API_KEY };
  // No deps.cache: falls back to globalThis.caches?.default (absent here).
  for (let i = 0; i < 2; i++) {
    const res = await handleYouTubeSearch(searchRequest("q=x"), env, { fetchImpl });
    assert.equal((await res.json()).cached, false);
  }
  assert.equal(calls.length, 2);
});

// --- Worker integration: routing, CORS, rate limit ------------------------------

function mockWorkerEnv(vars = {}) {
  const ipObjects = new Map();
  return {
    ...vars,
    RELAY: {
      idFromName: (name) => name,
      get: () => ({
        fetch: async () =>
          new Response(JSON.stringify({ error: "not_found" }), { status: 404 }),
      }),
    },
    IP_LIMITER: {
      idFromName: (name) => name,
      get(id) {
        if (!ipObjects.has(id)) {
          ipObjects.set(id, new IpRateLimiter({}, vars));
        }
        const limiter = ipObjects.get(id);
        return {
          fetch: (input, init) => limiter.fetch(new Request(input, init)),
        };
      },
    },
  };
}

async function withMockedGlobals({ fetchImpl, caches }, fn) {
  const savedFetch = globalThis.fetch;
  const savedCaches = globalThis.caches;
  if (fetchImpl) globalThis.fetch = fetchImpl;
  if (caches === undefined) delete globalThis.caches;
  else globalThis.caches = caches;
  try {
    return await fn();
  } finally {
    globalThis.fetch = savedFetch;
    if (savedCaches === undefined) delete globalThis.caches;
    else globalThis.caches = savedCaches;
  }
}

test("worker: OPTIONS preflight and non-GET on /yt/search", async () => {
  const env = mockWorkerEnv({ YOUTUBE_API_KEY: API_KEY });
  const options = await worker.fetch(
    new Request("https://relay.example/yt/search", {
      method: "OPTIONS",
      headers: {
        Origin: "https://desktop.example",
        "Access-Control-Request-Method": "GET",
      },
    }),
    env,
  );
  assert.equal(options.status, 204);
  assert.equal(options.headers.get("access-control-allow-origin"), "*");
  assert.match(options.headers.get("access-control-allow-methods"), /GET/);
  assert.match(options.headers.get("access-control-allow-methods"), /OPTIONS/);

  const post = await worker.fetch(
    new Request("https://relay.example/yt/search?q=x", { method: "POST" }),
    env,
  );
  assert.equal(post.status, 405);
  assert.match(post.headers.get("allow"), /GET/);
  assert.equal(post.headers.get("access-control-allow-origin"), "*");
});

test("worker: unknown /yt/* paths keep the uniform 404", async () => {
  const env = mockWorkerEnv({ YOUTUBE_API_KEY: API_KEY });
  for (const path of ["/yt", "/yt/other", "/yt/search/"]) {
    const res = await worker.fetch(new Request(`https://relay.example${path}`), env);
    assert.equal(res.status, 404, path);
    assert.equal(await res.text(), '{"error":"not_found"}');
  }
});

test("worker: GET /yt/search end to end with mocked upstream", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch({
    search: { items: [snippetItem("vid1")] },
    videos: { items: [videoItem("vid1", "PT2M")] },
  });
  await withMockedGlobals({ fetchImpl }, async () => {
    const res = await worker.fetch(
      searchRequest("q=song"),
      mockWorkerEnv({ YOUTUBE_API_KEY: API_KEY }),
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.ok, true);
    assert.equal(body.items[0].durationSec, 120);
  });
  assert.equal(calls.length, 2);
});

test("worker: search rate limit is strict, contract-shaped, MCP bucket untouched", async () => {
  const { fetchImpl, calls } = mockYouTubeFetch({ search: { items: [] } });
  const env = mockWorkerEnv({
    YOUTUBE_API_KEY: API_KEY,
    RELAY_YT_SEARCH_RATE_LIMIT_PER_MINUTE: "2",
  });
  const fromIp = (req) => {
    req.headers.set("cf-connecting-ip", "203.0.113.7");
    return req;
  };
  await withMockedGlobals({ fetchImpl }, async () => {
    assert.equal((await worker.fetch(fromIp(searchRequest("q=a")), env)).status, 200);
    assert.equal((await worker.fetch(fromIp(searchRequest("q=b")), env)).status, 200);
    const limited = await worker.fetch(fromIp(searchRequest("q=c")), env);
    assert.equal(limited.status, 429);
    assert.deepEqual(await limited.json(), {
      ok: false,
      error: "rate_limited",
      message: "少し待ってから検索してください",
    });
    assert.ok(Number(limited.headers.get("retry-after")) >= 1);
    assert.equal(limited.headers.get("access-control-allow-origin"), "*");
    assert.equal(calls.length, 2, "limited request never reached upstream");

    // The same IP still has its full MCP budget: an (unregistered) MCP
    // request is the uniform 404, not a 429.
    const mcp = await worker.fetch(
      fromIp(
        new Request(
          "https://relay.example/mcp/0123456789abcdef0123456789abcdef",
          { method: "POST", body: "{}" },
        ),
      ),
      env,
    );
    assert.equal(mcp.status, 404);

    // A different IP is not limited.
    const other = searchRequest("q=d");
    other.headers.set("cf-connecting-ip", "198.51.100.9");
    assert.equal((await worker.fetch(other, env)).status, 200);
  });
});

test("IpRateLimiter: yt-search bucket is separate from the default bucket", async () => {
  const limiter = new IpRateLimiter(
    {},
    {
      RELAY_IP_RATE_LIMIT_PER_MINUTE: "1",
      RELAY_YT_SEARCH_RATE_LIMIT_PER_MINUTE: "2",
    },
  );
  const hash = "a".repeat(64);
  const req = (bucket) =>
    new Request("https://relay.internal/ip-check", {
      method: "POST",
      headers: { "x-relay-ip-hash": hash, "x-relay-rate-bucket": bucket },
    });
  assert.equal((await limiter.fetch(req("yt-search"))).status, 200);
  assert.equal((await limiter.fetch(req("yt-search"))).status, 200);
  assert.equal((await limiter.fetch(req("yt-search"))).status, 429);
  // Default (MCP) bucket has its own counter and limit.
  assert.equal((await limiter.fetch(req("default"))).status, 200);
  assert.equal((await limiter.fetch(req("default"))).status, 429);
  // Unknown bucket values fall back to the default bucket.
  assert.equal((await limiter.fetch(req("whatever"))).status, 429);
});
