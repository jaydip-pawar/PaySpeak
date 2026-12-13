/**
 * PaySpeak Serverless Edge API on Cloudflare Workers + R2 + D1 (APAC)
 *
 * Routes:
 * - GET  /health                       -> Service health + active manifest versions
 * - GET  /models/manifest.json         -> OTA manifest served from R2
 * - GET  /models/*                     -> Streaming R2 downloads with HTTP Range (206) Pause/Resume
 * - POST /api/v1/feedback              -> Second-pass PII-scrubbed report ingestion into D1
 * - GET  /admin                        -> Built-in HTML review console
 * - GET  /admin/reports                -> List feedback reports (X-Admin-Key)
 * - POST /admin/reports/:id/approve    -> Approve report for synthetic ML expansion
 * - POST /admin/reports/:id/reject     -> Reject noisy/poisoned report
 * - GET  /admin/reports/export         -> Export approved reports JSON for ML retraining
 * - PUT  /admin/ota/*                  -> Authenticated streaming upload directly into R2
 */

const VALID_INTENTS = new Set([
  "GENUINE_CREDIT",
  "DEBIT",
  "COLLECT_REQUEST",
  "OTP_OR_INFO",
  "SPAM_OR_PROMO",
]);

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

async function sha256Hex(text) {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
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

async function handleModelGet(request, env, key) {
  if (!key || key.includes("..") || key.startsWith("/") || key.includes("\\")) {
    return Response.json({ error: "Invalid model key" }, { status: 400 });
  }

  const rangeHeader = request.headers.get("Range");
  if (request.method === "HEAD") {
    const head = await env.OTA_BUCKET.head(key);
    if (!head) return Response.json({ error: "Not found" }, { status: 404 });
    const headers = new Headers();
    head.writeHttpMetadata(headers);
    headers.set("ETag", head.httpEtag);
    headers.set("Accept-Ranges", "bytes");
    headers.set("Content-Length", String(head.size));
    return new Response(null, { status: 200, headers });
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
      headers.set("Cache-Control", key === "manifest.json" ? "public, max-age=60" : "public, max-age=86400, immutable");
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
      : key.endsWith(".mp4")
        ? "video/mp4"
        : key.endsWith(".webp")
          ? "image/webp"
          : "application/octet-stream"
  );
  headers.set("Cache-Control", key === "manifest.json" ? "public, max-age=60" : "public, max-age=86400, immutable");
  return new Response(obj.body, { status: 200, headers });
}

async function handleFeedbackPost(request, env) {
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
    // Handle concurrent first-time identical fingerprint collision cleanly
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
<h2>PaySpeak Cloudflare Edge Console (R2 + D1)</h2>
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
        const pendingRow = await env.FEEDBACK_DB.prepare(
          "SELECT COUNT(*) AS cnt FROM feedback_reports WHERE status = 'PENDING'"
        ).first();
        return Response.json({
          status: "ok",
          runtime: "cloudflare-workers",
          active_ner_version: activeNer,
          ota_artifact_count: artifactCount,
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
