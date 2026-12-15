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
const VALID_SHOP_ID_RE = /^shop_[0-9a-f]{20}$/;
const PAIR_CODE_TTL_MS = 10 * 60 * 1000; // 10 minutes
const MAX_SHOP_EVENTS = 200;
const MAX_WORKERS_PER_SHOP = 25;

let pairCodeTableReady = false;
let rateLimitTableReady = false;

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

async function verifyAdmin(request, env) {
  const expected = env.ADMIN_API_KEY;
  if (!expected) return false;
  const provided = request.headers.get("X-Admin-Key") || "";
  if (!provided) return false;
  const enc = new TextEncoder();
  const [h1, h2] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(provided)),
    crypto.subtle.digest("SHA-256", enc.encode(expected)),
  ]);
  return crypto.subtle.timingSafeEqual(h1, h2);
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
          created_at INTEGER NOT NULL
        );
      `);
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
        `INSERT INTO shop_events (event_id, amount_paise, txn_type, app_name, source_package, bank_label, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING seq`,
        eventId,
        amountPaise,
        txnType,
        appName,
        sourcePackage,
        bankLabel,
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
        `SELECT seq, event_id, amount_paise, txn_type, app_name, source_package, bank_label, created_at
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
            `SELECT seq, event_id, amount_paise, txn_type, app_name, source_package, bank_label, created_at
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

function adminHtml() {
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>PaySpeak Cloudflare OTA &amp; Feedback Console</title>
<link rel="icon" type="image/svg+xml" href="https://payspeak.in/assets/favicon.svg" />
<style>
body{font-family:system-ui,sans-serif;max-width:980px;margin:24px auto;padding:0 16px;color:#191c1e;background:#f7f9fb}
.card{background:#fff;border:1px solid #d8dde3;border-radius:12px;padding:16px;margin-bottom:14px}
button{padding:7px 14px;border-radius:8px;border:none;cursor:pointer;font-weight:600}
.primary{background:#006c49;color:#fff}.danger{background:#ba1a1a;color:#fff}.muted{background:#e6e8ea;color:#191c1e}
pre{background:#f2f4f6;padding:10px;border-radius:8px;white-space:pre-wrap;font-size:13px}
input,select{padding:6px 8px;border:1px solid #c6c6cd;border-radius:6px;margin-right:6px}
.row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-top:8px}
.badge{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;background:#e6f7f0;color:#006c49}
</style></head><body>
<h2>PaySpeak Cloudflare Edge Console (R2 + D1 + Durable Objects)</h2>
<div class="card">
  <div class="row">
    <label>Admin Key: <input id="key" type="password" placeholder="Enter your Admin Key"></label>
    <button class="primary" onclick="refreshAll()">Load Console</button>
  </div>
  <div id="status" style="margin-top:10px;font-size:13px;color:#45464d">Enter your Admin Key to view reports &amp; OTA artifacts.</div>
</div>
<h3>Live R2 OTA Manifest</h3>
<div id="manifest"></div>
<h3>User Feedback Reports (D1)</h3>
<div id="reports"></div>
<script>
const H = () => ({'Content-Type':'application/json','X-Admin-Key':document.getElementById('key').value});
function esc(v){
  return String(v==null?'':v)
    .replace(/&/g,'&amp;')
    .replace(/</g,'&lt;')
    .replace(/>/g,'&gt;')
    .replace(/"/g,'&quot;')
    .replace(/'/g,'&#39;');
}
async function refreshAll(){
  const [repRes, manRes] = await Promise.all([
    fetch('/admin/reports',{headers:H()}), fetch('/models/manifest.json')
  ]);
  if(!repRes.ok){document.getElementById('status').innerText='Unauthorized — check Admin Key.';return;}
  const rep = await repRes.json();
  const man = manRes.ok ? await manRes.json() : {artifacts:{}};
  const arts = Object.entries(man.artifacts || {});
  document.getElementById('status').innerText = 'Live OTA artifacts: ' + arts.length + ' | Total feedback reports: ' + (rep.reports||[]).length;
  document.getElementById('manifest').innerHTML = arts.map(([id,a]) =>
    '<div class="card"><strong>'+esc(id)+'</strong> <span class="badge">'+esc(a.version)+'</span> · '+(Number(a.sizeBytes||0)/1048576).toFixed(2)+' MB · <code>'+esc(a.url)+'</code></div>'
  ).join('') || '<div class="card">No OTA manifest uploaded yet.</div>';
  document.getElementById('reports').innerHTML = (rep.reports||[]).map(r => {
    const rid = Number.parseInt(String(r.id), 10) || 0;
    const occ = Number.parseInt(String(r.occurrence_count || 1), 10) || 1;
    return \`
    <div class="card">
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
  await fetch('/admin/reports/'+id+'/approve',{method:'POST',headers:H(),body:JSON.stringify({
    target_intent:document.getElementById('intent_'+id).value,
    target_amount_str:document.getElementById('amt_'+id).value,
    target_sender_str:document.getElementById('snd_'+id).value
  })}); refreshAll();
}
async function reject(id){ await fetch('/admin/reports/'+id+'/reject',{method:'POST',headers:H()}); refreshAll(); }
</script></body></html>`;
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname;
    try {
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
        const [catalogHead, remoteConfigHead, appReleaseHead] = await Promise.all([
          env.OTA_BUCKET.head("apps_catalog.json"),
          env.OTA_BUCKET.head("remote_config.json"),
          env.OTA_BUCKET.head("app_release.json"),
        ]);
        const pendingRow = await env.FEEDBACK_DB.prepare(
          "SELECT COUNT(*) AS cnt FROM feedback_reports WHERE status = 'PENDING'"
        ).first();
        return Response.json({
          status: "ok",
          runtime: "cloudflare-workers",
          active_ner_version: activeNer,
          ota_artifact_count: artifactCount,
          apps_catalog_live: Boolean(catalogHead),
          remote_config_live: Boolean(remoteConfigHead),
          app_release_live: Boolean(appReleaseHead),
          shop_relay_enabled: Boolean(env.SHOP_CHANNEL_DO),
          pending_reports: Number(pendingRow?.cnt || 0),
        });
      }

      if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/models/")) {
        const key = path.slice("/models/".length);
        return await handleModelGet(request, env, key);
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
        return new Response(adminHtml(), {
          headers: { "Content-Type": "text/html; charset=utf-8" },
        });
      }

      if (path.startsWith("/admin/")) {
        if (!(await verifyAdmin(request, env))) {
          return Response.json({ error: "Unauthorized" }, { status: 401 });
        }

        if (request.method === "PUT" && path.startsWith("/admin/ota/")) {
          const key = path.slice("/admin/ota/".length);
          if (!key || key.includes("..") || key.startsWith("/") || key.includes("\\")) {
            return Response.json({ error: "Invalid key" }, { status: 400 });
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
          return Response.json({ ok: true, key, size: stored?.size ?? 0, etag: stored?.etag ?? "" });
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
          return Response.json({ reports: results || [] });
        }

        if (request.method === "GET" && path === "/admin/reports/export") {
          const { results } = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM feedback_reports WHERE status IN ('APPROVED', 'TRAINED_AND_PUBLISHED') ORDER BY id ASC"
          ).all();
          return Response.json({ reports: results || [] });
        }

        const approveMatch = path.match(/^\/admin\/reports\/(\d+)\/approve$/);
        if (request.method === "POST" && approveMatch) {
          const id = Number.parseInt(approveMatch[1], 10);
          let body;
          try {
            body = await request.json();
          } catch {
            return Response.json({ error: "Invalid JSON" }, { status: 400 });
          }
          const intent = String(body?.target_intent || "").toUpperCase().trim();
          if (!VALID_INTENTS.has(intent)) {
            return Response.json({ error: "Invalid target_intent" }, { status: 400 });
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
          return updated
            ? Response.json({ ok: true, report: updated })
            : Response.json({ error: "Not found" }, { status: 404 });
        }

        const rejectMatch = path.match(/^\/admin\/reports\/(\d+)\/reject$/);
        if (request.method === "POST" && rejectMatch) {
          const id = Number.parseInt(rejectMatch[1], 10);
          await env.FEEDBACK_DB.prepare(
            "UPDATE feedback_reports SET status = 'REJECTED', updated_at = ? WHERE id = ?"
          )
            .bind(Date.now(), id)
            .run();
          return Response.json({ ok: true });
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
