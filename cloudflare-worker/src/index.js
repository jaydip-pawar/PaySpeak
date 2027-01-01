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
const DATA_RETENTION_DAYS = 90;
const VALID_AD_STAGES = new Set(["preload", "on_demand", "show", "timeout", "sync_throw"]);
const VALID_NET_TYPES = new Set(["wifi", "cell", "offline", "other"]);
const VALID_REPORT_STATUSES = new Set(["PENDING", "APPROVED", "REJECTED", "TRAINED", "TRAINED_AND_PUBLISHED", "ARCHIVED", "ALL"]);
const US_TEST_LAB_REGIONS = new Set(["Georgia", "Virginia", "Iowa", "Oregon", "South Carolina", "North Carolina"]);
const CITY_ALIASES = new Map([
  ["मुंबई", "Mumbai"], ["bombay", "Mumbai"], ["mumbai city", "Mumbai"], ["mumbai suburban", "Mumbai"],
  ["पुणे", "Pune"], ["poona", "Pune"],
  ["दिल्ली", "Delhi"], ["new delhi", "Delhi"], ["nct of delhi", "Delhi"],
  ["बेंगलुरु", "Bengaluru"], ["bangalore", "Bengaluru"],
  ["हैदराबाद", "Hyderabad"], ["सिकंदराबाद", "Hyderabad"],
  ["कोलकाता", "Kolkata"], ["calcutta", "Kolkata"],
  ["अहमदाबाद", "Ahmedabad"], ["चेन्नई", "Chennai"], ["madras", "Chennai"],
  ["ठाणे", "Thane"], ["नवी मुंबई", "Navi Mumbai"], ["नाशिक", "Nashik"], ["नागपूर", "Nagpur"],
  ["सुरत", "Surat"], ["जयपूर", "Jaipur"],
]);
function normalizeCityName(raw) {
  const cleaned = String(raw || "").trim().replace(/\s+/g, " ").slice(0, 48);
  if (!cleaned) return "";
  const hit = CITY_ALIASES.get(cleaned.toLowerCase());
  return hit || cleaned;
}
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
let feedbackTablesReady = false;
let feedbackArchiveReady = false;
let shopNameTablesReady = false;

const SHOP_NAME_LANGS = ["en", "hi", "mr", "gu", "bn", "kn", "te"];
const MAX_SHOP_NAME_CHANGES_PER_MONTH = 3;
const MAX_PRONUNCIATION_AUDIO_BYTES = 262144; // 256 KB (~6s AAC/M4A voice note)
const MAX_SHOP_CLIP_BYTES = 262144; // 256 KB per single-clip PSVP
const ALLOWED_PRONUNCIATION_MIMES = new Map([
  ["audio/mp4", "m4a"],
  ["audio/m4a", "m4a"],
  ["audio/x-m4a", "m4a"],
  ["audio/aac", "aac"],
  ["audio/webm", "webm"],
  ["audio/ogg", "ogg"],
]);
const SHOP_NAME_ENDINGS = [
  {
    id: "SHOP_VISIT",
    label: "Shop / Store Visit",
    hint: "Kirana, retail, medical, showroom",
    templates: {
      en: "Thank you for visiting {name}.",
      hi: "{name} में आने के लिए धन्यवाद।",
      mr: "{name} मध्ये आल्याबद्दल धन्यवाद.",
      gu: "{name} માં આવવા બદલ આભાર.",
      bn: "{name}-এ আসার জন্য ধন্যবাদ।",
      kn: "{name} ಗೆ ಭೇಟಿ ನೀಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
      te: "{name} కు వచ్చినందుకు ధన్యవాదాలు.",
    },
  },
  {
    id: "FOOD_CAFE",
    label: "Food / Cafe / Stall",
    hint: "Tea stall, hotel, bakery, restaurant",
    templates: {
      en: "Thank you for ordering from {name}.",
      hi: "{name} से ऑर्डर करने के लिए धन्यवाद।",
      mr: "{name} मधून ऑर्डर केल्याबद्दल धन्यवाद.",
      gu: "{name} માંથી ઓર્ડર કરવા બદલ આભાર.",
      bn: "{name} থেকে অর্ডার করার জন্য ধন্যবাদ।",
      kn: "{name} ನಿಂದ ಆರ್ಡರ್ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
      te: "{name} నుండి ఆర్డర్ చేసినందుకు ధన్యవాదాలు.",
    },
  },
  {
    id: "RIDE_DRIVER",
    label: "Auto / Cab / Driver",
    hint: "Auto-rickshaw, cab, bike taxi, driver",
    templates: {
      en: "Thank you for riding with {name}.",
      hi: "{name} के साथ सफ़र करने के लिए धन्यवाद।",
      mr: "{name} सोबत प्रवास केल्याबद्दल धन्यवाद.",
      gu: "{name} સાથે મુસાફરી કરવા બદલ આભાર.",
      bn: "{name}-এর সাথে যাতায়াতের জন্য ধন্যবাদ।",
      kn: "{name} ಜೊತೆ ಪ್ರಯಾಣಿಸಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
      te: "{name} తో ప్రయాణించినందుకు ధన్యవాదాలు.",
    },
  },
  {
    id: "DELIVERY_ORDER",
    label: "Delivery / Parcel",
    hint: "Courier, tiffin, milk, home delivery",
    templates: {
      en: "Thank you for your order with {name}.",
      hi: "{name} से डिलीवरी के लिए धन्यवाद।",
      mr: "{name} कडून डिलिव्हरी घेतल्याबद्दल धन्यवाद.",
      gu: "{name} ની ડિલિવરી માટે આભાર.",
      bn: "{name} থেকে ডেলিভারির জন্য ধন্যবাদ।",
      kn: "{name} ಡೆಲಿವರಿಗೆ ಧನ್ಯವಾದಗಳು.",
      te: "{name} డెలివరీకి ధన్యవాదాలు.",
    },
  },
  {
    id: "SERVICE_CHOOSE",
    label: "Service / Clinic / Salon",
    hint: "Salon, clinic, repair, coaching, studio",
    templates: {
      en: "Thank you for choosing {name}.",
      hi: "{name} को चुनने के लिए धन्यवाद।",
      mr: "{name} ची निवड केल्याबद्दल धन्यवाद.",
      gu: "{name} પસંદ કરવા બદલ આભાર.",
      bn: "{name} বেছে নেওয়ার জন্য ধন্যবাদ।",
      kn: "{name} ಆಯ್ಕೆ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
      te: "{name} ను ఎంచుకున్నందుకు ధన్యవాదాలు.",
    },
  },
  {
    id: "PAY_PERSONAL",
    label: "Personal / Freelancer",
    hint: "Tutor, plumber, electrician, creator",
    templates: {
      en: "Thank you from {name}.",
      hi: "{name} की तरफ़ से धन्यवाद।",
      mr: "{name} यांच्याकडून धन्यवाद.",
      gu: "{name} તરફથી આભાર.",
      bn: "{name}-এর পক্ষ থেকে ধন্যবাদ।",
      kn: "{name} ಅವರಿಂದ ಧನ್ಯವಾದಗಳು.",
      te: "{name} తరపున ధన్యవాదాలు.",
    },
  },
  {
    id: "THANK_YOU_NAME",
    label: "Short Thank-You",
    hint: "Quick closing for any business or name",
    templates: {
      en: "Thank you, {name}.",
      hi: "{name}, धन्यवाद।",
      mr: "धन्यवाद, {name}.",
      gu: "આભાર, {name}.",
      bn: "ধন্যবাদ, {name}।",
      kn: "ಧನ್ಯವಾದಗಳು, {name}.",
      te: "ధన్యవాదాలు, {name}.",
    },
  },
  {
    id: "NAME_ONLY",
    label: "Name Only",
    hint: "Shortest crisp ending — just the name",
    templates: {
      en: "{name}.",
      hi: "{name}।",
      mr: "{name}.",
      gu: "{name}.",
      bn: "{name}।",
      kn: "{name}.",
      te: "{name}.",
    },
  },
];
const SHOP_NAME_ENDING_MAP = new Map(SHOP_NAME_ENDINGS.map((e) => [e.id, e]));
const DEVICE_HASH_RE = /^[A-Za-z0-9_-]{8,80}$/;
let adHealthTableReady = false;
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
    const now = Date.now();
    const ipHash = (await sha256Hex(`ps_rl_v1:${istDayKey(now)}:${ip}`)).slice(0, 24);
    const key = `${scope}:${ipHash}`;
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

function suggestIntent(reportType, subReason, messageText = "") {
  const msg = String(messageText || "").toLowerCase();
  if (
    /(?:%\s*(?:off|sale|discount)|eoss|end of season sale|tonight'?s deals?|flash sale|lowest prices?|affordable loans?|emis?\s+from|pay any account by credit card|(?:1st|first)\s+transaction free|limited time)/i.test(msg)
  ) {
    return "SPAM_OR_PROMO";
  }
  if (reportType === "FALSE_NEGATIVE") {
    if (/\b(?:credited|received|deposited|refunded|paid\s+(?:you|to\s+you))\b/i.test(msg)) {
      return "GENUINE_CREDIT";
    }
    if (/\b(?:sent\s+(?:rs\.?|inr|₹)|debited|spent|withdrawn|deducted|paid\s+(?:rs\.?|inr|₹))/i.test(msg)) {
      return "DEBIT";
    }
    return "GENUINE_CREDIT";
  }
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
  if (key.startsWith("shop-name-notes/")) {
    return Response.json({ error: "Forbidden" }, { status: 403 });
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
          : key.endsWith(".png")
            ? "image/png"
            : key.endsWith(".webp")
              ? "image/webp"
              : key.endsWith(".svg")
                ? "image/svg+xml"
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
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark" />
<title>Join Shop on PaySpeak</title>
<link rel="icon" type="image/svg+xml" href="https://payspeak.in/assets/favicon.svg" />
<link rel="apple-touch-icon" sizes="180x180" href="https://payspeak.in/assets/apple-touch-icon.png" />
<link rel="preconnect" href="https://fonts.googleapis.com" />
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
<link href="https://fonts.googleapis.com/css2?family=Anek+Latin:wght@500;600;700;800&display=swap" rel="stylesheet" />
<style>
:root{--bg:#F7F6F2;--surface:#FFFFFF;--surface-soft:#F1EFE9;--text:#152020;--muted:#4D5A5A;--border:#E2DFD7;--primary:#0E4E53;--primary-on:#FFFFFF;--primary-soft:#E1F0F0;--primary-soft-ink:#09373B}
@media(prefers-color-scheme:dark){:root{--bg:#0B1415;--surface:#162426;--surface-soft:#111D1F;--text:#EDF2F2;--muted:#9EB0B1;--border:#26383B;--primary:#6FD0D3;--primary-on:#062527;--primary-soft:#143B3E;--primary-soft-ink:#CBEFEF}}
body{font-family:"Anek Latin",system-ui,-apple-system,sans-serif;margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:var(--bg);color:var(--text);padding:20px;box-sizing:border-box}
.card{max-width:410px;width:100%;background:var(--surface);border:1px solid var(--border);border-radius:24px;padding:28px 24px;text-align:center;box-shadow:0 16px 38px rgba(14,78,83,0.12)}
.logo{height:38px;width:auto;display:block;margin:0 auto 14px}
.logo-dark{display:none}
@media(prefers-color-scheme:dark){.logo-light{display:none}.logo-dark{display:block}}
.badge{display:inline-block;padding:6px 14px;border-radius:999px;background:var(--primary-soft);color:var(--primary-soft-ink);font-weight:700;font-size:12.5px;margin-bottom:14px}
h1{font-size:23px;font-weight:800;margin:0 0 8px}
p{font-size:14.5px;color:var(--muted);line-height:1.52;margin:0 0 20px}
.code{font-size:34px;font-weight:800;font-variant-numeric:tabular-nums;letter-spacing:8px;background:var(--surface-soft);border:1px solid var(--border);border-radius:14px;padding:16px 12px 16px 20px;margin:0 0 20px;color:var(--text)}
.btn{display:flex;align-items:center;justify-content:center;min-height:48px;width:100%;padding:12px 18px;border-radius:999px;background:var(--primary);color:var(--primary-on);text-decoration:none;font-weight:700;font-size:15px;box-sizing:border-box}
.hint{font-size:12.5px;color:var(--muted);margin-top:14px;line-height:1.45}
</style></head><body>
<div class="card">
  <img class="logo logo-light" src="https://payspeak.in/assets/logo-horizontal-light.svg" alt="PaySpeak" onerror="this.style.display='none'" />
  <img class="logo logo-dark" src="https://payspeak.in/assets/logo-horizontal-dark.svg" alt="PaySpeak" onerror="this.style.display='none'" />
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

async function addColumnIfMissing(env, tableName, colName, alterSql) {
  const pragma = await env.FEEDBACK_DB.prepare(`PRAGMA table_info('${tableName}')`).all();
  const cols = new Set((pragma?.results || []).map((r) => String(r?.name || "").toLowerCase()));
  if (cols.has(colName.toLowerCase())) return;
  try {
    await env.FEEDBACK_DB.prepare(alterSql).run();
  } catch (err) {
    if (!String(err?.message || "").toLowerCase().includes("duplicate column")) throw err;
  }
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
      location_source TEXT NOT NULL DEFAULT 'unknown',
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
  await addColumnIfMissing(env, "merchant_daily_stats", "location_source", "ALTER TABLE merchant_daily_stats ADD COLUMN location_source TEXT NOT NULL DEFAULT 'unknown'");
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
      location_source TEXT NOT NULL DEFAULT 'unknown',
      voice_lang TEXT NOT NULL DEFAULT 'en',
      voice_pack_id TEXT NOT NULL DEFAULT '',
      plan_tier TEXT NOT NULL DEFAULT 'free',
      pass_status TEXT NOT NULL DEFAULT 'UNKNOWN',
      app_version TEXT NOT NULL DEFAULT '',
      channel TEXT NOT NULL DEFAULT 'playStore',
      first_seen_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (day_key, install_id)
    )`
  ).run();
  await addColumnIfMissing(env, "app_analytics_daily", "location_source", "ALTER TABLE app_analytics_daily ADD COLUMN location_source TEXT NOT NULL DEFAULT 'unknown'");
  await addColumnIfMissing(env, "app_analytics_daily", "voice_pack_id", "ALTER TABLE app_analytics_daily ADD COLUMN voice_pack_id TEXT NOT NULL DEFAULT ''");
  await addColumnIfMissing(env, "app_analytics_daily", "app_version_code", "ALTER TABLE app_analytics_daily ADD COLUMN app_version_code INTEGER NOT NULL DEFAULT 0");
  await addColumnIfMissing(env, "app_analytics_daily", "os_sdk", "ALTER TABLE app_analytics_daily ADD COLUMN os_sdk INTEGER NOT NULL DEFAULT 0");
  await addColumnIfMissing(env, "app_analytics_daily", "oem_bucket", "ALTER TABLE app_analytics_daily ADD COLUMN oem_bucket TEXT NOT NULL DEFAULT ''");
  appAnalyticsTableReady = true;
}

async function ensureAdHealthTable(env) {
  if (adHealthTableReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS ad_health_daily (
      day_key TEXT NOT NULL,
      stage TEXT NOT NULL,
      fail_code TEXT NOT NULL,
      net_type TEXT NOT NULL,
      app_version TEXT NOT NULL DEFAULT '',
      channel TEXT NOT NULL DEFAULT 'playStore',
      count INTEGER NOT NULL DEFAULT 0,
      updated_at INTEGER NOT NULL,
      PRIMARY KEY (day_key, stage, fail_code, net_type, app_version, channel)
    )`
  ).run();
  adHealthTableReady = true;
}

async function ensureFeedbackTables(env) {
  if (feedbackTablesReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS feedback_reports (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      fingerprint TEXT NOT NULL UNIQUE,
      report_type TEXT NOT NULL,
      sub_reason TEXT NOT NULL,
      source TEXT NOT NULL,
      source_identifier TEXT NOT NULL,
      app_name TEXT NOT NULL,
      message_text TEXT NOT NULL,
      detected_amount_paise INTEGER NOT NULL DEFAULT 0,
      expected_amount_paise INTEGER NOT NULL DEFAULT 0,
      expected_sender TEXT NOT NULL DEFAULT '',
      model_version TEXT NOT NULL DEFAULT '',
      occurrence_count INTEGER NOT NULL DEFAULT 1,
      unique_installs_json TEXT NOT NULL DEFAULT '[]',
      status TEXT NOT NULL DEFAULT 'PENDING',
      target_intent TEXT NOT NULL DEFAULT '',
      target_amount_str TEXT NOT NULL DEFAULT '',
      target_sender_str TEXT NOT NULL DEFAULT '',
      trained_model_version TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    )`
  ).run();
  await addColumnIfMissing(env, "feedback_reports", "trained_model_version", "ALTER TABLE feedback_reports ADD COLUMN trained_model_version TEXT NOT NULL DEFAULT ''");
  await addColumnIfMissing(env, "feedback_reports", "app_version", "ALTER TABLE feedback_reports ADD COLUMN app_version TEXT NOT NULL DEFAULT ''");
  await addColumnIfMissing(env, "feedback_reports", "app_version_code", "ALTER TABLE feedback_reports ADD COLUMN app_version_code INTEGER NOT NULL DEFAULT 0");
  feedbackTablesReady = true;
}

async function ensureFeedbackArchiveTable(env) {
  if (feedbackArchiveReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.prepare(
    `CREATE TABLE IF NOT EXISTS feedback_trained_archive (
      original_id INTEGER PRIMARY KEY,
      fingerprint TEXT NOT NULL UNIQUE,
      report_type TEXT NOT NULL,
      sub_reason TEXT NOT NULL,
      source TEXT NOT NULL,
      source_identifier TEXT NOT NULL,
      app_name TEXT NOT NULL,
      message_text TEXT NOT NULL,
      detected_amount_paise INTEGER NOT NULL DEFAULT 0,
      expected_amount_paise INTEGER NOT NULL DEFAULT 0,
      model_version TEXT NOT NULL DEFAULT '',
      occurrence_count INTEGER NOT NULL DEFAULT 1,
      unique_install_count INTEGER NOT NULL DEFAULT 0,
      target_intent TEXT NOT NULL DEFAULT '',
      target_amount_str TEXT NOT NULL DEFAULT '',
      target_sender_str TEXT NOT NULL DEFAULT '',
      trained_model_version TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      archived_at INTEGER NOT NULL
    )`
  ).run();
  await addColumnIfMissing(env, "feedback_trained_archive", "app_version", "ALTER TABLE feedback_trained_archive ADD COLUMN app_version TEXT NOT NULL DEFAULT ''");
  await addColumnIfMissing(env, "feedback_trained_archive", "app_version_code", "ALTER TABLE feedback_trained_archive ADD COLUMN app_version_code INTEGER NOT NULL DEFAULT 0");
  feedbackArchiveReady = true;
}

function escapeHtml(raw) {
  return String(raw == null ? "" : raw)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function istMonthKey(epochMs = Date.now()) {
  return istDayKey(epochMs).slice(0, 7);
}

function normalizeShopName(raw) {
  return String(raw || "")
    .normalize("NFC")
    .trim()
    .replace(/\s+/g, " ")
    .replace(/[\s.,!?।]+$/g, "")
    .toLowerCase();
}

function sanitizeDisplayShopName(raw) {
  return String(raw || "")
    .normalize("NFC")
    .replace(/[\u0000-\u001F\u007F]/g, " ")
    .trim()
    .replace(/\s+/g, " ")
    .slice(0, 40);
}

async function computeShopNameKey(rawName, endingId) {
  const norm = normalizeShopName(rawName);
  const full = await sha256Hex(`${norm}|${endingId}`);
  return full.slice(0, 32);
}

function renderShopEndingText(endingId, lang, name) {
  const spec = SHOP_NAME_ENDING_MAP.get(endingId) || SHOP_NAME_ENDINGS[0];
  const tpl = spec.templates[lang] || spec.templates.en;
  return tpl.replace("{name}", name);
}

function buildShopClipUrls(nameKey, langsReady, version) {
  const base = "https://payspeak-api.payspeak-in.workers.dev/models/shop-names";
  const out = {};
  for (const lang of langsReady || []) {
    if (SHOP_NAME_LANGS.includes(lang)) {
      out[lang] = `${base}/${nameKey}/${lang}.psvp?v=${encodeURIComponent(String(version || 1))}`;
    }
  }
  return out;
}

function parseJsonSafe(raw, fallback) {
  try {
    const parsed = JSON.parse(raw || "");
    return parsed == null ? fallback : parsed;
  } catch {
    return fallback;
  }
}

function decodeBase64Strict(rawB64, maxBytes) {
  const clean = String(rawB64 || "").replace(/\s+/g, "");
  if (!clean) return null;
  if (clean.length > Math.ceil((maxBytes * 4) / 3) + 16) return null;
  try {
    const bin = atob(clean);
    if (bin.length === 0 || bin.length > maxBytes) return null;
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

async function deletePronunciationNoteSafe(env, r2Key) {
  if (!r2Key || !env.OTA_BUCKET || !r2Key.startsWith("shop-name-notes/")) return;
  try {
    await env.OTA_BUCKET.delete(r2Key);
  } catch (err) {
    console.error(JSON.stringify({ event: "shop_note_delete_err", key: r2Key, err: String(err) }));
  }
}

async function ensureShopNameTables(env) {
  if (shopNameTablesReady || !env.FEEDBACK_DB) return;
  await env.FEEDBACK_DB.batch([
    env.FEEDBACK_DB.prepare(
      `CREATE TABLE IF NOT EXISTS shop_name_audio_cache (
        name_key TEXT PRIMARY KEY,
        display_name TEXT NOT NULL,
        normalized_name TEXT NOT NULL,
        ending_id TEXT NOT NULL,
        spoken_text_json TEXT NOT NULL DEFAULT '{}',
        langs_ready_json TEXT NOT NULL DEFAULT '[]',
        status TEXT NOT NULL DEFAULT 'PENDING',
        version INTEGER NOT NULL DEFAULT 1,
        use_count INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
      )`
    ),
    env.FEEDBACK_DB.prepare(
      `CREATE TABLE IF NOT EXISTS shop_name_requests (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        device_id_hash TEXT NOT NULL,
        raw_name TEXT NOT NULL,
        normalized_name TEXT NOT NULL,
        name_key TEXT NOT NULL,
        ending_id TEXT NOT NULL,
        preferred_lang TEXT NOT NULL DEFAULT 'en',
        corrected_name TEXT NOT NULL DEFAULT '',
        spoken_text_json TEXT NOT NULL DEFAULT '{}',
        pronunciation_r2_key TEXT NOT NULL DEFAULT '',
        pronunciation_mime TEXT NOT NULL DEFAULT '',
        pronunciation_bytes INTEGER NOT NULL DEFAULT 0,
        status TEXT NOT NULL DEFAULT 'PENDING',
        reject_reason TEXT NOT NULL DEFAULT '',
        month_bucket TEXT NOT NULL,
        email_notified INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL,
        reviewed_at INTEGER NOT NULL DEFAULT 0
      )`
    ),
    env.FEEDBACK_DB.prepare(
      "CREATE INDEX IF NOT EXISTS idx_shop_req_device_month ON shop_name_requests(device_id_hash, month_bucket)"
    ),
    env.FEEDBACK_DB.prepare(
      "CREATE INDEX IF NOT EXISTS idx_shop_req_status_created ON shop_name_requests(status, created_at DESC)"
    ),
    env.FEEDBACK_DB.prepare(
      "CREATE INDEX IF NOT EXISTS idx_shop_req_name_key ON shop_name_requests(name_key)"
    ),
  ]);
  shopNameTablesReady = true;
}

async function deleteOrphanPendingCacheKey(env, nameKey) {
  if (!nameKey) return;
  const cacheRow = await env.FEEDBACK_DB.prepare(
    "SELECT status FROM shop_name_audio_cache WHERE name_key = ?"
  )
    .bind(nameKey)
    .first();
  if (!cacheRow || cacheRow.status === "READY") return;
  const activeRef = await env.FEEDBACK_DB.prepare(
    `SELECT COUNT(*) AS cnt FROM shop_name_requests
     WHERE name_key = ? AND status IN ('PENDING', 'APPROVED_CACHED')`
  )
    .bind(nameKey)
    .first();
  if (Number(activeRef?.cnt || 0) === 0) {
    await env.FEEDBACK_DB.prepare(
      "DELETE FROM shop_name_audio_cache WHERE name_key = ? AND status != 'READY'"
    )
      .bind(nameKey)
      .run();
  }
}

async function removeOtherPendingRequestsForDevice(env, deviceIdHash, keepNameKey) {
  const { results } = await env.FEEDBACK_DB.prepare(
    `SELECT id, name_key, pronunciation_r2_key FROM shop_name_requests
     WHERE device_id_hash = ? AND status = 'PENDING' AND name_key != ?`
  )
    .bind(deviceIdHash, keepNameKey)
    .all();
  const rows = results || [];
  if (rows.length === 0) return 0;

  for (const row of rows) {
    if (row?.pronunciation_r2_key) {
      await deletePronunciationNoteSafe(env, row.pronunciation_r2_key);
    }
  }
  await env.FEEDBACK_DB.prepare(
    `DELETE FROM shop_name_requests
     WHERE device_id_hash = ? AND status = 'PENDING' AND name_key != ?`
  )
    .bind(deviceIdHash, keepNameKey)
    .run();

  const oldKeys = new Set(rows.map((r) => r?.name_key).filter(Boolean));
  for (const oldKey of oldKeys) {
    await deleteOrphanPendingCacheKey(env, oldKey);
  }
  return rows.length;
}

async function getApprovedShopNamesForDevice(env, deviceIdHash) {
  const { results } = await env.FEEDBACK_DB.prepare(
    `SELECT r.name_key, c.display_name, c.ending_id, c.langs_ready_json, c.version,
            MAX(r.reviewed_at) AS last_reviewed_at, MAX(r.id) AS last_id
     FROM shop_name_requests r
     INNER JOIN shop_name_audio_cache c ON c.name_key = r.name_key
     WHERE r.device_id_hash = ? AND r.status = 'APPROVED_CACHED' AND c.status = 'READY'
     GROUP BY r.name_key
     ORDER BY last_reviewed_at DESC, last_id DESC`
  )
    .bind(deviceIdHash)
    .all();
  return (results || []).map((row) => {
    const langsReady = parseJsonSafe(row.langs_ready_json, []).filter((l) => SHOP_NAME_LANGS.includes(l));
    const version = Number(row.version || 1);
    return {
      name_key: row.name_key,
      display_name: row.display_name,
      ending_id: row.ending_id,
      version,
      langs_ready: langsReady,
      clip_urls: buildShopClipUrls(row.name_key, langsReady, version),
      reviewed_at: Number(row.last_reviewed_at || 0),
    };
  }).filter((item) => item.langs_ready.length > 0);
}

async function getMonthlyShopNameUsage(env, deviceIdHash, monthBucket) {
  const row = await env.FEEDBACK_DB.prepare(
    `SELECT COUNT(*) AS cnt FROM shop_name_requests
     WHERE device_id_hash = ? AND month_bucket = ? AND status IN ('PENDING', 'APPROVED_CACHED')`
  )
    .bind(deviceIdHash, monthBucket)
    .first();
  return Number(row?.cnt || 0);
}

async function getShopNameRequestCounts(env) {
  const { results } = await env.FEEDBACK_DB.prepare(
    "SELECT status, COUNT(*) AS cnt FROM shop_name_requests GROUP BY status"
  ).all();
  const counts = { PENDING: 0, APPROVED_CACHED: 0, REJECTED: 0 };
  for (const r of results || []) {
    if (r?.status in counts) counts[r.status] = Number(r.cnt || 0);
  }
  const cacheRow = await env.FEEDBACK_DB.prepare(
    "SELECT COUNT(*) AS cnt FROM shop_name_audio_cache WHERE status = 'READY'"
  ).first();
  counts.CACHED_READY = Number(cacheRow?.cnt || 0);
  return counts;
}

async function sendShopNameAdminEmail(env, details) {
  const to = String(env.ADMIN_NOTIFY_EMAIL || "").trim();
  const from = String(env.EMAIL_FROM || "noreply@payspeak.in").trim();
  if (!env.EMAIL || typeof env.EMAIL.send !== "function" || !to) {
    console.log(JSON.stringify({ event: "shop_email_skipped", reason: !env.EMAIL ? "no_binding" : "no_recipient" }));
    return false;
  }
  const endingLabel = SHOP_NAME_ENDING_MAP.get(details.endingId)?.label || details.endingId;
  const previewText = renderShopEndingText(details.endingId, details.preferredLang, details.displayName);
  const consoleUrl = `https://payspeak.in/ps-console#shop-names`;
  const subject = `[PaySpeak] New Shop Name Request #${details.requestId}: ${details.displayName}`;
  const noteLine = details.hasVoiceNote
    ? `Voice pronunciation note: Attached (${Math.round((details.voiceNoteBytes || 0) / 1024)} KB, deleted after review)`
    : "Voice pronunciation note: None provided";
  const text = [
    "A Pro merchant submitted a new Custom Shop Name for voice generation.",
    "",
    `Request ID: #${details.requestId}`,
    `Submitted Name: ${details.displayName}`,
    `Ending Style: ${endingLabel} (${details.endingId})`,
    `Preview (${details.preferredLang}): ${previewText}`,
    `Preferred Language: ${details.preferredLang}`,
    noteLine,
    `Month Changes Left: ${details.changesLeft}/${MAX_SHOP_NAME_CHANGES_PER_MONTH}`,
    "",
    `Review & generate all 7 voices: ${consoleUrl}`,
    `CLI shortcut: python3 tools/voicepack/generate_shop_name.py --request-id ${details.requestId}`,
  ].join("\n");
  const html = `
    <div style="font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; color: #132224; line-height: 1.5; max-width: 560px; margin: 0 auto; padding: 20px;">
      <div style="background: #0E4E53; color: #F5FAF8; padding: 16px 20px; border-radius: 12px 12px 0 0;">
        <div style="font-size: 12px; opacity: 0.85; font-weight: 700;">PaySpeak Soundbox Console</div>
        <h2 style="margin: 6px 0 0; font-size: 19px;">New Custom Shop Name #${escapeHtml(details.requestId)}</h2>
      </div>
      <div style="border: 1px solid #D3E0DE; border-top: none; padding: 18px 20px; border-radius: 0 0 12px 12px; background: #FFFFFF;">
        <p style="margin: 0 0 10px;"><strong>Submitted Name:</strong> ${escapeHtml(details.displayName)}</p>
        <p style="margin: 0 0 10px;"><strong>Ending Style:</strong> ${escapeHtml(endingLabel)} (<code>${escapeHtml(details.endingId)}</code>)</p>
        <p style="margin: 0 0 10px;"><strong>Preview (${escapeHtml(details.preferredLang)}):</strong> &ldquo;${escapeHtml(previewText)}&rdquo;</p>
        <p style="margin: 0 0 14px;"><strong>${escapeHtml(noteLine)}</strong></p>
        <p style="margin: 0 0 14px;"><a href="${consoleUrl}" style="display: inline-block; background: #FE6C30; color: #1C1007; font-weight: 700; text-decoration: none; padding: 10px 18px; border-radius: 8px;">Open Shop Names Queue</a></p>
        <pre style="background: #F4F7F5; border: 1px solid #D3E0DE; padding: 10px 12px; border-radius: 8px; font-size: 12px; overflow-x: auto;">python3 tools/voicepack/generate_shop_name.py --request-id ${escapeHtml(details.requestId)}</pre>
      </div>
    </div>`;
  try {
    await env.EMAIL.send({
      from,
      to,
      subject,
      text,
      html,
    });
    console.log(JSON.stringify({ event: "shop_email_sent", request_id: details.requestId }));
    return true;
  } catch (err) {
    console.error(JSON.stringify({
      event: "shop_email_error",
      request_id: details.requestId,
      code: err?.code || "",
      err: err instanceof Error ? err.message : String(err),
    }));
    return false;
  }
}

async function handleShopNameSubmit(request, env) {
  if (!env.FEEDBACK_DB) return Response.json({ error: "Database unavailable" }, { status: 503 });
  const rl = await checkRateLimit(request, env, "shop_name_submit", 15, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json(
      { error: "Too many submissions. Please try again later." },
      { status: 429, headers: { "Retry-After": String(rl.retryAfterSec || 120) } }
    );
  }
  await ensureShopNameTables(env);

  let body;
  try {
    const raw = await request.text();
    if (raw.length > 420_000) {
      return Response.json({ error: "Payload too large" }, { status: 413 });
    }
    body = JSON.parse(raw);
  } catch {
    return Response.json({ error: "Invalid JSON" }, { status: 400 });
  }

  const deviceIdHash = String(body?.device_id_hash || "").trim();
  const displayName = sanitizeDisplayShopName(body?.raw_name);
  const endingId = String(body?.ending_id || "SHOP_VISIT").trim().toUpperCase();
  const preferredLang = SHOP_NAME_LANGS.includes(String(body?.preferred_lang || "en").toLowerCase())
    ? String(body.preferred_lang).toLowerCase()
    : "en";

  if (!DEVICE_HASH_RE.test(deviceIdHash)) {
    return Response.json({ error: "Invalid device identifier" }, { status: 400 });
  }
  if (displayName.length < 2) {
    return Response.json({ error: "Please enter a name with at least 2 characters" }, { status: 400 });
  }
  if (!SHOP_NAME_ENDING_MAP.has(endingId)) {
    return Response.json({ error: "Invalid ending style" }, { status: 400 });
  }

  const normName = normalizeShopName(displayName);
  if (normName.length < 2) {
    return Response.json({ error: "Please enter a valid business or personal name" }, { status: 400 });
  }
  const nameKey = await computeShopNameKey(displayName, endingId);
  const now = Date.now();
  const monthBucket = istMonthKey(now);

  // Check if same device already has an active pending request (this month) or approved request (any month)
  const existingSamePending = await env.FEEDBACK_DB.prepare(
    `SELECT id, status, pronunciation_r2_key FROM shop_name_requests
     WHERE device_id_hash = ? AND name_key = ? AND status = 'PENDING'
     ORDER BY id DESC LIMIT 1`
  )
    .bind(deviceIdHash, nameKey)
    .first();
  const existingSameApproved = await env.FEEDBACK_DB.prepare(
    `SELECT id, status FROM shop_name_requests
     WHERE device_id_hash = ? AND name_key = ? AND status = 'APPROVED_CACHED'
     ORDER BY id DESC LIMIT 1`
  )
    .bind(deviceIdHash, nameKey)
    .first();
  const existingSame = existingSameApproved || existingSamePending;

  const [usedThisMonth, otherPendingSameMonthRow] = await Promise.all([
    getMonthlyShopNameUsage(env, deviceIdHash, monthBucket),
    env.FEEDBACK_DB.prepare(
      `SELECT COUNT(*) AS cnt FROM shop_name_requests
       WHERE device_id_hash = ? AND month_bucket = ? AND status = 'PENDING' AND name_key != ?`
    )
      .bind(deviceIdHash, monthBucket, nameKey)
      .first(),
  ]);
  const otherPendingSameMonth = Number(otherPendingSameMonthRow?.cnt || 0);
  const effectiveUsedBeforeSubmit = Math.max(0, usedThisMonth - otherPendingSameMonth);

  // 1. Reuse existing READY audio cache instantaneously (zero email, zero Sarvam credits)
  const cached = await env.FEEDBACK_DB.prepare(
    "SELECT name_key, display_name, ending_id, langs_ready_json, status, version, use_count FROM shop_name_audio_cache WHERE name_key = ?"
  )
    .bind(nameKey)
    .first();

  if (cached && cached.status === "READY") {
    const langsReady = parseJsonSafe(cached.langs_ready_json, []).filter((l) => SHOP_NAME_LANGS.includes(l));
    if (langsReady.length > 0) {
      if (!existingSame && effectiveUsedBeforeSubmit >= MAX_SHOP_NAME_CHANGES_PER_MONTH) {
        return Response.json(
          {
            error: "monthly_limit_reached",
            changes_left: 0,
            changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
          },
          { status: 429 }
        );
      }
      // Replace any older PENDING request for this device (never deletes APPROVED_CACHED rows)
      const replacedPendingCount = await removeOtherPendingRequestsForDevice(env, deviceIdHash, nameKey);

      let reqId = existingSame?.id || 0;
      if (!existingSame) {
        const ins = await env.FEEDBACK_DB.prepare(
          `INSERT INTO shop_name_requests (
             device_id_hash, raw_name, normalized_name, name_key, ending_id, preferred_lang,
             corrected_name, status, month_bucket, email_notified, created_at, reviewed_at
           ) VALUES (?, ?, ?, ?, ?, ?, ?, 'APPROVED_CACHED', ?, 0, ?, ?)`
        )
          .bind(deviceIdHash, displayName, normName, nameKey, endingId, preferredLang, cached.display_name || displayName, monthBucket, now, now)
          .run();
        reqId = Number(ins?.meta?.last_row_id || 0);
      } else if (existingSame.status === "PENDING") {
        if (existingSame.pronunciation_r2_key) await deletePronunciationNoteSafe(env, existingSame.pronunciation_r2_key);
        await env.FEEDBACK_DB.prepare(
          `UPDATE shop_name_requests
           SET status = 'APPROVED_CACHED', corrected_name = ?, pronunciation_r2_key = '', pronunciation_mime = '', pronunciation_bytes = 0, reviewed_at = ?
           WHERE id = ?`
        )
          .bind(cached.display_name || displayName, now, existingSame.id)
          .run();
      }
      await env.FEEDBACK_DB.prepare(
        "UPDATE shop_name_audio_cache SET use_count = use_count + 1, updated_at = ? WHERE name_key = ?"
      )
        .bind(now, nameKey)
        .run();
      const [usedAfter, approvedNames] = await Promise.all([
        getMonthlyShopNameUsage(env, deviceIdHash, monthBucket),
        getApprovedShopNamesForDevice(env, deviceIdHash),
      ]);
      const changesLeft = Math.max(0, MAX_SHOP_NAME_CHANGES_PER_MONTH - usedAfter);
      return Response.json({
        ok: true,
        request_id: reqId,
        status: "APPROVED_CACHED",
        cache_hit: true,
        name_key: nameKey,
        ending_id: endingId,
        display_name: cached.display_name || displayName,
        langs_ready: langsReady,
        version: Number(cached.version || 1),
        clip_urls: buildShopClipUrls(nameKey, langsReady, Number(cached.version || 1)),
        approved_names: approvedNames,
        replaced_pending_count: replacedPendingCount,
        changes_left: changesLeft,
        changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
      });
    }
  }

  // 2. Enforce 3 changes/month for new pending submissions (replacing a pending request reuses its slot)
  if (!existingSame && effectiveUsedBeforeSubmit >= MAX_SHOP_NAME_CHANGES_PER_MONTH) {
    return Response.json(
      {
        error: "monthly_limit_reached",
        changes_left: 0,
        changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
      },
      { status: 429 }
    );
  }

  // 3. Validate optional pronunciation voice note (<= 256 KB, deleted right after admin review)
  let audioBytes = null;
  let audioMime = "";
  let audioExt = "";
  if (body?.pronunciation_audio_b64) {
    const reqMime = String(body?.pronunciation_mime || "audio/mp4").split(";")[0].trim().toLowerCase();
    const mappedExt = ALLOWED_PRONUNCIATION_MIMES.get(reqMime);
    if (!mappedExt) {
      return Response.json({ error: "Unsupported audio format" }, { status: 400 });
    }
    const decoded = decodeBase64Strict(body.pronunciation_audio_b64, MAX_PRONUNCIATION_AUDIO_BYTES);
    if (!decoded) {
      return Response.json({ error: "Voice note is invalid or too large (max 256 KB)" }, { status: 400 });
    }
    audioBytes = decoded;
    audioMime = reqMime;
    audioExt = mappedExt;
  }

  // Remove any previous PENDING request for this device BEFORE inserting the replacement.
  // APPROVED_CACHED rows and READY cache entries are NEVER deleted.
  const replacedPendingCount = await removeOtherPendingRequestsForDevice(env, deviceIdHash, nameKey);

  const defaultSpoken = {};
  for (const lang of SHOP_NAME_LANGS) {
    defaultSpoken[lang] = renderShopEndingText(endingId, lang, displayName);
  }
  const spokenJson = JSON.stringify(defaultSpoken);

  let requestId = existingSame?.id || 0;
  if (existingSame && existingSame.status === "PENDING") {
    await env.FEEDBACK_DB.prepare(
      "UPDATE shop_name_requests SET raw_name = ?, preferred_lang = ?, created_at = ? WHERE id = ?"
    )
      .bind(displayName, preferredLang, now, existingSame.id)
      .run();
  } else if (existingSame && existingSame.status === "APPROVED_CACHED") {
    // Already approved for this device — never downgrade or create a duplicate pending row
    const [usedNow, approvedNames] = await Promise.all([
      getMonthlyShopNameUsage(env, deviceIdHash, monthBucket),
      getApprovedShopNamesForDevice(env, deviceIdHash),
    ]);
    const match = approvedNames.find((a) => a.name_key === nameKey);
    if (match) {
      return Response.json({
        ok: true,
        request_id: Number(existingSame.id),
        status: "APPROVED_CACHED",
        cache_hit: true,
        name_key: match.name_key,
        ending_id: match.ending_id,
        display_name: match.display_name,
        langs_ready: match.langs_ready,
        version: match.version,
        clip_urls: match.clip_urls,
        approved_names: approvedNames,
        replaced_pending_count: replacedPendingCount,
        changes_left: Math.max(0, MAX_SHOP_NAME_CHANGES_PER_MONTH - usedNow),
        changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
      });
    }
  } else {
    const ins = await env.FEEDBACK_DB.prepare(
      `INSERT INTO shop_name_requests (
         device_id_hash, raw_name, normalized_name, name_key, ending_id, preferred_lang,
         corrected_name, spoken_text_json, status, month_bucket, email_notified, created_at, reviewed_at
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 0, ?, 0)`
    )
      .bind(deviceIdHash, displayName, normName, nameKey, endingId, preferredLang, displayName, spokenJson, monthBucket, now)
      .run();
    requestId = Number(ins?.meta?.last_row_id || 0);
  }

  await env.FEEDBACK_DB.prepare(
    `INSERT OR IGNORE INTO shop_name_audio_cache (
       name_key, display_name, normalized_name, ending_id, spoken_text_json,
       langs_ready_json, status, version, use_count, created_at, updated_at
     ) VALUES (?, ?, ?, ?, ?, '[]', 'PENDING', 1, 0, ?, ?)`
  )
    .bind(nameKey, displayName, normName, endingId, spokenJson, now, now)
    .run();

  let r2NoteKey = "";
  if (audioBytes && env.OTA_BUCKET && requestId > 0) {
    r2NoteKey = `shop-name-notes/req_${requestId}.${audioExt}`;
    await env.OTA_BUCKET.put(r2NoteKey, audioBytes, {
      httpMetadata: { contentType: audioMime },
    });
    await env.FEEDBACK_DB.prepare(
      "UPDATE shop_name_requests SET pronunciation_r2_key = ?, pronunciation_mime = ?, pronunciation_bytes = ? WHERE id = ?"
    )
      .bind(r2NoteKey, audioMime, audioBytes.length, requestId)
      .run();
  }

  const [usedAfter, approvedNames] = await Promise.all([
    getMonthlyShopNameUsage(env, deviceIdHash, monthBucket),
    getApprovedShopNamesForDevice(env, deviceIdHash),
  ]);
  const changesLeft = Math.max(0, MAX_SHOP_NAME_CHANGES_PER_MONTH - usedAfter);

  const emailSent = await sendShopNameAdminEmail(env, {
    requestId,
    displayName,
    endingId,
    preferredLang,
    hasVoiceNote: Boolean(r2NoteKey),
    voiceNoteBytes: audioBytes ? audioBytes.length : 0,
    changesLeft,
  });
  if (emailSent && requestId > 0) {
    await env.FEEDBACK_DB.prepare("UPDATE shop_name_requests SET email_notified = 1 WHERE id = ?")
      .bind(requestId)
      .run();
  }

  return Response.json({
    ok: true,
    request_id: requestId,
    status: "PENDING",
    cache_hit: false,
    name_key: nameKey,
    ending_id: endingId,
    display_name: displayName,
    approved_names: approvedNames,
    replaced_pending_count: replacedPendingCount,
    changes_left: changesLeft,
    changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
    email_notified: emailSent,
  });
}

async function handleShopNameStatus(request, env, url) {
  if (!env.FEEDBACK_DB) return Response.json({ error: "Database unavailable" }, { status: 503 });
  const rl = await checkRateLimit(request, env, "shop_name_status", 60, 60 * 60 * 1000);
  if (!rl.allowed) {
    return Response.json({ error: "Rate limit exceeded" }, { status: 429 });
  }
  await ensureShopNameTables(env);
  const deviceIdHash = String(url.searchParams.get("device_id_hash") || "").trim();
  if (!DEVICE_HASH_RE.test(deviceIdHash)) {
    return Response.json({ error: "Invalid device identifier" }, { status: 400 });
  }
  const monthBucket = istMonthKey(Date.now());
  const [usedThisMonth, latest, approvedNames] = await Promise.all([
    getMonthlyShopNameUsage(env, deviceIdHash, monthBucket),
    env.FEEDBACK_DB.prepare(
      `SELECT id, raw_name, corrected_name, name_key, ending_id, preferred_lang, status, reject_reason, created_at, reviewed_at
       FROM shop_name_requests
       WHERE device_id_hash = ?
       ORDER BY id DESC LIMIT 1`
    )
      .bind(deviceIdHash)
      .first(),
    getApprovedShopNamesForDevice(env, deviceIdHash),
  ]);
  const changesLeft = Math.max(0, MAX_SHOP_NAME_CHANGES_PER_MONTH - usedThisMonth);

  if (!latest) {
    return Response.json(
      {
        ok: true,
        status: "NONE",
        approved_names: approvedNames,
        changes_left: changesLeft,
        changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
      },
      { headers: { "Cache-Control": "no-store" } }
    );
  }

  let langsReady = [];
  let version = 1;
  let displayName = latest.corrected_name || latest.raw_name;
  let status = latest.status;
  if (latest.name_key) {
    const cache = await env.FEEDBACK_DB.prepare(
      "SELECT display_name, langs_ready_json, status, version FROM shop_name_audio_cache WHERE name_key = ?"
    )
      .bind(latest.name_key)
      .first();
    if (cache) {
      version = Number(cache.version || 1);
      langsReady = parseJsonSafe(cache.langs_ready_json, []).filter((l) => SHOP_NAME_LANGS.includes(l));
      if (cache.display_name) displayName = cache.display_name;
      if (status === "PENDING" && cache.status === "READY" && langsReady.length > 0) {
        status = "APPROVED_CACHED";
      }
    }
  }

  return Response.json(
    {
      ok: true,
      request_id: Number(latest.id),
      status,
      name_key: latest.name_key,
      ending_id: latest.ending_id,
      display_name: displayName,
      preferred_lang: latest.preferred_lang,
      langs_ready: langsReady,
      version,
      clip_urls: status === "APPROVED_CACHED" ? buildShopClipUrls(latest.name_key, langsReady, version) : {},
      approved_names: approvedNames,
      reject_reason: latest.reject_reason || "",
      changes_left: changesLeft,
      changes_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH,
      created_at: Number(latest.created_at || 0),
      reviewed_at: Number(latest.reviewed_at || 0),
    },
    { headers: { "Cache-Control": "no-store" } }
  );
}

async function purgeExpiredData(env) {
  if (!env.FEEDBACK_DB) return { purged: false };
  await Promise.all([
    ensureActionCountsTable(env),
    ensureAppAnalyticsTable(env),
    ensureMerchantStatsTable(env),
    ensureAdHealthTable(env),
    ensureFeedbackTables(env),
    ensureProLeaseTable(env),
    ensureRateLimitTable(env),
    ensurePairCodeTable(env),
    ensureShopNameTables(env),
  ]);
  const nowMs = Date.now();
  const cutoffDay = istDayKey(nowMs - DATA_RETENTION_DAYS * 86400 * 1000);
  const cutoffMs = nowMs - DATA_RETENTION_DAYS * 86400 * 1000;
  const results = await env.FEEDBACK_DB.batch([
    env.FEEDBACK_DB.prepare("DELETE FROM app_action_counts_daily WHERE day_key < ?").bind(cutoffDay),
    env.FEEDBACK_DB.prepare("DELETE FROM app_analytics_daily WHERE day_key < ?").bind(cutoffDay),
    env.FEEDBACK_DB.prepare("DELETE FROM merchant_daily_stats WHERE day_key < ?").bind(cutoffDay),
    env.FEEDBACK_DB.prepare("DELETE FROM ad_health_daily WHERE day_key < ?").bind(cutoffDay),
    env.FEEDBACK_DB.prepare("DELETE FROM feedback_reports WHERE updated_at < ? AND status IN ('PENDING', 'REJECTED')").bind(cutoffMs),
    env.FEEDBACK_DB.prepare("DELETE FROM pro_device_leases WHERE updated_at < ?").bind(cutoffMs),
    env.FEEDBACK_DB.prepare("DELETE FROM api_rate_limits WHERE window_start < ?").bind(nowMs - 2 * 60 * 60 * 1000),
    env.FEEDBACK_DB.prepare("DELETE FROM shop_pair_codes WHERE expires_at < ?").bind(nowMs),
    env.FEEDBACK_DB.prepare("DELETE FROM shop_name_requests WHERE status = 'REJECTED' AND reviewed_at > 0 AND reviewed_at < ?").bind(cutoffMs),
  ]);
  return { purged: true, cutoff_day: cutoffDay, changes: results.map((r) => r?.meta?.changes || 0) };
}

async function getFeedbackStatusCounts(env) {
  await Promise.all([ensureFeedbackTables(env), ensureFeedbackArchiveTable(env)]);
  const [activeRes, archRow] = await Promise.all([
    env.FEEDBACK_DB.prepare("SELECT status, COUNT(*) AS cnt FROM feedback_reports GROUP BY status").all(),
    env.FEEDBACK_DB.prepare("SELECT COUNT(*) AS cnt FROM feedback_trained_archive").first(),
  ]);
  const counts = { PENDING: 0, APPROVED: 0, REJECTED: 0, TRAINED: 0, TRAINED_AND_PUBLISHED: 0, ARCHIVED: Number(archRow?.cnt || 0) };
  for (const r of activeRes?.results || []) {
    counts[String(r.status || "UNKNOWN")] = Number(r.cnt || 0);
  }
  return counts;
}

async function handleAdminPrivacyInventory(env) {
  await Promise.all([
    ensureRateLimitTable(env),
    ensurePairCodeTable(env),
    ensureProLeaseTable(env),
    ensureMerchantStatsTable(env),
    ensureAppAnalyticsTable(env),
    ensureActionCountsTable(env),
    ensureAdHealthTable(env),
    ensureFeedbackTables(env),
    ensureFeedbackArchiveTable(env),
    ensureShopNameTables(env),
  ]);
  const safeStat = async (sql) => {
    try {
      return (await env.FEEDBACK_DB.prepare(sql).first()) || { cnt: 0, oldest: null };
    } catch {
      return { cnt: 0, oldest: null };
    }
  };
  const [rl, pair, lease, merch, ops, act, adh, fb, fba, snr, snc] = await Promise.all([
    safeStat("SELECT COUNT(*) AS cnt, MIN(window_start) AS oldest FROM api_rate_limits"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(expires_at) AS oldest FROM shop_pair_codes"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(updated_at) AS oldest FROM pro_device_leases"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(day_key) AS oldest FROM merchant_daily_stats"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(day_key) AS oldest FROM app_analytics_daily"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(day_key) AS oldest FROM app_action_counts_daily"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(day_key) AS oldest FROM ad_health_daily"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(created_at) AS oldest FROM feedback_reports"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(archived_at) AS oldest FROM feedback_trained_archive"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(created_at) AS oldest FROM shop_name_requests"),
    safeStat("SELECT COUNT(*) AS cnt, MIN(created_at) AS oldest FROM shop_name_audio_cache"),
  ]);
  const fmtOld = (v) => (v == null ? "—" : typeof v === "number" ? new Date(v).toISOString().slice(0, 10) : String(v));
  return {
    ok: true,
    generated_at: Date.now(),
    cron_schedule: "Daily 09:00 IST (03:30 UTC)",
    tables: [
      { name: "app_analytics_daily", mode: "Always-on (minimal)", retention_days: 90, rows: Number(ops.cnt || 0), oldest: fmtOld(ops.oldest), fields: "day_key, hashed install_id, app_opens, ad_impressions, ad_rewards, ad_load_failed, ad_network splits, user pincode (never IP), city/region (location_source), voice_lang, voice_pack_id, plan_tier, pass_status, app_version, app_version_code, os_sdk, oem_bucket, channel", pii_note: "Zero AD_ID, zero IP pincode, zero raw SMS, zero phone/GPS. Play Test Lab bots skipped." },
      { name: "ad_health_daily", mode: "Always-on (aggregate)", retention_days: 90, rows: Number(adh.cnt || 0), oldest: fmtOld(adh.oldest), fields: "day_key, stage (preload/on_demand/show/timeout/sync_throw), fail_code, net_type, app_version, channel, count", pii_note: "Zero install_id, zero IP, zero location." },
      { name: "merchant_daily_stats", mode: "Opt-in only", retention_days: 90, rows: Number(merch.cnt || 0), oldest: fmtOld(merch.oldest), fields: "day_key, hashed install_id, daily credit/debit totals & counts, user pincode (never IP), city/region (location_source), voice_lang, plan_tier", pii_note: "Strictly gated on Improve detection toggle; zero individual transactions or sender names." },
      { name: "app_action_counts_daily", mode: "Opt-in only", retention_days: 90, rows: Number(act.cnt || 0), oldest: fmtOld(act.oldest), fields: "day_key, allowlisted event_name, dim_key, app_version, channel, voice_lang, plan_tier, os_sdk, oem_bucket, count", pii_note: "Zero install_id, zero location, purged locally immediately on opt-out." },
      { name: "feedback_reports", mode: "Opt-in / Manual", retention_days: 90, rows: Number(fb.cnt || 0), oldest: fmtOld(fb.oldest), fields: "fingerprint, report_type, sub_reason, source, scrubbed_text, status, target_intent/amount/sender, app_version, app_version_code, occurrence_count, hashed unique_installs (cap 50 on new rows)", pii_note: "Device-scrubbed before upload; PENDING/REJECTED purge after 90d (APPROVED retained for training). Trained rows move to feedback_trained_archive." },
      { name: "feedback_trained_archive", mode: "Log-only (trained)", retention_days: 0, rows: Number(fba.cnt || 0), oldest: fmtOld(fba.oldest), fields: "original_id, fingerprint, report_type, scrubbed_text, target_intent/amount/sender, occurrence_count, unique_install_count, trained_model_version, archived_at", pii_note: "ONLY trained rows move here; raw install_id UUID list stripped (count only)." },
      { name: "shop_name_requests", mode: "Pro feature (user-initiated)", retention_days: 90, rows: Number(snr.cnt || 0), oldest: fmtOld(snr.oldest), fields: "hashed device_id_hash, raw/corrected name, name_key, ending_id, preferred_lang, status, month_bucket, optional temp voice note key (max 256 KB)", pii_note: "Optional 6s pronunciation voice note stored privately in R2 (blocked from public /models/) and DELETED immediately upon approve/reject. REJECTED rows purge after 90d." },
      { name: "shop_name_audio_cache", mode: "Shared audio library", retention_days: 0, rows: Number(snc.cnt || 0), oldest: fmtOld(snc.oldest), fields: "name_key, display_name, ending_id, spoken_text_json, langs_ready_json, status, version, use_count", pii_note: "Zero user or device identifiers; reusable across merchants." },
      { name: "pro_device_leases", mode: "Pro billing only", retention_days: 90, rows: Number(lease.cnt || 0), oldest: fmtOld(lease.oldest), fields: "SHA-256 purchase token_hash, anonymous random install_id UUID, generic device_hint, plan_id, subscription_state, expiry_time_ms, is_test_purchase, verified_at", pii_note: "Never stores raw purchase token, email, card, or UPI ID." },
      { name: "api_rate_limits", mode: "Ephemeral security", retention_days: 0, rows: Number(rl.cnt || 0), oldest: fmtOld(rl.oldest), fields: "scope + daily-salted SHA-256(IP), window_start, count", pii_note: "Raw IP never stored; expires after 2 hours." },
      { name: "shop_pair_codes", mode: "Ephemeral relay", retention_days: 0, rows: Number(pair.cnt || 0), oldest: fmtOld(pair.oldest), fields: "6-digit code, shop_id, expires_at", pii_note: "Single-use; expires after 10 minutes." },
    ],
  };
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

function sanitizeAppVersion(raw) {
  return String(raw || "").trim().replace(/[^A-Za-z0-9._-]/g, "").slice(0, 24);
}

function parseVersionCode(raw) {
  const n = Number.parseInt(String(raw ?? 0), 10);
  if (!Number.isFinite(n) || n <= 0) return 0;
  return Math.min(1000000, n);
}

function parseSemverParts(ver) {
  const clean = String(ver || "").replace(/^v/i, "").split("-")[0];
  const m = clean.match(/^(\d+)(?:\.(\d+))?(?:\.(\d+))?/);
  if (!m) return null;
  return [Number(m[1] || 0), Number(m[2] || 0), Number(m[3] || 0)];
}

function compareVersionStringsDesc(a, b) {
  const pa = parseSemverParts(a);
  const pb = parseSemverParts(b);
  if (pa && pb) {
    for (let i = 0; i < 3; i++) {
      if (pa[i] !== pb[i]) return pb[i] - pa[i];
    }
  } else if (pa) {
    return -1;
  } else if (pb) {
    return 1;
  }
  return String(b || "").localeCompare(String(a || ""));
}

function makeVersionKey(appVersion, versionCode) {
  const v = sanitizeAppVersion(appVersion) || "unknown";
  const c = parseVersionCode(versionCode);
  return c > 0 ? `${v}#${c}` : `${v}#0`;
}

function makeVersionLabel(appVersion, versionCode) {
  const v = sanitizeAppVersion(appVersion);
  const c = parseVersionCode(versionCode);
  if (!v && c <= 0) return "Unknown";
  if (c > 0) return `${v || "Build"} (Build ${c})`;
  return `${v || "Unknown"}`;
}

async function handleAdminAnalyticsActions(env, days) {
  await ensureActionCountsTable(env);
  await purgeExpiredActionCounts(env);
  const cutoff = istDayKey(Date.now() - Math.max(0, days - 1) * 86400 * 1000);

  const [byEventRes, byEventDimRes, byLangRes, byOemRes, byDayRes, byVerRes] = await Promise.all([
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
    env.FEEDBACK_DB.prepare(
      `SELECT COALESCE(NULLIF(app_version, ''), 'unknown') AS app_version,
              SUM(CASE WHEN event_name = 'alert_spoken' THEN count ELSE 0 END) AS spoken,
              SUM(CASE WHEN event_name = 'alert_dropped' THEN count ELSE 0 END) AS dropped,
              SUM(CASE WHEN event_name = 'nls_disconnected' THEN count ELSE 0 END) AS nls_disc,
              SUM(count) AS total_events
       FROM app_action_counts_daily
       WHERE day_key >= ?
       GROUP BY app_version
       ORDER BY total_events DESC
       LIMIT 30`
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
    by_version: (byVerRes.results || []).map((r) => ({
      app_version: String(r.app_version || "unknown"),
      spoken: Number(r.spoken || 0),
      dropped: Number(r.dropped || 0),
      nls_disc: Number(r.nls_disc || 0),
      total_events: Number(r.total_events || 0),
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
  const minDay = istDayKey(Date.now() - 95 * 86400 * 1000);
  const maxDay = istDayKey(Date.now() + 86400 * 1000);
  if (!isValidCalendarDateKey(dayKey) || dayKey < minDay || dayKey > maxDay || installId.length < 8 || !VALID_ANALYTICS_EVENTS.has(eventType)) {
    return Response.json({ error: "Invalid analytics event payload" }, { status: 400 });
  }

  const cf = request.cf || {};
  const rawPin = String(body?.pincode || "").replace(/\D/g, "").slice(0, 10);
  const rawUserCity = normalizeCityName(body?.city || "");
  const cfCity = normalizeCityName(cf.city || "");
  const pincode = rawPin; // NEVER store IP-derived cf.postalCode as pincode
  const city = rawUserCity || cfCity;
  const region = String(cf.region || "").trim().slice(0, 48);
  const country = String(cf.country || "IN").trim().slice(0, 8);
  // Only mark city provenance 'user' when the user actually supplied a city name!
  const locationSource = rawUserCity ? "user" : (cfCity || region ? "ip" : "none");
  const voiceLang = String(body?.voice_lang || "en").trim().toLowerCase().slice(0, 8);
  const voicePackId = String(body?.voice_pack_id || "").trim().replace(/[^A-Za-z0-9._-]/g, "").slice(0, 40);
  const planTier = body?.plan_tier === "pro" ? "pro" : "free";
  const passStatus = String(body?.pass_status || "UNKNOWN").trim().toUpperCase().slice(0, 28);
  const appVersion = sanitizeAppVersion(body?.app_version || "");
  const appVersionCode = parseVersionCode(body?.app_version_code ?? body?.version_code ?? 0);
  const rawSdk = Number.parseInt(String(body?.os_sdk ?? 0), 10);
  const osSdk = Number.isFinite(rawSdk) && rawSdk >= 21 && rawSdk <= 99 ? rawSdk : 0;
  const rawOem = String(body?.oem_bucket || "").trim().toLowerCase();
  const oemBucket = rawOem ? (ACTION_OEM_BUCKETS.has(rawOem) ? rawOem : "other") : "";
  const channel = body?.channel === "directApk" ? "directApk" : "playStore";
  const adNet = String(body?.ad_network || "").trim().toLowerCase();
  const rawStage = String(body?.fail_stage || "").trim().toLowerCase();
  const failStage = VALID_AD_STAGES.has(rawStage) ? rawStage : "";
  const failCode = String(body?.fail_code || "").trim().toLowerCase().replace(/[^a-z0-9_]/g, "").slice(0, 24);
  const rawNet = String(body?.net_type || "").trim().toLowerCase();
  const netType = VALID_NET_TYPES.has(rawNet) ? rawNet : "other";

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
      pincode, city, region, country, location_source, voice_lang, voice_pack_id, plan_tier, pass_status,
      app_version, app_version_code, os_sdk, oem_bucket, channel, first_seen_at, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(day_key, install_id) DO UPDATE SET
      app_opens = app_analytics_daily.app_opens + excluded.app_opens,
      ad_impressions = app_analytics_daily.ad_impressions + excluded.ad_impressions,
      ad_rewards_earned = app_analytics_daily.ad_rewards_earned + excluded.ad_rewards_earned,
      ad_load_failed = app_analytics_daily.ad_load_failed + excluded.ad_load_failed,
      admob_impressions = app_analytics_daily.admob_impressions + excluded.admob_impressions,
      inmobi_impressions = app_analytics_daily.inmobi_impressions + excluded.inmobi_impressions,
      other_ad_impressions = app_analytics_daily.other_ad_impressions + excluded.other_ad_impressions,
      pincode = CASE
        WHEN excluded.pincode != '' THEN excluded.pincode
        ELSE app_analytics_daily.pincode
      END,
      city = CASE
        WHEN excluded.location_source = 'user' AND excluded.city != '' THEN excluded.city
        WHEN app_analytics_daily.location_source != 'user' AND excluded.city != '' THEN excluded.city
        ELSE app_analytics_daily.city
      END,
      region = CASE WHEN excluded.region != '' THEN excluded.region ELSE app_analytics_daily.region END,
      country = CASE WHEN excluded.country != '' THEN excluded.country ELSE app_analytics_daily.country END,
      location_source = CASE
        WHEN excluded.location_source = 'user' THEN 'user'
        WHEN app_analytics_daily.location_source = 'user' THEN 'user'
        WHEN excluded.location_source = 'ip' THEN 'ip'
        ELSE app_analytics_daily.location_source
      END,
      voice_lang = excluded.voice_lang,
      voice_pack_id = CASE WHEN excluded.voice_pack_id != '' THEN excluded.voice_pack_id ELSE app_analytics_daily.voice_pack_id END,
      plan_tier = excluded.plan_tier,
      pass_status = excluded.pass_status,
      app_version = CASE
        WHEN excluded.app_version_code > 0 AND excluded.app_version_code >= app_analytics_daily.app_version_code AND excluded.app_version != '' THEN excluded.app_version
        WHEN app_analytics_daily.app_version_code = 0 AND excluded.app_version != '' THEN excluded.app_version
        ELSE app_analytics_daily.app_version
      END,
      app_version_code = MAX(app_analytics_daily.app_version_code, excluded.app_version_code),
      os_sdk = CASE WHEN excluded.os_sdk > 0 THEN excluded.os_sdk ELSE app_analytics_daily.os_sdk END,
      oem_bucket = CASE WHEN excluded.oem_bucket != '' THEN excluded.oem_bucket ELSE app_analytics_daily.oem_bucket END,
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
      locationSource,
      voiceLang,
      voicePackId,
      planTier,
      passStatus,
      appVersion,
      appVersionCode,
      osSdk,
      oemBucket,
      channel,
      now,
      now
    )
    .run();

  if (eventType === "AD_LOAD_FAIL" && (failStage || failCode)) {
    await ensureAdHealthTable(env);
    await env.FEEDBACK_DB.prepare(
      `INSERT INTO ad_health_daily (day_key, stage, fail_code, net_type, app_version, channel, count, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, 1, ?)
       ON CONFLICT(day_key, stage, fail_code, net_type, app_version, channel)
       DO UPDATE SET count = ad_health_daily.count + 1, updated_at = excluded.updated_at`
    )
      .bind(dayKey, failStage || "preload", failCode || "unknown", netType, appVersion, channel, now)
      .run();
  }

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
  const minDay = istDayKey(Date.now() - 95 * 86400 * 1000);
  const maxDay = istDayKey(Date.now() + 86400 * 1000);
  if (!isValidCalendarDateKey(dayKey) || dayKey < minDay || dayKey > maxDay || installId.length < 8) {
    return Response.json({ error: "Invalid day_key or install_id" }, { status: 400 });
  }
  const cf = request.cf || {};
  const rawPin = String(body?.pincode || "").replace(/\D/g, "").slice(0, 10);
  const rawUserCity = normalizeCityName(body?.city || "");
  const cfCity = normalizeCityName(cf.city || "");
  const pincode = rawPin; // NEVER store IP-derived cf.postalCode as pincode
  const city = rawUserCity || cfCity;
  const region = String(cf.region || "").trim().slice(0, 48);
  const country = String(cf.country || "IN").trim().slice(0, 8);
  // Only mark city provenance 'user' when the user actually supplied a city name!
  const locationSource = rawUserCity ? "user" : (cfCity || region ? "ip" : "none");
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
  const appVersion = sanitizeAppVersion(body?.app_version || "");
  const appVersionCode = parseVersionCode(body?.app_version_code ?? body?.version_code ?? 0);
  const rawSdk = Number.parseInt(String(body?.os_sdk ?? 0), 10);
  const osSdk = Number.isFinite(rawSdk) && rawSdk >= 21 && rawSdk <= 99 ? rawSdk : 0;
  const rawOem = String(body?.oem_bucket || "").trim().toLowerCase();
  const oemBucket = rawOem ? (ACTION_OEM_BUCKETS.has(rawOem) ? rawOem : "other") : "";
  const channel = body?.channel === "directApk" ? "directApk" : "playStore";
  const now = Date.now();

  await Promise.all([ensureMerchantStatsTable(env), ensureAppAnalyticsTable(env)]);
  await env.FEEDBACK_DB.prepare(
    `INSERT OR REPLACE INTO merchant_daily_stats (
      day_key, install_id, pincode, city, region, country, location_source,
      credit_count, credit_paise, debit_count, debit_paise,
      voice_lang, plan_tier, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  )
    .bind(
      dayKey,
      installId,
      pincode,
      city,
      region,
      country,
      locationSource,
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
      pincode, city, region, country, location_source, voice_lang, voice_pack_id, plan_tier, pass_status,
      app_version, app_version_code, os_sdk, oem_bucket, channel, first_seen_at, updated_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', ?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(day_key, install_id) DO UPDATE SET
      app_opens = MAX(app_analytics_daily.app_opens, excluded.app_opens),
      ad_impressions = MAX(app_analytics_daily.ad_impressions, excluded.ad_impressions),
      ad_rewards_earned = MAX(app_analytics_daily.ad_rewards_earned, excluded.ad_rewards_earned),
      ad_load_failed = MAX(app_analytics_daily.ad_load_failed, excluded.ad_load_failed),
      admob_impressions = MAX(app_analytics_daily.admob_impressions, excluded.admob_impressions),
      inmobi_impressions = MAX(app_analytics_daily.inmobi_impressions, excluded.inmobi_impressions),
      other_ad_impressions = MAX(app_analytics_daily.other_ad_impressions, excluded.other_ad_impressions),
      pincode = CASE
        WHEN excluded.pincode != '' THEN excluded.pincode
        ELSE app_analytics_daily.pincode
      END,
      city = CASE
        WHEN excluded.location_source = 'user' AND excluded.city != '' THEN excluded.city
        WHEN app_analytics_daily.location_source != 'user' AND excluded.city != '' THEN excluded.city
        ELSE app_analytics_daily.city
      END,
      region = CASE WHEN excluded.region != '' THEN excluded.region ELSE app_analytics_daily.region END,
      country = CASE WHEN excluded.country != '' THEN excluded.country ELSE app_analytics_daily.country END,
      location_source = CASE
        WHEN excluded.location_source = 'user' THEN 'user'
        WHEN app_analytics_daily.location_source = 'user' THEN 'user'
        WHEN excluded.location_source = 'ip' THEN 'ip'
        ELSE app_analytics_daily.location_source
      END,
      voice_lang = excluded.voice_lang,
      plan_tier = excluded.plan_tier,
      pass_status = CASE WHEN excluded.pass_status != 'UNKNOWN' THEN excluded.pass_status ELSE app_analytics_daily.pass_status END,
      app_version = CASE
        WHEN excluded.app_version_code > 0 AND excluded.app_version_code >= app_analytics_daily.app_version_code AND excluded.app_version != '' THEN excluded.app_version
        WHEN app_analytics_daily.app_version_code = 0 AND excluded.app_version != '' THEN excluded.app_version
        ELSE app_analytics_daily.app_version
      END,
      app_version_code = MAX(app_analytics_daily.app_version_code, excluded.app_version_code),
      os_sdk = CASE WHEN excluded.os_sdk > 0 THEN excluded.os_sdk ELSE app_analytics_daily.os_sdk END,
      oem_bucket = CASE WHEN excluded.oem_bucket != '' THEN excluded.oem_bucket ELSE app_analytics_daily.oem_bucket END,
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
      locationSource,
      voiceLang,
      planTier,
      passStatus,
      appVersion,
      appVersionCode,
      osSdk,
      oemBucket,
      channel,
      now,
      now
    )
    .run();

  return Response.json({ ok: true, day_key: dayKey, city, pincode, location_source: locationSource });
}

async function readRemoteConfigTarget(env) {
  try {
    const obj = await env.OTA_BUCKET?.get("remote_config.json");
    if (!obj) return { min_supported_version_code: 0, recommended_version_code: 0 };
    const cfg = JSON.parse(await obj.text());
    return {
      min_supported_version_code: parseVersionCode(cfg?.min_supported_version_code),
      recommended_version_code: parseVersionCode(cfg?.recommended_version_code),
    };
  } catch {
    return { min_supported_version_code: 0, recommended_version_code: 0 };
  }
}

async function handleAdminAnalyticsVersions(env, days) {
  await Promise.all([ensureAppAnalyticsTable(env), ensureMerchantStatsTable(env)]);
  const safeDays = Math.max(1, Math.min(90, Number(days) || 30));
  const nowMs = Date.now();
  const dayKeys = [];
  for (let i = safeDays - 1; i >= 0; i--) {
    dayKeys.push(istDayKey(nowMs - i * 86400 * 1000));
  }
  const rangeStartKey = dayKeys[0];

  const [opsRes, merchRes, target] = await Promise.all([
    env.FEEDBACK_DB.prepare(
      `SELECT day_key, install_id, app_version, app_version_code, channel, voice_lang, plan_tier,
              ad_impressions, ad_rewards_earned, ad_load_failed, updated_at
       FROM app_analytics_daily
       WHERE day_key >= ?
       ORDER BY day_key ASC`
    ).bind(rangeStartKey).all(),
    env.FEEDBACK_DB.prepare(
      `SELECT day_key, install_id, voice_lang, plan_tier, updated_at
       FROM merchant_daily_stats
       WHERE day_key >= ?
       ORDER BY day_key ASC`
    ).bind(rangeStartKey).all(),
    readRemoteConfigTarget(env),
  ]);

  const opsList = opsRes?.results || [];
  const merchList = merchRes?.results || [];
  const byDayUser = new Map();
  let maxCodeSeen = 0;

  for (const r of opsList) {
    const code = parseVersionCode(r.app_version_code);
    const ver = sanitizeAppVersion(r.app_version);
    if (code > maxCodeSeen) maxCodeSeen = code;
    byDayUser.set(`${r.day_key}|${r.install_id}`, {
      day_key: r.day_key,
      install_id: r.install_id,
      app_version: ver,
      app_version_code: code,
      channel: r.channel === "directApk" ? "directApk" : "playStore",
      voice_lang: String(r.voice_lang || "en").toLowerCase(),
      plan_tier: r.plan_tier === "pro" ? "pro" : "free",
      ad_impressions: Number(r.ad_impressions || 0),
      ad_rewards: Number(r.ad_rewards_earned || 0),
      ad_load_failed: Number(r.ad_load_failed || 0),
      updated_at: Number(r.updated_at || 0),
    });
  }
  for (const m of merchList) {
    const k = `${m.day_key}|${m.install_id}`;
    const existing = byDayUser.get(k);
    if (existing) {
      if (m.plan_tier === "pro") existing.plan_tier = "pro";
      existing.updated_at = Math.max(existing.updated_at, Number(m.updated_at || 0));
    } else {
      byDayUser.set(k, {
        day_key: m.day_key,
        install_id: m.install_id,
        app_version: "",
        app_version_code: 0,
        channel: "playStore",
        voice_lang: String(m.voice_lang || "en").toLowerCase(),
        plan_tier: m.plan_tier === "pro" ? "pro" : "free",
        ad_impressions: 0,
        ad_rewards: 0,
        ad_load_failed: 0,
        updated_at: Number(m.updated_at || 0),
      });
    }
  }

  const hasNumericCodes = maxCodeSeen > 0;
  const userLatest = new Map();
  let highestSemverSeen = "";
  for (const rec of byDayUser.values()) {
    if (rec.app_version && (!highestSemverSeen || compareVersionStringsDesc(rec.app_version, highestSemverSeen) < 0)) {
      highestSemverSeen = rec.app_version;
    }
    const prev = userLatest.get(rec.install_id);
    if (!prev) {
      userLatest.set(rec.install_id, {
        ...rec,
        active_days: 1,
      });
    } else {
      prev.active_days += 1;
      prev.ad_impressions += rec.ad_impressions;
      prev.ad_rewards += rec.ad_rewards;
      prev.ad_load_failed += rec.ad_load_failed;
      if (rec.plan_tier === "pro") prev.plan_tier = "pro";
      const recIsNewerDay = rec.day_key > prev.day_key || (rec.day_key === prev.day_key && rec.updated_at >= prev.updated_at);
      const recHasHigherCode = rec.app_version_code > prev.app_version_code;
      if (recHasHigherCode || (rec.app_version_code === prev.app_version_code && recIsNewerDay)) {
        if (rec.app_version) prev.app_version = rec.app_version;
        prev.app_version_code = rec.app_version_code;
        prev.channel = rec.channel;
        prev.voice_lang = rec.voice_lang;
      }
      if (rec.day_key >= prev.day_key) {
        prev.day_key = rec.day_key;
        prev.updated_at = Math.max(prev.updated_at, rec.updated_at);
      }
    }
  }

  const latestRefCode = Math.max(maxCodeSeen, target.recommended_version_code || 0);
  const classifyStatus = (ver, code) => {
    if (!ver && code <= 0) return "unknown";
    if (code > 0) {
      if (target.min_supported_version_code > 0 && code < target.min_supported_version_code) return "blocked";
      if (latestRefCode > 0 && code >= latestRefCode) return "latest";
      return "older";
    }
    if (hasNumericCodes) return "earlier";
    return highestSemverSeen && ver === highestSemverSeen ? "latest" : "older";
  };

  const versionMap = new Map();
  const channelMap = new Map();
  const langVerMap = new Map();
  let legacyUserCount = 0;
  let latestUsers = 0;
  let olderUsers = 0;
  let blockedUsers = 0;
  let unknownUsers = 0;

  for (const u of userLatest.values()) {
    const vKey = makeVersionKey(u.app_version, u.app_version_code);
    const vLabel = makeVersionLabel(u.app_version, u.app_version_code);
    const status = classifyStatus(u.app_version, u.app_version_code);
    if (u.app_version_code <= 0 && u.app_version) legacyUserCount += 1;
    if (status === "latest") latestUsers += 1;
    else if (status === "blocked") blockedUsers += 1;
    else if (status === "unknown") unknownUsers += 1;
    else olderUsers += 1;

    let vb = versionMap.get(vKey);
    if (!vb) {
      vb = {
        version_key: vKey,
        app_version: u.app_version || "unknown",
        app_version_code: u.app_version_code,
        label: vLabel,
        status,
        users: 0,
        pro_users: 0,
        free_users: 0,
        active_days: 0,
        ad_impressions: 0,
        ad_rewards: 0,
        ad_load_failed: 0,
        last_seen_day: u.day_key,
        channels: {},
      };
      versionMap.set(vKey, vb);
    }
    vb.users += 1;
    if (u.plan_tier === "pro") vb.pro_users += 1;
    else vb.free_users += 1;
    vb.active_days += u.active_days;
    vb.ad_impressions += u.ad_impressions;
    vb.ad_rewards += u.ad_rewards;
    vb.ad_load_failed += u.ad_load_failed;
    if (u.day_key > vb.last_seen_day) vb.last_seen_day = u.day_key;
    vb.channels[u.channel] = (vb.channels[u.channel] || 0) + 1;

    channelMap.set(u.channel, (channelMap.get(u.channel) || 0) + 1);

    const lvKey = `${u.voice_lang}|${vKey}`;
    const lv = langVerMap.get(lvKey) || { voice_lang: u.voice_lang, version_key: vKey, label: vLabel, status, users: 0 };
    lv.users += 1;
    langVerMap.set(lvKey, lv);
  }

  const totalUsers = userLatest.size;
  const pct = (n) => (totalUsers > 0 ? Number(((n * 100) / totalUsers).toFixed(1)) : 0);

  const byVersion = Array.from(versionMap.values())
    .map((v) => ({
      ...v,
      share_pct: pct(v.users),
      ad_fail_pct: (v.ad_impressions + v.ad_load_failed) > 0
        ? Number(((v.ad_load_failed * 100) / (v.ad_impressions + v.ad_load_failed)).toFixed(1))
        : 0,
    }))
    .sort((a, b) => {
      const rank = { latest: 0, older: 1, earlier: 2, blocked: 3, unknown: 4 };
      if (rank[a.status] !== rank[b.status]) return rank[a.status] - rank[b.status];
      if (a.app_version_code !== b.app_version_code) return b.app_version_code - a.app_version_code;
      const cmp = compareVersionStringsDesc(a.app_version, b.app_version);
      if (cmp !== 0) return cmp;
      return b.users - a.users;
    });

  const dailyBuckets = new Map();
  for (const dk of dayKeys) {
    dailyBuckets.set(dk, {
      day_key: dk,
      latest: new Set(),
      older: new Set(),
      blocked: new Set(),
      unknown: new Set(),
      all: new Set(),
    });
  }
  for (const rec of byDayUser.values()) {
    const db = dailyBuckets.get(rec.day_key);
    if (!db) continue;
    const st = classifyStatus(rec.app_version, rec.app_version_code);
    db.all.add(rec.install_id);
    if (st === "latest") db.latest.add(rec.install_id);
    else if (st === "blocked") db.blocked.add(rec.install_id);
    else if (st === "unknown") db.unknown.add(rec.install_id);
    else db.older.add(rec.install_id);
  }
  const dailySeries = dayKeys.map((dk) => {
    const db = dailyBuckets.get(dk);
    return {
      day_key: dk,
      latest_users: db.latest.size,
      older_users: db.older.size,
      blocked_users: db.blocked.size,
      unknown_users: db.unknown.size,
      total_users: db.all.size,
    };
  });

  const byChannel = Array.from(channelMap.entries())
    .map(([channel, users]) => ({ channel, users, share_pct: pct(users) }))
    .sort((a, b) => b.users - a.users);

  const byLanguageVersion = Array.from(langVerMap.values())
    .sort((a, b) => b.users - a.users || a.voice_lang.localeCompare(b.voice_lang))
    .slice(0, 80);

  return {
    ok: true,
    days: safeDays,
    since_day: rangeStartKey,
    generated_at: nowMs,
    target: {
      min_supported_version_code: target.min_supported_version_code,
      recommended_version_code: target.recommended_version_code,
      latest_seen_version_code: maxCodeSeen,
      latest_seen_label: hasNumericCodes
        ? makeVersionLabel(byVersion.find((v) => v.status === "latest")?.app_version || "", maxCodeSeen)
        : (highestSemverSeen || "Unknown"),
      has_numeric_codes: hasNumericCodes,
      legacy_user_count: legacyUserCount,
    },
    summary: {
      total_users: totalUsers,
      latest_users: latestUsers,
      latest_pct: pct(latestUsers),
      older_users: olderUsers,
      older_pct: pct(olderUsers),
      blocked_users: blockedUsers,
      blocked_pct: pct(blockedUsers),
      unknown_users: unknownUsers,
      unknown_pct: pct(unknownUsers),
      versions_count: byVersion.length,
    },
    by_version: byVersion,
    daily_series: dailySeries,
    by_channel: byChannel,
    by_language_version: byLanguageVersion,
  };
}

async function handleAdminAnalyticsOverview(env, days) {
  await Promise.all([
    ensureAppAnalyticsTable(env),
    ensureMerchantStatsTable(env),
    ensureProLeaseTable(env),
    ensureAdHealthTable(env),
    ensureFeedbackTables(env),
    ensureFeedbackArchiveTable(env),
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
    reportCounts,
    adHealthRes,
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
      `SELECT token_hash, install_id, device_hint, plan_id, updated_at,
              expiry_time_ms, auto_renewing, subscription_state, is_test_purchase, verified_at
       FROM pro_device_leases
       WHERE updated_at >= ?
       ORDER BY updated_at DESC LIMIT 200`
    )
      .bind(leaseFreshCutoff)
      .all(),
    getFeedbackStatusCounts(env),
    env.FEEDBACK_DB.prepare(
      `SELECT stage, fail_code, net_type, SUM(count) AS total
       FROM ad_health_daily
       WHERE day_key >= ?
       GROUP BY stage, fail_code, net_type
       ORDER BY total DESC
       LIMIT 60`
    )
      .bind(rangeStartKey)
      .all(),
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
      city: normalizeCityName(r.city || ""),
      region: r.region || "",
      country: r.country || "IN",
      location_source: r.location_source || "unknown",
      voice_lang: r.voice_lang || "en",
      voice_pack_id: r.voice_pack_id || "",
      plan_tier: r.plan_tier === "pro" ? "pro" : "free",
      pass_status: r.pass_status || "UNKNOWN",
      app_version: sanitizeAppVersion(r.app_version || ""),
      app_version_code: parseVersionCode(r.app_version_code),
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
    const mCity = normalizeCityName(m.city || "");
    const existing = combinedByDayUser.get(k);
    if (existing) {
      existing.credit_count = Number(m.credit_count || 0);
      existing.credit_paise = Number(m.credit_paise || 0);
      existing.debit_count = Number(m.debit_count || 0);
      existing.debit_paise = Number(m.debit_paise || 0);
      existing.has_merch = true;
      if (m.location_source === "user" && mCity) {
        existing.city = mCity;
        existing.location_source = "user";
      } else if (!existing.city && mCity) {
        existing.city = mCity;
      }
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
        city: mCity,
        region: m.region || "",
        country: m.country || "IN",
        location_source: m.location_source || "unknown",
        voice_lang: m.voice_lang || "en",
        voice_pack_id: "",
        plan_tier: m.plan_tier === "pro" ? "pro" : "free",
        pass_status: m.plan_tier === "pro" ? "PRO_ACTIVE" : "ACTIVE",
        app_version: "",
        app_version_code: 0,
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
        country: rec.country || "IN",
        location_source: rec.location_source || "unknown",
        plan_tier: rec.plan_tier,
        voice_lang: rec.voice_lang,
        voice_pack_id: rec.voice_pack_id || "",
        app_version: rec.app_version || "",
        app_version_code: rec.app_version_code || 0,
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
      if (rec.location_source === "user" && rec.city) {
        u.city = rec.city;
        u.location_source = "user";
      } else if (u.location_source !== "user" && rec.city) {
        u.city = rec.city;
        u.location_source = rec.location_source || u.location_source;
      }
      if (rec.pincode && (rec.location_source === "user" || u.pincode === "—")) u.pincode = rec.pincode;
      if (rec.region && u.location_source !== "user") u.region = rec.region;
      if (rec.country) u.country = rec.country;
      u.plan_tier = rec.plan_tier;
      u.voice_lang = rec.voice_lang;
      if (rec.voice_pack_id) u.voice_pack_id = rec.voice_pack_id;
      if (rec.app_version_code > u.app_version_code || (rec.app_version_code === u.app_version_code && rec.app_version)) {
        if (rec.app_version) u.app_version = rec.app_version;
        u.app_version_code = Math.max(u.app_version_code, rec.app_version_code);
      }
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
        location_source: rec.location_source || "unknown",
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
    if (rec.location_source === "user") a.location_source = "user";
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
  const voicePackCounts = {};
  const tierCounts = { free: 0, pro: 0 };
  const channelCounts = {};
  const versionCounts = {};
  const passCounts = {};
  let uniqueAdWatchers = 0;

  const usersOut = Array.from(userMap.values()).map((u) => {
    langCounts[u.voice_lang] = (langCounts[u.voice_lang] || 0) + 1;
    const packKey = u.voice_pack_id || `legacy_${u.voice_lang}`;
    voicePackCounts[packKey] = (voicePackCounts[packKey] || 0) + 1;
    tierCounts[u.plan_tier] = (tierCounts[u.plan_tier] || 0) + 1;
    channelCounts[u.channel] = (channelCounts[u.channel] || 0) + 1;
    const vKey = u.app_version || "unknown";
    versionCounts[vKey] = (versionCounts[vKey] || 0) + 1;
    passCounts[u.pass_status] = (passCounts[u.pass_status] || 0) + 1;
    if (u.total_impressions > 0) uniqueAdWatchers += 1;

    const cleanShortBase = String(u.install_id || "").replace(/^ds_/, "").replace(/[^a-zA-Z0-9]/g, "");
    const shortId = "usr_" + cleanShortBase.slice(0, 8);
    const isUsTestBot = u.country === "US" && US_TEST_LAB_REGIONS.has(u.region) && u.active_days <= 1 && u.total_impressions === 0 && u.credit_count === 0;
    return {
      user_id_short: shortId,
      is_scoped_device_id: String(u.install_id || "").startsWith("ds_"),
      is_us_test_candidate: isUsTestBot,
      city: u.city,
      pincode: u.pincode,
      region: u.region,
      location_source: u.location_source,
      plan_tier: u.plan_tier,
      voice_lang: u.voice_lang,
      voice_pack_id: u.voice_pack_id || "",
      app_version: u.app_version || "",
      app_version_code: u.app_version_code || 0,
      version_key: makeVersionKey(u.app_version, u.app_version_code),
      version_label: makeVersionLabel(u.app_version, u.app_version_code),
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
        location_source: a.location_source,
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

  const repCounts = reportCounts || { PENDING: 0, APPROVED: 0, REJECTED: 0, TRAINED: 0, TRAINED_AND_PUBLISHED: 0, ARCHIVED: 0 };
  const totalReports = (repCounts.PENDING || 0) + (repCounts.APPROVED || 0) + (repCounts.REJECTED || 0) + (repCounts.TRAINED || 0) + (repCounts.TRAINED_AND_PUBLISHED || 0);
  const proLeaseStates = {};
  for (const l of leases) {
    const k = Number(l.verified_at || 0) > 0
      ? (Number(l.is_test_purchase || 0) === 1 ? "TEST" : String(l.subscription_state || "VERIFIED").replace("SUBSCRIPTION_STATE_", ""))
      : "UNVERIFIED";
    proLeaseStates[k] = (proLeaseStates[k] || 0) + 1;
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
      users_returned_capped: usersOut.length > 200,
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
      pro_lease_states: proLeaseStates,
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
      rejected_reports: repCounts.REJECTED || 0,
      trained_reports: (repCounts.TRAINED || 0) + (repCounts.TRAINED_AND_PUBLISHED || 0),
      archived_reports: repCounts.ARCHIVED || 0,
      total_reports: totalReports,
    },
    daily_series: dailySeries,
    users: usersOut.slice(0, 200),
    areas: areasOut,
    ad_health: (adHealthRes?.results || []).map((r) => ({
      stage: r.stage,
      fail_code: r.fail_code,
      net_type: r.net_type,
      count: Number(r.total || 0),
    })),
    breakdowns: {
      by_language: langCounts,
      by_voice_pack: voicePackCounts,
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
      user_short_id: "usr_" + String(l.install_id || "").replace(/^ds_/, "").replace(/[^a-zA-Z0-9]/g, "").slice(0, 8),
      subscription_state: String(l.subscription_state || ""),
      expiry_time_ms: Number(l.expiry_time_ms || 0),
      auto_renewing: Number(l.verified_at || 0) > 0 ? Boolean(l.auto_renewing) : null,
      is_test_purchase: Number(l.is_test_purchase || 0) === 1,
      verified_at: Number(l.verified_at || 0),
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
  const appVersion = sanitizeAppVersion(body.app_version || "");
  const appVersionCode = parseVersionCode(body.app_version_code ?? body.version_code ?? 0);
  const fp = await structuralFingerprint(reportType, source, cleanedText, subReason, sourceIdentifier);
  const installHash = installId ? (await sha256Hex(`ps_fb_v1:${installId}`)).slice(0, 16) : "";
  const now = Date.now();

  await Promise.all([ensureFeedbackTables(env), ensureFeedbackArchiveTable(env)]);

  const existing = await env.FEEDBACK_DB.prepare(
    "SELECT id, occurrence_count, unique_installs_json, status FROM feedback_reports WHERE fingerprint = ?"
  )
    .bind(fp)
    .first();

  if (existing) {
    const installs = new Set(JSON.parse(existing.unique_installs_json || "[]"));
    if (installHash && installs.size < 50) installs.add(installHash);
    const newCount = Number(existing.occurrence_count || 1) + 1;
    await env.FEEDBACK_DB.prepare(
      `UPDATE feedback_reports
       SET occurrence_count = ?,
           unique_installs_json = ?,
           app_version = CASE
             WHEN ? > 0 AND ? >= app_version_code AND ? != '' THEN ?
             WHEN app_version_code = 0 AND ? != '' THEN ?
             ELSE app_version
           END,
           app_version_code = MAX(app_version_code, ?),
           updated_at = ?
       WHERE id = ?`
    )
      .bind(
        newCount,
        JSON.stringify([...installs].sort().slice(0, 50)),
        appVersionCode,
        appVersionCode,
        appVersion,
        appVersion,
        appVersion,
        appVersion,
        appVersionCode,
        now,
        existing.id
      )
      .run();
    return Response.json({
      ok: true,
      id: existing.id,
      deduplicated: true,
      occurrence_count: newCount,
      status: existing.status,
    });
  }

  const archived = await env.FEEDBACK_DB.prepare(
    "SELECT original_id, occurrence_count FROM feedback_trained_archive WHERE fingerprint = ?"
  )
    .bind(fp)
    .first();
  if (archived) {
    const newArchCount = Number(archived.occurrence_count || 1) + 1;
    await env.FEEDBACK_DB.prepare(
      "UPDATE feedback_trained_archive SET occurrence_count = ?, updated_at = ? WHERE original_id = ?"
    )
      .bind(newArchCount, now, archived.original_id)
      .run();
    return Response.json({
      ok: true,
      id: archived.original_id,
      deduplicated: true,
      occurrence_count: newArchCount,
      status: "TRAINED_ARCHIVED",
    });
  }

  const suggested = suggestIntent(reportType, subReason, cleanedText);
  const expectedAmtStr =
    expectedPaise > 0 ? (expectedPaise / 100).toFixed(2).replace(/\.?0+$/, "") : "";
  const installsJson = JSON.stringify(installHash ? [installHash] : []);

  let inserted;
  try {
    inserted = await env.FEEDBACK_DB.prepare(
      `INSERT INTO feedback_reports (
        fingerprint, report_type, sub_reason, source, source_identifier, app_name,
        message_text, detected_amount_paise, expected_amount_paise, expected_sender,
        model_version, app_version, app_version_code, occurrence_count, unique_installs_json, status,
        target_intent, target_amount_str, target_sender_str, created_at, updated_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, 'PENDING', ?, ?, ?, ?, ?)`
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
        appVersion,
        appVersionCode,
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
    if (installHash && installs.size < 50) installs.add(installHash);
    const newCount = Number(raceRow.occurrence_count || 1) + 1;
    await env.FEEDBACK_DB.prepare(
      "UPDATE feedback_reports SET occurrence_count = ?, unique_installs_json = ?, updated_at = ? WHERE id = ?"
    )
      .bind(newCount, JSON.stringify([...installs].sort().slice(0, 50)), now, raceRow.id)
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

      if (request.method === "GET" && path === "/api/v1/shop-name/endings") {
        return Response.json(
          { ok: true, endings: SHOP_NAME_ENDINGS, langs: SHOP_NAME_LANGS, monthly_limit: MAX_SHOP_NAME_CHANGES_PER_MONTH },
          { headers: { "Cache-Control": "public, max-age=3600" } }
        );
      }

      if (request.method === "POST" && path === "/api/v1/shop-name/submit") {
        return await handleShopNameSubmit(request, env);
      }

      if (request.method === "GET" && path === "/api/v1/shop-name/status") {
        return await handleShopNameStatus(request, env, url);
      }

      if (request.method === "POST" && path === "/api/v1/feedback") {
        const res = await handleFeedbackPost(request, env);
        console.log(JSON.stringify({ event: "feedback_ingested", status: res.status }));
        return res;
      }

      if (request.method === "GET" && (path === "/admin" || path === "/admin/")) {
        return new Response(null, {
          status: 302,
          headers: {
            Location: "https://payspeak.in/ps-console",
            "Cache-Control": "no-store",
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

        if (request.method === "GET" && path === "/admin/analytics/versions") {
          const days = Math.max(1, Math.min(90, Number.parseInt(url.searchParams.get("days") || "30", 10) || 30));
          const versions = await handleAdminAnalyticsVersions(env, days);
          return withCors(
            request,
            Response.json(versions, { headers: { "Cache-Control": "no-store" } })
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
                : key.endsWith(".png")
                  ? "image/png"
                  : key.endsWith(".webp")
                    ? "image/webp"
                    : key.endsWith(".svg")
                      ? "image/svg+xml"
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

        if (request.method === "GET" && path === "/admin/privacy/inventory") {
          const inv = await handleAdminPrivacyInventory(env);
          return withCors(
            request,
            Response.json(inv, { headers: { "Cache-Control": "no-store" } })
          );
        }

        if (request.method === "GET" && path === "/admin/stats/areas") {
          await ensureMerchantStatsTable(env);
          const days = Math.max(1, Math.min(90, Number.parseInt(url.searchParams.get("days") || "30", 10) || 30));
          const cutoffDate = istDayKey(Date.now() - Math.max(0, days - 1) * 86400 * 1000);
          const { results } = await env.FEEDBACK_DB.prepare(
            `SELECT
              COALESCE(NULLIF(pincode, ''), 'UNSPECIFIED') AS pincode,
              COALESCE(NULLIF(city, ''), 'Unknown') AS city,
              COALESCE(NULLIF(region, ''), '') AS region,
              location_source,
              COUNT(DISTINCT install_id) AS active_shops,
              COUNT(*) AS shop_days,
              SUM(credit_count) AS total_credit_count,
              SUM(credit_paise) AS total_credit_paise,
              SUM(debit_count) AS total_debit_count,
              SUM(debit_paise) AS total_debit_paise
            FROM merchant_daily_stats
            WHERE day_key >= ?
            GROUP BY pincode, city, region, location_source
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
              city: normalizeCityName(r.city),
              region: r.region,
              location_source: r.location_source || "unknown",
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
          await Promise.all([ensureFeedbackTables(env), ensureFeedbackArchiveTable(env)]);
          const rawStatus = String(url.searchParams.get("status") || "ALL").toUpperCase().trim();
          const statusFilter = VALID_REPORT_STATUSES.has(rawStatus) ? rawStatus : "ALL";
          const limit = Math.max(1, Math.min(200, Number.parseInt(url.searchParams.get("limit") || "100", 10) || 100));
          const offset = Math.max(0, Number.parseInt(url.searchParams.get("offset") || "0", 10) || 0);
          const counts = await getFeedbackStatusCounts(env);

          let results;
          let total;
          if (statusFilter === "ARCHIVED") {
            const res = await env.FEEDBACK_DB.prepare(
              `SELECT original_id AS id, fingerprint, report_type, sub_reason, source, source_identifier,
                      app_name, message_text, detected_amount_paise, expected_amount_paise, model_version,
                      occurrence_count, unique_install_count, 'ARCHIVED' AS status, target_intent,
                      target_amount_str, target_sender_str, trained_model_version, created_at, updated_at, archived_at
               FROM feedback_trained_archive
               ORDER BY archived_at DESC
               LIMIT ? OFFSET ?`
            ).bind(limit, offset).all();
            results = res?.results || [];
            total = counts.ARCHIVED || 0;
          } else if (statusFilter === "ALL") {
            const res = await env.FEEDBACK_DB.prepare(
              `SELECT * FROM feedback_reports
               ORDER BY CASE status WHEN 'PENDING' THEN 0 WHEN 'APPROVED' THEN 1 WHEN 'TRAINED_AND_PUBLISHED' THEN 2 WHEN 'TRAINED' THEN 2 ELSE 3 END,
                        occurrence_count DESC, updated_at DESC
               LIMIT ? OFFSET ?`
            ).bind(limit, offset).all();
            results = res?.results || [];
            total = (counts.PENDING || 0) + (counts.APPROVED || 0) + (counts.REJECTED || 0) + (counts.TRAINED || 0) + (counts.TRAINED_AND_PUBLISHED || 0);
          } else {
            const res = await env.FEEDBACK_DB.prepare(
              "SELECT * FROM feedback_reports WHERE status = ? ORDER BY occurrence_count DESC, updated_at DESC LIMIT ? OFFSET ?"
            ).bind(statusFilter, limit, offset).all();
            results = res?.results || [];
            total = counts[statusFilter] || 0;
          }
          return withCors(
            request,
            Response.json({ reports: results, total, counts, status: statusFilter }, { headers: { "Cache-Control": "no-store" } })
          );
        }

        if (request.method === "GET" && path === "/admin/reports/export") {
          await Promise.all([ensureFeedbackTables(env), ensureFeedbackArchiveTable(env)]);
          const includeArchived = url.searchParams.get("include_archived") === "1";
          const { results } = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM feedback_reports WHERE status IN ('APPROVED', 'TRAINED', 'TRAINED_AND_PUBLISHED') ORDER BY id ASC"
          ).all();
          const out = (results || []).map((r) => ({ ...r, archived: false }));
          if (includeArchived) {
            const arch = await env.FEEDBACK_DB.prepare(
              `SELECT original_id AS id, fingerprint, report_type, sub_reason, source, source_identifier,
                      app_name, message_text, detected_amount_paise, expected_amount_paise, model_version,
                      occurrence_count, unique_install_count, 'TRAINED_AND_PUBLISHED' AS status,
                      target_intent, target_amount_str, target_sender_str, trained_model_version,
                      created_at, updated_at, archived_at
               FROM feedback_trained_archive ORDER BY original_id ASC`
            ).all();
            for (const r of arch?.results || []) {
              out.push({ ...r, archived: true });
            }
          }
          return withCors(request, Response.json({ reports: out }));
        }

        if (request.method === "POST" && path === "/admin/reports/mark-trained") {
          await ensureFeedbackTables(env);
          let body;
          try {
            body = await request.json();
          } catch {
            return withCors(request, Response.json({ error: "Invalid JSON" }, { status: 400 }));
          }
          const rawIds = Array.isArray(body?.ids) ? body.ids : [];
          const ids = [...new Set(rawIds.map((x) => Number.parseInt(String(x), 10)).filter((n) => Number.isInteger(n) && n > 0))].slice(0, 200);
          if (!ids.length) {
            return withCors(request, Response.json({ error: "Provide 1..200 valid approved report IDs" }, { status: 400 }));
          }
          const trainedVer = String(body?.trained_model_version || "manual").replace(/[^A-Za-z0-9._-]/g, "").slice(0, 32);
          const now = Date.now();
          const placeholders = ids.map(() => "?").join(",");
          const upd = await env.FEEDBACK_DB.prepare(
            `UPDATE feedback_reports
             SET status = 'TRAINED_AND_PUBLISHED', trained_model_version = ?, updated_at = ?
             WHERE status = 'APPROVED' AND id IN (${placeholders})`
          ).bind(trainedVer, now, ...ids).run();
          const counts = await getFeedbackStatusCounts(env);
          return withCors(request, Response.json({ ok: true, marked_count: upd?.meta?.changes || 0, counts }));
        }

        if (request.method === "POST" && path === "/admin/reports/archive-trained") {
          await Promise.all([ensureFeedbackTables(env), ensureFeedbackArchiveTable(env)]);
          let body = {};
          try {
            const txt = await request.text();
            if (txt.trim()) body = JSON.parse(txt);
          } catch {
            body = {};
          }
          const fallbackVer = String(body?.trained_model_version || "").replace(/[^A-Za-z0-9._-]/g, "").slice(0, 32);
          const now = Date.now();
          const eligibleRow = await env.FEEDBACK_DB.prepare(
            "SELECT COUNT(*) AS cnt FROM feedback_reports WHERE status IN ('TRAINED', 'TRAINED_AND_PUBLISHED')"
          ).first();
          const eligibleCount = Number(eligibleRow?.cnt || 0);
          if (eligibleCount === 0) {
            const counts = await getFeedbackStatusCounts(env);
            return withCors(request, Response.json({ ok: true, archived_count: 0, remaining_counts: counts }));
          }
          // Atomic move strictly of TRAINED / TRAINED_AND_PUBLISHED rows — NEVER touches PENDING/APPROVED/REJECTED!
          const [, delRes] = await env.FEEDBACK_DB.batch([
            env.FEEDBACK_DB.prepare(
              `INSERT OR IGNORE INTO feedback_trained_archive (
                 original_id, fingerprint, report_type, sub_reason, source, source_identifier,
                 app_name, message_text, detected_amount_paise, expected_amount_paise, model_version,
                 occurrence_count, unique_install_count, target_intent, target_amount_str,
                 target_sender_str, trained_model_version, created_at, updated_at, archived_at
               )
               SELECT
                 id, fingerprint, report_type, sub_reason, source, source_identifier,
                 app_name, message_text, detected_amount_paise, expected_amount_paise, model_version,
                 occurrence_count,
                 CASE WHEN json_valid(unique_installs_json) THEN json_array_length(unique_installs_json) ELSE 0 END,
                 target_intent, target_amount_str, target_sender_str,
                 CASE WHEN COALESCE(trained_model_version, '') != '' THEN trained_model_version ELSE ? END,
                 created_at, updated_at, ?
               FROM feedback_reports
               WHERE status IN ('TRAINED', 'TRAINED_AND_PUBLISHED')`
            ).bind(fallbackVer, now),
            env.FEEDBACK_DB.prepare(
              `DELETE FROM feedback_reports
               WHERE status IN ('TRAINED', 'TRAINED_AND_PUBLISHED')
                 AND id IN (SELECT original_id FROM feedback_trained_archive)`
            ),
          ]);
          const counts = await getFeedbackStatusCounts(env);
          return withCors(request, Response.json({
            ok: true,
            archived_count: delRes?.meta?.changes || 0,
            remaining_counts: counts,
          }));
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

        // --- Custom Shop Name Review Queue & Shared Audio Cache ---
        if (request.method === "GET" && path === "/admin/shop-names") {
          await ensureShopNameTables(env);
          const rawStatus = String(url.searchParams.get("status") || "ALL").toUpperCase().trim();
          const counts = await getShopNameRequestCounts(env);
          const allowed = new Set(["ALL", "PENDING", "APPROVED_CACHED", "REJECTED"]);
          const filter = allowed.has(rawStatus) ? rawStatus : "ALL";
          const reqRes = filter === "ALL"
            ? await env.FEEDBACK_DB.prepare(
                `SELECT r.*, c.langs_ready_json, c.status AS cache_status, c.version AS cache_version, c.use_count AS cache_use_count
                 FROM shop_name_requests r
                 LEFT JOIN shop_name_audio_cache c ON c.name_key = r.name_key
                 ORDER BY CASE r.status WHEN 'PENDING' THEN 0 WHEN 'APPROVED_CACHED' THEN 1 ELSE 2 END, r.created_at DESC
                 LIMIT 120`
              ).all()
            : await env.FEEDBACK_DB.prepare(
                `SELECT r.*, c.langs_ready_json, c.status AS cache_status, c.version AS cache_version, c.use_count AS cache_use_count
                 FROM shop_name_requests r
                 LEFT JOIN shop_name_audio_cache c ON c.name_key = r.name_key
                 WHERE r.status = ?
                 ORDER BY r.created_at DESC
                 LIMIT 120`
              ).bind(filter).all();

          const cacheRes = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM shop_name_audio_cache WHERE status = 'READY' ORDER BY use_count DESC, updated_at DESC LIMIT 200"
          ).all();

          const requests = (reqRes?.results || []).map((r) => {
            const langsReady = parseJsonSafe(r.langs_ready_json, []);
            const spoken = parseJsonSafe(r.spoken_text_json, {});
            return {
              id: Number(r.id),
              device_id_short: String(r.device_id_hash || "").slice(0, 12),
              raw_name: r.raw_name,
              corrected_name: r.corrected_name || r.raw_name,
              name_key: r.name_key,
              ending_id: r.ending_id,
              preferred_lang: r.preferred_lang,
              spoken_text: spoken,
              has_voice_note: Boolean(r.pronunciation_r2_key),
              pronunciation_bytes: Number(r.pronunciation_bytes || 0),
              status: r.status,
              reject_reason: r.reject_reason || "",
              month_bucket: r.month_bucket,
              email_notified: Boolean(r.email_notified),
              langs_ready: langsReady,
              cache_status: r.cache_status || "PENDING",
              cache_version: Number(r.cache_version || 1),
              cache_use_count: Number(r.cache_use_count || 0),
              created_at: Number(r.created_at || 0),
              reviewed_at: Number(r.reviewed_at || 0),
            };
          });

          const cache = (cacheRes?.results || []).map((c) => {
            const langsReady = parseJsonSafe(c.langs_ready_json, []);
            return {
              name_key: c.name_key,
              display_name: c.display_name,
              ending_id: c.ending_id,
              spoken_text: parseJsonSafe(c.spoken_text_json, {}),
              langs_ready: langsReady,
              status: c.status,
              version: Number(c.version || 1),
              use_count: Number(c.use_count || 0),
              clip_urls: c.status === "READY" ? buildShopClipUrls(c.name_key, langsReady, Number(c.version || 1)) : {},
              updated_at: Number(c.updated_at || 0),
            };
          });

          return withCors(
            request,
            Response.json(
              { ok: true, status: filter, counts, requests, cache, endings: SHOP_NAME_ENDINGS, langs: SHOP_NAME_LANGS },
              { headers: { "Cache-Control": "no-store" } }
            )
          );
        }

        const shopNoteMatch = path.match(/^\/admin\/shop-names\/(\d+)\/note$/);
        if (request.method === "GET" && shopNoteMatch) {
          await ensureShopNameTables(env);
          const id = Number.parseInt(shopNoteMatch[1], 10);
          const row = await env.FEEDBACK_DB.prepare(
            "SELECT pronunciation_r2_key, pronunciation_mime FROM shop_name_requests WHERE id = ?"
          ).bind(id).first();
          if (!row?.pronunciation_r2_key) {
            return withCors(request, Response.json({ error: "Voice note not found" }, { status: 404 }));
          }
          const obj = await env.OTA_BUCKET.get(row.pronunciation_r2_key);
          if (!obj || !obj.body) {
            return withCors(request, Response.json({ error: "Voice note expired or deleted" }, { status: 404 }));
          }
          return withCors(
            request,
            new Response(obj.body, {
              headers: {
                "Content-Type": row.pronunciation_mime || "audio/mp4",
                "Cache-Control": "no-store",
                "Content-Length": String(obj.size),
              },
            })
          );
        }

        const shopAudioPutMatch = path.match(/^\/admin\/shop-names\/(\d+)\/audio\/([a-z]{2})$/);
        if (request.method === "PUT" && shopAudioPutMatch) {
          await ensureShopNameTables(env);
          const id = Number.parseInt(shopAudioPutMatch[1], 10);
          const lang = shopAudioPutMatch[2];
          if (!SHOP_NAME_LANGS.includes(lang)) {
            return withCors(request, Response.json({ error: "Unsupported language" }, { status: 400 }));
          }
          const reqRow = await env.FEEDBACK_DB.prepare(
            "SELECT id, name_key, raw_name, normalized_name, ending_id, spoken_text_json FROM shop_name_requests WHERE id = ?"
          ).bind(id).first();
          if (!reqRow) {
            return withCors(request, Response.json({ error: "Request not found" }, { status: 404 }));
          }
          const buf = new Uint8Array(await request.arrayBuffer());
          if (buf.length < 64 || buf.length > MAX_SHOP_CLIP_BYTES) {
            return withCors(request, Response.json({ error: "Invalid PSVP clip size" }, { status: 400 }));
          }
          if (buf[0] !== 0x50 || buf[1] !== 0x53 || buf[2] !== 0x56 || buf[3] !== 0x50) {
            return withCors(request, Response.json({ error: "File must be a valid PSVP v1 binary" }, { status: 400 }));
          }
          const r2Key = `shop-names/${reqRow.name_key}/${lang}.psvp`;
          await env.OTA_BUCKET.put(r2Key, buf, {
            httpMetadata: { contentType: "application/octet-stream" },
          });
          const now = Date.now();
          await env.FEEDBACK_DB.prepare(
            `INSERT OR IGNORE INTO shop_name_audio_cache (
               name_key, display_name, normalized_name, ending_id, spoken_text_json,
               langs_ready_json, status, version, use_count, created_at, updated_at
             ) VALUES (?, ?, ?, ?, ?, '[]', 'PENDING', 1, 0, ?, ?)`
          ).bind(reqRow.name_key, reqRow.raw_name, reqRow.normalized_name, reqRow.ending_id, reqRow.spoken_text_json || "{}", now, now).run();
          const cache = await env.FEEDBACK_DB.prepare(
            "SELECT langs_ready_json FROM shop_name_audio_cache WHERE name_key = ?"
          ).bind(reqRow.name_key).first();
          const langsReady = [...new Set([...parseJsonSafe(cache?.langs_ready_json, []), lang])].filter((l) => SHOP_NAME_LANGS.includes(l));
          await env.FEEDBACK_DB.prepare(
            "UPDATE shop_name_audio_cache SET langs_ready_json = ?, updated_at = ? WHERE name_key = ?"
          ).bind(JSON.stringify(langsReady), now, reqRow.name_key).run();
          return withCors(request, Response.json({ ok: true, key: r2Key, size: buf.length, lang, langs_ready: langsReady }));
        }

        const shopApproveMatch = path.match(/^\/admin\/shop-names\/(\d+)\/approve$/);
        if (request.method === "POST" && shopApproveMatch) {
          await ensureShopNameTables(env);
          const id = Number.parseInt(shopApproveMatch[1], 10);
          let body = {};
          try {
            const t = await request.text();
            if (t.trim()) body = JSON.parse(t);
          } catch {
            return withCors(request, Response.json({ error: "Invalid JSON" }, { status: 400 }));
          }
          const reqRow = await env.FEEDBACK_DB.prepare(
            "SELECT * FROM shop_name_requests WHERE id = ?"
          ).bind(id).first();
          if (!reqRow) {
            return withCors(request, Response.json({ error: "Request not found" }, { status: 404 }));
          }
          const cache = await env.FEEDBACK_DB.prepare(
            "SELECT langs_ready_json, version FROM shop_name_audio_cache WHERE name_key = ?"
          ).bind(reqRow.name_key).first();
          const langsReady = parseJsonSafe(cache?.langs_ready_json, []).filter((l) => SHOP_NAME_LANGS.includes(l));
          const allowPartial = Boolean(body?.allow_partial);
          if (!allowPartial && langsReady.length < SHOP_NAME_LANGS.length) {
            const missing = SHOP_NAME_LANGS.filter((l) => !langsReady.includes(l));
            return withCors(
              request,
              Response.json({ error: `Upload all 7 language clips before approving. Missing: ${missing.join(", ")}`, missing }, { status: 400 })
            );
          }
          if (langsReady.length === 0) {
            return withCors(request, Response.json({ error: "Upload at least 1 language clip first" }, { status: 400 }));
          }
          const correctedName = sanitizeDisplayShopName(body?.corrected_name || reqRow.corrected_name || reqRow.raw_name) || reqRow.raw_name;
          const incomingSpoken = body?.spoken_text && typeof body.spoken_text === "object"
            ? body.spoken_text
            : parseJsonSafe(reqRow.spoken_text_json, {});
          const cleanSpoken = {};
          for (const l of SHOP_NAME_LANGS) {
            cleanSpoken[l] = String(incomingSpoken[l] || renderShopEndingText(reqRow.ending_id, l, correctedName)).trim().slice(0, 180);
          }
          const spokenJson = JSON.stringify(cleanSpoken);
          const now = Date.now();
          const nextVer = Number(cache?.version || 0) + 1;

          // Delete temporary pronunciation notes for this request & any duplicate pending requests sharing name_key
          const dupPending = await env.FEEDBACK_DB.prepare(
            "SELECT id, pronunciation_r2_key FROM shop_name_requests WHERE name_key = ? AND status = 'PENDING'"
          ).bind(reqRow.name_key).all();
          for (const d of dupPending?.results || []) {
            if (d?.pronunciation_r2_key) await deletePronunciationNoteSafe(env, d.pronunciation_r2_key);
          }
          if (reqRow.pronunciation_r2_key) await deletePronunciationNoteSafe(env, reqRow.pronunciation_r2_key);

          await env.FEEDBACK_DB.batch([
            env.FEEDBACK_DB.prepare(
              `UPDATE shop_name_audio_cache
               SET display_name = ?, spoken_text_json = ?, langs_ready_json = ?, status = 'READY', version = ?, updated_at = ?
               WHERE name_key = ?`
            ).bind(correctedName, spokenJson, JSON.stringify(langsReady), nextVer, now, reqRow.name_key),
            env.FEEDBACK_DB.prepare(
              `UPDATE shop_name_requests
               SET corrected_name = ?, spoken_text_json = ?, status = 'APPROVED_CACHED',
                   reject_reason = '', pronunciation_r2_key = '', pronunciation_mime = '', pronunciation_bytes = 0, reviewed_at = ?
               WHERE name_key = ? AND status IN ('PENDING', 'APPROVED_CACHED')`
            ).bind(correctedName, spokenJson, now, reqRow.name_key),
          ]);

          return withCors(
            request,
            Response.json({
              ok: true,
              name_key: reqRow.name_key,
              display_name: correctedName,
              langs_ready: langsReady,
              version: nextVer,
              clip_urls: buildShopClipUrls(reqRow.name_key, langsReady, nextVer),
            })
          );
        }

        const shopRejectMatch = path.match(/^\/admin\/shop-names\/(\d+)\/reject$/);
        if (request.method === "POST" && shopRejectMatch) {
          await ensureShopNameTables(env);
          const id = Number.parseInt(shopRejectMatch[1], 10);
          let body = {};
          try {
            const t = await request.text();
            if (t.trim()) body = JSON.parse(t);
          } catch {
            body = {};
          }
          const reqRow = await env.FEEDBACK_DB.prepare(
            "SELECT id, name_key, pronunciation_r2_key FROM shop_name_requests WHERE id = ?"
          ).bind(id).first();
          if (!reqRow) {
            return withCors(request, Response.json({ error: "Request not found" }, { status: 404 }));
          }
          if (reqRow.pronunciation_r2_key) await deletePronunciationNoteSafe(env, reqRow.pronunciation_r2_key);
          const reason = String(body?.reject_reason || "Please check the spelling and submit a clearer business or personal name.").trim().slice(0, 240);
          await env.FEEDBACK_DB.prepare(
            `UPDATE shop_name_requests
             SET status = 'REJECTED', reject_reason = ?, pronunciation_r2_key = '', pronunciation_mime = '', pronunciation_bytes = 0, reviewed_at = ?
             WHERE id = ?`
          ).bind(reason, Date.now(), id).run();
          await deleteOrphanPendingCacheKey(env, reqRow.name_key);
          return withCors(request, Response.json({ ok: true, id, reject_reason: reason }));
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

  async scheduled(_event, env, ctx) {
    ctx.waitUntil(
      purgeExpiredData(env)
        .then((res) => console.log(JSON.stringify({ event: "cron_retention_purge", ...res })))
        .catch((err) => console.error(JSON.stringify({ event: "cron_retention_error", error: String(err) })))
    );
  },
};
