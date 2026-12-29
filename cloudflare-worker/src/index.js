/**
 * PaySpeak Serverless Edge API on Cloudflare Workers + R2 + D1 + SQLite Durable Objects (APAC)
 *
 * Routes:
 * - GET  /health                        -> Service health + active manifest versions
 * - GET  /api/time                      -> Tamper-proof UTC server clock
 * - GET  /models/manifest.json          -> OTA manifest served from R2 (ETag / 304 support)
 * - GET  /models/apps_catalog.json      -> OTA UPI/Bank apps catalog from R2 (ETag / 304 support)
 * - GET  /models/*                      -> Streaming R2 downloads with HTTP Range (206) Pause/Resume
 * - POST /api/v1/feedback               -> Second-pass PII-scrubbed report ingestion into D1
 * - GET  /join/:code                    -> Zero-login Worker QR deep-link landing page
 * - POST /api/v1/shop/create            -> Create anonymous Shop channel (zero login/OTP)
 * - POST /api/v1/shop/pair-code         -> Owner generates single-use 10-min 6-digit pairing code
 * - POST /api/v1/shop/join              -> Worker redeems 6-digit code -> receives scoped worker token
 * - GET  /api/v1/shop/workers           -> Owner lists linked workers + live online count
 * - PATCH/DELETE /api/v1/shop/workers/:id -> Owner pauses, edits scope, or revokes worker instantly
 * - POST /api/v1/shop/events            -> Owner publishes zero-PII payment alert to live workers
 * - GET  /api/v1/shop/ws                -> Worker WebSocket Hibernation connection ($0 idle cost!)
 * - GET  /api/v1/shop/events            -> Worker REST catch-up for missed events after reconnect
 * - POST /api/v1/shop/fcm-token         -> Worker registers FCM token for future push wakeups
 * - GET/POST/PUT /admin*                -> Admin console & R2 OTA upload endpoints
 */

import { DurableObject } from "cloudflare:workers";

const VALID_INTENTS = new Set([
  "GENUINE_CREDIT",
  "DEBIT",
  "COLLECT_REQUEST",
  "OTP_OR_INFO",
  "SPAM_OR_PROMO",
]);

const VALID_WORKER_SCOPES = new Set(["VOICE_ONLY", "VOICE_AND_TODAY"]);
const VALID_TXN_TYPES = new Set(["CREDIT", "DEBIT"]);
const VALID_CURRENCIES = new Set(["INR", "USD", "EUR", "GBP", "AED", "SGD", "AUD", "CAD", "JPY"]);
const VALID_LEGAL_DOCS = new Set(["terms", "privacy", "refund", "supported_apps"]);
const VALID_ANALYTICS_EVENTS = new Set(["APP_ACTIVE", "AD_IMPRESSION", "AD_REWARD_EARNED", "AD_LOAD_FAIL"]);
const VALID_ACTION_EVENTS = new Set([
  "onb_step_view", "onb_lang_pick", "perm_guide_open", "perm_grant",
  "onb_consent_choice", "onb_complete",
  "alert_spoken", "alert_skipped", "alert_dropped", "alert_latency_ms",
  "nls_disconnected", "nls_rebind_ok", "nls_rebind_fail",
  "voice_lang_switch", "voice_download_ok", "voice_download_fail",
  "voice_preview", "setting_changed",
  "ad_cta_tap", "ad_dismiss_no_reward", "pro_screen_open",
  "pro_plan_select", "pro_purchase_ok", "pro_purchase_cancel",
  "replay_last", "daily_summary_tap", "history_export",
  "history_search", "staff_link_open", "staff_link_ok", "feedback_submit",
]);
const ACTION_DIM_KEY_RE = /^[A-Za-z0-9._-]{0,40}$/;
const ACTION_OEM_BUCKETS = new Set(["xiaomi", "samsung", "vivo", "oppo", "realme", "oneplus", "motorola", "google", "nokia", "transsion", "other"]);
const ADMIN_SESSION_COOKIE_NAME = "ps_admin_sess";
const ACTION_RETENTION_DAYS = 90;
const ALLOWED_ADMIN_ORIGINS = new Set(["https://payspeak.in", "https://www.payspeak.in"]);
const VALID_SHOP_ID_RE = /^shop_[0-9a-f]{20}$/;
const PAIR_CODE_TTL_MS = 10 * 60 * 1000; // 10 minutes
const PRO_LEASE_TTL_MS = 30 * 24 * 60 * 60 * 1000; // 30 days
const PLAY_PACKAGE_NAME = "com.pp.payspeak";
const PLAY_SUB_PRODUCT_ID = "payspeak_pro";
const PLAY_PURCHASE_TOKEN_RE = /^[A-Za-z0-9._~:+=-]{16,512}$/;
const PLAY_CACHE_ACTIVE_TTL_MS = 5 * 60 * 1000; // 5 minutes for healthy production ACTIVE
const PLAY_CACHE_VOLATILE_TTL_MS = 25 * 1000; // 25s for test / grace / canceled / <1h / on-hold / paused
const PLAY_FORCE_COOLDOWN_MS = 12 * 1000; // 12s anti-hammer cooldown (never clips 15s client backoff)
const PLAY_OAUTH_MARGIN_MS = 120 * 1000; // refresh OAuth2 access token 2 min before expiry
const ADMIN_SESSION_TTL_MS = 8 * 60 * 60 * 1000; // 8 hours
const IST_OFFSET_MS = 330 * 60 * 1000; // UTC+05:30
const MAX_SHOP_EVENTS = 200;
const MAX_WORKERS_PER_SHOP = 25;

let pairCodeTableReady = false;
let rateLimitTableReady = false;
let proLeaseTableReady = false;
let merchantStatsTableReady = false;
let appAnalyticsTableReady = false;
let actionCountsTableReady = false;
// Isolate-local plain-primitive caches ONLY (never store cross-request in-flight I/O Promises!)
let cachedPlaySigningKey = null; // { keyId: string, cryptoKey: CryptoKey }
let cachedPlayOAuth = null; // { keyId: string, accessToken: string, expiresAtMs: number }

async function ensureRateLimitTable(env) {
  if (rateLimitTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS api_rate_limits (
      bucket_key TEXT PRIMARY KEY,
      window_start INTEGER NOT NULL,
      count INTEGER NOT NULL
    )`
  ).run();
  rateLimitTableReady = true;
}

async function checkRateLimit(request, env, scope, maxRequests, windowMs) {
  if (!env.FEEDBACK_DB) return { allowed: true };
  try {
    await ensureRateLimitTable(env);
    const ip =
      request.headers.get("CF-Connecting-IP") ||
      (request.headers.get("X-Forwarded-For") || "").split(",")[0].trim() ||
      "unknown";
    const key = `${scope}:${ip}`;
    const now = Date.now();
    const row = await env.FEEDBACK_DB.prepare(
      "SELECT window_start, count FROM api_rate_limits WHERE bucket_key = ?"
    )
      .bind(key)
      .first();

    if (!row || now - Number(row.window_start) >= windowMs) {
      await env.FEEDBACK_DB.prepare(
        "INSERT OR REPLACE INTO api_rate_limits (bucket_key, window_start, count) VALUES (?, ?, 1)"
      )
        .bind(key, now)
        .run();
      // Opportunistic cleanup of expired buckets (~2% of calls)
      if ((now & 63) === 0) {
        await env.FEEDBACK_DB.prepare("DELETE FROM api_rate_limits WHERE window_start < ?")
          .bind(now - 2 * 60 * 60 * 1000)
          .run();
      }
      return { allowed: true };
    }

    const nextCount = Number(row.count || 0) + 1;
    if (nextCount > maxRequests) {
      const retryAfterSec = Math.max(1, Math.ceil((Number(row.window_start) + windowMs - now) / 1000));
      return { allowed: false, retryAfterSec };
    }
    await env.FEEDBACK_DB.prepare("UPDATE api_rate_limits SET count = ? WHERE bucket_key = ?")
      .bind(nextCount, key)
      .run();
    return { allowed: true };
  } catch {
    return { allowed: true };
  }
}

const OTP_NEAR_CODE_RE =
  /(\b(?:otp|one\s+time\s+password|verification\s+code|passcode|mpin|pin)\b[^\d]{0,18})(\d{4,8})\b/gi;
const CODE_BEFORE_OTP_RE =
  /\b(\d{4,8})(\s+is\s+(?:your\s+)?(?:the\s+)?(?:otp|one\s+time\s+password|verification\s+code)\b)/gi;
const ACCOUNT_MASK_RE =
  /(\b(?:a\/c|a\/v|acct|account|ac|card)\s*(?:no\.?|number|#|ending(?:\s+with)?)?\s*)(?:(?:[xX*]{1,12}|\.{2,4})\d{3,6}|\d{6,18}|(?<=ending\s)\d{3,6}|(?<=ending\swith\s)\d{3,6})/gi;
const STANDALONE_X_ACCOUNT_RE = /(?<![A-Za-z0-9])(?:[xX*]{1,12}|\.{3})\d{3,6}\b/gi;
const EMAIL_RE = /\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g;
const UPI_VPA_RE = /\b[A-Za-z0-9._-]{2,}@([A-Za-z0-9]{2,20})\b/g;
const LONG_REF_RE = /(?<![.,\d])(?:\+91[\s-]?)?\b\d{8,18}\b(?![.,\d])/g;
const SPACED_PHONE_RE = /(?<!\d)(?:\+91[\s-]?)?[6-9]\d{4}[\s-]\d{5}(?!\d)/g;
const NUM_NORM_RE = /\d+(?:,\d+)*(?:\.\d{1,2})?/g;

function scrubText(raw) {
  if (!raw || typeof raw !== "string") return "";
  let out = raw.trim();
  out = out.replace(OTP_NEAR_CODE_RE, "$1000000");
  out = out.replace(CODE_BEFORE_OTP_RE, "000000$2");
  out = out.replace(EMAIL_RE, "user@example.com");
  out = out.replace(UPI_VPA_RE, "user@$1");
  out = out.replace(ACCOUNT_MASK_RE, "$1XX0000");
  out = out.replace(STANDALONE_X_ACCOUNT_RE, "XX0000");
  out = out.replace(SPACED_PHONE_RE, "0000000000");
  out = out.replace(LONG_REF_RE, "000000000000");
  return out.slice(0, 600);
}

function scrubSourceIdentifier(identifier) {
  const trimmed = String(identifier || "").trim();
  if (!trimmed) return "";
  const digits = trimmed.replace(/\D/g, "");
  if (digits.length >= 10 && !trimmed.includes(".")) {
    return "PERSONAL_PHONE";
  }
  return trimmed.slice(0, 80);
}

function randomHex(byteLen = 32) {
  const bytes = new Uint8Array(byteLen);
  crypto.getRandomValues(bytes);
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function randomSixDigitCode() {
  const arr = new Uint32Array(1);
  crypto.getRandomValues(arr);
  return String(100000 + (arr[0] % 900000));
}

async function sha256Hex(text) {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function timingSafeEqualsHex(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  const enc = new TextEncoder();
  return crypto.subtle.timingSafeEqual(enc.encode(a), enc.encode(b));
}

async function structuralFingerprint(reportType, source, scrubbedText, subReason = "", sourceIdentifier = "") {
  const skeleton = scrubbedText.toLowerCase().replace(NUM_NORM_RE, "<N>").replace(/\s+/g, " ").trim();
  const base = String(subReason || "").startsWith("AUTO_MISSING")
    ? `${reportType}|${source}|${String(sourceIdentifier || "").toLowerCase()}|${skeleton}`
    : `${reportType}|${source}|${skeleton}`;
  const fullHash = await sha256Hex(base);
  return fullHash.slice(0, 24);
}

function suggestIntent(reportType, subReason) {
  if (reportType === "FALSE_NEGATIVE") return "GENUINE_CREDIT";
  const r = String(subReason || "").toUpperCase();
  if (r === "DEBIT") return "DEBIT";
  if (r === "WRONG_AMOUNT") return "GENUINE_CREDIT";
  return "SPAM_OR_PROMO";
}

async function hmacSha256Hex(secret, message) {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey(
    "raw",
    enc.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const sig = await crypto.subtle.sign("HMAC", key, enc.encode(message));
  return Array.from(new Uint8Array(sig))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function adminSigningSecret(env) {
  return env.ADMIN_API_KEY || env.ADMIN_PASSWORD_HASH || "";
}

async function createAdminSessionToken(env) {
  const secret = adminSigningSecret(env);
  if (!secret) throw new Error("Admin signing secret missing");
  const expiresAt = Date.now() + ADMIN_SESSION_TTL_MS;
  const nonce = randomHex(12);
  const payload = `v1.${expiresAt}.${nonce}`;
  const sig = await hmacSha256Hex(`ps_admin_sess:${secret}`, payload);
  return { token: `${payload}.${sig}`, expiresAt };
}

async function verifyAdminSessionToken(token, env) {
  const secret = adminSigningSecret(env);
  if (!token || !secret) return false;
  const parts = token.split(".");
  if (parts.length !== 4 || parts[0] !== "v1") return false;
  const expMs = Number.parseInt(parts[1], 10);
  if (!Number.isFinite(expMs) || expMs <= Date.now()) return false;
  const payload = `${parts[0]}.${parts[1]}.${parts[2]}`;
  const expectedSig = await hmacSha256Hex(`ps_admin_sess:${secret}`, payload);
  return timingSafeEqualsHex(parts[3], expectedSig);
}

function readCookie(request, name) {
  const raw = request.headers.get("Cookie") || "";
  if (!raw) return "";
  for (const part of raw.split(";")) {
    const eq = part.indexOf("=");
    if (eq <= 0) continue;
    if (part.slice(0, eq).trim() === name) {
      return part.slice(eq + 1).trim();
    }
  }
  return "";
}

function buildAdminCookieHeader(token, maxAgeSec) {
  return `${ADMIN_SESSION_COOKIE_NAME}=${token}; HttpOnly; Secure; SameSite=Strict; Path=/admin; Max-Age=${maxAgeSec}`;
}

function hexToBytes(hex) {
  if (!hex || hex.length % 2 !== 0 || !/^[0-9a-fA-F]+$/.test(hex)) return null;
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = Number.parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

function hasPasswordAuthConfigured(env) {
  return Boolean(env.ADMIN_LOGIN_ID && env.ADMIN_PASSWORD_HASH);
}

async function verifyAdminPasswordPbkdf2(password, storedHash) {
  if (!password || !storedHash) return false;
  const parts = String(storedHash).split("$");
  if (parts.length !== 4 || parts[0] !== "pbkdf2-sha256") return false;
  const iterations = Number.parseInt(parts[1], 10);
  if (!Number.isFinite(iterations) || iterations < 10_000 || iterations > 100_000) return false;
  const saltBytes = hexToBytes(parts[2]);
  const expectedHex = parts[3].toLowerCase();
  if (!saltBytes || saltBytes.length < 8 || expectedHex.length !== 64) return false;

  const enc = new TextEncoder();
  const keyMaterial = await crypto.subtle.importKey("raw", enc.encode(password), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits(
    { name: "PBKDF2", salt: saltBytes, iterations, hash: "SHA-256" },
    keyMaterial,
    256
  );
  const derivedHex = Array.from(new Uint8Array(bits))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  return timingSafeEqualsHex(derivedHex, expectedHex);
}

async function verifyAdminLoginId(providedId, env) {
  const expected = String(env.ADMIN_LOGIN_ID || "");
  if (!expected || !providedId) return false;
  const enc = new TextEncoder();
  const [h1, h2] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(String(providedId).trim())),
    crypto.subtle.digest("SHA-256", enc.encode(expected.trim())),
  ]);
  return crypto.subtle.timingSafeEqual(h1, h2);
}

async function verifyAdminCredentials(loginId, password, env) {
  // Always evaluate both checks before combining to avoid login-ID timing leaks.
  const [idOk, pwOk] = await Promise.all([
    verifyAdminLoginId(loginId, env),
    verifyAdminPasswordPbkdf2(password, env.ADMIN_PASSWORD_HASH),
  ]);
  return idOk && pwOk;
}

async function verifyAdminKeyRaw(provided, env) {
  const expected = env.ADMIN_API_KEY;
  if (!expected || !provided) return false;
  const enc = new TextEncoder();
  const [h1, h2] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(provided)),
    crypto.subtle.digest("SHA-256", enc.encode(expected)),
  ]);
  return crypto.subtle.timingSafeEqual(h1, h2);
}

async function verifyAdmin(request, env) {
  if (!adminSigningSecret(env)) return false;
  const cookieToken = readCookie(request, ADMIN_SESSION_COOKIE_NAME);
  if (cookieToken && (await verifyAdminSessionToken(cookieToken, env))) return true;
  const auth = request.headers.get("Authorization") || "";
  if (auth.startsWith("Bearer ")) {
    const bearer = auth.slice(7).trim();
    if (await verifyAdminSessionToken(bearer, env)) return true;
  }
  const provided = request.headers.get("X-Admin-Key") || "";
  return verifyAdminKeyRaw(provided, env);
}

function getCorsHeaders(request) {
  const origin = request.headers.get("Origin") || "";
  if (!ALLOWED_ADMIN_ORIGINS.has(origin)) return null;
  return {
    "Access-Control-Allow-Origin": origin,
    "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Admin-Key",
    "Access-Control-Max-Age": "3600",
    Vary: "Origin",
  };
}

function withCors(request, response) {
  const cors = getCorsHeaders(request);
  if (!cors) return response;
  const headers = new Headers(response.headers);
  for (const [k, v] of Object.entries(cors)) {
    headers.set(k, v);
  }
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers,
  });
}

function istDayKey(epochMs = Date.now()) {
  return new Date(epochMs + IST_OFFSET_MS).toISOString().slice(0, 10);
}

function buildDayRangeKeys(days, endEpochMs = Date.now()) {
  const keys = [];
  for (let i = days - 1; i >= 0; i--) {
    keys.push(istDayKey(endEpochMs - i * 86400 * 1000));
  }
  return keys;
}

function extractBearerToken(request) {
  const auth = request.headers.get("Authorization") || "";
  if (auth.startsWith("Bearer ")) return auth.slice(7).trim();
  return (request.headers.get("X-Shop-Token") || "").trim();
}

function parseRangeHeader(rangeHeader, totalSize) {
  if (!rangeHeader || !rangeHeader.startsWith("bytes=")) return null;
  const spec = rangeHeader.slice(6).split(",")[0].trim();
  const [startStr, endStr] = spec.split("-");
  if (startStr === "" && endStr) {
    const suffix = Number.parseInt(endStr, 10);
    if (!Number.isFinite(suffix) || suffix <= 0) return null;
    const offset = Math.max(0, totalSize - suffix);
    return { offset, length: totalSize - offset, start: offset, end: totalSize - 1 };
  }
  const start = Number.parseInt(startStr, 10);
  if (!Number.isFinite(start) || start < 0 || start >= totalSize) return { invalid: true };
  const end = endStr ? Math.min(totalSize - 1, Number.parseInt(endStr, 10)) : totalSize - 1;
  if (!Number.isFinite(end) || end < start) return { invalid: true };
  return { offset: start, length: end - start + 1, start, end };
}

function cacheControlForKey(key) {
  if (key.startsWith("legal/")) return "public, max-age=300";
  return key === "manifest.json" ||
    key === "apps_catalog.json" ||
    key === "remote_config.json" ||
    key === "app_release.json"
    ? "public, max-age=60"
    : "public, max-age=86400, immutable";
}

function etagMatches(ifNoneMatch, currentEtag) {
  if (!ifNoneMatch || !currentEtag) return false;
  const norm = (s) => s.trim().replace(/^W\//, "").replace(/^"|"$/g, "");
  const target = norm(currentEtag);
  return ifNoneMatch.split(",").some((part) => norm(part) === target || part.trim() === "*");
}

async function handleModelGet(request, env, key) {
  if (!key || key.includes("..") || key.startsWith("/") || key.includes("\\")) {
    return Response.json({ error: "Invalid model key" }, { status: 400 });
  }

  const rangeHeader = request.headers.get("Range");
  const ifNoneMatch = request.headers.get("If-None-Match");

  if (request.method === "HEAD") {
    const head = await env.OTA_BUCKET.head(key);
    if (!head) return Response.json({ error: "Not found" }, { status: 404 });
    const headers = new Headers();
    head.writeHttpMetadata(headers);
    headers.set("ETag", head.httpEtag);
    headers.set("Accept-Ranges", "bytes");
    headers.set("Content-Length", String(head.size));
    headers.set("Cache-Control", cacheControlForKey(key));
    return new Response(null, { status: 200, headers });
  }

  if (!rangeHeader && ifNoneMatch) {
    const head = await env.OTA_BUCKET.head(key);
    if (!head) return Response.json({ error: "Not found" }, { status: 404 });
    if (etagMatches(ifNoneMatch, head.httpEtag)) {
      return new Response(null, {
        status: 304,
        headers: {
          ETag: head.httpEtag,
          "Cache-Control": cacheControlForKey(key),
        },
      });
    }
  }

  if (rangeHeader) {
    const head = await env.OTA_BUCKET.head(key);
    if (!head) return Response.json({ error: "Not found" }, { status: 404 });
    const parsed = parseRangeHeader(rangeHeader, head.size);
    if (parsed?.invalid) {
      return new Response("Range Not Satisfiable", {
        status: 416,
        headers: { "Content-Range": `bytes */${head.size}` },
      });
    }
    if (parsed) {
      const obj = await env.OTA_BUCKET.get(key, {
        range: { offset: parsed.offset, length: parsed.length },
      });
      if (!obj || !obj.body) return Response.json({ error: "Not found" }, { status: 404 });
      const headers = new Headers();
      obj.writeHttpMetadata(headers);
      headers.set("ETag", obj.httpEtag);
      headers.set("Accept-Ranges", "bytes");
      headers.set("Content-Range", `bytes ${parsed.start}-${parsed.end}/${head.size}`);
      headers.set("Content-Length", String(parsed.length));
      headers.set("Cache-Control", cacheControlForKey(key));
      return new Response(obj.body, { status: 206, headers });
    }
  }

  const obj = await env.OTA_BUCKET.get(key);
  if (!obj || !obj.body) return Response.json({ error: "Not found" }, { status: 404 });
  const headers = new Headers();
  obj.writeHttpMetadata(headers);
  headers.set("ETag", obj.httpEtag);
  headers.set("Accept-Ranges", "bytes");
  headers.set("Content-Length", String(obj.size));
  headers.set(
    "Content-Type",
    key.endsWith(".json")
      ? "application/json; charset=utf-8"
      : key.endsWith(".apk")
        ? "application/vnd.android.package-archive"
        : key.endsWith(".mp4")
          ? "video/mp4"
          : key.endsWith(".webp")
            ? "image/webp"
            : "application/octet-stream"
  );
  headers.set("Cache-Control", cacheControlForKey(key));
  return new Response(obj.body, { status: 200, headers });
}

async function ensurePairCodeTable(env) {
  if (pairCodeTableReady) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS shop_pair_codes (
      code TEXT PRIMARY KEY,
      shop_id TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    )`
  ).run();
  pairCodeTableReady = true;
}

/**
 * Pluggable FCM Wakeup Hook (ready for future drop-in Firebase Cloud Messaging push wakeups).
 * No-op until `FCM_WEBHOOK_URL` secret is configured in Cloudflare Worker settings.
 */
async function maybeDispatchFcmWakeup(env, workersWithTokens, eventPayload) {
  if (!env.FCM_WEBHOOK_URL || !workersWithTokens.length) return;
  try {
    await fetch(env.FCM_WEBHOOK_URL, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(env.FCM_WEBHOOK_SECRET ? { Authorization: `Bearer ${env.FCM_WEBHOOK_SECRET}` } : {}),
      },
      body: JSON.stringify({
        tokens: workersWithTokens.map((w) => w.fcm_token),
        data: eventPayload,
      }),
    });
  } catch (err) {
    console.error(JSON.stringify({ event: "fcm_hook_error", error: String(err) }));
  }
}

/**
 * Per-Shop SQLite Durable Object with Cloudflare WebSocket Hibernation API.
 * One isolated DO per `shop_id` -> strong consistency, instant broadcast, and $0 idle cost!
 */
export class ShopChannelDO extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
    this.ctx.blockConcurrencyWhile(async () => {
      this.ctx.storage.sql.exec(`
        CREATE TABLE IF NOT EXISTS shop_meta (
          id INTEGER PRIMARY KEY CHECK (id = 1),
          shop_id TEXT NOT NULL,
          shop_name TEXT NOT NULL,
          owner_token_hash TEXT NOT NULL,
          created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS workers (
          worker_id TEXT PRIMARY KEY,
          name TEXT NOT NULL,
          token_hash TEXT NOT NULL,
          scope TEXT NOT NULL,
          active INTEGER NOT NULL DEFAULT 1,
          fcm_token TEXT NOT NULL DEFAULT '',
          created_at INTEGER NOT NULL,
          last_seen_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS pairing_codes (
          code TEXT PRIMARY KEY,
          worker_name TEXT NOT NULL,
          scope TEXT NOT NULL,
          expires_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS shop_events (
          seq INTEGER PRIMARY KEY AUTOINCREMENT,
          event_id TEXT NOT NULL UNIQUE,
          amount_paise INTEGER NOT NULL,
          txn_type TEXT NOT NULL,
          app_name TEXT NOT NULL,
          source_package TEXT NOT NULL,
          bank_label TEXT NOT NULL,
          currency TEXT NOT NULL DEFAULT 'INR',
          created_at INTEGER NOT NULL
        );
      `);
      try {
        this.ctx.storage.sql.exec("ALTER TABLE shop_events ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'");
      } catch {}
    });
  }

  _getMeta() {
    const rows = this.ctx.storage.sql.exec("SELECT * FROM shop_meta WHERE id = 1").toArray();
    return rows.length ? rows[0] : null;
  }

  async _isOwner(ownerToken) {
    const meta = this._getMeta();
    if (!meta || !ownerToken) return false;
    const providedHash = await sha256Hex(ownerToken);
    return timingSafeEqualsHex(providedHash, meta.owner_token_hash);
  }

  async _findWorkerByToken(workerToken) {
    if (!workerToken) return null;
    const providedHash = await sha256Hex(workerToken);
    const rows = this.ctx.storage.sql
      .exec("SELECT * FROM workers WHERE token_hash = ? LIMIT 1", providedHash)
      .toArray();
    if (!rows.length) return null;
    const row = rows[0];
    const ok = await timingSafeEqualsHex(providedHash, row.token_hash);
    return ok ? row : null;
  }

  async initShop(shopId, shopName) {
    const existing = this._getMeta();
    if (existing) {
      return { ok: false, error: "Shop already exists" };
    }
    const ownerToken = randomHex(32);
    const ownerHash = await sha256Hex(ownerToken);
    const cleanName = String(shopName || "My Shop").trim().slice(0, 48) || "My Shop";
    const now = Date.now();
    this.ctx.storage.sql.exec(
      "INSERT INTO shop_meta (id, shop_id, shop_name, owner_token_hash, created_at) VALUES (1, ?, ?, ?, ?)",
      shopId,
      cleanName,
      ownerHash,
      now
    );
    return {
      ok: true,
      shop_id: shopId,
      shop_name: cleanName,
      owner_token: ownerToken,
    };
  }

  async createPairCode(ownerToken, code, workerName, scope) {
    if (!(await this._isOwner(ownerToken))) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }
    const activeCount = this.ctx.storage.sql
      .exec("SELECT COUNT(*) AS cnt FROM workers")
      .one().cnt;
    if (Number(activeCount) >= MAX_WORKERS_PER_SHOP) {
      return { ok: false, status: 400, error: "Maximum worker limit reached" };
    }
    const cleanName = String(workerName || "Staff").trim().slice(0, 40) || "Staff";
    const cleanScope = VALID_WORKER_SCOPES.has(scope) ? scope : "VOICE_ONLY";
    const now = Date.now();
    const expiresAt = now + PAIR_CODE_TTL_MS;
    this.ctx.storage.sql.exec("DELETE FROM pairing_codes WHERE expires_at <= ?", now);
    this.ctx.storage.sql.exec(
      "INSERT OR REPLACE INTO pairing_codes (code, worker_name, scope, expires_at) VALUES (?, ?, ?, ?)",
      code,
      cleanName,
      cleanScope,
      expiresAt
    );
    return {
      ok: true,
      code,
      worker_name: cleanName,
      scope: cleanScope,
      expires_at: expiresAt,
    };
  }

  async redeemPairCode(code, deviceName, fcmToken) {
    const meta = this._getMeta();
    if (!meta) return { ok: false, status: 404, error: "Shop not found" };
    const activeCount = this.ctx.storage.sql
      .exec("SELECT COUNT(*) AS cnt FROM workers")
      .one().cnt;
    if (Number(activeCount) >= MAX_WORKERS_PER_SHOP) {
      return { ok: false, status: 400, error: "Maximum worker limit reached" };
    }
    const now = Date.now();
    this.ctx.storage.sql.exec("DELETE FROM pairing_codes WHERE expires_at <= ?", now);
    const rows = this.ctx.storage.sql
      .exec("SELECT * FROM pairing_codes WHERE code = ? LIMIT 1", code)
      .toArray();
    if (!rows.length) {
      return { ok: false, status: 404, error: "Invalid or expired code" };
    }
    const invite = rows[0];
    this.ctx.storage.sql.exec("DELETE FROM pairing_codes WHERE code = ?", code);

    const workerId = "wrk_" + randomHex(8);
    const workerToken = randomHex(32);
    const tokenHash = await sha256Hex(workerToken);
    const finalName =
      String(invite.worker_name || "").trim() ||
      String(deviceName || "Staff").trim().slice(0, 40) ||
      "Staff";
    const cleanFcm = String(fcmToken || "").trim().slice(0, 256);

    this.ctx.storage.sql.exec(
      `INSERT INTO workers (worker_id, name, token_hash, scope, active, fcm_token, created_at, last_seen_at)
       VALUES (?, ?, ?, ?, 1, ?, ?, ?)`,
      workerId,
      finalName,
      tokenHash,
      invite.scope,
      cleanFcm,
      now,
      now
    );

    const latestRow = this.ctx.storage.sql
      .exec("SELECT COALESCE(MAX(seq), 0) AS latest_seq FROM shop_events")
      .one();

    return {
      ok: true,
      shop_id: meta.shop_id,
      shop_name: meta.shop_name,
      worker_id: workerId,
      worker_name: finalName,
      worker_token: workerToken,
      scope: invite.scope,
      latest_seq: Number(latestRow?.latest_seq || 0),
    };
  }

  async listWorkers(ownerToken) {
    if (!(await this._isOwner(ownerToken))) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }
    const meta = this._getMeta();
    const rows = this.ctx.storage.sql
      .exec(
        "SELECT worker_id, name, scope, active, created_at, last_seen_at FROM workers ORDER BY created_at DESC"
      )
      .toArray();
    const workers = rows.map((w) => ({
      worker_id: w.worker_id,
      name: w.name,
      scope: w.scope,
      active: Boolean(w.active),
      online: this.ctx.getWebSockets(w.worker_id).length > 0,
      created_at: Number(w.created_at),
      last_seen_at: Number(w.last_seen_at),
    }));
    return {
      ok: true,
      shop_id: meta?.shop_id || "",
      shop_name: meta?.shop_name || "",
      workers,
    };
  }

  async updateWorker(ownerToken, workerId, patch) {
    if (!(await this._isOwner(ownerToken))) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }
    const existing = this.ctx.storage.sql
      .exec("SELECT * FROM workers WHERE worker_id = ? LIMIT 1", workerId)
      .toArray();
    if (!existing.length) return { ok: false, status: 404, error: "Worker not found" };
    const cur = existing[0];
    const nextActive = typeof patch?.active === "boolean" ? (patch.active ? 1 : 0) : cur.active;
    const nextScope = VALID_WORKER_SCOPES.has(patch?.scope) ? patch.scope : cur.scope;
    const nextName =
      typeof patch?.name === "string" && patch.name.trim()
        ? patch.name.trim().slice(0, 40)
        : cur.name;

    this.ctx.storage.sql.exec(
      "UPDATE workers SET active = ?, scope = ?, name = ? WHERE worker_id = ?",
      nextActive,
      nextScope,
      nextName,
      workerId
    );
    if (!nextActive) {
      for (const ws of this.ctx.getWebSockets(workerId)) {
        try {
          ws.close(4408, "paused");
        } catch {}
      }
    }
    return { ok: true, worker_id: workerId, active: Boolean(nextActive), scope: nextScope, name: nextName };
  }

  async revokeWorker(ownerToken, workerId) {
    if (!(await this._isOwner(ownerToken))) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }
    this.ctx.storage.sql.exec("DELETE FROM workers WHERE worker_id = ?", workerId);
    for (const ws of this.ctx.getWebSockets(workerId)) {
      try {
        ws.close(4403, "revoked");
      } catch {}
    }
    return { ok: true, revoked: workerId };
  }

  async registerFcmToken(workerToken, fcmToken) {
    const worker = await this._findWorkerByToken(workerToken);
    if (!worker) return { ok: false, status: 401, error: "Unauthorized" };
    const clean = String(fcmToken || "").trim().slice(0, 256);
    this.ctx.storage.sql.exec(
      "UPDATE workers SET fcm_token = ?, last_seen_at = ? WHERE worker_id = ?",
      clean,
      Date.now(),
      worker.worker_id
    );
    return { ok: true };
  }

  async publishPayment(ownerToken, payload) {
    if (!(await this._isOwner(ownerToken))) {
      return { ok: false, status: 401, error: "Unauthorized" };
    }
    const amountPaise = Math.trunc(Number(payload?.amount_paise || 0));
    if (!Number.isFinite(amountPaise) || amountPaise <= 0 || amountPaise > 10_000_000_000) {
      return { ok: false, status: 400, error: "Invalid amount_paise" };
    }
    const txnType = VALID_TXN_TYPES.has(String(payload?.txn_type || "").toUpperCase())
      ? String(payload.txn_type).toUpperCase()
      : "CREDIT";
    // Zero-PII strict allowlist: NEVER accept or broadcast sender names, balances, OTPs, or raw SMS text!
    const appName = String(payload?.app_name || "BANK_SMS").trim().slice(0, 40);
    const sourcePackage = String(payload?.source_package || "").trim().slice(0, 100);
    const bankLabel = String(payload?.bank_label || "").trim().slice(0, 40);
    const rawCurrency = String(payload?.currency || "INR").trim().toUpperCase();
    const currency = VALID_CURRENCIES.has(rawCurrency) ? rawCurrency : "INR";
    const eventId = String(payload?.event_id || `ev_${Date.now()}_${randomHex(4)}`).trim().slice(0, 80);
    const now = Date.now();

    const dup = this.ctx.storage.sql
      .exec("SELECT seq FROM shop_events WHERE event_id = ? LIMIT 1", eventId)
      .toArray();
    if (dup.length) {
      return { ok: true, seq: Number(dup[0].seq), deduplicated: true, delivered_ws: 0 };
    }

    const inserted = this.ctx.storage.sql
      .exec(
        `INSERT INTO shop_events (event_id, amount_paise, txn_type, app_name, source_package, bank_label, currency, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
        eventId,
        amountPaise,
        txnType,
        appName,
        sourcePackage,
        bankLabel,
        currency,
        now
      )
      .one();
    const seq = Number(inserted.seq);

    // Prune older events to keep DO SQLite footprint tiny
    this.ctx.storage.sql.exec(
      "DELETE FROM shop_events WHERE seq NOT IN (SELECT seq FROM shop_events ORDER BY seq DESC LIMIT ?)",
      MAX_SHOP_EVENTS
    );

    const frame = JSON.stringify({
      type: "payment",
      seq,
      event_id: eventId,
      amount_paise: amountPaise,
      txn_type: txnType,
      app_name: appName,
      source_package: sourcePackage,
      bank_label: bankLabel,
      currency,
      created_at: now,
    });

    const activeWorkers = this.ctx.storage.sql
      .exec("SELECT worker_id, active, fcm_token FROM workers WHERE active = 1")
      .toArray();
    const activeSet = new Set(activeWorkers.map((w) => w.worker_id));

    let deliveredWs = 0;
    const onlineWorkerIds = new Set();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() || {};
      if (!att.workerId || !activeSet.has(att.workerId)) {
        try {
          ws.close(4403, "revoked");
        } catch {}
        continue;
      }
      try {
        ws.send(frame);
        deliveredWs += 1;
        onlineWorkerIds.add(att.workerId);
      } catch {}
    }

    // Trigger optional FCM wakeup hook ONLY for active offline workers that registered an FCM token
    const offlineFcmWorkers = activeWorkers.filter(
      (w) => w.fcm_token && !onlineWorkerIds.has(w.worker_id)
    );
    if (offlineFcmWorkers.length > 0) {
      this.ctx.waitUntil(
        maybeDispatchFcmWakeup(this.env, offlineFcmWorkers, {
          seq: String(seq),
          event_id: eventId,
          amount_paise: String(amountPaise),
          txn_type: txnType,
          app_name: appName,
          source_package: sourcePackage,
          bank_label: bankLabel,
          created_at: String(now),
        })
      );
    }

    return { ok: true, seq, delivered_ws: deliveredWs };
  }

  async fetchMissedEvents(workerToken, afterSeq) {
    const worker = await this._findWorkerByToken(workerToken);
    if (!worker) return { ok: false, status: 401, error: "Unauthorized" };
    if (!worker.active) return { ok: false, status: 403, error: "Worker paused" };
    const safeAfter = Math.max(0, Math.trunc(Number(afterSeq || 0)));
    const cutoff = Date.now() - 24 * 60 * 60 * 1000;
    const rows = this.ctx.storage.sql
      .exec(
        `SELECT seq, event_id, amount_paise, txn_type, app_name, source_package, bank_label, currency, created_at
         FROM shop_events WHERE seq > ? AND created_at >= ? ORDER BY seq ASC LIMIT 50`,
        safeAfter,
        cutoff
      )
      .toArray();
    this.ctx.storage.sql.exec(
      "UPDATE workers SET last_seen_at = ? WHERE worker_id = ?",
      Date.now(),
      worker.worker_id
    );
    return {
      ok: true,
      scope: worker.scope,
      active: Boolean(worker.active),
      events: rows.map((r) => ({
        seq: Number(r.seq),
        event_id: r.event_id,
        amount_paise: Number(r.amount_paise),
        txn_type: r.txn_type,
        app_name: r.app_name,
        source_package: r.source_package,
        bank_label: r.bank_label,
        currency: r.currency || "INR",
        created_at: Number(r.created_at),
      })),
    };
  }

  async fetch(request) {
    const upgradeHeader = request.headers.get("Upgrade") || "";
    if (upgradeHeader.toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket upgrade", { status: 426 });
    }
    const url = new URL(request.url);
    const token = url.searchParams.get("token") || extractBearerToken(request);
    const afterSeq = Math.max(0, Number.parseInt(url.searchParams.get("after_seq") || "0", 10) || 0);

    const worker = await this._findWorkerByToken(token);
    if (!worker) {
      return Response.json({ error: "Unauthorized" }, { status: 401 });
    }
    if (!worker.active) {
      return Response.json({ error: "Worker paused" }, { status: 403 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);

    // Close any stale duplicate sockets for the same workerId
    for (const oldWs of this.ctx.getWebSockets(worker.worker_id)) {
      try {
        oldWs.close(1000, "replaced");
      } catch {}
    }

    // Cloudflare WebSocket Hibernation API requires accepting BEFORE serializeAttachment!
    this.ctx.acceptWebSocket(server, [worker.worker_id]);
    server.serializeAttachment({ workerId: worker.worker_id, scope: worker.scope });
    this.ctx.storage.sql.exec(
      "UPDATE workers SET last_seen_at = ? WHERE worker_id = ?",
      Date.now(),
      worker.worker_id
    );

    const meta = this._getMeta();
    try {
      server.send(
        JSON.stringify({
          type: "hello",
          shop_name: meta?.shop_name || "",
          worker_id: worker.worker_id,
          scope: worker.scope,
        })
      );
      if (afterSeq > 0) {
        const cutoff = Date.now() - 12 * 60 * 60 * 1000;
        const missed = this.ctx.storage.sql
          .exec(
            `SELECT seq, event_id, amount_paise, txn_type, app_name, source_package, bank_label, currency, created_at
             FROM shop_events WHERE seq > ? AND created_at >= ? ORDER BY seq ASC LIMIT 25`,
            afterSeq,
            cutoff
          )
          .toArray();
        for (const r of missed) {
          server.send(
            JSON.stringify({
              type: "payment",
              seq: Number(r.seq),
              event_id: r.event_id,
              amount_paise: Number(r.amount_paise),
              txn_type: r.txn_type,
              app_name: r.app_name,
              source_package: r.source_package,
              bank_label: r.bank_label,
              currency: r.currency || "INR",
              created_at: Number(r.created_at),
            })
          );
        }
      }
    } catch {}

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    if (message === "ping") {
      try {
        ws.send("pong");
      } catch {}
    }
  }

  async webSocketClose(ws) {
    try {
      ws.close();
    } catch {}
  }

  async webSocketError(ws) {
    try {
      ws.close(1011, "error");
    } catch {}
  }
}

function joinLandingHtml(code) {
  const safeCode = String(code || "").replace(/[^0-9]/g, "").slice(0, 6);
  const deepLink = `payspeak://join?code=${safeCode}`;
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Join Shop on PaySpeak</title>
<link rel="icon" type="image/svg+xml" href="https://payspeak.in/assets/favicon.svg" />
<link rel="apple-touch-icon" sizes="180x180" href="https://payspeak.in/assets/apple-touch-icon.png" />
<style>
body{font-family:system-ui,-apple-system,sans-serif;margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#f7f9fb;color:#111827;padding:20px;box-sizing:border-box}
.card{max-width:400px;width:100%;background:#fff;border:1px solid #e5e7eb;border-radius:20px;padding:28px 24px;text-align:center;box-shadow:0 8px 24px rgba(0,0,0,0.05)}
.logo{height:38px;width:auto;display:block;margin:0 auto 14px}
.badge{display:inline-block;padding:6px 14px;border-radius:999px;background:#e8f0fe;color:#1a73e8;font-weight:700;font-size:12px;margin-bottom:14px}
h1{font-size:22px;margin:0 0 8px}
p{font-size:14px;color:#4b5563;line-height:1.5;margin:0 0 20px}
.code{font-size:34px;font-weight:800;letter-spacing:8px;background:#f3f4f6;border-radius:14px;padding:16px 12px;margin:0 0 20px;color:#111827}
.btn{display:block;width:100%;padding:14px 18px;border-radius:999px;background:#1a73e8;color:#fff;text-decoration:none;font-weight:700;font-size:15px;box-sizing:border-box}
.hint{font-size:12px;color:#6b7280;margin-top:14px}
</style></head><body>
<div class="card">
  <img class="logo" src="https://payspeak.in/assets/logo-horizontal-light.svg" alt="PaySpeak" onerror="this.style.display='none'" />
  <div class="badge">PaySpeak Shop Staff Invite</div>
  <h1>Connect to Your Shop</h1>
  <p>Open PaySpeak to hear live payment alerts on your phone. No login or password needed.</p>
  <div class="code">${safeCode || "------"}</div>
  <a class="btn" href="${deepLink}">Open PaySpeak &amp; Join Shop</a>
  <div class="hint">If PaySpeak does not open automatically, open the app, go to <strong>Shop Staff</strong>, and enter this 6-digit code.</div>
</div>
<script>setTimeout(function(){if("${safeCode}"){window.location.href="${deepLink}";}},300);</script>
</body></html>`;
}

async function handleShopRoute(request, env, url, path) {
  if (!env.SHOP_CHANNEL_DO) {
    return Response.json({ error: "Shop relay not configured" }, { status: 503 });
  }

  // POST /api/v1/shop/create -> zero-login anonymous shop creation (rate-limited: 10/hr per IP)
  if (request.method === "POST" && path === "/api/v1/shop/create") {
    const rl = await checkRateLimit(request, env, "shop_create", 10, 60 * 60 * 1000);
    if (!rl.allowed) {
      return Response.json(
        { error: "Too many requests. Please try again later." },
        { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 60) } }
      );
    }
    let body = {};
    try {
      body = await request.json();
    } catch {}
    const shopId = "shop_" + randomHex(10);
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.initShop(shopId, body?.shop_name || "My Shop");
    return Response.json(res, { status: res.ok ? 200 : 400 });
  }

  // POST /api/v1/shop/pair-code -> Owner creates 10-min single-use 6-digit code
  if (request.method === "POST" && path === "/api/v1/shop/pair-code") {
    let body;
    try {
      body = await request.json();
    } catch {
      return Response.json({ error: "Invalid JSON" }, { status: 400 });
    }
    const shopId = String(body?.shop_id || "").trim();
    const token = extractBearerToken(request);
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });

    await ensurePairCodeTable(env);
    const now = Date.now();
    await env.FEEDBACK_DB.prepare("DELETE FROM shop_pair_codes WHERE expires_at <= ?").bind(now).run();

    let code = "";
    for (let attempt = 0; attempt < 8; attempt++) {
      const candidate = randomSixDigitCode();
      const exists = await env.FEEDBACK_DB.prepare(
        "SELECT code FROM shop_pair_codes WHERE code = ?"
      )
        .bind(candidate)
        .first();
      if (!exists) {
        code = candidate;
        break;
      }
    }
    if (!code) return Response.json({ error: "Could not allocate code, retry" }, { status: 503 });

    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.createPairCode(
      token,
      code,
      body?.worker_name || "Staff",
      body?.scope || "VOICE_ONLY"
    );
    if (!res.ok) return Response.json(res, { status: res.status || 400 });

    await env.FEEDBACK_DB.prepare(
      "INSERT OR REPLACE INTO shop_pair_codes (code, shop_id, expires_at) VALUES (?, ?, ?)"
    )
      .bind(code, shopId, res.expires_at)
      .run();

    return Response.json({
      ...res,
      join_url: `${url.origin}/join/${code}`,
    });
  }

  // POST /api/v1/shop/join -> Worker redeems 6-digit code (rate-limited: 10 attempts / 10 min per IP)
  if (request.method === "POST" && path === "/api/v1/shop/join") {
    const rl = await checkRateLimit(request, env, "shop_join", 10, 10 * 60 * 1000);
    if (!rl.allowed) {
      return Response.json(
        { error: "Too many code attempts. Please wait a few minutes." },
        { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
      );
    }
    let body;
    try {
      body = await request.json();
    } catch {
      return Response.json({ error: "Invalid JSON" }, { status: 400 });
    }
    const code = String(body?.code || "").replace(/\D/g, "");
    if (code.length !== 6) {
      return Response.json({ error: "Enter a valid 6-digit code" }, { status: 400 });
    }
    await ensurePairCodeTable(env);
    const now = Date.now();
    const mapping = await env.FEEDBACK_DB.prepare(
      "SELECT shop_id, expires_at FROM shop_pair_codes WHERE code = ?"
    )
      .bind(code)
      .first();
    if (!mapping || Number(mapping.expires_at) <= now) {
      if (mapping) {
        await env.FEEDBACK_DB.prepare("DELETE FROM shop_pair_codes WHERE code = ?").bind(code).run();
      }
      return Response.json({ error: "Code expired or not found" }, { status: 404 });
    }
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(mapping.shop_id));
    const res = await stub.redeemPairCode(code, body?.device_name || "", body?.fcm_token || "");
    await env.FEEDBACK_DB.prepare("DELETE FROM shop_pair_codes WHERE code = ?").bind(code).run();
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // GET /api/v1/shop/workers?shop_id=...
  if (request.method === "GET" && path === "/api/v1/shop/workers") {
    const shopId = (url.searchParams.get("shop_id") || "").trim();
    const token = extractBearerToken(request);
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.listWorkers(token);
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // PATCH or DELETE /api/v1/shop/workers/:workerId?shop_id=...
  const workerMatch = path.match(/^\/api\/v1\/shop\/workers\/([A-Za-z0-9_-]{4,40})$/);
  if (workerMatch && (request.method === "DELETE" || request.method === "PATCH")) {
    const workerId = workerMatch[1];
    const token = extractBearerToken(request);
    let body = {};
    if (request.method === "PATCH") {
      try {
        body = await request.json();
      } catch {
        return Response.json({ error: "Invalid JSON" }, { status: 400 });
      }
    }
    const shopId = (url.searchParams.get("shop_id") || String(body?.shop_id || "")).trim();
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res =
      request.method === "DELETE"
        ? await stub.revokeWorker(token, workerId)
        : await stub.updateWorker(token, workerId, body);
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // POST /api/v1/shop/events -> Owner publishes zero-PII payment alert
  if (request.method === "POST" && path === "/api/v1/shop/events") {
    let body;
    try {
      body = await request.json();
    } catch {
      return Response.json({ error: "Invalid JSON" }, { status: 400 });
    }
    const shopId = String(body?.shop_id || "").trim();
    const token = extractBearerToken(request);
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.publishPayment(token, body);
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // GET /api/v1/shop/events?shop_id=...&after_seq=... -> Worker REST catch-up
  if (request.method === "GET" && path === "/api/v1/shop/events") {
    const shopId = (url.searchParams.get("shop_id") || "").trim();
    const afterSeq = url.searchParams.get("after_seq") || "0";
    const token = extractBearerToken(request);
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.fetchMissedEvents(token, afterSeq);
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // POST /api/v1/shop/fcm-token -> Worker registers FCM token
  if (request.method === "POST" && path === "/api/v1/shop/fcm-token") {
    let body;
    try {
      body = await request.json();
    } catch {
      return Response.json({ error: "Invalid JSON" }, { status: 400 });
    }
    const shopId = String(body?.shop_id || "").trim();
    const token = extractBearerToken(request);
    if (!VALID_SHOP_ID_RE.test(shopId) || !token) return Response.json({ error: "Missing shop_id or token" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    const res = await stub.registerFcmToken(token, body?.fcm_token || "");
    return Response.json(res, { status: res.ok ? 200 : res.status || 400 });
  }

  // GET /api/v1/shop/ws?shop_id=... -> Worker WebSocket Hibernation upgrade (auth via Bearer header or query fallback)
  if (request.method === "GET" && path === "/api/v1/shop/ws") {
    const shopId = (url.searchParams.get("shop_id") || "").trim();
    if (!VALID_SHOP_ID_RE.test(shopId)) return Response.json({ error: "Missing or invalid shop_id" }, { status: 400 });
    const stub = env.SHOP_CHANNEL_DO.get(env.SHOP_CHANNEL_DO.idFromName(shopId));
    return stub.fetch(request);
  }

  return Response.json({ error: "Not found" }, { status: 404 });
}

function base64UrlEncodeBytes(bytes) {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function base64UrlEncodeJson(obj) {
  return base64UrlEncodeBytes(new TextEncoder().encode(JSON.stringify(obj)));
}

function pemToPkcs8Der(pem) {
  const clean = String(pem || "")
    .replace(/\\n/g, "\n")
    .replace(/-----BEGIN [A-Z0-9 ]+-----/g, "")
    .replace(/-----END [A-Z0-9 ]+-----/g, "")
    .replace(/[\r\n\s]+/g, "");
  const bin = atob(clean);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out.buffer;
}

async function getPlayAccessToken(env, forceRefresh = false) {
  const rawSecret = String(env?.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON || "").trim();
  if (!rawSecret) {
    return { ok: false, status: "NOT_CONFIGURED", token: null, keyId: "" };
  }
  let sa;
  try {
    sa = JSON.parse(rawSecret);
  } catch {
    return { ok: false, status: "CONFIG_ERROR", token: null, keyId: "" };
  }
  const clientEmail = String(sa?.client_email || "").trim();
  const privateKey = String(sa?.private_key || "").trim();
  const tokenUri = String(sa?.token_uri || "https://oauth2.googleapis.com/token").trim();
  const keyId = String(sa?.private_key_id || clientEmail || "default").trim();
  if (!clientEmail || !privateKey || !tokenUri.startsWith("https://")) {
    return { ok: false, status: "CONFIG_ERROR", token: null, keyId };
  }

  const nowBefore = Date.now();
  if (
    !forceRefresh &&
    cachedPlayOAuth &&
    cachedPlayOAuth.keyId === keyId &&
    nowBefore < cachedPlayOAuth.expiresAtMs - PLAY_OAUTH_MARGIN_MS
  ) {
    return { ok: true, status: "OK", token: cachedPlayOAuth.accessToken, keyId };
  }

  try {
    let cryptoKey;
    if (cachedPlaySigningKey && cachedPlaySigningKey.keyId === keyId) {
      cryptoKey = cachedPlaySigningKey.cryptoKey;
    } else {
      const der = pemToPkcs8Der(privateKey);
      cryptoKey = await crypto.subtle.importKey(
        "pkcs8",
        der,
        { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
        false,
        ["sign"]
      );
      cachedPlaySigningKey = { keyId, cryptoKey };
    }

    const iat = Math.floor(Date.now() / 1000);
    const exp = iat + 3540; // <= iat + 3600 per RFC 7523 / Google OAuth2
    const header = base64UrlEncodeJson({ alg: "RS256", typ: "JWT" });
    const claims = base64UrlEncodeJson({
      iss: clientEmail,
      scope: "https://www.googleapis.com/auth/androidpublisher",
      aud: tokenUri,
      iat,
      exp,
    });
    const unsigned = `${header}.${claims}`;
    const sigBuf = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      cryptoKey,
      new TextEncoder().encode(unsigned)
    );
    const assertion = `${unsigned}.${base64UrlEncodeBytes(new Uint8Array(sigBuf))}`;

    const formBody =
      "grant_type=" +
      encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer") +
      "&assertion=" +
      encodeURIComponent(assertion);

    const resp = await fetch(tokenUri, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: formBody,
      signal: AbortSignal.timeout(3000),
    });
    if (!resp.ok) {
      const code = resp.status;
      return { ok: false, status: code >= 500 ? "HTTP_5XX" : `HTTP_${code}`, token: null, keyId };
    }
    let data;
    try {
      data = await resp.json();
    } catch {
      return { ok: false, status: "BAD_JSON", token: null, keyId };
    }
    const accessToken = String(data?.access_token || "").trim();
    const expiresInSec = Number(data?.expires_in || 3600);
    if (!accessToken) {
      return { ok: false, status: "BAD_JSON", token: null, keyId };
    }
    // Read Date.now() AFTER I/O completes (Cloudflare Workers Spectre clock semantics)
    const nowAfter = Date.now();
    cachedPlayOAuth = {
      keyId,
      accessToken,
      expiresAtMs: nowAfter + Math.max(60, Math.min(3600, expiresInSec)) * 1000,
    };
    return { ok: true, status: "OK", token: accessToken, keyId };
  } catch (err) {
    const timedOut = err?.name === "TimeoutError" || err?.name === "AbortError";
    return { ok: false, status: timedOut ? "TIMEOUT" : "NETWORK_ERROR", token: null, keyId };
  }
}

async function verifyPlaySubscriptionV2(env, purchaseToken) {
  for (let attempt = 0; attempt < 2; attempt++) {
    const auth = await getPlayAccessToken(env, attempt === 1);
    if (!auth.ok || !auth.token) {
      return { verified: false, verifyStatus: auth.status };
    }
    const url =
      `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/` +
      `${PLAY_PACKAGE_NAME}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;
    let resp;
    try {
      resp = await fetch(url, {
        method: "GET",
        headers: {
          Authorization: `Bearer ${auth.token}`,
          Accept: "application/json",
        },
        signal: AbortSignal.timeout(4000),
      });
    } catch (err) {
      const timedOut = err?.name === "TimeoutError" || err?.name === "AbortError";
      return { verified: false, verifyStatus: timedOut ? "TIMEOUT" : "NETWORK_ERROR" };
    }

    if (resp.status === 401 && attempt === 0) {
      // Evict stale isolate OAuth token and retry once cleanly
      cachedPlayOAuth = null;
      continue;
    }
    if (resp.status === 410) {
      // Terminal: subscription expired > 60 days or token purged by Google Play
      return {
        verified: true,
        verifyStatus: "HTTP_410",
        expiryTimeMs: 0,
        autoRenewing: false,
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        basePlanId: "",
        isTestPurchase: false,
      };
    }
    if (!resp.ok) {
      const st = resp.status >= 500 ? "HTTP_5XX" : `HTTP_${resp.status}`;
      return { verified: false, verifyStatus: st };
    }

    let data;
    try {
      data = await resp.json();
    } catch {
      return { verified: false, verifyStatus: "BAD_JSON" };
    }

    const subscriptionState = String(data?.subscriptionState || "SUBSCRIPTION_STATE_UNSPECIFIED").trim();
    const items = Array.isArray(data?.lineItems) ? data.lineItems : [];
    const matchedItems = items.filter((it) => String(it?.productId || "") === PLAY_SUB_PRODUCT_ID);
    if (matchedItems.length === 0) {
      return { verified: false, verifyStatus: "BAD_JSON" };
    }
    let bestItem = matchedItems[0];
    let bestExpiryMs = 0;
    for (const it of matchedItems) {
      const parsed = it?.expiryTime ? Date.parse(String(it.expiryTime)) : NaN;
      const ms = Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : 0;
      if (ms >= bestExpiryMs) {
        bestExpiryMs = ms;
        bestItem = it;
      }
    }
    const autoRenewing = Boolean(bestItem?.autoRenewingPlan?.autoRenewEnabled);
    const rawBasePlan = String(bestItem?.offerDetails?.basePlanId || "").trim().slice(0, 24);
    const isTestPurchase = data?.testPurchase != null;

    return {
      verified: true,
      verifyStatus: "LIVE",
      expiryTimeMs: bestExpiryMs,
      autoRenewing,
      subscriptionState,
      basePlanId: rawBasePlan,
      isTestPurchase,
    };
  }
  return { verified: false, verifyStatus: "HTTP_401" };
}

async function ensureProLeaseTable(env) {
  if (proLeaseTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS pro_device_leases (
      token_hash TEXT PRIMARY KEY,
      install_id TEXT NOT NULL,
      device_hint TEXT NOT NULL DEFAULT '',
      plan_id TEXT NOT NULL DEFAULT '',
      updated_at INTEGER NOT NULL,
      expiry_time_ms INTEGER NOT NULL DEFAULT 0,
      auto_renewing INTEGER NOT NULL DEFAULT 1,
      subscription_state TEXT NOT NULL DEFAULT '',
      is_test_purchase INTEGER NOT NULL DEFAULT 0,
      verified_at INTEGER NOT NULL DEFAULT 0
    )`
  ).run();

  const pragma = await env.FEEDBACK_DB.prepare("PRAGMA table_info('pro_device_leases')").all();
  const existingCols = new Set((pragma?.results || []).map((r) => String(r?.name || "").toLowerCase()));
  const migrations = [
    ["expiry_time_ms", "ALTER TABLE pro_device_leases ADD COLUMN expiry_time_ms INTEGER NOT NULL DEFAULT 0"],
    ["auto_renewing", "ALTER TABLE pro_device_leases ADD COLUMN auto_renewing INTEGER NOT NULL DEFAULT 1"],
    ["subscription_state", "ALTER TABLE pro_device_leases ADD COLUMN subscription_state TEXT NOT NULL DEFAULT ''"],
    ["is_test_purchase", "ALTER TABLE pro_device_leases ADD COLUMN is_test_purchase INTEGER NOT NULL DEFAULT 0"],
    ["verified_at", "ALTER TABLE pro_device_leases ADD COLUMN verified_at INTEGER NOT NULL DEFAULT 0"],
  ];
  for (const [col, sql] of migrations) {
    if (existingCols.has(col)) continue;
    try {
      await env.FEEDBACK_DB.prepare(sql).run();
    } catch (err) {
      const msg = String(err?.message || "").toLowerCase();
      if (!msg.includes("duplicate column")) {
        throw err;
      }
    }
  }
  proLeaseTableReady = true;
}

async function ensureMerchantStatsTable(env) {
  if (merchantStatsTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS merchant_daily_stats (
      day_key TEXT NOT NULL,
      install_id TEXT NOT NULL,
      pincode TEXT NOT NULL DEFAULT '',
      city TEXT NOT NULL DEFAULT '',
      region TEXT NOT NULL DEFAULT '',
      country TEXT NOT NULL DEFAULT '',
      credit_count INTEGER NOT NULL DEFAULT 0,
      credit_paise INTEGER NOT NULL DEFAULT 0,
      debit_count INTEGER NOT NULL DEFAULT 0,
      debit_paise INTEGER NOT NULL DEFAULT 0,
      voice_lang TEXT NOT NULL DEFAULT 'en',
      plan_tier TEXT NOT NULL DEFAULT 'free',
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (day_key, install_id)
    )`
  ).run();
  merchantStatsTableReady = true;
}

async function ensureAppAnalyticsTable(env) {
  if (appAnalyticsTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS app_analytics_daily (
      day_key TEXT NOT NULL,
      install_id TEXT NOT NULL,
      app_opens INTEGER NOT NULL DEFAULT 0,
      ad_impressions INTEGER NOT NULL DEFAULT 0,
      ad_rewards_earned INTEGER NOT NULL DEFAULT 0,
      ad_load_failed INTEGER NOT NULL DEFAULT 0,
      admob_impressions INTEGER NOT NULL DEFAULT 0,
      inmobi_impressions INTEGER NOT NULL DEFAULT 0,
      other_ad_impressions INTEGER NOT NULL DEFAULT 0,
      pincode TEXT NOT NULL DEFAULT '',
      city TEXT NOT NULL DEFAULT '',
      region TEXT NOT NULL DEFAULT '',
      country TEXT NOT NULL DEFAULT '',
      voice_lang TEXT NOT NULL DEFAULT 'en',
      plan_tier TEXT NOT NULL DEFAULT 'free',
      pass_status TEXT NOT NULL DEFAULT 'UNKNOWN',
      app_version TEXT NOT NULL DEFAULT '',
      channel TEXT NOT NULL DEFAULT 'playStore',
      first_seen_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (day_key, install_id)
    )`
  ).run();
  appAnalyticsTableReady = true;
}

async function ensureActionCountsTable(env) {
  if (actionCountsTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS app_action_counts_daily (
      day_key TEXT NOT NULL,
      event_name TEXT NOT NULL,
      dim_key TEXT NOT NULL DEFAULT '',
      app_version TEXT NOT NULL DEFAULT '',
      channel TEXT NOT NULL DEFAULT 'playStore',
      voice_lang TEXT NOT NULL DEFAULT 'en',
      plan_tier TEXT NOT NULL DEFAULT 'free',
      os_sdk INTEGER NOT NULL DEFAULT 0,
      oem_bucket TEXT NOT NULL DEFAULT 'other',
      count INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (day_key, event_name, dim_key, app_version, channel, voice_lang, plan_tier, os_sdk, oem_bucket)
    )`
  ).run();
  actionCountsTableReady = true;
}

async function purgeExpiredActionCounts(env) {
  if (!env.FEEDBACK_DB) return;
  const cutoff = istDayKey(Date.now() - ACTION_RETENTION_DAYS * 86400 * 1000);
  await env.FEEDBACK_DB.prepare("DELETE FROM app_action_counts_daily WHERE day_key < ?").bind(cutoff).run();
}

function isValidCalendarDateKey(dayKey) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(dayKey)) return false;
  const d = new Date(`${dayKey}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === dayKey;
}

function isSameOriginOrNonBrowser(request) {
  const origin = request.headers.get("Origin") || "";
  if (origin && ALLOWED_ADMIN_ORIGINS.has(origin)) {
    const auth = request.headers.get("Authorization") || "";
    const hasKey = Boolean(request.headers.get("X-Admin-Key"));
    const isLogin = new URL(request.url).pathname === "/admin/auth/login";
    if (isLogin || auth.startsWith("Bearer ") || hasKey) return true;
  }
  const fetchSite = (request.headers.get("Sec-Fetch-Site") || "").toLowerCase();
  if (fetchSite && fetchSite !== "same-origin" && fetchSite !== "none") return false;
  if (!origin) return true;
  try {
    return new URL(origin).origin === new URL(request.url).origin || ALLOWED_ADMIN_ORIGINS.has(origin);
  } catch {
    return false;
  }
}

async function handleAnalyticsBatchPost(request, env, ctx) {
  const rl = await checkRateLimit(request, env, "analytics_batch", 60, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Rate limit exceeded" },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
    );
  }
  const contentLen = Number(request.headers.get("Content-Length") || "0");
  if (contentLen > 32_768) {
    return Response.json({ error: "Payload too large" }, { status: 413 });
  }
  let rawText;
  try {
    rawText = await request.text();
  } catch {
    return Response.json({ error: "Invalid body" }, { status: 400 });
  }
  if (rawText.length > 32_768) {
    return Response.json({ error: "Payload too large" }, { status: 413 });
  }
  let body;
  try {
    body = JSON.parse(rawText);
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }
  const events = Array.isArray(body?.events) ? body.events : null;
  if (!events || events.length === 0 || events.length > 50) {
    return Response.json({ error: "events must contain 1..50 items" }, { status: 400 });
  }

  const appVersion = String(body?.app_version || "").replace(/[^A-Za-z0-9._-]/g, "").slice(0, 24);
  const channel = body?.channel === "directApk" ? "directApk" : "playStore";
  const voiceLang = String(body?.voice_lang || "en").trim().toLowerCase().replace(/[^a-z_-]/g, "").slice(0, 8) || "en";
  const planTier = body?.plan_tier === "pro" ? "pro" : "free";
  const rawSdk = Number(body?.os_sdk);
  const osSdk = Number.isInteger(rawSdk) ? Math.max(0, Math.min(99, rawSdk)) : 0;
  const rawOem = String(body?.oem_bucket || "other").trim().toLowerCase();
  const oemBucket = ACTION_OEM_BUCKETS.has(rawOem) ? rawOem : "other";

  const minDay = istDayKey(Date.now() - 8 * 86400 * 1000);
  const maxDay = istDayKey(Date.now() + 86400 * 1000);
  const now = Date.now();
  const stmts = [];

  await ensureActionCountsTable(env);
  for (const item of events) {
    const dayKey = String(item?.day_key || "").trim();
    const eventName = String(item?.event_name || "").trim();
    const dimKey = String(item?.dim_key || "").trim();
    const rawCount = Number(item?.count);
    if (!isValidCalendarDateKey(dayKey) || dayKey < minDay || dayKey > maxDay) continue;
    if (!VALID_ACTION_EVENTS.has(eventName)) continue;
    if (!ACTION_DIM_KEY_RE.test(dimKey)) continue;
    if (!Number.isInteger(rawCount) || rawCount <= 0) continue;
    const count = Math.min(500, rawCount);

    stmts.push(
      env.FEEDBACK_DB.prepare(
        `INSERT INTO app_action_counts_daily (
           day_key, event_name, dim_key, app_version, channel, voice_lang, plan_tier, os_sdk, oem_bucket, count, updated_at
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
         ON CONFLICT(day_key, event_name, dim_key, app_version, channel, voice_lang, plan_tier, os_sdk, oem_bucket)
         DO UPDATE SET count = app_action_counts_daily.count + excluded.count, updated_at = excluded.updated_at`
      ).bind(dayKey, eventName, dimKey, appVersion, channel, voiceLang, planTier, osSdk, oemBucket, count, now)
    );
  }
  if (stmts.length === 0) {
    return Response.json({ error: "No valid events in batch" }, { status: 400 });
  }
  await env.FEEDBACK_DB.batch(stmts);
  if ((now & 63) === 0) {
    const purgePromise = purgeExpiredActionCounts(env).catch(() => {});
    if (ctx && typeof ctx.waitUntil === "function") {
      ctx.waitUntil(purgePromise);
    } else {
      await purgePromise;
    }
  }
  return Response.json({ ok: true, accepted: stmts.length });
}

async function handleAdminAnalyticsActions(env, days) {
  await ensureActionCountsTable(env);
  await purgeExpiredActionCounts(env);
  const cutoff = istDayKey(Date.now() - Math.max(0, days - 1) * 86400 * 1000);

  const [byEventRes, byEventDimRes, byLangRes, byOemRes, byDayRes] = await Promise.all([
    env.FEEDBACK_DB.prepare(
      `SELECT event_name, SUM(count) AS total
       FROM app_action_counts_daily
       WHERE day_key >= ?
       GROUP BY event_name`
    ).bind(cutoff).all(),
    env.FEEDBACK_DB.prepare(
      `SELECT event_name, dim_key, SUM(count) AS total
       FROM app_action_counts_daily
       WHERE day_key >= ?
       GROUP BY event_name, dim_key
       ORDER BY total DESC
       LIMIT 150`
    ).bind(cutoff).all(),
    env.FEEDBACK_DB.prepare(
      `SELECT voice_lang, SUM(count) AS total
       FROM app_action_counts_daily
       WHERE day_key >= ? AND event_name IN ('alert_spoken', 'voice_lang_switch', 'voice_preview')
       GROUP BY voice_lang
       ORDER BY total DESC`
    ).bind(cutoff).all(),
    env.FEEDBACK_DB.prepare(
      `SELECT oem_bucket, os_sdk,
              SUM(CASE WHEN event_name = 'alert_spoken' THEN count ELSE 0 END) AS spoken,
              SUM(CASE WHEN event_name = 'alert_dropped' THEN count ELSE 0 END) AS dropped,
              SUM(CASE WHEN event_name = 'nls_disconnected' THEN count ELSE 0 END) AS nls_disc
       FROM app_action_counts_daily
       WHERE day_key >= ?
       GROUP BY oem_bucket, os_sdk
       ORDER BY (spoken + dropped + nls_disc) DESC
       LIMIT 40`
    ).bind(cutoff).all(),
    env.FEEDBACK_DB.prepare(
      `SELECT day_key,
              SUM(CASE WHEN event_name = 'alert_spoken' THEN count ELSE 0 END) AS spoken,
              SUM(CASE WHEN event_name = 'onb_complete' THEN count ELSE 0 END) AS onb_done,
              SUM(CASE WHEN event_name = 'ad_dismiss_no_reward' THEN count ELSE 0 END) AS ad_abort
       FROM app_action_counts_daily
       WHERE day_key >= ?
       GROUP BY day_key
       ORDER BY day_key ASC`
    ).bind(cutoff).all(),
  ]);

  const totals = {};
  for (const r of byEventRes.results || []) {
    totals[r.event_name] = Number(r.total || 0);
  }
  const dims = {};
  for (const r of byEventDimRes.results || []) {
    if (!dims[r.event_name]) dims[r.event_name] = [];
    dims[r.event_name].push({ dim: r.dim_key || "(none)", count: Number(r.total || 0) });
  }
  return {
    days,
    since_day: cutoff,
    totals,
    dims,
    by_voice_lang: (byLangRes.results || []).map((r) => ({ voice_lang: r.voice_lang, count: Number(r.total || 0) })),
    oem_sdk_health: (byOemRes.results || []).map((r) => ({
      oem: r.oem_bucket,
      os_sdk: Number(r.os_sdk || 0),
      spoken: Number(r.spoken || 0),
      dropped: Number(r.dropped || 0),
      nls_disc: Number(r.nls_disc || 0),
    })),
    daily: (byDayRes.results || []).map((r) => ({
      day_key: r.day_key,
      spoken: Number(r.spoken || 0),
      onb_done: Number(r.onb_done || 0),
      ad_abort: Number(r.ad_abort || 0),
    })),
  };
}

async function handleProLeasePost(request, env) {
  const rl = await checkRateLimit(request, env, "pro_lease", 60, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Rate limit exceeded" },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 60) } }
    );
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }
  const tokenHash = String(body?.token_hash || "").trim().toLowerCase();
  const installId = String(body?.install_id || "").trim().slice(0, 64);
  const deviceHint = String(body?.device_hint || "").trim().slice(0, 48);
  const clientPlanId = String(body?.plan_id || "").trim().slice(0, 24);
  const action = String(body?.action || "check").trim().toLowerCase();
  const forceRefresh = Boolean(body?.force_refresh);
  const rawPurchaseToken = typeof body?.purchase_token === "string" ? body.purchase_token.trim() : "";

  if (!/^[0-9a-f]{32,128}$/.test(tokenHash) || installId.length < 8) {
    return Response.json({ error: "Invalid token_hash or install_id" }, { status: 400 });
  }
  if (rawPurchaseToken) {
    if (!PLAY_PURCHASE_TOKEN_RE.test(rawPurchaseToken) || rawPurchaseToken.includes("..")) {
      return Response.json({ error: "Invalid purchase_token format" }, { status: 400 });
    }
    const computedHash = await sha256Hex(rawPurchaseToken);
    const hashMatches = await timingSafeEqualsHex(computedHash, tokenHash);
    if (!hashMatches) {
      return Response.json({ error: "Token hash mismatch" }, { status: 400 });
    }
  }

  await ensureProLeaseTable(env);
  const now = Date.now();
  const existing = await env.FEEDBACK_DB.prepare(
    `SELECT install_id, device_hint, plan_id, updated_at,
            expiry_time_ms, auto_renewing, subscription_state, is_test_purchase, verified_at
     FROM pro_device_leases WHERE token_hash = ?`
  )
    .bind(tokenHash)
    .first();

  const leaseFresh = existing && now - Number(existing.updated_at || 0) < PRO_LEASE_TTL_MS;
  if (leaseFresh && existing.install_id !== installId && action !== "claim") {
    return Response.json({
      ok: true,
      status: "LEASE_CONFLICT",
      active_device_hint: existing.device_hint || "Another phone",
      server_time_ms: Date.now(),
    });
  }

  const existingVerifiedAt = Number(existing?.verified_at || 0);
  const existingExpiryMs = Number(existing?.expiry_time_ms || 0);
  const existingState = String(existing?.subscription_state || "");
  const existingIsTest = Number(existing?.is_test_purchase || 0) === 1;
  const existingAutoRenew = Number(existing?.auto_renewing ?? 1) === 1;
  const existingPlanId = String(existing?.plan_id || "");

  let playVerified = existingVerifiedAt > 0;
  let playVerifyStatus = existingVerifiedAt > 0 ? "CACHED" : "NOT_CONFIGURED";
  let expiryTimeMs = existingVerifiedAt > 0 ? existingExpiryMs : 0;
  let autoRenewing = existingVerifiedAt > 0 ? existingAutoRenew : null;
  let subscriptionState = existingVerifiedAt > 0 ? existingState : "";
  let basePlanId = existingPlanId || clientPlanId;
  let isTestPurchase = existingIsTest;
  let newVerifiedAt = 0; // 0 tells ON CONFLICT DO UPDATE to preserve existing verified columns

  if (rawPurchaseToken) {
    const isTerminalGone = existingVerifiedAt > 0 && existingState === "SUBSCRIPTION_STATE_EXPIRED" && existingExpiryMs === 0;
    const isVolatile =
      existingIsTest ||
      existingState === "SUBSCRIPTION_STATE_IN_GRACE_PERIOD" ||
      existingState === "SUBSCRIPTION_STATE_CANCELED" ||
      existingState === "SUBSCRIPTION_STATE_PENDING" ||
      existingState === "SUBSCRIPTION_STATE_ON_HOLD" ||
      existingState === "SUBSCRIPTION_STATE_PAUSED" ||
      (existingExpiryMs > 0 && existingExpiryMs - now < 60 * 60 * 1000);
    const cacheTtlMs = isVolatile ? PLAY_CACHE_VOLATILE_TTL_MS : PLAY_CACHE_ACTIVE_TTL_MS;
    const cacheExpired = existingVerifiedAt === 0 || now - existingVerifiedAt >= cacheTtlMs;
    const nearOrPastExpiry = existingExpiryMs > 0 && now >= existingExpiryMs - 15 * 1000;
    const withinCooldown = existingVerifiedAt > 0 && now - existingVerifiedAt < PLAY_FORCE_COOLDOWN_MS;
    const wantsLive = !isTerminalGone && (forceRefresh || action === "claim" || cacheExpired || nearOrPastExpiry);

    if (wantsLive && !withinCooldown) {
      const verify = await verifyPlaySubscriptionV2(env, rawPurchaseToken);
      if (verify.verified) {
        newVerifiedAt = Date.now();
        playVerified = true;
        playVerifyStatus = verify.verifyStatus; // "LIVE" or "HTTP_410"
        expiryTimeMs = verify.expiryTimeMs;
        autoRenewing = verify.autoRenewing;
        subscriptionState = verify.subscriptionState;
        if (verify.basePlanId) basePlanId = verify.basePlanId;
        isTestPurchase = verify.isTestPurchase;
      } else {
        // Fail open cleanly: keep any previously cached verified expiry; never expose SQL DEFAULT 1 if unverified
        playVerifyStatus = verify.verifyStatus;
        playVerified = existingVerifiedAt > 0;
      }
    } else if (isTerminalGone) {
      playVerified = true;
      playVerifyStatus = "HTTP_410";
      expiryTimeMs = 0;
      autoRenewing = false;
      subscriptionState = "SUBSCRIPTION_STATE_EXPIRED";
    }
  } else if (!existingVerifiedAt) {
    playVerifyStatus = env?.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON ? "NO_TOKEN" : "NOT_CONFIGURED";
  }

  const transferred = Boolean(existing && existing.install_id !== installId);
  const nowWrite = Date.now();
  await env.FEEDBACK_DB.prepare(
    `INSERT INTO pro_device_leases (
       token_hash, install_id, device_hint, plan_id, updated_at,
       expiry_time_ms, auto_renewing, subscription_state, is_test_purchase, verified_at
     ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(token_hash) DO UPDATE SET
       install_id = excluded.install_id,
       device_hint = excluded.device_hint,
       plan_id = CASE WHEN excluded.plan_id != '' THEN excluded.plan_id ELSE pro_device_leases.plan_id END,
       updated_at = excluded.updated_at,
       expiry_time_ms = CASE WHEN excluded.verified_at > 0 THEN excluded.expiry_time_ms ELSE pro_device_leases.expiry_time_ms END,
       auto_renewing = CASE WHEN excluded.verified_at > 0 THEN excluded.auto_renewing ELSE pro_device_leases.auto_renewing END,
       subscription_state = CASE WHEN excluded.verified_at > 0 THEN excluded.subscription_state ELSE pro_device_leases.subscription_state END,
       is_test_purchase = CASE WHEN excluded.verified_at > 0 THEN excluded.is_test_purchase ELSE pro_device_leases.is_test_purchase END,
       verified_at = CASE WHEN excluded.verified_at > 0 THEN excluded.verified_at ELSE pro_device_leases.verified_at END`
  )
    .bind(
      tokenHash,
      installId,
      deviceHint,
      basePlanId || clientPlanId,
      nowWrite,
      newVerifiedAt > 0 ? expiryTimeMs : 0,
      newVerifiedAt > 0 ? (autoRenewing ? 1 : 0) : 1,
      newVerifiedAt > 0 ? subscriptionState : "",
      newVerifiedAt > 0 ? (isTestPurchase ? 1 : 0) : 0,
      newVerifiedAt
    )
    .run();

  return Response.json({
    ok: true,
    status: "LEASE_ACTIVE",
    transferred,
    play_verified: playVerified,
    play_verify_status: playVerifyStatus,
    expiry_time_ms: expiryTimeMs,
    auto_renewing: autoRenewing,
    subscription_state: subscriptionState,
    base_plan_id: basePlanId || clientPlanId,
    is_test_purchase: isTestPurchase,
    server_time_ms: Date.now(),
  });
}

async function handleAnalyticsEventPost(request, env) {
  const rl = await checkRateLimit(request, env, "analytics_event", 180, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Rate limit exceeded" },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
    );
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }
  const dayKey = String(body?.day_key || istDayKey()).trim();
  const installId = String(body?.install_id || "").trim().slice(0, 64);
  const eventType = String(body?.event_type || "").trim().toUpperCase();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(dayKey) || installId.length < 8 || !VALID_ANALYTICS_EVENTS.has(eventType)) {
    return Response.json({ error: "Invalid analytics event payload" }, { status: 400 });
  }

  const cf = request.cf || {};
  const rawPin = String(body?.pincode || "").replace(/\D/g, "").slice(0, 10);
  const pincode = rawPin || String(cf.postalCode || "").replace(/[^A-Za-z0-9-]/g, "").slice(0, 10);
  const city = String(body?.city || "").trim().slice(0, 48) || String(cf.city || "").trim().slice(0, 48);
  const region = String(cf.region || "").trim().slice(0, 48);
  const country = String(cf.country || "IN").trim().slice(0, 8);
  const voiceLang = String(body?.voice_lang || "en").trim().toLowerCase().slice(0, 8);
  const planTier = body?.plan_tier === "pro" ? "pro" : "free";
  const passStatus = String(body?.pass_status || "UNKNOWN").trim().toUpperCase().slice(0, 28);
  const appVersion = String(body?.app_version || "").trim().slice(0, 24);
  const channel = body?.channel === "directApk" ? "directApk" : "playStore";
  const adNet = String(body?.ad_network || "").trim().toLowerCase();

  const incOpens = eventType === "APP_ACTIVE" ? 1 : 0;
  const incImp = eventType === "AD_IMPRESSION" ? 1 : 0;
  const incRew = eventType === "AD_REWARD_EARNED" ? 1 : 0;
  const incFail = eventType === "AD_LOAD_FAIL" ? 1 : 0;
  const incAdmob = incImp && adNet === "admob" ? 1 : 0;
  const incInmobi = incImp && adNet === "inmobi" ? 1 : 0;
  const incOther = incImp && adNet !== "admob" && adNet !== "inmobi" ? 1 : 0;
  const now = Date.now();

  await ensureAppAnalyticsTable(env);
  await env.FEEDBACK_DB.prepare(
    `INSERT INTO app_analytics_daily (
      day_key, install_id, app_opens, ad_impressions, ad_rewards_earned, ad_load_failed,
      admob_impressions, inmobi_impressions, other_ad_impressions,
      pincode, city, region, country, voice_lang, plan_tier, pass_status,
      app_version, channel, first_seen_at, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(day_key, install_id) DO UPDATE SET
      app_opens = app_analytics_daily.app_opens + excluded.app_opens,
      ad_impressions = app_analytics_daily.ad_impressions + excluded.ad_impressions,
      ad_rewards_earned = app_analytics_daily.ad_rewards_earned + excluded.ad_rewards_earned,
      ad_load_failed = app_analytics_daily.ad_load_failed + excluded.ad_load_failed,
      admob_impressions = app_analytics_daily.admob_impressions + excluded.admob_impressions,
      inmobi_impressions = app_analytics_daily.inmobi_impressions + excluded.inmobi_impressions,
      other_ad_impressions = app_analytics_daily.other_ad_impressions + excluded.other_ad_impressions,
      pincode = CASE WHEN excluded.pincode != '' THEN excluded.pincode ELSE app_analytics_daily.pincode END,
      city = CASE WHEN excluded.city != '' THEN excluded.city ELSE app_analytics_daily.city END,
      region = CASE WHEN excluded.region != '' THEN excluded.region ELSE app_analytics_daily.region END,
      country = CASE WHEN excluded.country != '' THEN excluded.country ELSE app_analytics_daily.country END,
      voice_lang = excluded.voice_lang,
      plan_tier = excluded.plan_tier,
      pass_status = excluded.pass_status,
      app_version = CASE WHEN excluded.app_version != '' THEN excluded.app_version ELSE app_analytics_daily.app_version END,
      channel = excluded.channel,
      updated_at = excluded.updated_at`
  )
    .bind(
      dayKey,
      installId,
      incOpens,
      incImp,
      incRew,
      incFail,
      incAdmob,
      incInmobi,
      incOther,
      pincode,
      city,
      region,
      country,
      voiceLang,
      planTier,
      passStatus,
      appVersion,
      channel,
      now,
      now
    )
    .run();

  return Response.json({ ok: true, day_key: dayKey, event_type: eventType });
}

async function handleMerchantStatsPost(request, env) {
  const rl = await checkRateLimit(request, env, "merchant_stats", 30, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Rate limit exceeded" },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
    );
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }
  const dayKey = String(body?.day_key || "").trim();
  const installId = String(body?.install_id || "").trim().slice(0, 64);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(dayKey) || installId.length < 8) {
    return Response.json({ error: "Invalid day_key or install_id" }, { status: 400 });
  }
  const cf = request.cf || {};
  const rawPin = String(body?.pincode || "").replace(/\D/g, "").slice(0, 10);
  const pincode = rawPin || String(cf.postalCode || "").replace(/[^A-Za-z0-9-]/g, "").slice(0, 10);
  const city = String(body?.city || "").trim().slice(0, 48) || String(cf.city || "").trim().slice(0, 48);
  const region = String(cf.region || "").trim().slice(0, 48);
  const country = String(cf.country || "IN").trim().slice(0, 8);
  const creditCount = Math.max(0, Math.min(100000, Math.trunc(Number(body?.credit_count || 0))));
  const creditPaise = Math.max(0, Math.min(1_000_000_000_000, Math.trunc(Number(body?.credit_paise || 0))));
  const debitCount = Math.max(0, Math.min(100000, Math.trunc(Number(body?.debit_count || 0))));
  const debitPaise = Math.max(0, Math.min(1_000_000_000_000, Math.trunc(Number(body?.debit_paise || 0))));
  const voiceLang = String(body?.voice_lang || "en").trim().toLowerCase().slice(0, 8);
  const planTier = body?.plan_tier === "pro" ? "pro" : "free";
  const appOpens = Math.max(0, Math.min(10000, Math.trunc(Number(body?.app_opens || 0))));
  const adImpressions = Math.max(0, Math.min(10000, Math.trunc(Number(body?.ad_impressions || 0))));
  const adRewardsEarned = Math.max(0, Math.min(10000, Math.trunc(Number(body?.ad_rewards_earned || 0))));
  const adLoadFailed = Math.max(0, Math.min(10000, Math.trunc(Number(body?.ad_load_failed || 0))));
  const admobImpressions = Math.max(0, Math.min(10000, Math.trunc(Number(body?.admob_impressions || 0))));
  const inmobiImpressions = Math.max(0, Math.min(10000, Math.trunc(Number(body?.inmobi_impressions || 0))));
  const otherAdImpressions = Math.max(0, Math.min(10000, Math.trunc(Number(body?.other_ad_impressions || 0))));
  const passStatus = String(body?.pass_status || "UNKNOWN").trim().toUpperCase().slice(0, 28);
  const appVersion = String(body?.app_version || "").trim().slice(0, 24);
  const channel = body?.channel === "directApk" ? "directApk" : "playStore";
  const now = Date.now();

  await Promise.all([ensureMerchantStatsTable(env), ensureAppAnalyticsTable(env)]);
  await env.FEEDBACK_DB.prepare(
    `INSERT OR REPLACE INTO merchant_daily_stats (
      day_key, install_id, pincode, city, region, country,
      credit_count, credit_paise, debit_count, debit_paise,
      voice_lang, plan_tier, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  )
    .bind(
      dayKey,
      installId,
      pincode,
      city,
      region,
      country,
      creditCount,
      creditPaise,
      debitCount,
      debitPaise,
      voiceLang,
      planTier,
      now
    )
    .run();

  // Reconcile offline operational counters without double-counting real-time events via MAX()
  await env.FEEDBACK_DB.prepare(
    `INSERT INTO app_analytics_daily (
      day_key, install_id, app_opens, ad_impressions, ad_rewards_earned, ad_load_failed,
      admob_impressions, inmobi_impressions, other_ad_impressions,
      pincode, city, region, country, voice_lang, plan_tier, pass_status,
      app_version, channel, first_seen_at, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(day_key, install_id) DO UPDATE SET
      app_opens = MAX(app_analytics_daily.app_opens, excluded.app_opens),
      ad_impressions = MAX(app_analytics_daily.ad_impressions, excluded.ad_impressions),
      ad_rewards_earned = MAX(app_analytics_daily.ad_rewards_earned, excluded.ad_rewards_earned),
      ad_load_failed = MAX(app_analytics_daily.ad_load_failed, excluded.ad_load_failed),
      admob_impressions = MAX(app_analytics_daily.admob_impressions, excluded.admob_impressions),
      inmobi_impressions = MAX(app_analytics_daily.inmobi_impressions, excluded.inmobi_impressions),
      other_ad_impressions = MAX(app_analytics_daily.other_ad_impressions, excluded.other_ad_impressions),
      pincode = CASE WHEN excluded.pincode != '' THEN excluded.pincode ELSE app_analytics_daily.pincode END,
      city = CASE WHEN excluded.city != '' THEN excluded.city ELSE app_analytics_daily.city END,
      region = CASE WHEN excluded.region != '' THEN excluded.region ELSE app_analytics_daily.region END,
      country = CASE WHEN excluded.country != '' THEN excluded.country ELSE app_analytics_daily.country END,
      voice_lang = excluded.voice_lang,
      plan_tier = excluded.plan_tier,
      pass_status = CASE WHEN excluded.pass_status != 'UNKNOWN' THEN excluded.pass_status ELSE app_analytics_daily.pass_status END,
      app_version = CASE WHEN excluded.app_version != '' THEN excluded.app_version ELSE app_analytics_daily.app_version END,
      channel = excluded.channel,
      updated_at = excluded.updated_at`
  )
    .bind(
      dayKey,
      installId,
      Math.max(appOpens, creditCount > 0 || debitCount > 0 ? 1 : 0),
      adImpressions,
      adRewardsEarned,
      adLoadFailed,
      admobImpressions,
      inmobiImpressions,
      otherAdImpressions,
      pincode,
      city,
      region,
      country,
      voiceLang,
      planTier,
      passStatus,
      appVersion,
      channel,
      now,
      now
    )
    .run();

  return Response.json({ ok: true, day_key: dayKey, city, pincode });
}

async function handleAdminAnalyticsOverview(env, days) {
  await Promise.all([
    ensureAppAnalyticsTable(env),
    ensureMerchantStatsTable(env),
    ensureProLeaseTable(env),
  ]);

  const nowMs = Date.now();
  const todayKey = istDayKey(nowMs);
  const dayKeys = buildDayRangeKeys(days, nowMs);
  const rangeStartKey = dayKeys[0];
  const cutoff7d = istDayKey(nowMs - 6 * 86400 * 1000);
  const cutoff30d = istDayKey(nowMs - 29 * 86400 * 1000);
  const leaseFreshCutoff = nowMs - PRO_LEASE_TTL_MS;

  const [
    dauRow,
    wauRow,
    mauRow,
    knownUsersRow,
    todayAdsRow,
    rangeOpsRows,
    rangeMerchRows,
    proLeaseRows,
    reportStatsRows,
  ] = await Promise.all([
    env.FEEDBACK_DB.prepare(
      `SELECT COUNT(DISTINCT install_id) AS cnt FROM (
         SELECT install_id FROM app_analytics_daily WHERE day_key = ?
         UNION
         SELECT install_id FROM merchant_daily_stats WHERE day_key = ?
       )`
    )
      .bind(todayKey, todayKey)
      .first(),
    env.FEEDBACK_DB.prepare(
      `SELECT COUNT(DISTINCT install_id) AS cnt FROM (
         SELECT install_id FROM app_analytics_daily WHERE day_key >= ?
         UNION
         SELECT install_id FROM merchant_daily_stats WHERE day_key >= ?
       )`
    )
      .bind(cutoff7d, cutoff7d)
      .first(),
    env.FEEDBACK_DB.prepare(
      `SELECT COUNT(DISTINCT install_id) AS cnt FROM (
         SELECT install_id FROM app_analytics_daily WHERE day_key >= ?
         UNION
         SELECT install_id FROM merchant_daily_stats WHERE day_key >= ?
       )`
    )
      .bind(cutoff30d, cutoff30d)
      .first(),
    env.FEEDBACK_DB.prepare(
      `SELECT COUNT(DISTINCT install_id) AS cnt FROM (
         SELECT install_id FROM app_analytics_daily
         UNION
         SELECT install_id FROM merchant_daily_stats
         UNION
         SELECT install_id FROM pro_device_leases
       )`
    ).first(),
    env.FEEDBACK_DB.prepare(
      `SELECT
         COALESCE(SUM(ad_impressions), 0) AS imp,
         COALESCE(SUM(ad_rewards_earned), 0) AS rew,
         COALESCE(SUM(ad_load_failed), 0) AS fail
       FROM app_analytics_daily WHERE day_key = ?`
    )
      .bind(todayKey)
      .first(),
    env.FEEDBACK_DB.prepare(
      `SELECT * FROM app_analytics_daily WHERE day_key >= ? ORDER BY day_key ASC`
    )
      .bind(rangeStartKey)
      .all(),
    env.FEEDBACK_DB.prepare(
      `SELECT * FROM merchant_daily_stats WHERE day_key >= ? ORDER BY day_key ASC`
    )
      .bind(rangeStartKey)
      .all(),
    env.FEEDBACK_DB.prepare(
      `SELECT token_hash, install_id, device_hint, plan_id, updated_at
       FROM pro_device_leases
       WHERE updated_at >= ?
       ORDER BY updated_at DESC LIMIT 200`
    )
      .bind(leaseFreshCutoff)
      .all(),
    env.FEEDBACK_DB.prepare(
      `SELECT status, COUNT(*) AS cnt FROM feedback_reports GROUP BY status`
    ).all(),
  ]);

  const opsList = rangeOpsRows?.results || [];
  const merchList = rangeMerchRows?.results || [];
  const leases = proLeaseRows?.results || [];

  // Index merchant stats by (day_key|install_id) so we combine ops + merchant payment stats cleanly
  const combinedByDayUser = new Map();
  for (const r of opsList) {
    const k = `${r.day_key}|${r.install_id}`;
    combinedByDayUser.set(k, {
      day_key: r.day_key,
      install_id: r.install_id,
      app_opens: Number(r.app_opens || 0),
      ad_impressions: Number(r.ad_impressions || 0),
      ad_rewards_earned: Number(r.ad_rewards_earned || 0),
      ad_load_failed: Number(r.ad_load_failed || 0),
      admob_impressions: Number(r.admob_impressions || 0),
      inmobi_impressions: Number(r.inmobi_impressions || 0),
      other_ad_impressions: Number(r.other_ad_impressions || 0),
      pincode: r.pincode || "",
      city: r.city || "",
      region: r.region || "",
      country: r.country || "IN",
      voice_lang: r.voice_lang || "en",
      plan_tier: r.plan_tier === "pro" ? "pro" : "free",
      pass_status: r.pass_status || "UNKNOWN",
      app_version: r.app_version || "",
      channel: r.channel || "playStore",
      updated_at: Number(r.updated_at || 0),
      credit_count: 0,
      credit_paise: 0,
      debit_count: 0,
      debit_paise: 0,
      has_merch: false,
    });
  }
  for (const m of merchList) {
    const k = `${m.day_key}|${m.install_id}`;
    const existing = combinedByDayUser.get(k);
    if (existing) {
      existing.credit_count = Number(m.credit_count || 0);
      existing.credit_paise = Number(m.credit_paise || 0);
      existing.debit_count = Number(m.debit_count || 0);
      existing.debit_paise = Number(m.debit_paise || 0);
      existing.has_merch = true;
      if (!existing.city && m.city) existing.city = m.city;
      if (!existing.pincode && m.pincode) existing.pincode = m.pincode;
      if (!existing.region && m.region) existing.region = m.region;
      if (m.plan_tier === "pro") existing.plan_tier = "pro";
      existing.updated_at = Math.max(existing.updated_at, Number(m.updated_at || 0));
    } else {
      combinedByDayUser.set(k, {
        day_key: m.day_key,
        install_id: m.install_id,
        app_opens: 1,
        ad_impressions: 0,
        ad_rewards_earned: 0,
        ad_load_failed: 0,
        admob_impressions: 0,
        inmobi_impressions: 0,
        other_ad_impressions: 0,
        pincode: m.pincode || "",
        city: m.city || "",
        region: m.region || "",
        country: m.country || "IN",
        voice_lang: m.voice_lang || "en",
        plan_tier: m.plan_tier === "pro" ? "pro" : "free",
        pass_status: m.plan_tier === "pro" ? "PRO_ACTIVE" : "ACTIVE",
        app_version: "",
        channel: "playStore",
        updated_at: Number(m.updated_at || 0),
        credit_count: Number(m.credit_count || 0),
        credit_paise: Number(m.credit_paise || 0),
        debit_count: Number(m.debit_count || 0),
        debit_paise: Number(m.debit_paise || 0),
        has_merch: true,
      });
    }
  }

  // Daily series buckets
  const dailyMap = new Map();
  for (const dk of dayKeys) {
    dailyMap.set(dk, {
      day_key: dk,
      users: new Set(),
      pro_users: new Set(),
      free_users: new Set(),
      ad_impressions: 0,
      ad_rewards: 0,
      ad_load_failed: 0,
      app_opens: 0,
      credit_count: 0,
      credit_paise: 0,
      debit_count: 0,
      debit_paise: 0,
    });
  }

  // Per-user, per-area, and distribution accumulators
  const userMap = new Map();
  const areaMap = new Map();
  let totalImp = 0;
  let totalRew = 0;
  let totalFail = 0;
  let totalOpens = 0;
  let totalAdmob = 0;
  let totalInmobi = 0;
  let totalOtherNet = 0;
  let totalCreditCount = 0;
  let totalCreditPaise = 0;
  let totalDebitCount = 0;
  let totalDebitPaise = 0;
  let activeUserDays = 0;
  let merchShopDays = 0;
  const reportingShopSet = new Set();
  const activeCalendarDaysSet = new Set();

  for (const rec of combinedByDayUser.values()) {
    activeUserDays += 1;
    activeCalendarDaysSet.add(rec.day_key);
    totalImp += rec.ad_impressions;
    totalRew += rec.ad_rewards_earned;
    totalFail += rec.ad_load_failed;
    totalOpens += rec.app_opens;
    totalAdmob += rec.admob_impressions;
    totalInmobi += rec.inmobi_impressions;
    totalOtherNet += rec.other_ad_impressions;
    totalCreditCount += rec.credit_count;
    totalCreditPaise += rec.credit_paise;
    totalDebitCount += rec.debit_count;
    totalDebitPaise += rec.debit_paise;
    if (rec.has_merch) {
      merchShopDays += 1;
      reportingShopSet.add(rec.install_id);
    }

    const dayBucket = dailyMap.get(rec.day_key);
    if (dayBucket) {
      dayBucket.users.add(rec.install_id);
      if (rec.plan_tier === "pro") dayBucket.pro_users.add(rec.install_id);
      else dayBucket.free_users.add(rec.install_id);
      dayBucket.ad_impressions += rec.ad_impressions;
      dayBucket.ad_rewards += rec.ad_rewards_earned;
      dayBucket.ad_load_failed += rec.ad_load_failed;
      dayBucket.app_opens += rec.app_opens;
      dayBucket.credit_count += rec.credit_count;
      dayBucket.credit_paise += rec.credit_paise;
      dayBucket.debit_count += rec.debit_count;
      dayBucket.debit_paise += rec.debit_paise;
    }

    let u = userMap.get(rec.install_id);
    if (!u) {
      u = {
        install_id: rec.install_id,
        city: rec.city || "Unknown",
        pincode: rec.pincode || "—",
        region: rec.region || "",
        plan_tier: rec.plan_tier,
        voice_lang: rec.voice_lang,
        app_version: rec.app_version || "—",
        channel: rec.channel,
        pass_status: rec.pass_status,
        active_days: 0,
        today_impressions: 0,
        total_impressions: 0,
        total_rewards: 0,
        ad_load_failed: 0,
        app_opens: 0,
        credit_count: 0,
        credit_paise: 0,
        debit_count: 0,
        debit_paise: 0,
        last_seen_day: rec.day_key,
        last_updated_at: rec.updated_at,
      };
      userMap.set(rec.install_id, u);
    }
    u.active_days += 1;
    if (rec.day_key === todayKey) u.today_impressions += rec.ad_impressions;
    u.total_impressions += rec.ad_impressions;
    u.total_rewards += rec.ad_rewards_earned;
    u.ad_load_failed += rec.ad_load_failed;
    u.app_opens += rec.app_opens;
    u.credit_count += rec.credit_count;
    u.credit_paise += rec.credit_paise;
    u.debit_count += rec.debit_count;
    u.debit_paise += rec.debit_paise;
    if (rec.day_key >= u.last_seen_day) {
      u.last_seen_day = rec.day_key;
      u.last_updated_at = Math.max(u.last_updated_at, rec.updated_at);
      if (rec.city) u.city = rec.city;
      if (rec.pincode) u.pincode = rec.pincode;
      if (rec.region) u.region = rec.region;
      u.plan_tier = rec.plan_tier;
      u.voice_lang = rec.voice_lang;
      if (rec.app_version) u.app_version = rec.app_version;
      u.channel = rec.channel;
      if (rec.pass_status && rec.pass_status !== "UNKNOWN") u.pass_status = rec.pass_status;
    }

    const areaCity = rec.city || "Unknown";
    const areaPin = rec.pincode || "UNSPECIFIED";
    const areaRegion = rec.region || "";
    const areaKey = `${areaCity}|${areaPin}|${areaRegion}`;
    let a = areaMap.get(areaKey);
    if (!a) {
      a = {
        city: areaCity,
        pincode: areaPin,
        region: areaRegion,
        users: new Set(),
        shops: new Set(),
        shop_days: 0,
        user_days: 0,
        ad_impressions: 0,
        ad_rewards: 0,
        credit_count: 0,
        credit_paise: 0,
      };
      areaMap.set(areaKey, a);
    }
    a.users.add(rec.install_id);
    a.user_days += 1;
    a.ad_impressions += rec.ad_impressions;
    a.ad_rewards += rec.ad_rewards_earned;
    if (rec.has_merch) {
      a.shops.add(rec.install_id);
      a.shop_days += 1;
      a.credit_count += rec.credit_count;
      a.credit_paise += rec.credit_paise;
    }
  }

  // Latest-state breakdowns by unique user
  const langCounts = {};
  const tierCounts = { free: 0, pro: 0 };
  const channelCounts = {};
  const versionCounts = {};
  const passCounts = {};
  let uniqueAdWatchers = 0;

  const usersOut = Array.from(userMap.values()).map((u) => {
    langCounts[u.voice_lang] = (langCounts[u.voice_lang] || 0) + 1;
    tierCounts[u.plan_tier] = (tierCounts[u.plan_tier] || 0) + 1;
    channelCounts[u.channel] = (channelCounts[u.channel] || 0) + 1;
    const vKey = u.app_version || "unknown";
    versionCounts[vKey] = (versionCounts[vKey] || 0) + 1;
    passCounts[u.pass_status] = (passCounts[u.pass_status] || 0) + 1;
    if (u.total_impressions > 0) uniqueAdWatchers += 1;

    const shortId = "usr_" + u.install_id.replace(/[^a-zA-Z0-9]/g, "").slice(0, 8);
    return {
      user_id_short: shortId,
      city: u.city,
      pincode: u.pincode,
      region: u.region,
      plan_tier: u.plan_tier,
      voice_lang: u.voice_lang,
      app_version: u.app_version,
      channel: u.channel,
      pass_status: u.pass_status,
      active_days: u.active_days,
      today_impressions: u.today_impressions,
      total_impressions: u.total_impressions,
      avg_daily_impressions: Number((u.total_impressions / Math.max(1, u.active_days)).toFixed(2)),
      total_rewards: u.total_rewards,
      ad_load_failed: u.ad_load_failed,
      app_opens: u.app_opens,
      credit_count: u.credit_count,
      credit_rupees: Math.round(u.credit_paise / 100),
      last_seen_day: u.last_seen_day,
      last_updated_at: u.last_updated_at,
    };
  });

  usersOut.sort((a, b) =>
    b.total_impressions - a.total_impressions ||
    b.active_days - a.active_days ||
    b.credit_rupees - a.credit_rupees
  );

  const areasOut = Array.from(areaMap.values())
    .map((a) => {
      const shopDays = Math.max(1, a.shop_days);
      return {
        city: a.city,
        pincode: a.pincode,
        region: a.region,
        active_users: a.users.size,
        reporting_shops: a.shops.size,
        total_ad_impressions: a.ad_impressions,
        avg_daily_impressions_per_user: Number((a.ad_impressions / Math.max(1, a.user_days)).toFixed(2)),
        total_credit_count: a.credit_count,
        total_credit_rupees: Math.round(a.credit_paise / 100),
        avg_daily_credit_rupees_per_shop: a.shops.size > 0 ? Math.round(a.credit_paise / 100 / shopDays) : 0,
        avg_daily_txns_per_shop: a.shops.size > 0 ? Number((a.credit_count / shopDays).toFixed(1)) : 0,
      };
    })
    .sort((a, b) => b.active_users - a.active_users || b.total_credit_rupees - a.total_credit_rupees)
    .slice(0, 200);

  const dailySeries = dayKeys.map((dk) => {
    const b = dailyMap.get(dk);
    const dau = b.users.size;
    return {
      day_key: dk,
      dau,
      pro_users: b.pro_users.size,
      free_users: b.free_users.size,
      ad_impressions: b.ad_impressions,
      ad_rewards: b.ad_rewards,
      ad_load_failed: b.ad_load_failed,
      avg_impressions_per_user: dau > 0 ? Number((b.ad_impressions / dau).toFixed(2)) : 0,
      app_opens: b.app_opens,
      credit_count: b.credit_count,
      credit_rupees: Math.round(b.credit_paise / 100),
    };
  });

  const repCounts = { PENDING: 0, APPROVED: 0, REJECTED: 0 };
  let totalReports = 0;
  for (const r of reportStatsRows?.results || []) {
    const c = Number(r.cnt || 0);
    repCounts[r.status] = c;
    totalReports += c;
  }

  const dauToday = Number(dauRow?.cnt || 0);
  const wau7d = Number(wauRow?.cnt || 0);
  const mau30d = Number(mauRow?.cnt || 0);
  const activeCalendarDays = Math.max(1, activeCalendarDaysSet.size);

  return {
    ok: true,
    generated_at: nowMs,
    summary: {
      today_key: todayKey,
      days,
      dau_today: dauToday,
      wau_7d: wau7d,
      mau_30d: mau30d,
      active_users_in_range: userMap.size,
      total_known_users: Number(knownUsersRow?.cnt || 0),
      stickiness_pct: mau30d > 0 ? Number(((dauToday / mau30d) * 100).toFixed(1)) : 0,
      today_ad_impressions: Number(todayAdsRow?.imp || 0),
      today_ad_rewards: Number(todayAdsRow?.rew || 0),
      today_ad_load_failed: Number(todayAdsRow?.fail || 0),
      total_ad_impressions: totalImp,
      total_ad_rewards: totalRew,
      total_ad_load_failed: totalFail,
      avg_daily_impressions: Number((totalImp / activeCalendarDays).toFixed(1)),
      avg_daily_impressions_calendar: Number((totalImp / Math.max(1, days)).toFixed(1)),
      avg_daily_impressions_per_active_user: activeUserDays > 0 ? Number((totalImp / activeUserDays).toFixed(2)) : 0,
      avg_impressions_per_ad_watcher: uniqueAdWatchers > 0 ? Number((totalImp / uniqueAdWatchers).toFixed(2)) : 0,
      unique_ad_watchers: uniqueAdWatchers,
      ad_completion_rate_pct: totalImp > 0 ? Number(((totalRew / totalImp) * 100).toFixed(1)) : 0,
      ad_fill_failure_rate_pct: totalImp + totalFail > 0 ? Number(((totalFail / (totalImp + totalFail)) * 100).toFixed(1)) : 0,
      pro_active_leases: leases.length,
      pro_active_users: tierCounts.pro || 0,
      free_active_users: tierCounts.free || 0,
      total_app_opens: totalOpens,
      reporting_shops: reportingShopSet.size,
      total_credit_count: totalCreditCount,
      total_credit_rupees: Math.round(totalCreditPaise / 100),
      total_debit_count: totalDebitCount,
      total_debit_rupees: Math.round(totalDebitPaise / 100),
      avg_daily_credit_rupees_per_shop: merchShopDays > 0 ? Math.round(totalCreditPaise / 100 / merchShopDays) : 0,
      avg_daily_txns_per_shop: merchShopDays > 0 ? Number((totalCreditCount / merchShopDays).toFixed(1)) : 0,
      pending_reports: repCounts.PENDING || 0,
      approved_reports: repCounts.APPROVED || 0,
      total_reports: totalReports,
    },
    daily_series: dailySeries,
    users: usersOut.slice(0, 200),
    areas: areasOut,
    breakdowns: {
      by_language: langCounts,
      by_plan_tier: tierCounts,
      by_channel: channelCounts,
      by_app_version: versionCounts,
      by_pass_status: passCounts,
      by_ad_network: {
        AdMob: totalAdmob,
        InMobi: totalInmobi,
        Other: totalOtherNet,
      },
    },
    pro_leases: leases.map((l) => ({
      device_hint: l.device_hint || "Android Device",
      plan_id: l.plan_id || "pro",
      token_prefix: String(l.token_hash || "").slice(0, 10),
      user_short_id: "usr_" + String(l.install_id || "").replace(/[^a-zA-Z0-9]/g, "").slice(0, 8),
      updated_at: Number(l.updated_at || 0),
    })),
  };
}

async function handleFeedbackPost(request, env) {
  const rl = await checkRateLimit(request, env, "feedback_post", 60, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Rate limit exceeded" },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
    );
  }
  const contentLen = Number.parseInt(request.headers.get("Content-Length") || "0", 10);
  if (contentLen > 32768) {
    return Response.json({ error: "Payload too large" }, { status: 413 });
  }
  const rawBody = await request.text();
  if (new TextEncoder().encode(rawBody).byteLength > 32768) {
    return Response.json({ error: "Payload too large" }, { status: 413 });
  }
  let body;
  try {
    body = JSON.parse(rawBody);
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }
  if (!body || typeof body !== "object") {
    return Response.json({ error: "Invalid payload" }, { status: 400 });
  }
  const reportType = String(body.report_type || "");
  if (reportType !== "FALSE_POSITIVE" && reportType !== "FALSE_NEGATIVE") {
    return Response.json({ error: "Invalid report_type" }, { status: 400 });
  }

  const cleanedText = scrubText(body.message_text);
  if (cleanedText.length < 3) {
    return Response.json({ error: "Empty message_text" }, { status: 400 });
  }

  const subReason = String(body.sub_reason || "NOT_A_PAYMENT").slice(0, 64);
  const source = String(body.source || "SMS").slice(0, 32);
  const sourceIdentifier = scrubSourceIdentifier(body.source_identifier);
  const appName = String(body.app_name || "UNKNOWN").slice(0, 64);
  const installId = String(body.install_id || "").slice(0, 64);
  const detectedPaise = Math.max(0, Number.parseInt(String(body.detected_amount_paise || 0), 10) || 0);
  const expectedPaise = Math.max(0, Number.parseInt(String(body.expected_amount_paise || 0), 10) || 0);
  const expectedSender = scrubText(body.expected_sender).slice(0, 60);
  const modelVersion = String(body.model_version || "unknown").slice(0, 32);
  const fp = await structuralFingerprint(reportType, source, cleanedText, subReason, sourceIdentifier);
  const now = Date.now();

  const existing = await env.FEEDBACK_DB.prepare(
    "SELECT id, occurrence_count, unique_installs_json, status FROM feedback_reports WHERE fingerprint = ?"
  )
    .bind(fp)
    .first();

  if (existing) {
    const installs = new Set(JSON.parse(existing.unique_installs_json || "[]"));
    if (installId) installs.add(installId);
    const newCount = Number(existing.occurrence_count || 1) + 1;
    await env.FEEDBACK_DB.prepare(
      "UPDATE feedback_reports SET occurrence_count = ?, unique_installs_json = ?, updated_at = ? WHERE id = ?"
    )
      .bind(newCount, JSON.stringify([...installs].sort()), now, existing.id)
      .run();
    return Response.json({
      ok: true,
      id: existing.id,
      deduplicated: true,
      occurrence_count: newCount,
      status: existing.status,
    });
  }

  const suggested = suggestIntent(reportType, subReason);
  const expectedAmtStr =
    expectedPaise > 0 ? (expectedPaise / 100).toFixed(2).replace(/\.?0+$/, "") : "";
  const installsJson = JSON.stringify(installId ? [installId] : []);

  let inserted;
  try {
    inserted = await env.FEEDBACK_DB.prepare(
      `INSERT INTO feedback_reports (
        fingerprint, report_type, sub_reason, source, source_identifier, app_name,
        message_text, detected_amount_paise, expected_amount_paise, expected_sender,
        model_version, occurrence_count, unique_installs_json, status,
        target_intent, target_amount_str, target_sender_str, created_at, updated_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, 'PENDING', ?, ?, ?, ?, ?)`
    )
      .bind(
        fp,
        reportType,
        subReason,
        source,
        sourceIdentifier,
        appName,
        cleanedText,
        detectedPaise,
        expectedPaise,
        expectedSender,
        modelVersion,
        installsJson,
        suggested,
        expectedAmtStr,
        expectedSender,
        now,
        now
      )
      .run();
  } catch (insertErr) {
    const raceRow = await env.FEEDBACK_DB.prepare(
      "SELECT id, occurrence_count, unique_installs_json, status FROM feedback_reports WHERE fingerprint = ?"
    )
      .bind(fp)
      .first();
    if (!raceRow) throw insertErr;
    const installs = new Set(JSON.parse(raceRow.unique_installs_json || "[]"));
    if (installId) installs.add(installId);
    const newCount = Number(raceRow.occurrence_count || 1) + 1;
    await env.FEEDBACK_DB.prepare(
      "UPDATE feedback_reports SET occurrence_count = ?, unique_installs_json = ?, updated_at = ? WHERE id = ?"
    )
      .bind(newCount, JSON.stringify([...installs].sort()), now, raceRow.id)
      .run();
    return Response.json({
      ok: true,
      id: raceRow.id,
      deduplicated: true,
      occurrence_count: newCount,
      status: raceRow.status,
    });
  }

  return Response.json({
    ok: true,
    id: inserted.meta?.last_row_id ?? 0,
    deduplicated: false,
    occurrence_count: 1,
    status: "PENDING",
  });
}

function adminHtml(passwordModeEnabled = false) {
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>PaySpeak Admin Console</title>
<link rel="icon" type="image/svg+xml" href="https://payspeak.in/assets/favicon.svg" />
<style>
body{font-family:system-ui,-apple-system,sans-serif;max-width:1080px;margin:20px auto;padding:0 16px;color:#191c1e;background:#f4f7f6}
.card{background:#fff;border:1px solid #d8dde3;border-radius:12px;padding:16px;margin-bottom:14px}
button{padding:7px 14px;border-radius:8px;border:none;cursor:pointer;font-weight:600}
.primary{background:#006c49;color:#fff}.danger{background:#ba1a1a;color:#fff}.muted{background:#e6e8ea;color:#191c1e}
.tabs{display:flex;gap:8px;flex-wrap:wrap;margin:14px 0}
.tab{background:#e6e8ea;color:#191c1e}.tab.active{background:#006c49;color:#fff}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:10px;margin-bottom:14px}
.kpi{background:#fff;border:1px solid #d8dde3;border-radius:12px;padding:12px}
.kpi .val{font-size:24px;font-weight:700;color:#006c49}.kpi .lbl{font-size:12px;color:#555a60}
table{width:100%;border-collapse:collapse;font-size:13px}
th,td{text-align:left;padding:7px 8px;border-bottom:1px solid #e6e8ea}
pre{background:#f2f4f6;padding:10px;border-radius:8px;white-space:pre-wrap;font-size:13px}
input,select{padding:7px 9px;border:1px solid #c6c6cd;border-radius:6px;margin-right:6px}
.row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-top:8px}
.badge{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;background:#e6f7f0;color:#006c49}
.hidden{display:none!important}
</style></head><body>
<div class="row" style="justify-content:space-between;margin-bottom:10px">
  <h2 style="margin:0">PaySpeak Admin Console</h2>
  <div class="row" style="margin:0">
    <select id="days" onchange="refreshAll()" class="hidden">
      <option value="7">Last 7 days</option>
      <option value="30" selected>Last 30 days</option>
      <option value="90">Last 90 days</option>
    </select>
    <button id="btnLogout" class="muted hidden" onclick="logout()">Sign out</button>
  </div>
</div>
<div id="loginCard" class="card">
  <div id="pwLoginWrap" class="${passwordModeEnabled ? "" : "hidden"}">
    <div style="font-weight:600;margin-bottom:8px">Sign in with Admin Login ID &amp; Password</div>
    <div class="row">
      <input id="loginId" type="text" autocomplete="username" placeholder="Admin Login ID">
      <input id="loginPw" type="password" autocomplete="current-password" placeholder="Password" onkeydown="if(event.key==='Enter')signIn()">
      <button class="primary" onclick="signIn()">Sign in</button>
    </div>
  </div>
  <details ${passwordModeEnabled ? "" : "open"} style="margin-top:10px">
    <summary style="cursor:pointer;font-size:13px;color:#45464d">${passwordModeEnabled ? "Fallback: sign in with Admin API Key" : "Sign in with Admin API Key (set ADMIN_LOGIN_ID &amp; ADMIN_PASSWORD_HASH to enable ID/Password)"}</summary>
    <div class="row">
      <input id="adminKey" type="password" placeholder="Admin API Key" onkeydown="if(event.key==='Enter')signInWithKey()">
      <button class="primary" onclick="signInWithKey()">Sign in with Key</button>
    </div>
  </details>
  <div id="status" style="margin-top:10px;font-size:13px;color:#45464d"></div>
</div>
<div id="appWrap" class="hidden">
  <div class="tabs">
    <button class="tab active" onclick="showTab('analytics', this)">Overview &amp; Funnels</button>
    <button class="tab" onclick="showTab('manifest', this)">OTA Manifest</button>
    <button class="tab" onclick="showTab('areas', this)">Area Shop Stats</button>
    <button class="tab" onclick="showTab('reports', this)">Feedback Reports</button>
    <button class="muted" onclick="refreshAll()" style="margin-left:auto">Refresh</button>
  </div>
  <div id="tab_analytics">
    <div id="kpis" class="grid"></div>
    <div id="funnels"></div>
  </div>
  <div id="tab_manifest" class="hidden"><div id="manifest"></div></div>
  <div id="tab_areas" class="hidden"><div id="areas"></div></div>
  <div id="tab_reports" class="hidden"><div id="reports"></div></div>
</div>
<script>
const H = () => ({'Content-Type':'application/json'});
function esc(v){
  return String(v==null?'':v)
    .replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')
    .replace(/"/g,'&quot;').replace(/'/g,'&#39;');
}
function showTab(name, btn){
  ['analytics','manifest','areas','reports'].forEach(t => document.getElementById('tab_'+t).classList.toggle('hidden', t!==name));
  document.querySelectorAll('.tab').forEach(b => b.classList.remove('active'));
  if (btn) btn.classList.add('active');
}
function setSignedIn(yes){
  document.getElementById('loginCard').classList.toggle('hidden', yes);
  document.getElementById('appWrap').classList.toggle('hidden', !yes);
  document.getElementById('btnLogout').classList.toggle('hidden', !yes);
  document.getElementById('days').classList.toggle('hidden', !yes);
}
async function signIn(){
  const res = await fetch('/admin/auth/login',{method:'POST',headers:H(),credentials:'same-origin',body:JSON.stringify({
    login_id:document.getElementById('loginId').value,
    password:document.getElementById('loginPw').value
  })});
  if(!res.ok){const d=await res.json().catch(()=>({}));document.getElementById('status').innerText=d.error||'Sign in failed';return;}
  document.getElementById('loginPw').value='';
  setSignedIn(true); refreshAll();
}
async function signInWithKey(){
  const res = await fetch('/admin/auth/login',{method:'POST',headers:H(),credentials:'same-origin',body:JSON.stringify({
    admin_key:document.getElementById('adminKey').value
  })});
  if(!res.ok){const d=await res.json().catch(()=>({}));document.getElementById('status').innerText=d.error||'Invalid key';return;}
  document.getElementById('adminKey').value='';
  setSignedIn(true); refreshAll();
}
async function logout(){
  await fetch('/admin/auth/logout',{method:'POST',credentials:'same-origin'});
  setSignedIn(false);
  document.getElementById('status').innerText='Signed out.';
}
function renderKvTable(title, rows){
  if(!rows||!rows.length) return '<div class="card"><strong>'+esc(title)+'</strong><div style="color:#555a60;font-size:13px;margin-top:6px">No events recorded in this period yet.</div></div>';
  return '<div class="card"><strong>'+esc(title)+'</strong><table><thead><tr><th>Metric</th><th>Count</th></tr></thead><tbody>'+
    rows.map(([k,v])=>'<tr><td>'+esc(k)+'</td><td>'+Number(v||0).toLocaleString('en-IN')+'</td></tr>').join('')+'</tbody></table></div>';
}
async function refreshAll(){
  const days = document.getElementById('days').value || '30';
  const [ovRes, actRes, repRes, manRes, areaRes] = await Promise.all([
    fetch('/admin/analytics/overview?days='+days,{credentials:'same-origin'}),
    fetch('/admin/analytics/actions?days='+days,{credentials:'same-origin'}),
    fetch('/admin/reports',{credentials:'same-origin'}),
    fetch('/models/manifest.json'),
    fetch('/admin/stats/areas?days='+days,{credentials:'same-origin'})
  ]);
  if(repRes.status===401 || ovRes.status===401 || actRes.status===401 || areaRes.status===401){setSignedIn(false);return;}
  setSignedIn(true);
  const ov = ovRes.ok ? await ovRes.json() : {};
  const ovSum = ov.summary || {};
  const act = actRes.ok ? await actRes.json() : {totals:{},dims:{},by_voice_lang:[],oem_sdk_health:[]};
  const rep = repRes.ok ? await repRes.json() : {reports:[]};
  const man = manRes.ok ? await manRes.json() : {artifacts:{}};
  const areaData = areaRes.ok ? await areaRes.json() : {areas:[]};
  const t = act.totals || {};
  const arts = Object.entries(man.artifacts || {});
  const kpiList = [
    ['DAU (Today)', ovSum.dau_today ?? 0],
    ['WAU (7d)', ovSum.wau_7d ?? 0],
    ['MAU (30d)', ovSum.mau_30d ?? 0],
    ['Alerts Spoken', t.alert_spoken || 0],
    ['Alerts Dropped', t.alert_dropped || 0],
    ['Onboard Done', t.onb_complete || 0],
    ['Ad Rewards', ovSum.today_ad_rewards ?? 0],
    ['OTA Artifacts', arts.length],
  ];
  document.getElementById('kpis').innerHTML = kpiList.map(([l,v])=>'<div class="kpi"><div class="val">'+Number(v||0).toLocaleString('en-IN')+'</div><div class="lbl">'+esc(l)+'</div></div>').join('');
  const oemRows = (act.oem_sdk_health||[]).map(r=>'<tr><td>'+esc(r.oem)+'</td><td>API '+Number(r.os_sdk||0)+'</td><td>'+Number(r.spoken||0)+'</td><td>'+Number(r.dropped||0)+'</td><td>'+Number(r.nls_disc||0)+'</td></tr>').join('');
  document.getElementById('funnels').innerHTML =
    renderKvTable('Onboarding & Consent Funnel', [
      ['Consent Allowed / Skipped', (t.onb_consent_choice||0)],
      ['Onboarding Completed', (t.onb_complete||0)],
      ['Permission Guide Opened', (t.perm_guide_open||0)],
      ['Permission Granted', (t.perm_grant||0)],
      ...((act.dims?.onb_consent_choice||[]).map(x=>['Consent: '+x.dim, x.count]))
    ]) +
    renderKvTable('Alert Health & Latency', [
      ['Alerts Spoken', t.alert_spoken||0],
      ['Alerts Skipped', t.alert_skipped||0],
      ['Alerts Dropped', t.alert_dropped||0],
      ['NLS Disconnected', t.nls_disconnected||0],
      ['NLS Rebind OK / Fail', (t.nls_rebind_ok||0)+' / '+(t.nls_rebind_fail||0)],
      ...((act.dims?.alert_latency_ms||[]).map(x=>['Latency '+x.dim+' ms', x.count]))
    ]) +
    renderKvTable('Voice, Ads & Feature Usage', [
      ['Voice Language Switch', t.voice_lang_switch||0],
      ['Voice Download OK / Fail', (t.voice_download_ok||0)+' / '+(t.voice_download_fail||0)],
      ['Voice Previews', t.voice_preview||0],
      ['Replay Last Tap', t.replay_last||0],
      ['Daily Summary Tap', t.daily_summary_tap||0],
      ['Ad Dismissed (No Reward)', t.ad_dismiss_no_reward||0],
      ['Pro Screen / Purchased / Cancel', (t.pro_screen_open||0)+' / '+(t.pro_purchase_ok||0)+' / '+(t.pro_purchase_cancel||0)],
      ...((act.by_voice_lang||[]).map(x=>['Voice lang: '+x.voice_lang, x.count]))
    ]) +
    '<div class="card"><strong>OEM / Android SDK Reliability</strong>'+(oemRows?'<table><thead><tr><th>Brand</th><th>OS</th><th>Spoken</th><th>Dropped</th><th>NLS Disc</th></tr></thead><tbody>'+oemRows+'</tbody></table>':'<div style="color:#555a60;font-size:13px;margin-top:6px">No data yet.</div>')+'</div>';
  document.getElementById('manifest').innerHTML = arts.map(([id,a]) =>
    '<div class="card"><strong>'+esc(id)+'</strong> <span class="badge">'+esc(a.version)+'</span> · '+(Number(a.sizeBytes||0)/1048576).toFixed(2)+' MB · <code>'+esc(a.url)+'</code></div>'
  ).join('') || '<div class="card">No OTA manifest uploaded yet.</div>';
  document.getElementById('areas').innerHTML = (areaData.areas||[]).map(a =>
    '<div class="card"><strong>'+esc(a.city)+'</strong> ('+esc(a.pincode)+') '+esc(a.region)+' · <span class="badge">'+Number(a.active_shops)+' active shops</span> · Avg ₹'+Number(a.avg_daily_credit_rupees_per_shop).toLocaleString('en-IN')+'/day/shop · Avg '+Number(a.avg_daily_txn_per_shop)+' txns/day/shop</div>'
  ).join('') || '<div class="card">No daily shop stats reported yet.</div>';
  document.getElementById('reports').innerHTML = (rep.reports||[]).map(r => {
    const rid = Number.parseInt(String(r.id), 10) || 0;
    const occ = Number.parseInt(String(r.occurrence_count || 1), 10) || 1;
    return \`<div class="card">
      <div><strong>#\${rid}</strong> <span class="badge">\${esc(r.status)}</span> <strong>\${esc(r.report_type)}</strong> (\${esc(r.sub_reason)}) · \${esc(r.source)} · \${esc(r.app_name)} · <code>\${esc(r.source_identifier || '')}</code> · Seen \${occ}x</div>
      <pre>\${esc(r.message_text)}</pre>
      <div class="row">
        <select id="intent_\${rid}">
          \${['GENUINE_CREDIT','DEBIT','COLLECT_REQUEST','OTP_OR_INFO','SPAM_OR_PROMO'].map(i=>\`<option value="\${i}" \${r.target_intent===i?'selected':''}>\${i}</option>\`).join('')}
        </select>
        <input id="amt_\${rid}" placeholder="Amount (e.g. 500)" value="\${esc(r.target_amount_str)}">
        <input id="snd_\${rid}" placeholder="Sender (optional)" value="\${esc(r.target_sender_str)}">
        <button class="primary" onclick="approve(\${rid})">Approve</button>
        <button class="danger" onclick="reject(\${rid})">Reject</button>
      </div>
    </div>\`;
  }).join('') || '<div class="card">No reports submitted yet.</div>';
}
async function approve(id){
  const r = await fetch('/admin/reports/'+id+'/approve',{method:'POST',headers:H(),credentials:'same-origin',body:JSON.stringify({
    target_intent:document.getElementById('intent_'+id).value,
    target_amount_str:document.getElementById('amt_'+id).value,
    target_sender_str:document.getElementById('snd_'+id).value
  })});
  if(!r.ok){alert('Approve failed ('+r.status+')');return;}
  refreshAll();
}
async function reject(id){
  const r = await fetch('/admin/reports/'+id+'/reject',{method:'POST',headers:H(),credentials:'same-origin'});
  if(!r.ok){alert('Reject failed ('+r.status+')');return;}
  refreshAll();
}
// Auto-resume active HttpOnly session cookie if valid
refreshAll().catch(()=>{});
</script></body></html>`;
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname;
    try {
      if (request.method === "OPTIONS") {
        const cors = getCorsHeaders(request);
        if (cors) {
          return new Response(null, { status: 204, headers: cors });
        }
        return new Response(null, { status: 403 });
      }

      if (request.method === "GET" && path === "/api/time") {
        return Response.json(
          { utc_ms: Date.now() },
          { headers: { "Cache-Control": "no-store, no-cache, must-revalidate" } }
        );
      }

      if (request.method === "GET" && path === "/health") {
        const manObj = await env.OTA_BUCKET.get("manifest.json");
        let activeNer = "none";
        let artifactCount = 0;
        if (manObj) {
          const m = await manObj.json();
          const arts = m.artifacts || {};
          artifactCount = Object.keys(arts).length;
          activeNer = arts.ner_payment_intent_v1?.version || "none";
        }
        const [catalogHead, remoteConfigHead, appReleaseHead, legalTermsHead] = await Promise.all([
          env.OTA_BUCKET.head("apps_catalog.json"),
          env.OTA_BUCKET.head("remote_config.json"),
          env.OTA_BUCKET.head("app_release.json"),
          env.OTA_BUCKET.head("legal/terms.json"),
        ]);
        const pendingRow = await env.FEEDBACK_DB.prepare(
          "SELECT COUNT(*) AS cnt FROM feedback_reports WHERE status = 'PENDING'"
        ).first();
        return withCors(
          request,
          Response.json({
            status: "ok",
            runtime: "cloudflare-workers",
            active_ner_version: activeNer,
            ota_artifact_count: artifactCount,
            apps_catalog_live: Boolean(catalogHead),
            remote_config_live: Boolean(remoteConfigHead),
            app_release_live: Boolean(appReleaseHead),
            legal_docs_live: Boolean(legalTermsHead),
            shop_relay_enabled: Boolean(env.SHOP_CHANNEL_DO),
            play_billing_verify_configured: Boolean(env.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON),
            pending_reports: Number(pendingRow?.cnt || 0),
          })
        );
      }

      const legalMatch = path.match(/^\/api\/v1\/legal\/([a-z_]{3,24})$/);
      if ((request.method === "GET" || request.method === "HEAD") && legalMatch) {
        const doc = legalMatch[1];
        if (!VALID_LEGAL_DOCS.has(doc)) {
          return Response.json({ error: "Unknown legal document" }, { status: 404 });
        }
        return await handleModelGet(request, env, `legal/${doc}.json`);
      }

      if (request.method === "POST" && path === "/api/v1/pro/lease") {
        return await handleProLeasePost(request, env);
      }

      if (request.method === "POST" && path === "/api/v1/analytics/event") {
        return await handleAnalyticsEventPost(request, env);
      }

      if (request.method === "POST" && path === "/api/v1/stats/daily") {
        return await handleMerchantStatsPost(request, env);
      }

      if (request.method === "POST" && path === "/api/v1/analytics/batch") {
        return await handleAnalyticsBatchPost(request, env, ctx);
      }

      if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/models/")) {
        const key = path.slice("/models/".length);
        return withCors(request, await handleModelGet(request, env, key));
      }

      if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/videos/")) {
        const key = "videos/" + path.slice("/videos/".length);
        return await handleModelGet(request, env, key);
      }

      if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/apk/")) {
        const key = "apk/" + path.slice("/apk/".length);
        return await handleModelGet(request, env, key);
      }

      if ((request.method === "GET" || request.method === "HEAD") && path === "/api/v1/remote-config") {
        return await handleModelGet(request, env, "remote_config.json");
      }

      if ((request.method === "GET" || request.method === "HEAD") && path === "/api/v1/app-release") {
        return await handleModelGet(request, env, "app_release.json");
      }

      const joinMatch = path.match(/^\/join\/([0-9]{6})$/);
      if (request.method === "GET" && joinMatch) {
        return new Response(joinLandingHtml(joinMatch[1]), {
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "no-store",
          },
        });
      }

      if (path.startsWith("/api/v1/shop/")) {
        return await handleShopRoute(request, env, url, path);
      }

      if (request.method === "POST" && path === "/api/v1/feedback") {
        const res = await handleFeedbackPost(request, env);
        console.log(JSON.stringify({ event: "feedback_ingested", status: res.status }));
        return res;
      }

      if (request.method === "GET" && path === "/admin") {
        return new Response(adminHtml(hasPasswordAuthConfigured(env)), {
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "no-store",
            "X-Frame-Options": "DENY",
            "X-Content-Type-Options": "nosniff",
            "Referrer-Policy": "no-referrer",
            "Content-Security-Policy": "default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://payspeak.in data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'",
          },
        });
      }

      if (request.method === "POST" && path === "/admin/auth/logout") {
        if (!isSameOriginOrNonBrowser(request)) {
          return withCors(request, Response.json({ error: "Forbidden origin" }, { status: 403 }));
        }
        return withCors(
          request,
          Response.json(
            { ok: true },
            {
              headers: {
                "Cache-Control": "no-store",
                "Set-Cookie": buildAdminCookieHeader("", 0),
              },
            }
          )
        );
      }

      if (request.method === "POST" && path === "/admin/auth/login") {
        if (!isSameOriginOrNonBrowser(request)) {
          return withCors(request, Response.json({ error: "Forbidden origin" }, { status: 403 }));
        }
        const rl = await checkRateLimit(request, env, "admin_login", 5, 15 * 60 * 1000);
        if (!rl.allowed) {
          return withCors(
            request,
            Response.json(
              { error: "Too many login attempts. Please wait before trying again." },
              { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 300) } }
            )
          );
        }
        let body;
        try {
          body = await request.json();
        } catch {
          return withCors(request, Response.json({ error: "Invalid JSON" }, { status: 400 }));
        }
        let ok = false;
        if (typeof body?.login_id === "string" || typeof body?.password === "string") {
          if (!hasPasswordAuthConfigured(env)) {
            return withCors(
              request,
              Response.json({ error: "ID/Password login is not configured yet" }, { status: 400 })
            );
          }
          ok = await verifyAdminCredentials(body?.login_id || "", body?.password || "", env);
        } else if (typeof body?.admin_key === "string" && body.admin_key) {
          ok = await verifyAdminKeyRaw(body.admin_key, env);
        }
        if (!ok) {
          return withCors(request, Response.json({ error: "Invalid admin credentials" }, { status: 401 }));
        }
        const session = await createAdminSessionToken(env);
        const maxAgeSec = Math.floor(ADMIN_SESSION_TTL_MS / 1000);
        return withCors(
          request,
          Response.json(
            { ok: true, token: session.token, expires_at: session.expiresAt },
            {
              headers: {
                "Cache-Control": "no-store",
                "Set-Cookie": buildAdminCookieHeader(session.token, maxAgeSec),
              },
            }
          )
        );
      }

      if (path.startsWith("/admin/")) {
        if (request.method !== "GET" && request.method !== "HEAD" && !isSameOriginOrNonBrowser(request)) {
          return withCors(request, Response.json({ error: "Forbidden origin" }, { status: 403 }));
        }
        if (!(await verifyAdmin(request, env))) {
          return withCors(request, Response.json({ error: "Unauthorized" }, { status: 401 }));
        }

        if (request.method === "GET" && path === "/admin/analytics/actions") {
          const days = Math.max(1, Math.min(90, Number.parseInt(url.searchParams.get("days") || "30", 10) || 30));
          const actions = await handleAdminAnalyticsActions(env, days);
          return withCors(
            request,
            Response.json(actions, { headers: { "Cache-Control": "no-store" } })
          );
        }

        if (request.method === "GET" && path === "/admin/analytics/overview") {
          const days = Math.max(1, Math.min(90, Number.parseInt(url.searchParams.get("days") || "30", 10) || 30));
          const overview = await handleAdminAnalyticsOverview(env, days);
          return withCors(
            request,
            Response.json(overview, { headers: { "Cache-Control": "no-store" } })
          );
        }

        if (request.method === "PUT" && path.startsWith("/admin/ota/")) {
          const key = path.slice("/admin/ota/".length);
          if (!key || key.includes("..") || key.startsWith("/") || key.includes("\\")) {
            return withCors(request, Response.json({ error: "Invalid key" }, { status: 400 }));
          }
          const contentType = key.endsWith(".json")
            ? "application/json; charset=utf-8"
            : key.endsWith(".apk")
              ? "application/vnd.android.package-archive"
              : key.endsWith(".mp4")
                ? "video/mp4"
                : "application/octet-stream";
          const stored = await env.OTA_BUCKET.put(key, request.body, {
            httpMetadata: { contentType },
          });
          console.log(JSON.stringify({ event: "ota_uploaded", key, size: stored?.size ?? 0 }));
          return withCors(
            request,
            Response.json({ ok: true, key, size: stored?.size ?? 0, etag: stored?.etag ?? "" })
          );
        }

        if (request.method === "GET" && path === "/admin/stats/areas") {
          await ensureMerchantStatsTable(env);
          const days = Math.max(1, Math.min(90, Number.parseInt(url.searchParams.get("days") || "30", 10) || 30));
          const cutoffDate = new Date(Date.now() - days * 86400 * 1000).toISOString().slice(0, 10);
          const { results } = await env.FEEDBACK_DB.prepare(
            `SELECT
              COALESCE(NULLIF(pincode, ''), 'UNSPECIFIED') AS pincode,
              COALESCE(NULLIF(city, ''), 'Unknown') AS city,
              COALESCE(NULLIF(region, ''), '') AS region,
              COUNT(DISTINCT install_id) AS active_shops,
              COUNT(*) AS shop_days,
              SUM(credit_count) AS total_credit_count,
              SUM(credit_paise) AS total_credit_paise,
              SUM(debit_count) AS total_debit_count,
              SUM(debit_paise) AS total_debit_paise
            FROM merchant_daily_stats
            WHERE day_key >= ?
            GROUP BY pincode, city, region
            ORDER BY active_shops DESC, total_credit_paise DESC
            LIMIT 200`
          )
            .bind(cutoffDate)
            .all();
          const areas = (results || []).map((r) => {
            const shopDays = Math.max(1, Number(r.shop_days || 1));
            const totalCreditPaise = Number(r.total_credit_paise || 0);
            const totalCreditCount = Number(r.total_credit_count || 0);
            return {
              pincode: r.pincode,
              city: r.city,
              region: r.region,
              active_shops: Number(r.active_shops || 0),
              shop_days: shopDays,
              total_credit_count: totalCreditCount,
              total_credit_rupees: Math.round(totalCreditPaise / 100),
              avg_daily_credit_rupees_per_shop: Math.round(totalCreditPaise / 100 / shopDays),
              avg_daily_txn_per_shop: Number((totalCreditCount / shopDays).toFixed(1)),
            };
          });
          return withCors(request, Response.json({ ok: true, days, areas }));
        }

        if (request.method === "GET" && path === "/admin/reports") {
          const statusFilter = url.searchParams.get("status");
          const stmt = statusFilter
            ? env.FEEDBACK_DB.prepare(
                "SELECT * FROM feedback_reports WHERE status = ? ORDER BY occurrence_count DESC, updated_at DESC LIMIT 100"
              ).bind(statusFilter.toUpperCase())
            : env.FEEDBACK_DB.prepare(
                "SELECT * FROM feedback_reports ORDER BY CASE status WHEN 'PENDING' THEN 0 WHEN 'APPROVED' THEN 1 ELSE 2 END, occurrence_count DESC, updated_at DESC LIMIT 100"
              );
          const { results } = await stmt.all();
          return withCors(request, Response.json({ reports: results || [] }));
        }

        if (request.method === "GET" && path === "/admin/reports/export") {
          const { results } = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM feedback_reports WHERE status IN ('APPROVED', 'TRAINED_AND_PUBLISHED') ORDER BY id ASC"
          ).all();
          return withCors(request, Response.json({ reports: results || [] }));
        }

        const approveMatch = path.match(/^\/admin\/reports\/(\d+)\/approve$/);
        if (request.method === "POST" && approveMatch) {
          const id = Number.parseInt(approveMatch[1], 10);
          let body;
          try {
            body = await request.json();
          } catch {
            return withCors(request, Response.json({ error: "Invalid JSON" }, { status: 400 }));
          }
          const intent = String(body?.target_intent || "").toUpperCase().trim();
          if (!VALID_INTENTS.has(intent)) {
            return withCors(request, Response.json({ error: "Invalid target_intent" }, { status: 400 }));
          }
          const amt = String(body.target_amount_str || "").trim();
          const snd = String(body.target_sender_str || "").trim();
          const now = Date.now();
          await env.FEEDBACK_DB.prepare(
            "UPDATE feedback_reports SET status = 'APPROVED', target_intent = ?, target_amount_str = ?, target_sender_str = ?, updated_at = ? WHERE id = ?"
          )
            .bind(intent, amt, snd, now, id)
            .run();
          const updated = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM feedback_reports WHERE id = ?"
          )
            .bind(id)
            .first();
          return withCors(
            request,
            updated
              ? Response.json({ ok: true, report: updated })
              : Response.json({ error: "Not found" }, { status: 404 })
          );
        }

        const rejectMatch = path.match(/^\/admin\/reports\/(\d+)\/reject$/);
        if (request.method === "POST" && rejectMatch) {
          const id = Number.parseInt(rejectMatch[1], 10);
          await env.FEEDBACK_DB.prepare(
            "UPDATE feedback_reports SET status = 'REJECTED', updated_at = ? WHERE id = ?"
          )
            .bind(Date.now(), id)
            .run();
          return withCors(request, Response.json({ ok: true }));
        }
      }

      return Response.json({ error: "Not found" }, { status: 404 });
    } catch (err) {
      console.error(
        JSON.stringify({
          event: "worker_error",
          path,
          method: request.method,
          error: err instanceof Error ? err.message : String(err),
        })
      );
      return Response.json({ error: "Internal server error" }, { status: 500 });
    }
  },
};
