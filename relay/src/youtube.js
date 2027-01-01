// utAIte WR-25 YouTube search relay endpoint.
//
// GET /yt/search?q=<query>&pageToken=<optional>
//
// The Android/desktop apps cannot ship a YouTube Data API key, so search
// goes through this relay: the key lives only in the YOUTUBE_API_KEY
// Worker secret (never in code, wrangler.toml, or logs) and the relay
// calls YouTube Data API v3 server-side.
//
// Fixed contract (agreed with the app side; do not change casually):
//   200 {"ok":true,"cached":boolean,"nextPageToken":string|null,
//        "items":[{"videoId","title","channelTitle","thumbnailUrl",
//                  "durationSec":number|null}]}
//   400 {"ok":false,"error":"bad_query",...}          q empty / >200 chars
//   503 {"ok":false,"error":"search_not_configured"}  no API key secret
//   429 {"ok":false,"error":"quota_exceeded",...}     Google daily quota
//   429 {"ok":false,"error":"rate_limited",...}       per-IP limit (core.js)
//   502 {"ok":false,"error":"upstream",...}           any other upstream fail
// CORS allows GET/OPTIONS (desktop WebView calls this cross-origin).
//
// Quota: one uncached search costs search.list (100 units) + videos.list
// (1 unit) = 101 of the default 10,000 units/day, i.e. about 99 searches
// per day for all users combined. Results are cached for 6 hours in the
// Cache API to stretch that; see README for the estimate and key setup.
//
// Privacy: the query passes through this relay to Google. It is never
// logged and never stored persistently; the only retention is the 6-hour
// result cache keyed by the normalized query (see PRIVACY.md).

export const YT_SEARCH_MAX_QUERY_CHARS = 200;
export const YT_SEARCH_MAX_RESULTS = 12;
export const YT_SEARCH_CACHE_TTL_SECONDS = 6 * 60 * 60;
// Much stricter than the MCP per-IP limit (1200/min): every uncached
// search burns shared daily quota, so one IP must not be able to drain it.
export const DEFAULT_YT_SEARCH_RATE_LIMIT_PER_MINUTE = 20;

const YOUTUBE_API_BASE = "https://www.googleapis.com/youtube/v3";
const UPSTREAM_TIMEOUT_MS = 10_000;

export const YT_CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
  "Access-Control-Expose-Headers": "Retry-After",
  "Access-Control-Max-Age": "86400",
};

const ERRORS = {
  bad_query: [400, "曲名を入れてください"],
  search_not_configured: [
    503,
    "検索はまだ使えません。動画URLを貼ってください",
  ],
  quota_exceeded: [
    429,
    "今日の検索枠を使い切りました。動画URLを貼ってください",
  ],
  rate_limited: [429, "少し待ってから検索してください"],
  upstream: [502, "検索に失敗しました。動画URLを貼る方法も使えます"],
};

/** Contract error response for /yt/search. Extra headers are merged in. */
export function ytErrorResponse(error, extraHeaders = {}) {
  const [status, message] = ERRORS[error];
  return new Response(JSON.stringify({ ok: false, error, message }), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
      ...YT_CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function ytOkResponse(payload) {
  return new Response(JSON.stringify(payload), {
    status: 200,
    headers: {
      "Content-Type": "application/json",
      // The shared 6-hour cache lives server-side in the Cache API; the
      // client always asks the relay so `cached` stays truthful.
      "Cache-Control": "no-store",
      ...YT_CORS_HEADERS,
    },
  });
}

/**
 * Normalize a query for both the upstream call and the cache key, so
 * "  YOASOBI   夜に駆ける " and "yoasobi 夜に駆ける" share one cache
 * entry and one quota spend. NFKC folds full/half-width variants.
 */
export function normalizeQuery(raw) {
  if (typeof raw !== "string") return "";
  return raw.normalize("NFKC").trim().replace(/\s+/g, " ").toLowerCase();
}

/**
 * ISO 8601 duration (YouTube contentDetails.duration) to seconds.
 * Handles P<n>W, P<n>DT<n>H<n>M<n>S and fractional seconds.
 * Returns null for anything unparseable (durationSec is nullable).
 */
export function parseIso8601DurationSec(value) {
  if (typeof value !== "string") return null;
  const m =
    /^P(?:(\d+(?:\.\d+)?)W)?(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$/.exec(
      value,
    );
  if (!m) return null;
  const [, weeks, days, hours, minutes, seconds] = m;
  if (
    weeks === undefined &&
    days === undefined &&
    hours === undefined &&
    minutes === undefined &&
    seconds === undefined
  ) {
    return null; // "P" or "PT" alone carries no duration.
  }
  const total =
    Number(weeks || 0) * 7 * 24 * 3600 +
    Number(days || 0) * 24 * 3600 +
    Number(hours || 0) * 3600 +
    Number(minutes || 0) * 60 +
    Number(seconds || 0);
  return Math.round(total);
}

/** YouTube snippet titles can contain HTML entities; decode the basics. */
export function decodeHtmlEntities(text) {
  if (typeof text !== "string") return "";
  return text.replace(
    /&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);/g,
    (whole, entity) => {
      switch (entity) {
        case "amp":
          return "&";
        case "lt":
          return "<";
        case "gt":
          return ">";
        case "quot":
          return '"';
        case "apos":
          return "'";
        case "nbsp":
          return "\u00a0";
        default: {
          const code = entity.startsWith("#x")
            ? Number.parseInt(entity.slice(2), 16)
            : Number.parseInt(entity.slice(1), 10);
          return Number.isFinite(code) && code >= 0 && code <= 0x10ffff
            ? String.fromCodePoint(code)
            : whole;
        }
      }
    },
  );
}

/**
 * True when a Google API error body is the daily-quota error.
 * Shape: {"error":{"code":403,"errors":[{"reason":"quotaExceeded",...}]}}
 * (reason is "dailyLimitExceeded" on some APIs/keys).
 */
export function isQuotaExceededError(status, body) {
  if (status !== 403 || !body || typeof body !== "object") return false;
  const errors = body.error && body.error.errors;
  if (!Array.isArray(errors)) return false;
  return errors.some(
    (e) =>
      e &&
      (e.reason === "quotaExceeded" || e.reason === "dailyLimitExceeded"),
  );
}

function cacheKeyUrl(normalizedQuery, pageToken) {
  const params = new URLSearchParams({ q: normalizedQuery });
  if (pageToken) params.set("pageToken", pageToken);
  // Synthetic URL, only ever used as a Cache API key. It never leaves the
  // Worker and contains no API key and no user identity.
  return `https://yt-search-cache.internal/v1/yt/search?${params}`;
}

/**
 * Call one YouTube Data API endpoint. Returns { ok:true, json } or
 * { ok:false, quota:boolean }. Never throws and never logs: the URL
 * carries the API key, so it must not reach any log or error message.
 */
async function callYouTubeApi(fetchImpl, path, params) {
  let response;
  try {
    const url = `${YOUTUBE_API_BASE}${path}?${new URLSearchParams(params)}`;
    response = await fetchImpl(url, {
      headers: { Accept: "application/json" },
      signal:
        typeof AbortSignal !== "undefined" &&
        typeof AbortSignal.timeout === "function"
          ? AbortSignal.timeout(UPSTREAM_TIMEOUT_MS)
          : undefined,
    });
  } catch {
    return { ok: false, quota: false };
  }
  let json = null;
  try {
    json = await response.json();
  } catch {
    json = null;
  }
  if (response.status !== 200 || !json || typeof json !== "object") {
    return {
      ok: false,
      quota: isQuotaExceededError(response.status, json),
    };
  }
  return { ok: true, json };
}

/**
 * Handle GET /yt/search. Method/CORS preflight handling lives in core.js.
 *
 * deps (test seams; production defaults use the Worker globals):
 *   fetchImpl       - fetch for upstream calls (default: global fetch)
 *   cache           - Cache API cache, or null to bypass
 *                     (default: globalThis.caches?.default, absent in Node)
 *   checkRateLimit  - async () => Response|null, a 429 to return as-is
 */
export async function handleYouTubeSearch(request, env = {}, deps = {}) {
  const url = new URL(request.url);
  const query = normalizeQuery(url.searchParams.get("q") ?? "");
  const pageToken = url.searchParams.get("pageToken") || null;

  if (!query || [...query].length > YT_SEARCH_MAX_QUERY_CHARS) {
    return ytErrorResponse("bad_query");
  }

  const apiKey =
    typeof env.YOUTUBE_API_KEY === "string" ? env.YOUTUBE_API_KEY.trim() : "";
  if (!apiKey) {
    return ytErrorResponse("search_not_configured");
  }

  // Rate limit before the cache lookup: cached answers still cost a
  // Worker request, and the limit is the abuse brake for the endpoint
  // as a whole, not only for quota spend.
  if (deps.checkRateLimit) {
    const limited = await deps.checkRateLimit();
    if (limited) return limited;
  }

  const fetchImpl = deps.fetchImpl || globalThis.fetch;
  const cache =
    deps.cache !== undefined
      ? deps.cache
      : typeof globalThis.caches !== "undefined"
        ? globalThis.caches.default
        : null;

  const key = cacheKeyUrl(query, pageToken);
  if (cache) {
    try {
      const hit = await cache.match(new Request(key));
      if (hit) {
        const payload = await hit.json();
        if (payload && payload.ok === true && Array.isArray(payload.items)) {
          return ytOkResponse({ ...payload, cached: true });
        }
      }
    } catch {
      // Cache is an optimization; a cache failure must not fail search.
    }
  }

  const searchParams = {
    part: "snippet",
    type: "video",
    videoEmbeddable: "true",
    maxResults: String(YT_SEARCH_MAX_RESULTS),
    relevanceLanguage: "ja",
    regionCode: "JP",
    safeSearch: "moderate",
    q: query,
    key: apiKey,
  };
  if (pageToken) searchParams.pageToken = pageToken;

  const search = await callYouTubeApi(fetchImpl, "/search", searchParams);
  if (!search.ok) {
    return ytErrorResponse(search.quota ? "quota_exceeded" : "upstream");
  }

  const searchItems = Array.isArray(search.json.items)
    ? search.json.items
    : [];
  const candidates = [];
  for (const item of searchItems) {
    const videoId = item && item.id && item.id.videoId;
    if (typeof videoId !== "string" || !videoId) continue;
    const snippet = item.snippet || {};
    const thumbnails = snippet.thumbnails || {};
    const thumbnail =
      thumbnails.medium || thumbnails.high || thumbnails.default || {};
    candidates.push({
      videoId,
      title: decodeHtmlEntities(snippet.title),
      channelTitle: decodeHtmlEntities(snippet.channelTitle),
      thumbnailUrl: typeof thumbnail.url === "string" ? thumbnail.url : "",
    });
  }

  // videos.list confirms embeddability (search's videoEmbeddable filter
  // is not a guarantee at playback time) and supplies durations.
  // Skipped entirely when there is nothing to look up, saving the unit.
  const detailsById = new Map();
  if (candidates.length > 0) {
    const videos = await callYouTubeApi(fetchImpl, "/videos", {
      part: "contentDetails,status",
      id: candidates.map((c) => c.videoId).join(","),
      key: apiKey,
    });
    if (!videos.ok) {
      return ytErrorResponse(videos.quota ? "quota_exceeded" : "upstream");
    }
    const videoItems = Array.isArray(videos.json.items)
      ? videos.json.items
      : [];
    for (const item of videoItems) {
      if (item && typeof item.id === "string") detailsById.set(item.id, item);
    }
  }

  const items = [];
  for (const candidate of candidates) {
    const details = detailsById.get(candidate.videoId);
    // Missing from videos.list (deleted/private since indexing) or not
    // embeddable: the app could not play it, so it does not ship.
    if (!details || !details.status || details.status.embeddable !== true) {
      continue;
    }
    items.push({
      ...candidate,
      durationSec: parseIso8601DurationSec(
        details.contentDetails && details.contentDetails.duration,
      ),
    });
  }

  const payload = {
    ok: true,
    cached: false,
    nextPageToken:
      typeof search.json.nextPageToken === "string" &&
      search.json.nextPageToken
        ? search.json.nextPageToken
        : null,
    items,
  };

  if (cache) {
    try {
      await cache.put(
        new Request(key),
        new Response(JSON.stringify(payload), {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "Cache-Control": `public, max-age=${YT_SEARCH_CACHE_TTL_SECONDS}`,
          },
        }),
      );
    } catch {
      // See cache.match above: never fail the search over the cache.
    }
  }

  return ytOkResponse(payload);
}
