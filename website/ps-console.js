(() => {
  const API_BASE = "https://payspeak-api.payspeak-in.workers.dev";
  const SESSION_TOKEN_KEY = "ps_admin_session_token";
  const SESSION_EXP_KEY = "ps_admin_session_exp";

  const SECTION_META = {
    summary: { title: "Summary", sub: "Quick snapshot of people, ads, shop payments, and versions." },
    versions: { title: "App Versions", sub: "See how many people are on the latest build vs older builds." },
    people: { title: "People & Cities", sub: "Browse active devices, cities, and daily totals." },
    health: { title: "App Health", sub: "Alerts spoken, ad reliability, phone brands, and feature usage." },
    inbox: { title: "Inbox", sub: "Review missed/false payment reports and custom shop name requests." },
    system: { title: "Updates & System", sub: "Control update popups, paid accounts, saved data, and files." },
  };

  const LANG_NAMES = {
    en: "English",
    hi: "Hindi (हिंदी)",
    mr: "Marathi (मराठी)",
    gu: "Gujarati (ગુજરાતી)",
    bn: "Bengali (বাংলা)",
    kn: "Kannada (ಕನ್ನಡ)",
    te: "Telugu (తెలుగు)",
  };

  const INTENT_LABELS = {
    SPAM_OR_PROMO: "Spam / Promo",
    OTP_OR_ALERT: "OTP or Bank Alert",
    PAYMENT_REQUEST: "Payment Request",
    GENUINE_CREDIT: "Real Money Received",
    GENUINE_DEBIT: "Real Money Sent",
    NOT_A_PAYMENT: "Not a Payment",
    MISSED_PAYMENT: "Missed Payment",
    WRONG_AMOUNT: "Wrong Amount",
    WRONG_SENDER: "Wrong Sender",
  };

  const TABLE_LABELS = {
    app_analytics_daily: "Daily usage & ads",
    ad_health_daily: "Ad failure counts",
    merchant_daily_stats: "Daily shop totals (opt-in)",
    app_action_counts_daily: "Feature & alert counts (opt-in)",
    feedback_reports: "Payment reports",
    feedback_trained_archive: "Trained reports log",
    shop_name_requests: "Shop name requests",
    shop_name_audio_cache: "Saved shop voice library",
    pro_device_leases: "Paid account phone links",
    api_rate_limits: "Spam protection counters",
    shop_pair_codes: "Temporary cashier codes",
  };

  const ANDROID_LABELS = {
    26: "Android 8.0", 27: "Android 8.1", 28: "Android 9", 29: "Android 10",
    30: "Android 11", 31: "Android 12", 32: "Android 12L", 33: "Android 13",
    34: "Android 14", 35: "Android 15", 36: "Android 16",
  };

  const STATUS_META = {
    latest: { label: "Latest", cls: "badge-ok", bar: "" },
    older: { label: "Older", cls: "badge-accent", bar: "is-older" },
    earlier: { label: "Earlier build", cls: "badge-warn", bar: "is-older" },
    blocked: { label: "Below min", cls: "badge-danger", bar: "is-blocked" },
    unknown: { label: "Unknown", cls: "", bar: "is-unknown" },
  };

  const PASS_LABELS = {
    PRO_ACTIVE: "Pro Active",
    ACTIVE: "Free Time Active",
    EXPIRING_SOON: "Ending Soon",
    GRACE_PERIOD: "Grace Alerts",
    EXPIRED_PAUSED: "Free Time Ended",
    NEEDS_FIRST_ACTIVATION: "Not Activated",
    UNKNOWN: "Not Reported",
  };

  const EVENT_LABELS = {
    onb_lang_selected: "Picked language",
    onb_step_view: "Viewed setup step",
    onb_consent_choice: "Privacy choice",
    onb_complete: "Finished setup",
    perm_guide_open: "Opened help guide",
    perm_granted: "Allowed permission",
    alert_spoken: "Payment alerts spoken",
    alert_skipped: "Alerts skipped",
    alert_dropped: "Alerts missed / dropped",
    nls_disconnected: "Listener stopped",
    nls_rebind_ok: "Auto-restart worked",
    nls_rebind_fail: "Auto-restart failed",
    voice_lang_switch: "Switched voice language",
    voice_dl_ok: "Voice downloaded",
    voice_dl_fail: "Voice download failed",
    voice_preview: "Played test voice",
    ad_watch_tap: "Tapped watch ad",
    ad_dismiss_no_reward: "Closed ad early",
    replay_last_tap: "Tapped replay last",
    daily_summary_tap: "Tapped today's total",
    pro_screen_open: "Opened Pro screen",
    pro_purchase_ok: "Bought Pro",
    pro_purchase_cancel: "Cancelled Pro checkout",
  };

  // State
  let selectedDays = 30;
  let activeSection = "summary";
  let activeChartMetric = "dau";
  let activePeopleSub = "devices";
  let activeHealthSub = "alerts";
  let activeInboxSub = "feedback";
  let activeSystemSub = "updates";
  let activeReportStatus = "ALL";
  let activeShopStatus = "ALL";

  let lastOverview = null;
  let lastVersions = null;
  let lastActions = null;
  let lastReports = [];
  let lastReportCounts = {};
  let lastShopData = { requests: [], cache: [], counts: {}, endings: [], langs: ["en", "hi", "mr", "gu", "bn", "kn", "te"] };
  let lastInventory = null;
  let lastManifest = null;
  let lastRemoteConfig = null;
  let lastHealth = null;
  let errorsByKey = {};
  let toastTimer = null;

  // Theme
  const root = document.documentElement;
  const savedTheme = localStorage.getItem("payspeak-theme");
  const prefersDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const paramTheme = new URLSearchParams(window.location.search).get("theme");
  function applyTheme(mode) {
    root.setAttribute("data-theme", mode);
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute("content", mode === "dark" ? "#0B1415" : "#0E4E53");
  }
  applyTheme(paramTheme === "light" || paramTheme === "dark" ? paramTheme : (savedTheme || (prefersDark ? "dark" : "light")));
  function toggleTheme() {
    const next = root.getAttribute("data-theme") === "dark" ? "light" : "dark";
    localStorage.setItem("payspeak-theme", next);
    applyTheme(next);
    renderChartsOnly();
  }
  ["themeToggle", "themeToggleLogin", "themeToggleMob"].forEach((id) => {
    document.getElementById(id)?.addEventListener("click", toggleTheme);
  });

  // Helpers
  function esc(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }
  function fmtInt(n) { return Number(n || 0).toLocaleString("en-IN"); }
  function fmtInr(n) { return "₹" + Number(n || 0).toLocaleString("en-IN"); }
  function fmtPct(n) { return `${Number(n || 0).toFixed(1)}%`; }
  function fmtDate(dayKey) {
    if (!dayKey) return "—";
    try {
      const [y, m, d] = String(dayKey).split("-").map(Number);
      return new Date(y, (m || 1) - 1, d || 1).toLocaleDateString("en-IN", { day: "2-digit", month: "short" });
    } catch {
      return dayKey;
    }
  }
  function fmtTime(ms) {
    if (!ms) return "—";
    try {
      return new Date(Number(ms)).toLocaleString("en-IN", { day: "2-digit", month: "short", hour: "2-digit", minute: "2-digit" });
    } catch {
      return "—";
    }
  }
  function langName(code) { return LANG_NAMES[code] || String(code || "en").toUpperCase(); }
  function androidLabel(sdk) {
    const n = Number(sdk || 0);
    return ANDROID_LABELS[n] || (n > 0 ? `Android API ${n}` : "Unknown");
  }
  function cssVar(name) { return getComputedStyle(root).getPropertyValue(name).trim(); }
  function showToast(msg) {
    const el = document.getElementById("admToast");
    if (!el) return;
    el.textContent = msg;
    el.classList.remove("hidden");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.add("hidden"), 3000);
  }

  // Accessible Modal (replaces window.confirm / window.prompt)
  function askModal({ title, body, confirmLabel = "Confirm", danger = false, inputDefault = null, inputPlaceholder = "" }) {
    return new Promise((resolve) => {
      const back = document.getElementById("admModalBackdrop");
      const titleEl = document.getElementById("admModalTitle");
      const bodyEl = document.getElementById("admModalBody");
      const inpEl = document.getElementById("admModalInput");
      const okBtn = document.getElementById("admModalConfirm");
      const cancelBtn = document.getElementById("admModalCancel");
      if (!back || !titleEl || !bodyEl || !okBtn || !cancelBtn) { resolve(null); return; }

      titleEl.textContent = title;
      bodyEl.textContent = body;
      okBtn.textContent = confirmLabel;
      okBtn.className = danger ? "adm-btn adm-btn-danger" : "adm-btn adm-btn-primary";
      const hasInput = inputDefault !== null;
      if (hasInput && inpEl) {
        inpEl.classList.remove("hidden");
        inpEl.value = inputDefault;
        inpEl.placeholder = inputPlaceholder;
      } else {
        inpEl?.classList.add("hidden");
      }
      back.classList.remove("hidden");
      if (hasInput && inpEl) setTimeout(() => inpEl.focus(), 20);
      else setTimeout(() => okBtn.focus(), 20);

      const finish = (val) => {
        back.classList.add("hidden");
        okBtn.removeEventListener("click", onOk);
        cancelBtn.removeEventListener("click", onCancel);
        back.removeEventListener("click", onBack);
        document.removeEventListener("keydown", onKey);
        resolve(val);
      };
      const onOk = () => finish(hasInput ? (inpEl?.value || "").trim() : true);
      const onCancel = () => finish(null);
      const onBack = (e) => { if (e.target === back) finish(null); };
      const onKey = (e) => {
        if (e.key === "Escape") finish(null);
        if (e.key === "Enter" && hasInput) onOk();
      };
      okBtn.addEventListener("click", onOk);
      cancelBtn.addEventListener("click", onCancel);
      back.addEventListener("click", onBack);
      document.addEventListener("keydown", onKey);
    });
  }

  // Auth / Session
  function getSessionToken() {
    const tok = sessionStorage.getItem(SESSION_TOKEN_KEY) || "";
    const exp = Number(sessionStorage.getItem(SESSION_EXP_KEY) || "0");
    if (!tok || exp <= Date.now()) { clearSession(); return ""; }
    return tok;
  }
  function saveSession(token, expiresAt) {
    sessionStorage.setItem(SESSION_TOKEN_KEY, token);
    sessionStorage.setItem(SESSION_EXP_KEY, String(expiresAt || Date.now() + 8 * 3600 * 1000));
  }
  function clearSession() {
    sessionStorage.removeItem(SESSION_TOKEN_KEY);
    sessionStorage.removeItem(SESSION_EXP_KEY);
  }
  function resetClientData() {
    lastOverview = null;
    lastVersions = null;
    lastActions = null;
    lastReports = [];
    lastReportCounts = {};
    lastShopData = { requests: [], cache: [], counts: {}, endings: [], langs: ["en", "hi", "mr", "gu", "bn", "kn", "te"] };
    lastInventory = null;
    lastManifest = null;
    lastRemoteConfig = null;
    lastHealth = null;
    errorsByKey = {};
    ["summaryKpis", "verKpis", "verTableBody", "verLangBody", "usersTableBody", "areasTableBody", "dailyTableBody", "healthContent", "reportsList", "shopRequestsList", "shopCacheTbody", "proLeasesBody", "privacyInvBody", "manifestBody"].forEach((id) => {
      const el = document.getElementById(id);
      if (el) el.innerHTML = "";
    });
  }
  function authHeaders(isJson = true) {
    const h = { Authorization: `Bearer ${getSessionToken()}` };
    if (isJson) h["Content-Type"] = "application/json";
    return h;
  }
  function showLogin(errorMsg = "") {
    document.getElementById("loginStage")?.classList.remove("hidden");
    document.getElementById("dashboardStage")?.classList.add("hidden");
    const errEl = document.getElementById("loginError");
    if (errEl) {
      if (errorMsg) { errEl.textContent = errorMsg; errEl.classList.remove("hidden"); }
      else errEl.classList.add("hidden");
    }
  }
  function showDashboard() {
    document.getElementById("loginStage")?.classList.add("hidden");
    document.getElementById("dashboardStage")?.classList.remove("hidden");
  }
  function showGlobalError(msg) {
    const box = document.getElementById("globalError");
    const txt = document.getElementById("globalErrorText");
    if (!box || !txt) return;
    if (msg) { txt.textContent = msg; box.classList.remove("hidden"); }
    else box.classList.add("hidden");
  }

  // Login handlers
  document.getElementById("btnTogglePw")?.addEventListener("click", () => {
    const inp = document.getElementById("adminPasswordInput");
    if (inp) inp.type = inp.type === "password" ? "text" : "password";
  });
  document.getElementById("btnToggleKey")?.addEventListener("click", () => {
    const inp = document.getElementById("adminKeyInput");
    if (inp) inp.type = inp.type === "password" ? "text" : "password";
  });

  async function submitLogin(payload, btn, label, clearFn) {
    btn.disabled = true;
    btn.textContent = "Checking…";
    document.getElementById("loginError")?.classList.add("hidden");
    try {
      const res = await fetch(`${API_BASE}/admin/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.token) {
        showLogin(res.status === 429 ? "Too many tries. Please wait a few minutes." : (data.error || "Wrong login details. Please try again."));
        return;
      }
      saveSession(data.token, data.expires_at);
      clearFn();
      showDashboard();
      await loadAllData();
    } catch {
      showLogin("Could not connect. Check your internet and try again.");
    } finally {
      btn.disabled = false;
      btn.textContent = label;
    }
  }
  document.getElementById("loginForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const u = document.getElementById("adminUserInput");
    const p = document.getElementById("adminPasswordInput");
    const btn = document.getElementById("btnLogin");
    if (!u?.value.trim() || !p?.value) return;
    await submitLogin({ username: u.value.trim(), password: p.value }, btn, "Sign In", () => { p.value = ""; });
  });
  document.getElementById("keyLoginForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const k = document.getElementById("adminKeyInput");
    const btn = document.getElementById("btnKeyLogin");
    if (!k?.value.trim()) return;
    await submitLogin({ admin_key: k.value.trim() }, btn, "Unlock with Key", () => { k.value = ""; });
  });
  function doLogout() {
    fetch(`${API_BASE}/admin/auth/logout`, { method: "POST" }).catch(() => {});
    clearSession();
    resetClientData();
    showLogin();
  }
  document.getElementById("btnLogout")?.addEventListener("click", doLogout);
  document.getElementById("btnLogoutMob")?.addEventListener("click", doLogout);

  // Navigation
  function switchSection(section, opts = {}) {
    if (!SECTION_META[section]) section = "summary";
    activeSection = section;
    document.querySelectorAll("[data-section]").forEach((btn) => {
      const match = btn.dataset.section === section;
      btn.classList.toggle("is-active", match);
      btn.setAttribute("aria-selected", match ? "true" : "false");
    });
    Object.keys(SECTION_META).forEach((s) => {
      document.getElementById(`sec-${s}`)?.classList.toggle("hidden", s !== section);
    });
    document.getElementById("pageTitle").textContent = SECTION_META[section].title;
    document.getElementById("pageSub").textContent = SECTION_META[section].sub;
    const hideDate = section === "inbox" || section === "system";
    document.getElementById("rangePills")?.classList.toggle("hidden", hideDate);

    if (opts.sub) {
      if (section === "inbox") setInboxSub(opts.sub);
      if (section === "people") setPeopleSub(opts.sub);
      if (section === "health") setHealthSub(opts.sub);
      if (section === "system") setSystemSub(opts.sub);
    }
    if (!opts.skipHash) {
      const h = section === "inbox" && activeInboxSub === "shopnames" ? "#shop-names" : `#${section}`;
      if (window.location.hash !== h) history.replaceState(null, "", h);
    }
    renderChartsOnly();
  }

  function bindSubTabs(groupId, prefix, setter, names) {
    document.getElementById(groupId)?.addEventListener("click", (e) => {
      const btn = e.target.closest(".sub-tab");
      if (!btn) return;
      const sub = btn.dataset.sub;
      setter(sub);
      document.querySelectorAll(`#${groupId} .sub-tab`).forEach((b) => {
        const m = b.dataset.sub === sub;
        b.classList.toggle("is-active", m);
        b.setAttribute("aria-selected", m ? "true" : "false");
      });
      names.forEach((n) => document.getElementById(`${prefix}-${n}`)?.classList.toggle("hidden", n !== sub));
      if (groupId === "healthSubTabs") renderHealth();
    });
  }
  function setPeopleSub(sub) {
    activePeopleSub = sub;
    document.querySelectorAll("#peopleSubTabs .sub-tab").forEach((b) => {
      const m = b.dataset.sub === sub;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-selected", m ? "true" : "false");
    });
    ["devices", "cities", "daily"].forEach((n) => document.getElementById(`people-${n}`)?.classList.toggle("hidden", n !== sub));
  }
  function setHealthSub(sub) {
    activeHealthSub = sub;
    document.querySelectorAll("#healthSubTabs .sub-tab").forEach((b) => {
      const m = b.dataset.sub === sub;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-selected", m ? "true" : "false");
    });
    renderHealth();
  }
  function setInboxSub(sub) {
    activeInboxSub = sub;
    document.querySelectorAll("#inboxSubTabs .sub-tab").forEach((b) => {
      const m = b.dataset.sub === sub;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-selected", m ? "true" : "false");
    });
    ["feedback", "shopnames"].forEach((n) => document.getElementById(`inbox-${n}`)?.classList.toggle("hidden", n !== sub));
  }
  function setSystemSub(sub) {
    activeSystemSub = sub;
    document.querySelectorAll("#systemSubTabs .sub-tab").forEach((b) => {
      const m = b.dataset.sub === sub;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-selected", m ? "true" : "false");
    });
    ["updates", "paid", "privacy"].forEach((n) => document.getElementById(`system-${n}`)?.classList.toggle("hidden", n !== sub));
  }

  document.getElementById("sidebarNav")?.addEventListener("click", (e) => {
    const b = e.target.closest("[data-section]");
    if (b) switchSection(b.dataset.section);
  });
  document.getElementById("mobileNav")?.addEventListener("click", (e) => {
    const b = e.target.closest("[data-section]");
    if (b) switchSection(b.dataset.section);
  });
  document.body.addEventListener("click", (e) => {
    const goto = e.target.closest("[data-goto]");
    if (goto) {
      switchSection(goto.dataset.goto, { sub: goto.dataset.gotoSub || undefined });
      window.scrollTo({ top: 0, behavior: "smooth" });
    }
    const retry = e.target.closest("[data-retry]");
    if (retry) loadAllData();
  });
  bindSubTabs("peopleSubTabs", "people", (s) => { activePeopleSub = s; }, ["devices", "cities", "daily"]);
  bindSubTabs("healthSubTabs", "health", (s) => { activeHealthSub = s; }, ["alerts", "ads", "usage"]);
  bindSubTabs("inboxSubTabs", "inbox", (s) => { activeInboxSub = s; }, ["feedback", "shopnames"]);
  bindSubTabs("systemSubTabs", "system", (s) => { activeSystemSub = s; }, ["updates", "paid", "privacy"]);

  // Loading Skeleton
  function showLoadingSkeletons() {
    const sk = (n) => Array.from({ length: n }).map(() => `<div class="kpi-card"><div class="kpi-label">&nbsp;</div><div class="kpi-skeleton"></div></div>`).join("");
    if (!lastOverview) document.getElementById("summaryKpis").innerHTML = sk(5);
    if (!lastVersions) document.getElementById("verKpis").innerHTML = sk(4);
  }

  // Data Fetcher (handles partial failures explicitly — zero fake empties)
  async function loadAllData() {
    if (!getSessionToken()) { showLogin("Please sign in to continue."); return; }
    showGlobalError("");
    showLoadingSkeletons();
    const btn = document.getElementById("btnRefresh");
    const lbl = document.getElementById("btnRefreshLabel");
    if (btn) btn.disabled = true;
    if (lbl) lbl.textContent = "Loading…";
    try {
      const safeFetch = async (url, auth = false, extra = {}) => {
        try {
          const r = await fetch(url, { ...(auth ? { headers: authHeaders() } : {}), ...extra });
          if (r.status === 401) return { __unauth: true };
          if (!r.ok) return { __err: `HTTP ${r.status}` };
          return { data: await r.json() };
        } catch {
          return { __err: "Network error" };
        }
      };
      const [ov, ver, act, rep, shop, inv, health, man, rc] = await Promise.all([
        safeFetch(`${API_BASE}/admin/analytics/overview?days=${selectedDays}`, true),
        safeFetch(`${API_BASE}/admin/analytics/versions?days=${selectedDays}`, true),
        safeFetch(`${API_BASE}/admin/analytics/actions?days=${selectedDays}`, true),
        safeFetch(`${API_BASE}/admin/reports?status=${encodeURIComponent(activeReportStatus)}`, true),
        safeFetch(`${API_BASE}/admin/shop-names?status=${encodeURIComponent(activeShopStatus)}`, true),
        safeFetch(`${API_BASE}/admin/privacy/inventory`, true),
        safeFetch(`${API_BASE}/health`),
        safeFetch(`${API_BASE}/models/manifest.json`),
        safeFetch(`${API_BASE}/models/remote_config.json`, false, { cache: "no-store" }),
      ]);
      if ([ov, ver, act, rep, shop, inv].some((x) => x.__unauth)) {
        clearSession();
        resetClientData();
        showLogin("Your session expired. Please sign in again.");
        return;
      }
      errorsByKey = {};
      if (ov.data) lastOverview = ov.data; else errorsByKey.overview = ov.__err;
      if (ver.data) lastVersions = ver.data; else errorsByKey.versions = ver.__err;
      if (act.data) lastActions = act.data; else errorsByKey.actions = act.__err;
      if (rep.data) { lastReports = rep.data.reports || []; lastReportCounts = rep.data.counts || {}; } else errorsByKey.reports = rep.__err;
      if (shop.data) lastShopData = shop.data; else errorsByKey.shop = shop.__err;
      if (inv.data) lastInventory = inv.data; else errorsByKey.inventory = inv.__err;
      if (health.data) lastHealth = health.data;
      if (man.data) lastManifest = man.data;
      if (rc.data) lastRemoteConfig = rc.data;

      if (errorsByKey.overview && !lastOverview) {
        showGlobalError("Could not load analytics data right now. Please tap Retry.");
      }
      const ts = document.getElementById("lastUpdatedLabel");
      if (ts) ts.textContent = `Updated ${new Date().toLocaleTimeString("en-IN", { hour: "2-digit", minute: "2-digit" })}`;
      renderAll();
    } finally {
      if (btn) btn.disabled = false;
      if (lbl) lbl.textContent = "Refresh";
    }
  }

  async function refreshReportsOnly() {
    const r = await fetch(`${API_BASE}/admin/reports?status=${encodeURIComponent(activeReportStatus)}`, { headers: authHeaders() }).catch(() => null);
    if (!r) { showToast("Could not refresh reports."); return; }
    if (r.status === 401) { doLogout(); return; }
    if (!r.ok) { showToast("Could not load reports."); return; }
    const j = await r.json();
    lastReports = j.reports || [];
    lastReportCounts = j.counts || {};
    updateBadges();
    renderReports();
  }

  async function refreshShopOnly() {
    const r = await fetch(`${API_BASE}/admin/shop-names?status=${encodeURIComponent(activeShopStatus)}`, { headers: authHeaders() }).catch(() => null);
    if (!r) { showToast("Could not refresh shop names."); return; }
    if (r.status === 401) { doLogout(); return; }
    if (!r.ok) { showToast("Could not load shop names."); return; }
    lastShopData = await r.json();
    updateBadges();
    renderShopNames();
  }

  // Rendering helpers
  function renderBarList(elId, rows, emptyText = "No data yet.") {
    const el = document.getElementById(elId);
    if (!el) return;
    if (!rows.length) { el.innerHTML = `<div class="empty-box" style="padding:12px 0;">${esc(emptyText)}</div>`; return; }
    const total = rows.reduce((a, b) => a + Number(b.value || 0), 0) || 1;
    el.innerHTML = rows.map((r) => {
      const pct = Math.min(100, (Number(r.value || 0) * 100) / total);
      return `<div class="bar-row">
        <span class="bar-label">${esc(r.label)}</span>
        <span class="bar-val">${fmtInt(r.value)} · ${pct.toFixed(0)}%</span>
        <div class="bar-track"><div class="bar-fill ${r.cls || ""}" style="width:${pct.toFixed(1)}%"></div></div>
      </div>`;
    }).join("");
  }

  function updateBadges() {
    const pRep = Number(lastReportCounts?.PENDING ?? lastOverview?.summary?.pending_reports ?? 0);
    const pShop = Number(lastShopData?.counts?.PENDING ?? 0);
    const total = pRep + pShop;
    const navC = document.getElementById("navInboxCount");
    const mobC = document.getElementById("mobInboxCount");
    const subR = document.getElementById("subRepBadge");
    const subS = document.getElementById("subShopBadge");
    if (navC) navC.textContent = total > 0 ? String(total) : "";
    if (mobC) mobC.textContent = total > 0 ? `(${total})` : "";
    if (subR) subR.textContent = pRep > 0 ? `(${pRep})` : "";
    if (subS) subS.textContent = pShop > 0 ? `(${pShop})` : "";

    const strip = document.getElementById("actionStrip");
    const stripTxt = document.getElementById("actionStripText");
    const stripLinks = document.getElementById("actionStripLinks");
    if (strip && stripTxt && stripLinks) {
      if (total > 0) {
        const parts = [];
        if (pRep > 0) parts.push(`${pRep} payment report${pRep === 1 ? "" : "s"}`);
        if (pShop > 0) parts.push(`${pShop} shop name${pShop === 1 ? "" : "s"}`);
        stripTxt.textContent = `Waiting for review: ${parts.join(" and ")}.`;
        stripLinks.innerHTML =
          (pRep > 0 ? `<button class="adm-btn adm-btn-sm" type="button" data-goto="inbox" data-goto-sub="feedback">Review Reports</button>` : "") +
          (pShop > 0 ? `<button class="adm-btn adm-btn-sm" type="button" data-goto="inbox" data-goto-sub="shopnames">Review Shop Names</button>` : "");
        strip.classList.remove("hidden");
      } else {
        strip.classList.add("hidden");
      }
    }
  }

  function renderAll() {
    updateBadges();
    renderSummary();
    renderVersions();
    populateVersionFilter();
    renderPeopleTable();
    renderCitiesTable();
    renderDailyTable();
    renderHealth();
    renderReports();
    renderShopNames();
    renderSystem();
  }

  function renderChartsOnly() {
    if (activeSection === "summary" && lastOverview) renderSummaryChart();
    if (activeSection === "versions" && lastVersions) renderVersionChart();
  }

  // 1. SUMMARY
  function renderSummary() {
    const kpiEl = document.getElementById("summaryKpis");
    const s = lastOverview?.summary;
    if (!s || !kpiEl) return;

    const proActive = Number(s.pro_lease_states?.ACTIVE ?? s.pro_active_users ?? 0);
    kpiEl.innerHTML = `
      <div class="kpi-card">
        <div class="kpi-label"><span>Daily Users</span><span class="badge badge-primary">${fmtPct(s.stickiness_pct)} return</span></div>
        <div class="kpi-value">${fmtInt(s.dau_today)}</div>
        <div class="kpi-foot">7 days: ${fmtInt(s.wau_7d)} · 30 days: ${fmtInt(s.mau_30d)}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Today's Ads</span><span class="badge badge-ok">Live</span></div>
        <div class="kpi-value">${fmtInt(s.today_ad_impressions)}</div>
        <div class="kpi-foot">Finished: ${fmtInt(s.today_ad_rewards)} · Failed: ${fmtInt(s.today_ad_load_failed)}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Ads Shown (${selectedDays}d)</span><span class="badge">${fmtInt(s.avg_daily_impressions)}/day</span></div>
        <div class="kpi-value">${fmtInt(s.total_ad_impressions)}</div>
        <div class="kpi-foot">Avg per user/day: ${s.avg_daily_impressions_per_active_user ?? 0}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Paid (Pro) Users</span></div>
        <div class="kpi-value">${fmtInt(proActive)}</div>
        <div class="kpi-foot">Free active users: ${fmtInt(s.free_active_users)}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Shop Payments (${selectedDays}d)</span></div>
        <div class="kpi-value">${fmtInr(s.total_credit_rupees)}</div>
        <div class="kpi-foot">${fmtInt(s.reporting_shops)} shops sharing · ${fmtInt(s.total_credit_count)} received</div>
      </div>`;

    // Version teaser (100% accurate from /versions endpoint!)
    if (lastVersions?.summary) {
      const vs = lastVersions.summary;
      renderBarList("sumVersionSplit", [
        { label: `Latest (${lastVersions.target?.latest_seen_label || "Newest"})`, value: vs.latest_users, cls: "" },
        { label: "Older / Earlier Builds", value: vs.older_users + vs.blocked_users, cls: "is-older" },
        ...(vs.unknown_users > 0 ? [{ label: "Unknown", value: vs.unknown_users, cls: "is-unknown" }] : []),
      ]);
    } else {
      const verMap = lastOverview?.breakdowns?.by_app_version || {};
      const rows = Object.entries(verMap).map(([k, v]) => ({ label: k === "unknown" ? "Unknown" : k, value: Number(v || 0) })).sort((a, b) => b.value - a.value);
      renderBarList("sumVersionSplit", rows);
    }

    // Voice Languages (100% independent denominator)
    const langs = lastOverview?.breakdowns?.by_language || {};
    renderBarList("sumLanguages", Object.entries(langs).map(([k, v]) => ({ label: langName(k), value: Number(v || 0) })).sort((a, b) => b.value - a.value));

    // Plan & Install Source shown SEPARATELY (fixes old 200% mixing bug!)
    const psWrap = document.getElementById("sumPlanSource");
    if (psWrap) {
      const tiers = lastOverview?.breakdowns?.by_plan_tier || {};
      const chans = lastOverview?.breakdowns?.by_channel || {};
      const mkMini = (title, items) => {
        const tot = items.reduce((a, b) => a + b.value, 0) || 1;
        return `<div style="margin-bottom:14px;">
          <div style="font-size:12px;font-weight:700;color:var(--muted);margin-bottom:8px;">${esc(title)}</div>
          <div class="bar-list">${items.map((r) => {
            const p = Math.min(100, (r.value * 100) / tot);
            return `<div class="bar-row"><span class="bar-label">${esc(r.label)}</span><span class="bar-val">${fmtInt(r.value)} · ${p.toFixed(0)}%</span><div class="bar-track"><div class="bar-fill ${r.cls || ""}" style="width:${p.toFixed(1)}%"></div></div></div>`;
          }).join("")}</div>
        </div>`;
      };
      psWrap.innerHTML =
        mkMini("Plan", [
          { label: "Free", value: Number(tiers.free || 0), cls: "" },
          { label: "Pro (Paid)", value: Number(tiers.pro || 0), cls: "is-green" },
        ]) +
        mkMini("Where Installed", [
          { label: "Google Play", value: Number(chans.playStore || 0), cls: "" },
          { label: "Direct APK", value: Number(chans.directApk || 0), cls: "is-older" },
        ]);
    }
    renderSummaryChart();
  }

  function buildBarSvg(wrap, series, renderBarsFn, legendEl, legendHtml) {
    if (!wrap) return;
    if (!series.length) {
      wrap.innerHTML = `<div class="empty-box">No activity in this date range yet.</div>`;
      if (legendEl) legendEl.innerHTML = "";
      return;
    }
    const width = Math.max(300, Math.round(wrap.clientWidth || 680));
    const height = 220;
    const padL = 42, padR = 12, padT = 18, padB = 30;
    const plotW = width - padL - padR;
    const plotH = height - padT - padB;
    const built = renderBarsFn({ width, height, padL, padR, padT, padB, plotW, plotH });
    const step = Math.max(1, Math.ceil(series.length / Math.max(4, Math.floor(plotW / 64))));
    const xLabels = series.map((d, i) => {
      if (i % step !== 0 && i !== series.length - 1) return "";
      const x = padL + (i + 0.5) * (plotW / series.length);
      return `<text x="${x.toFixed(1)}" y="${height - 8}" text-anchor="middle" font-size="11" fill="${esc(cssVar("--muted"))}">${esc(fmtDate(d.day_key))}</text>`;
    }).join("");

    wrap.innerHTML = `
      <svg viewBox="0 0 ${width} ${height}" width="${width}" height="${height}" role="img" aria-label="Chart">
        ${built.grid}
        ${built.bars}
        ${xLabels}
      </svg>
      <div class="chart-tip hidden"></div>`;
    if (legendEl && legendHtml != null) legendEl.innerHTML = legendHtml;

    const tip = wrap.querySelector(".chart-tip");
    wrap.querySelectorAll("[data-tip]").forEach((node) => {
      const show = () => {
        if (!tip) return;
        tip.textContent = node.getAttribute("data-tip") || "";
        tip.classList.remove("hidden");
      };
      node.addEventListener("mouseenter", show);
      node.addEventListener("click", (ev) => { ev.stopPropagation(); show(); });
      node.addEventListener("mouseleave", () => tip?.classList.add("hidden"));
    });
  }

  function renderSummaryChart() {
    const wrap = document.getElementById("summaryChartWrap");
    const leg = document.getElementById("summaryChartLegend");
    const series = lastOverview?.daily_series || [];
    const cfg = {
      dau: { label: "Daily Users", get: (d) => Number(d.dau || 0), fmt: (v) => fmtInt(Math.round(v)), color: cssVar("--chart-latest"), int: true },
      impressions: { label: "Ads Shown", get: (d) => Number(d.ad_impressions || 0), fmt: (v) => fmtInt(Math.round(v)), color: cssVar("--chart-older"), int: true },
      avg: { label: "Ads / User", get: (d) => Number(d.avg_impressions_per_user || 0), fmt: (v) => Number(v).toFixed(2), color: cssVar("--chart-latest"), int: false },
      rupees: { label: "Shop ₹", get: (d) => Number(d.credit_rupees || 0), fmt: (v) => fmtInr(Math.round(v)), color: cssVar("--green"), int: true },
    }[activeChartMetric] || { label: "Daily Users", get: (d) => Number(d.dau || 0), fmt: (v) => fmtInt(Math.round(v)), color: cssVar("--chart-latest"), int: true };

    const rawMax = Math.max(1, ...series.map(cfg.get));
    const maxVal = cfg.int ? Math.ceil(rawMax / 2) * 2 : rawMax;
    buildBarSvg(wrap, series, ({ padL, padT, plotW, plotH, width }) => {
      const grid = [0, 0.5, 1].map((t) => {
        const y = padT + plotH - t * plotH;
        const val = maxVal * t;
        return `<line x1="${padL}" y1="${y.toFixed(1)}" x2="${width - 12}" y2="${y.toFixed(1)}" stroke="${esc(cssVar("--border"))}" stroke-dasharray="${t === 0 ? "" : "3 3"}" />
          <text x="${padL - 6}" y="${(y + 4).toFixed(1)}" text-anchor="end" font-size="11" fill="${esc(cssVar("--muted"))}">${esc(cfg.fmt(val >= 1000 ? Math.round(val) : val))}</text>`;
      }).join("");
      const slotW = plotW / series.length;
      const bw = Math.max(4, Math.min(28, slotW * 0.64));
      const bars = series.map((d, i) => {
        const v = cfg.get(d);
        const h = (v / maxVal) * plotH;
        const x = padL + i * slotW + (slotW - bw) / 2;
        const y = padT + plotH - h;
        const tipTxt = `${fmtDate(d.day_key)} · ${cfg.label}: ${cfg.fmt(v)}`;
        return `<g data-tip="${esc(tipTxt)}" style="cursor:pointer;">
          <rect x="${(padL + i * slotW).toFixed(1)}" y="${padT}" width="${slotW.toFixed(1)}" height="${plotH}" fill="transparent" />
          <rect x="${x.toFixed(1)}" y="${y.toFixed(1)}" width="${bw.toFixed(1)}" height="${Math.max(v > 0 ? 2 : 0, h).toFixed(1)}" rx="4" fill="${esc(cfg.color)}" />
        </g>`;
      }).join("");
      return { grid, bars };
    }, leg, `<span class="legend-item"><span class="legend-dot" style="background:${esc(cfg.color)};"></span>${esc(cfg.label)}</span>`);
  }

  // 2. APP VERSIONS (dedicated section!)
  function renderVersions() {
    const kpiEl = document.getElementById("verKpis");
    const noticeEl = document.getElementById("verLegacyNotice");
    const tbody = document.getElementById("verTableBody");
    const langBody = document.getElementById("verLangBody");
    if (!kpiEl || !tbody) return;

    if (!lastVersions) {
      kpiEl.innerHTML = "";
      tbody.innerHTML = `<tr><td colspan="8" class="empty-box">${errorsByKey.versions ? "Could not load app version stats. Tap Refresh to try again." : "Loading…"}</td></tr>`;
      return;
    }

    const s = lastVersions.summary || {};
    const tgt = lastVersions.target || {};
    if (noticeEl) {
      if (!tgt.has_numeric_codes && s.total_users > 0) {
        noticeEl.textContent = "Note: Earlier app builds sent only the version name (for example, 1.0.0) without a build number. Future app releases will include the build number so newer and older 1.0.0 builds split automatically.";
        noticeEl.classList.remove("hidden");
      } else if (tgt.legacy_user_count > 0) {
        noticeEl.textContent = `${fmtInt(tgt.legacy_user_count)} device${tgt.legacy_user_count === 1 ? "" : "s"} are still on earlier builds that don't report a build number. They appear as "Earlier build" below.`;
        noticeEl.classList.remove("hidden");
      } else {
        noticeEl.classList.add("hidden");
      }
    }

    const minLabel = tgt.min_supported_version_code > 0 ? `Build ${tgt.min_supported_version_code}` : "Not set";
    kpiEl.innerHTML = `
      <div class="kpi-card">
        <div class="kpi-label"><span>On Latest Version</span><span class="badge badge-ok">${fmtPct(s.latest_pct)}</span></div>
        <div class="kpi-value">${fmtInt(s.latest_users)}</div>
        <div class="kpi-foot">${esc(tgt.latest_seen_label || "Newest seen")}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>On Older Builds</span><span class="badge badge-accent">${fmtPct(s.older_pct)}</span></div>
        <div class="kpi-value">${fmtInt(s.older_users)}</div>
        <div class="kpi-foot">Still working, behind latest</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Below Minimum</span><span class="badge ${s.blocked_users > 0 ? "badge-danger" : ""}">${fmtPct(s.blocked_pct)}</span></div>
        <div class="kpi-value">${fmtInt(s.blocked_users)}</div>
        <div class="kpi-foot">Min required: ${esc(minLabel)}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label"><span>Total Versions Seen</span></div>
        <div class="kpi-value">${fmtInt(s.versions_count)}</div>
        <div class="kpi-foot">Across ${fmtInt(s.total_users)} active people (${selectedDays}d)</div>
      </div>`;

    const rows = lastVersions.by_version || [];
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="8" class="empty-box">No active devices in this date range.</td></tr>`;
    } else {
      tbody.innerHTML = rows.map((v) => {
        const st = STATUS_META[v.status] || STATUS_META.unknown;
        const chanTxt = Object.entries(v.channels || {}).map(([c, n]) => `${c === "directApk" ? "Direct" : "Play"}: ${n}`).join(", ");
        return `<tr>
          <td class="sticky-col"><strong>${esc(v.label)}</strong>${chanTxt ? `<span class="cell-sub">${esc(chanTxt)}</span>` : ""}</td>
          <td><span class="badge ${st.cls}">${esc(st.label)}</span></td>
          <td class="num"><strong>${fmtInt(v.users)}</strong></td>
          <td class="num">${fmtPct(v.share_pct)}</td>
          <td class="num">${fmtInt(v.free_users)} / ${fmtInt(v.pro_users)}</td>
          <td class="num">${fmtPct(v.ad_fail_pct)}</td>
          <td>${esc(fmtDate(v.last_seen_day))}</td>
          <td class="num"><button class="adm-btn adm-btn-sm" type="button" data-filter-ver="${esc(v.version_key)}">View People →</button></td>
        </tr>`;
      }).join("");
      tbody.querySelectorAll("[data-filter-ver]").forEach((btn) => {
        btn.addEventListener("click", () => {
          const sel = document.getElementById("userVersionFilter");
          if (sel) sel.value = btn.getAttribute("data-filter-ver") || "all";
          switchSection("people", { sub: "devices" });
          renderPeopleTable();
        });
      });
    }

    if (langBody) {
      const lv = lastVersions.by_language_version || [];
      langBody.innerHTML = lv.length
        ? lv.map((r) => {
            const st = STATUS_META[r.status] || STATUS_META.unknown;
            return `<tr>
              <td class="sticky-col">${esc(langName(r.voice_lang))}</td>
              <td>${esc(r.label)}</td>
              <td><span class="badge ${st.cls}">${esc(st.label)}</span></td>
              <td class="num"><strong>${fmtInt(r.users)}</strong></td>
            </tr>`;
          }).join("")
        : `<tr><td colspan="4" class="empty-box">No language breakdown yet.</td></tr>`;
    }

    renderBarList("verChannels", (lastVersions.by_channel || []).map((c) => ({
      label: c.channel === "directApk" ? "Direct APK" : "Google Play Store",
      value: c.users,
      cls: c.channel === "directApk" ? "is-older" : "",
    })));
    renderVersionChart();
  }

  function renderVersionChart() {
    const wrap = document.getElementById("versionChartWrap");
    const series = lastVersions?.daily_series || [];
    const maxVal = Math.max(1, ...series.map((d) => Number(d.total_users || 0)));
    const cLatest = cssVar("--chart-latest");
    const cOlder = cssVar("--chart-older");
    const cBlocked = cssVar("--chart-blocked");
    const cUnknown = cssVar("--chart-unknown");

    buildBarSvg(wrap, series, ({ padL, padT, plotW, plotH, width }) => {
      const grid = [0, 0.5, 1].map((t) => {
        const y = padT + plotH - t * plotH;
        const val = Math.round(maxVal * t);
        return `<line x1="${padL}" y1="${y.toFixed(1)}" x2="${width - 12}" y2="${y.toFixed(1)}" stroke="${esc(cssVar("--border"))}" stroke-dasharray="${t === 0 ? "" : "3 3"}" />
          <text x="${padL - 6}" y="${(y + 4).toFixed(1)}" text-anchor="end" font-size="11" fill="${esc(cssVar("--muted"))}">${fmtInt(val)}</text>`;
      }).join("");
      const slotW = plotW / series.length;
      const bw = Math.max(4, Math.min(28, slotW * 0.64));
      const bars = series.map((d, i) => {
        const x = padL + i * slotW + (slotW - bw) / 2;
        let curY = padT + plotH;
        const seg = (val, color) => {
          const h = (Number(val || 0) / maxVal) * plotH;
          if (h <= 0) return "";
          curY -= h;
          return `<rect x="${x.toFixed(1)}" y="${curY.toFixed(1)}" width="${bw.toFixed(1)}" height="${Math.max(1.5, h).toFixed(1)}" fill="${esc(color)}" />`;
        };
        const rects = seg(d.unknown_users, cUnknown) + seg(d.blocked_users, cBlocked) + seg(d.older_users, cOlder) + seg(d.latest_users, cLatest);
        const tip = `${fmtDate(d.day_key)} · Latest: ${d.latest_users}, Older: ${d.older_users}, Below Min: ${d.blocked_users}, Unknown: ${d.unknown_users}`;
        return `<g data-tip="${esc(tip)}" style="cursor:pointer;">
          <rect x="${(padL + i * slotW).toFixed(1)}" y="${padT}" width="${slotW.toFixed(1)}" height="${plotH}" fill="transparent" />
          ${rects}
        </g>`;
      }).join("");
      return { grid, bars };
    }, null, null);
  }

  // 3. PEOPLE & CITIES
  function populateVersionFilter() {
    const sel = document.getElementById("userVersionFilter");
    if (!sel) return;
    const prev = sel.value || "all";
    const opts = new Map();
    (lastVersions?.by_version || []).forEach((v) => opts.set(v.version_key, `${v.label} (${v.users})`));
    (lastOverview?.users || []).forEach((u) => {
      const k = u.version_key || `${u.app_version || "unknown"}#${u.app_version_code || 0}`;
      if (!opts.has(k)) opts.set(k, u.version_label || u.app_version || "Unknown");
    });
    sel.innerHTML = `<option value="all">All Versions</option>` +
      Array.from(opts.entries()).map(([k, lbl]) => `<option value="${esc(k)}">${esc(lbl)}</option>`).join("");
    if (prev !== "all" && opts.has(prev)) sel.value = prev;
  }

  function getFilteredPeople() {
    let rows = [...(lastOverview?.users || [])];
    const aud = document.getElementById("userAudienceFilter")?.value || "all";
    const tier = document.getElementById("userTierFilter")?.value || "all";
    const ver = document.getElementById("userVersionFilter")?.value || "all";
    const q = (document.getElementById("userSearch")?.value || "").trim().toLowerCase();
    const sortBy = document.getElementById("userSort")?.value || "impressions";

    if (aud === "real") rows = rows.filter((u) => Number(u.active_days || 0) >= 2 && !u.is_us_test_candidate);
    if (aud === "no_bots") rows = rows.filter((u) => !u.is_us_test_candidate);
    if (tier !== "all") rows = rows.filter((u) => u.plan_tier === tier);
    if (ver !== "all") rows = rows.filter((u) => (u.version_key || `${u.app_version || "unknown"}#${u.app_version_code || 0}`) === ver);
    if (q) {
      rows = rows.filter((u) =>
        `${u.user_id_short} ${u.city} ${u.pincode} ${u.region} ${u.voice_lang} ${u.version_label || u.app_version}`.toLowerCase().includes(q)
      );
    }
    const sorters = {
      impressions: (a, b) => b.total_impressions - a.total_impressions,
      active_days: (a, b) => b.active_days - a.active_days,
      last_seen: (a, b) => String(b.last_seen_day || "").localeCompare(String(a.last_seen_day || "")),
      rupees: (a, b) => b.credit_rupees - a.credit_rupees,
      failures: (a, b) => b.ad_load_failed - a.ad_load_failed,
    };
    rows.sort(sorters[sortBy] || sorters.impressions);
    return rows;
  }

  function renderPeopleTable() {
    const tbody = document.getElementById("usersTableBody");
    const note = document.getElementById("usersNote");
    if (!tbody) return;
    const rows = getFilteredPeople();
    const total = Number(lastOverview?.summary?.active_users_in_range || rows.length);
    if (note) {
      note.textContent = `Showing ${fmtInt(rows.length)} of ${fmtInt(total)} active people${total > 200 ? " (top 200 loaded)" : ""}.`;
    }
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="11" class="empty-box">No matching devices. Try clearing a filter or choosing a longer date range.</td></tr>`;
      return;
    }
    tbody.innerHTML = rows.map((u) => {
      const citySub = u.location_source === "user" ? "Entered by shop" : u.location_source === "ip" ? "From internet" : "";
      const idTag = u.is_us_test_candidate ? `<span class="badge badge-warn">Test bot?</span>` : "";
      return `<tr>
        <td class="sticky-col"><code>${esc(u.user_id_short)}</code> ${idTag}</td>
        <td>${esc(u.city || "Unknown")}${citySub ? `<span class="cell-sub">${esc(citySub)}</span>` : ""}</td>
        <td><strong>${esc(u.version_label || u.app_version || "Unknown")}</strong><span class="cell-sub">${u.channel === "directApk" ? "Direct APK" : "Play Store"}</span></td>
        <td><span class="badge ${u.plan_tier === "pro" ? "badge-ok" : ""}">${u.plan_tier === "pro" ? "Pro" : "Free"}</span><span class="cell-sub">${esc(PASS_LABELS[u.pass_status] || u.pass_status || "")}</span></td>
        <td>${esc(langName(u.voice_lang))}</td>
        <td class="num">${fmtInt(u.active_days)}</td>
        <td class="num">${fmtInt(u.today_impressions)}</td>
        <td class="num"><strong>${fmtInt(u.total_impressions)}</strong></td>
        <td class="num">${fmtInt(u.ad_load_failed)}</td>
        <td class="num">${fmtInr(u.credit_rupees)}</td>
        <td>${esc(fmtDate(u.last_seen_day))}</td>
      </tr>`;
    }).join("");
  }

  function renderCitiesTable() {
    const tbody = document.getElementById("areasTableBody");
    if (!tbody) return;
    const q = (document.getElementById("areaSearch")?.value || "").trim().toLowerCase();
    const rows = (lastOverview?.areas || []).filter((a) => !q || `${a.city} ${a.pincode} ${a.region}`.toLowerCase().includes(q));
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="8" class="empty-box">No cities found for this range.</td></tr>`;
      return;
    }
    tbody.innerHTML = rows.map((a) => `<tr>
      <td class="sticky-col"><strong>${esc(a.city)}</strong><span class="cell-sub">${a.location_source === "user" ? "Entered by shop" : "From internet"}</span></td>
      <td>${esc(a.pincode === "UNSPECIFIED" ? "—" : a.pincode)}</td>
      <td>${esc(a.region || "—")}</td>
      <td class="num">${fmtInt(a.active_users)}</td>
      <td class="num">${fmtInt(a.reporting_shops)}</td>
      <td class="num">${fmtInt(a.total_ad_impressions)}</td>
      <td class="num">${fmtInr(a.avg_daily_credit_rupees_per_shop)}</td>
      <td class="num"><strong>${fmtInr(a.total_credit_rupees)}</strong></td>
    </tr>`).join("");
  }

  function renderDailyTable() {
    const tbody = document.getElementById("dailyTableBody");
    if (!tbody) return;
    const rows = [...(lastOverview?.daily_series || [])].reverse();
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="9" class="empty-box">No daily records yet.</td></tr>`;
      return;
    }
    tbody.innerHTML = rows.map((d) => `<tr>
      <td class="sticky-col"><strong>${esc(fmtDate(d.day_key))}</strong></td>
      <td class="num">${fmtInt(d.dau)}</td>
      <td class="num">${fmtInt(d.free_users)} / ${fmtInt(d.pro_users)}</td>
      <td class="num"><strong>${fmtInt(d.ad_impressions)}</strong></td>
      <td class="num">${fmtInt(d.ad_rewards)}</td>
      <td class="num">${fmtInt(d.ad_load_failed)}</td>
      <td class="num">${fmtInt(d.app_opens)}</td>
      <td class="num">${fmtInt(d.credit_count)}</td>
      <td class="num">${fmtInr(d.credit_rupees)}</td>
    </tr>`).join("");
  }

  // 4. APP HEALTH (3 clean separated sub-tabs!)
  function renderHealth() {
    const errBox = document.getElementById("healthError");
    const errTxt = document.getElementById("healthErrorText");
    if (errBox && errTxt) {
      if (errorsByKey.actions) {
        errTxt.textContent = "Could not load detailed health counts. Showing available data.";
        errBox.classList.remove("hidden");
      } else errBox.classList.add("hidden");
    }
    const wrap = document.getElementById("healthContent");
    if (!wrap) return;
    const act = lastActions || { totals: {}, dims: {}, oem_sdk_health: [], by_version: [] };
    const t = act.totals || {};

    if (activeHealthSub === "alerts") {
      const oemRows = (act.oem_sdk_health || []).map((r) => `<tr>
        <td class="sticky-col" style="text-transform:capitalize;"><strong>${esc(r.oem || "Other")}</strong></td>
        <td>${esc(androidLabel(r.os_sdk))}</td>
        <td class="num">${fmtInt(r.spoken)}</td>
        <td class="num">${fmtInt(r.dropped)}</td>
        <td class="num">${fmtInt(r.nls_disc)}</td>
      </tr>`).join("");
      const speedRows = (act.dims?.alert_spoken || []).slice(0, 12).map((d) => `<tr>
        <td class="sticky-col">${esc(d.dim)}</td><td class="num">${fmtInt(d.count)}</td>
      </tr>`).join("");
      wrap.innerHTML = `
        <div class="kpi-row">
          <div class="kpi-card"><div class="kpi-label">Alerts Spoken</div><div class="kpi-value">${fmtInt(t.alert_spoken)}</div><div class="kpi-foot">From phones sharing stats</div></div>
          <div class="kpi-card"><div class="kpi-label">Alerts Skipped</div><div class="kpi-value">${fmtInt(t.alert_skipped)}</div><div class="kpi-foot">Duplicates or quiet rules</div></div>
          <div class="kpi-card"><div class="kpi-label">Alerts Missed</div><div class="kpi-value">${fmtInt(t.alert_dropped)}</div><div class="kpi-foot">Dropped before speaking</div></div>
          <div class="kpi-card"><div class="kpi-label">Auto-Restart Worked</div><div class="kpi-value">${fmtInt(t.nls_rebind_ok)}</div><div class="kpi-foot">Stopped: ${fmtInt(t.nls_disconnected)} · Failed: ${fmtInt(t.nls_rebind_fail)}</div></div>
        </div>
        <div class="grid-2">
          <div class="surface-block">
            <div class="block-head"><div><h2>By Phone Brand &amp; Android</h2><p class="hint">Spots brands that pause PaySpeak in the background</p></div></div>
            <div class="table-wrap"><table class="adm-table"><thead><tr><th class="sticky-col">Brand</th><th>Android</th><th class="num">Spoken</th><th class="num">Missed</th><th class="num">Stopped</th></tr></thead><tbody>${oemRows || `<tr><td colspan="5" class="empty-box">No phone brand data yet.</td></tr>`}</tbody></table></div>
          </div>
          <div class="surface-block">
            <div class="block-head"><div><h2>Alert Speed Breakdown</h2><p class="hint">Time taken from payment to voice</p></div></div>
            <div class="table-wrap"><table class="adm-table"><thead><tr><th class="sticky-col">Bucket</th><th class="num">Count</th></tr></thead><tbody>${speedRows || `<tr><td colspan="2" class="empty-box">No speed samples yet.</td></tr>`}</tbody></table></div>
          </div>
        </div>`;
      return;
    }

    if (activeHealthSub === "ads") {
      const ov = lastOverview?.summary || {};
      const adNet = lastOverview?.breakdowns?.by_ad_network || {};
      const adFailRows = (lastOverview?.ad_health || []).map((r) => `<tr>
        <td class="sticky-col" style="text-transform:capitalize;">${esc(r.stage)}</td>
        <td><code>${esc(r.fail_code)}</code></td>
        <td style="text-transform:uppercase;">${esc(r.net_type)}</td>
        <td class="num"><strong>${fmtInt(r.count)}</strong></td>
      </tr>`).join("");
      wrap.innerHTML = `
        <div class="kpi-row">
          <div class="kpi-card"><div class="kpi-label">Ads Shown (${selectedDays}d)</div><div class="kpi-value">${fmtInt(ov.total_ad_impressions)}</div><div class="kpi-foot">${fmtInt(ov.unique_ad_watchers)} people watched ads</div></div>
          <div class="kpi-card"><div class="kpi-label">Ads Finished</div><div class="kpi-value">${fmtPct(ov.ad_completion_rate_pct)}</div><div class="kpi-foot">${fmtInt(ov.total_ad_rewards)} earned free time</div></div>
          <div class="kpi-card"><div class="kpi-label">Ad Load Failures</div><div class="kpi-value">${fmtInt(ov.total_ad_load_failed)}</div><div class="kpi-foot">Fail rate: ${fmtPct(ov.ad_fill_failure_rate_pct)}</div></div>
          <div class="kpi-card"><div class="kpi-label">Closed Ad Early</div><div class="kpi-value">${fmtInt(t.ad_dismiss_no_reward)}</div><div class="kpi-foot">Tapped watch: ${fmtInt(t.ad_watch_tap)}</div></div>
        </div>
        <div class="grid-2">
          <div class="surface-block">
            <div class="block-head"><div><h2>Ad Networks</h2><p class="hint">Share of ads shown</p></div></div>
            <div id="healthAdNet" class="bar-list"></div>
          </div>
          <div class="surface-block">
            <div class="block-head"><div><h2>Why Ads Failed to Load</h2><p class="hint">Grouped by step, reason, and connection</p></div></div>
            <div class="table-wrap"><table class="adm-table"><thead><tr><th class="sticky-col">Step</th><th>Reason</th><th>Network</th><th class="num">Count</th></tr></thead><tbody>${adFailRows || `<tr><td colspan="4" class="empty-box">No ad failures recorded.</td></tr>`}</tbody></table></div>
          </div>
        </div>`;
      renderBarList("healthAdNet", Object.entries(adNet).map(([k, v]) => ({ label: k, value: Number(v || 0) })));
      return;
    }

    // Usage sub-tab
    const eventRows = Object.entries(t)
      .filter(([, v]) => Number(v) > 0)
      .sort((a, b) => Number(b[1]) - Number(a[1]))
      .map(([k, v]) => `<tr><td class="sticky-col">${esc(EVENT_LABELS[k] || k.replace(/_/g, " "))}</td><td class="num"><strong>${fmtInt(v)}</strong></td></tr>`)
      .join("");
    const verUsageRows = (act.by_version || []).map((v) => `<tr>
      <td class="sticky-col"><strong>${esc(v.app_version)}</strong></td>
      <td class="num">${fmtInt(v.spoken)}</td>
      <td class="num">${fmtInt(v.dropped)}</td>
      <td class="num">${fmtInt(v.nls_disc)}</td>
      <td class="num">${fmtInt(v.total_events)}</td>
    </tr>`).join("");
    wrap.innerHTML = `
      <div class="grid-2">
        <div class="surface-block">
          <div class="block-head"><div><h2>Steps &amp; Button Taps</h2><p class="hint">Counts from phones that turned on Improve Detection</p></div></div>
          <div class="table-wrap"><table class="adm-table"><thead><tr><th class="sticky-col">Action</th><th class="num">Count</th></tr></thead><tbody>${eventRows || `<tr><td colspan="2" class="empty-box">No usage counts yet.</td></tr>`}</tbody></table></div>
        </div>
        <div class="surface-block">
          <div class="block-head"><div><h2>Health by App Version</h2><p class="hint">Compare spoken vs missed alerts across versions</p></div></div>
          <div class="table-wrap"><table class="adm-table"><thead><tr><th class="sticky-col">Version</th><th class="num">Spoken</th><th class="num">Missed</th><th class="num">Stopped</th><th class="num">Total</th></tr></thead><tbody>${verUsageRows || `<tr><td colspan="5" class="empty-box">No version health counts yet.</td></tr>`}</tbody></table></div>
        </div>
      </div>`;
  }

  // 5. INBOX — REPORTS
  function renderReports() {
    const wrap = document.getElementById("reportsList");
    if (!wrap) return;
    const archBtn = document.getElementById("btnArchiveTrained");
    const trainedCnt = Number(lastReportCounts.TRAINED || 0) + Number(lastReportCounts.TRAINED_AND_PUBLISHED || 0);
    if (archBtn) {
      archBtn.disabled = trainedCnt === 0;
      archBtn.textContent = trainedCnt > 0 ? `Move ${trainedCnt} Trained to Log` : "Move Trained to Log";
    }
    if (!lastReports.length) {
      wrap.innerHTML = `<div class="empty-box"><strong>All caught up</strong>No payment reports in this filter.</div>`;
      return;
    }
    const statusBadge = {
      PENDING: ["Waiting", "badge-warn"],
      APPROVED: ["Approved", "badge-ok"],
      REJECTED: ["Rejected", "badge-danger"],
      TRAINED: ["Trained", "badge-primary"],
      TRAINED_AND_PUBLISHED: ["Trained", "badge-primary"],
      ARCHIVED: ["Saved Log", ""],
    };
    wrap.innerHTML = lastReports.map((r) => {
      const rid = r.id || r.original_id;
      const [sLabel, sCls] = statusBadge[r.status] || [r.status, ""];
      const typeLabel = r.report_type === "FALSE_POSITIVE" ? "Wrongly Announced" : "Missed Payment";
      const verTxt = r.app_version ? ` · App ${r.app_version}${r.app_version_code > 0 ? ` (Build ${r.app_version_code})` : ""}` : "";
      const isPendingOrApproved = r.status === "PENDING" || r.status === "APPROVED";
      const actions = isPendingOrApproved ? `
        <div class="item-actions">
          <select id="rep_intent_${rid}" class="adm-select" aria-label="Correct label">
            ${Object.entries(INTENT_LABELS).filter(([k]) => k !== "NOT_A_PAYMENT" && k !== "MISSED_PAYMENT" && k !== "WRONG_AMOUNT" && k !== "WRONG_SENDER").map(([k, lbl]) =>
              `<option value="${k}" ${(r.target_intent || "SPAM_OR_PROMO") === k ? "selected" : ""}>${esc(lbl)}</option>`
            ).join("")}
          </select>
          <input id="rep_amt_${rid}" class="adm-input" style="width:120px;" placeholder="Amount ₹" value="${esc(r.target_amount_str || "")}" />
          <input id="rep_snd_${rid}" class="adm-input" style="width:150px;" placeholder="Sender" value="${esc(r.target_sender_str || "")}" />
          <button class="adm-btn adm-btn-primary adm-btn-sm" type="button" data-approve="${rid}">Approve</button>
          <button class="adm-btn adm-btn-danger adm-btn-sm" type="button" data-reject="${rid}">Reject</button>
          ${r.status === "APPROVED" ? `<button class="adm-btn adm-btn-sm" type="button" data-mark-trained="${rid}">Mark Trained</button>` : ""}
        </div>` : "";
      return `<div class="item-row">
        <div class="item-head">
          <div class="item-badges">
            <strong>#${rid}</strong>
            <span class="badge ${sCls}">${esc(sLabel)}</span>
            <span class="badge">${esc(typeLabel)}</span>
            <span class="badge">${esc(r.app_name || r.source || "")}</span>
          </div>
          <span style="font-size:12px;color:var(--muted);">Seen ${fmtInt(r.occurrence_count || 1)}×${esc(verTxt)}</span>
        </div>
        <div class="item-meta">${esc(INTENT_LABELS[r.sub_reason] || r.sub_reason || "")} · Sender code: <code>${esc(r.source_identifier || "—")}</code>${r.trained_model_version ? ` · Model ${esc(r.trained_model_version)}` : ""}</div>
        <pre class="msg-quote">${esc(r.message_text)}</pre>
        ${actions}
      </div>`;
    }).join("");

    wrap.querySelectorAll("[data-approve]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-approve");
        btn.disabled = true;
        try {
          const res = await fetch(`${API_BASE}/admin/reports/${id}/approve`, {
            method: "POST",
            headers: authHeaders(),
            body: JSON.stringify({
              target_intent: document.getElementById(`rep_intent_${id}`)?.value || "SPAM_OR_PROMO",
              target_amount_str: document.getElementById(`rep_amt_${id}`)?.value || "",
              target_sender_str: document.getElementById(`rep_snd_${id}`)?.value || "",
            }),
          });
          if (!res.ok) { showToast("Could not approve report."); return; }
          showToast(`Approved report #${id}.`);
          await refreshReportsOnly();
        } finally { btn.disabled = false; }
      });
    });
    wrap.querySelectorAll("[data-reject]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-reject");
        btn.disabled = true;
        try {
          const res = await fetch(`${API_BASE}/admin/reports/${id}/reject`, { method: "POST", headers: authHeaders() });
          if (!res.ok) { showToast("Could not reject report."); return; }
          showToast(`Rejected report #${id}.`);
          await refreshReportsOnly();
        } finally { btn.disabled = false; }
      });
    });
    wrap.querySelectorAll("[data-mark-trained]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = Number.parseInt(btn.getAttribute("data-mark-trained") || "0", 10);
        const ver = await askModal({
          title: "Mark report as trained",
          body: "Enter the detection model version that includes this fix.",
          confirmLabel: "Save",
          inputDefault: lastHealth?.active_ner_version || "v1",
          inputPlaceholder: "e.g. v1",
        });
        if (!ver) return;
        btn.disabled = true;
        try {
          const res = await fetch(`${API_BASE}/admin/reports/mark-trained`, {
            method: "POST",
            headers: authHeaders(),
            body: JSON.stringify({ ids: [id], trained_model_version: ver }),
          });
          const data = await res.json().catch(() => ({}));
          showToast(res.ok ? `Marked #${id} as trained (${ver}).` : (data.error || "Could not update report."));
          await refreshReportsOnly();
        } finally { btn.disabled = false; }
      });
    });
  }

  // 5B. INBOX — SHOP NAMES
  function renderShopNames() {
    const endingMap = new Map((lastShopData?.endings || []).map((e) => [e.id, e]));
    const langs = lastShopData?.langs || ["en", "hi", "mr", "gu", "bn", "kn", "te"];
    const wrap = document.getElementById("shopRequestsList");
    const msgEl = document.getElementById("shopActionMsg");
    const showShopMsg = (m, isErr = false) => {
      if (!msgEl) return;
      msgEl.textContent = m;
      msgEl.className = `alert-box ${isErr ? "alert-danger" : "alert-info"} mb-14`;
      msgEl.classList.remove("hidden");
    };

    if (wrap) {
      const reqs = lastShopData?.requests || [];
      if (!reqs.length) {
        wrap.innerHTML = `<div class="empty-box"><strong>No shop name requests</strong>Requests from Pro users appear here for review.</div>`;
      } else {
        wrap.innerHTML = reqs.map((r) => {
          const endLabel = endingMap.get(r.ending_id)?.label || r.ending_id;
          if (r.status === "REJECTED") {
            return `<div class="item-row">
              <div class="item-head">
                <div class="item-badges">
                  <strong>#${r.id} · ${esc(r.corrected_name || r.raw_name)}</strong>
                  <span class="badge badge-danger">Rejected</span>
                  <span class="badge">${esc(endLabel)}</span>
                </div>
                <span style="font-size:12px;color:var(--muted);">${esc(fmtTime(r.reviewed_at || r.created_at))}</span>
              </div>
              ${r.reject_reason ? `<div class="item-meta">Reason: ${esc(r.reject_reason)}</div>` : ""}
            </div>`;
          }
          const readySet = new Set(r.langs_ready || []);
          const approved = r.status === "APPROVED_CACHED";
          const preview = (r.spoken_text && r.spoken_text[r.preferred_lang]) || r.corrected_name || r.raw_name;
          const cliCmd = `python3 tools/voicepack/generate_shop_name.py --request-id ${r.id}`;
          const langInputs = langs.map((l) => {
            const val = (r.spoken_text && r.spoken_text[l]) || "";
            const ok = readySet.has(l);
            return `<div class="sn-lang-row">
              <span class="badge ${ok ? "badge-ok" : ""}" style="justify-content:center;">${esc(l.toUpperCase())}${ok ? " OK" : ""}</span>
              <input class="adm-input" data-sn-lang="${esc(l)}" data-sn-req="${r.id}" value="${esc(val)}" placeholder="Spoken text for ${esc(l)}" />
              <label class="adm-btn adm-btn-sm" style="cursor:pointer;">
                Upload
                <input type="file" accept=".psvp,application/octet-stream" data-sn-upload="${r.id}" data-sn-upload-lang="${esc(l)}" style="display:none;" />
              </label>
            </div>`;
          }).join("");

          return `<div class="item-row">
            <div class="item-head">
              <div class="item-badges">
                <strong>#${r.id} · ${esc(r.corrected_name || r.raw_name)}</strong>
                <span class="badge ${approved ? "badge-ok" : "badge-warn"}">${approved ? "Approved" : "Waiting"}</span>
                <span class="badge">${esc(endLabel)}</span>
                <span class="badge">${readySet.size}/${langs.length} voices</span>
                ${r.email_notified ? `<span class="badge badge-ok">Email sent</span>` : `<span class="badge">No email</span>`}
              </div>
              <span style="font-size:12px;color:var(--muted);">${esc(fmtTime(r.created_at))}</span>
            </div>
            <div class="item-meta">Greeting (${esc(langName(r.preferred_lang))}): <strong>&ldquo;${esc(preview)}&rdquo;</strong></div>
            ${r.has_voice_note ? `<div class="sn-note-bar">
              <span>Optional voice note (${Math.max(1, Math.round((r.pronunciation_bytes || 0) / 1024))} KB — deleted after review)</span>
              <button class="adm-btn adm-btn-sm" type="button" data-sn-play="${r.id}">Play Note</button>
              <audio controls preload="none" id="snAudio_${r.id}" style="height:32px;max-width:240px;" class="hidden"></audio>
            </div>` : ""}
            <div style="margin-top:10px;">
              <label class="adm-field-label">Display Name</label>
              <input class="adm-input" data-sn-name="${r.id}" value="${esc(r.corrected_name || r.raw_name)}" maxlength="40" style="width:100%;max-width:340px;" />
            </div>
            <details ${!approved ? "open" : ""} style="margin-top:10px;">
              <summary style="cursor:pointer;font-size:13px;font-weight:700;color:var(--primary);">Voice clips &amp; spoken lines (${readySet.size}/${langs.length} ready)</summary>
              ${langInputs}
            </details>
            <div class="item-actions">
              ${!approved ? `<button class="adm-btn adm-btn-primary adm-btn-sm" type="button" data-sn-approve="${r.id}">Approve (${readySet.size}/${langs.length})</button>` : ""}
              ${r.status === "PENDING" ? `<input class="adm-input" data-sn-reason="${r.id}" placeholder="Short friendly reject reason…" style="min-width:210px;" />
              <button class="adm-btn adm-btn-danger adm-btn-sm" type="button" data-sn-reject="${r.id}">Reject</button>` : ""}
            </div>
            <details class="dev-fold">
              <summary>Developer tools</summary>
              <div style="margin-top:8px;display:flex;flex-wrap:wrap;gap:8px;align-items:center;">
                <code>${esc(cliCmd)}</code>
                <button class="adm-btn adm-btn-sm" type="button" data-sn-copy="${esc(cliCmd)}">Copy command</button>
              </div>
              <div class="item-meta">Ref: <code>${esc(r.name_key)}</code> · Device: <code>${esc(r.device_id_short)}</code></div>
            </details>
          </div>`;
        }).join("");

        wrap.querySelectorAll("[data-sn-copy]").forEach((btn) => {
          btn.addEventListener("click", async () => {
            const cmd = btn.getAttribute("data-sn-copy") || "";
            try { await navigator.clipboard.writeText(cmd); } catch { /* ignore */ }
            showToast("Command copied.");
          });
        });
        wrap.querySelectorAll("[data-sn-play]").forEach((btn) => {
          btn.addEventListener("click", async () => {
            const id = btn.getAttribute("data-sn-play");
            const audioEl = document.getElementById(`snAudio_${id}`);
            if (!audioEl) return;
            btn.disabled = true;
            try {
              const res = await fetch(`${API_BASE}/admin/shop-names/${id}/note`, { headers: authHeaders(false) });
              if (!res.ok) { showShopMsg("Voice note is no longer available.", true); return; }
              const blob = await res.blob();
              audioEl.src = URL.createObjectURL(blob);
              audioEl.classList.remove("hidden");
              audioEl.play().catch(() => {});
            } finally { btn.disabled = false; }
          });
        });
        wrap.querySelectorAll("[data-sn-upload]").forEach((inp) => {
          inp.addEventListener("change", async () => {
            const file = inp.files?.[0];
            if (!file) return;
            const id = inp.getAttribute("data-sn-upload");
            const lang = inp.getAttribute("data-sn-upload-lang");
            showShopMsg(`Uploading ${lang.toUpperCase()} clip for #${id}…`);
            const res = await fetch(`${API_BASE}/admin/shop-names/${id}/audio/${lang}`, {
              method: "PUT",
              headers: { "Content-Type": "application/octet-stream", Authorization: `Bearer ${getSessionToken()}` },
              body: await file.arrayBuffer(),
            });
            const data = await res.json().catch(() => ({}));
            showShopMsg(res.ok ? `Uploaded ${lang.toUpperCase()} clip.` : (data.error || "Upload failed."), !res.ok);
            await refreshShopOnly();
          });
        });
        wrap.querySelectorAll("[data-sn-approve]").forEach((btn) => {
          btn.addEventListener("click", async () => {
            const id = btn.getAttribute("data-sn-approve");
            const nameInp = wrap.querySelector(`[data-sn-name="${id}"]`);
            const spoken = {};
            wrap.querySelectorAll(`[data-sn-req="${id}"]`).forEach((inp) => { spoken[inp.getAttribute("data-sn-lang")] = inp.value; });
            btn.disabled = true;
            const res = await fetch(`${API_BASE}/admin/shop-names/${id}/approve`, {
              method: "POST",
              headers: authHeaders(),
              body: JSON.stringify({ corrected_name: nameInp?.value || "", spoken_text: spoken }),
            });
            const data = await res.json().catch(() => ({}));
            showShopMsg(res.ok ? `Approved "${data.display_name}". Voice note cleaned up.` : (data.error || "Approve failed."), !res.ok);
            await refreshShopOnly();
          });
        });
        wrap.querySelectorAll("[data-sn-reject]").forEach((btn) => {
          btn.addEventListener("click", async () => {
            const id = btn.getAttribute("data-sn-reject");
            const reason = wrap.querySelector(`[data-sn-reason="${id}"]`)?.value || "";
            const ok = await askModal({
              title: "Reject shop name request?",
              body: "Any attached voice note will be deleted permanently.",
              confirmLabel: "Reject",
              danger: true,
            });
            if (!ok) return;
            btn.disabled = true;
            const res = await fetch(`${API_BASE}/admin/shop-names/${id}/reject`, {
              method: "POST",
              headers: authHeaders(),
              body: JSON.stringify({ reject_reason: reason }),
            });
            showShopMsg(res.ok ? `Rejected #${id}.` : "Could not reject request.", !res.ok);
            await refreshShopOnly();
          });
        });
      }
    }

    const cacheTbody = document.getElementById("shopCacheTbody");
    if (cacheTbody) {
      const ready = (lastShopData?.cache || []).filter((c) => c.status === "READY");
      cacheTbody.innerHTML = ready.length
        ? ready.map((c) => `<tr>
            <td class="sticky-col"><strong>${esc(c.display_name)}</strong></td>
            <td>${esc(endingMap.get(c.ending_id)?.label || c.ending_id)}</td>
            <td>${esc((c.langs_ready || []).map((l) => l.toUpperCase()).join(", ") || "—")}</td>
            <td class="num">${fmtInt(c.use_count)}</td>
            <td>${esc(fmtTime(c.updated_at))}</td>
          </tr>`).join("")
        : `<tr><td colspan="5" class="empty-box">No approved reusable names saved yet.</td></tr>`;
    }
  }

  // 6. UPDATES & SYSTEM
  function renderSystem() {
    // Update Policy
    const minInp = document.getElementById("rcMinVersion");
    const recInp = document.getElementById("rcRecVersion");
    const autoSel = document.getElementById("rcOptionalAutoPrompt");
    const coolInp = document.getElementById("rcOptionalCooldownHours");
    const badge = document.getElementById("rcStatusBadge");
    if (lastRemoteConfig) {
      const minV = Math.max(1, Number.parseInt(String(lastRemoteConfig.min_supported_version_code || 1), 10) || 1);
      const recV = Math.max(minV, Number.parseInt(String(lastRemoteConfig.recommended_version_code || minV), 10) || minV);
      const autoPrompt = lastRemoteConfig.optional_update_auto_prompt !== false;
      const coolHrs = Number.isFinite(Number(lastRemoteConfig.optional_update_cooldown_hours)) ? Math.max(0, Math.min(720, Math.trunc(Number(lastRemoteConfig.optional_update_cooldown_hours)))) : 24;
      if (minInp) minInp.value = String(minV);
      if (recInp) recInp.value = String(recV);
      if (autoSel) autoSel.value = autoPrompt ? "true" : "false";
      if (coolInp) coolInp.value = String(coolHrs);
      if (badge) {
        badge.textContent = minV > 1 ? `Required < Build ${minV}` : autoPrompt ? "Gentle Reminder" : "No Popup";
        badge.className = minV > 1 ? "badge badge-warn" : "badge badge-ok";
      }
      renderUpdatePreview();
    }

    // Paid Accounts
    const proBody = document.getElementById("proLeasesBody");
    const showAdv = document.getElementById("toggleProAdvanced")?.checked === true;
    document.querySelectorAll(".pro-adv").forEach((el) => el.classList.toggle("hidden", !showAdv));
    if (proBody) {
      const leases = lastOverview?.pro_leases || [];
      proBody.innerHTML = leases.length
        ? leases.map((l) => {
            const state = String(l.subscription_state || "ACTIVE").replace("SUBSCRIPTION_STATE_", "").replace(/_/g, " ");
            return `<tr>
              <td class="sticky-col"><code>${esc(l.user_short_id)}</code></td>
              <td>${esc(l.device_hint || "Android Phone")}</td>
              <td>${esc(l.plan_id === "yearly" ? "Yearly" : l.plan_id === "monthly" ? "Monthly" : l.plan_id)}</td>
              <td><span class="badge ${state.includes("ACTIVE") ? "badge-ok" : "badge-warn"}">${esc(state)}</span>${l.is_test_purchase ? ` <span class="badge">Test</span>` : ""}</td>
              <td>${l.expiry_time_ms > 0 ? esc(fmtTime(l.expiry_time_ms)) : "—"}</td>
              ${showAdv ? `<td><code>${esc(l.token_prefix || "—")}</code></td>` : ""}
              <td>${esc(fmtTime(l.verified_at || l.updated_at))}</td>
            </tr>`;
          }).join("")
        : `<tr><td colspan="${showAdv ? 7 : 6}" class="empty-box">No active paid phones in the last 30 days.</td></tr>`;
    }

    // Saved Data & Cleanup
    const invMeta = document.getElementById("privacyInvMeta");
    const invBody = document.getElementById("privacyInvBody");
    if (invMeta && lastInventory) invMeta.textContent = `Auto-cleanup runs ${lastInventory.cron_schedule || "daily at 09:00 IST"}.`;
    if (invBody) {
      const tables = lastInventory?.tables || [];
      invBody.innerHTML = tables.length
        ? tables.map((t) => `<tr>
            <td class="sticky-col"><strong>${esc(TABLE_LABELS[t.name] || t.name)}</strong><span class="cell-sub">${esc(t.name)}</span></td>
            <td>${esc(t.mode)}</td>
            <td class="num">${fmtInt(t.rows)}</td>
            <td>${esc(t.oldest || "—")}</td>
            <td>${t.retention_days > 0 ? `After ${t.retention_days} days` : "Permanent / Auto"}</td>
          </tr>`).join("")
        : `<tr><td colspan="5" class="empty-box">${errorsByKey.inventory ? "Could not load data list." : "Loading…"}</td></tr>`;
    }

    // Voice & Model Files
    const manBody = document.getElementById("manifestBody");
    if (manBody) {
      const artMap = lastManifest?.artifacts || lastManifest?.models || {};
      const items = Array.isArray(artMap)
        ? artMap
        : Object.entries(artMap).map(([id, m]) => ({ id, ...(m || {}) }));
      manBody.innerHTML = items.length
        ? items.map((a) => {
            const ver = String(a.version || "v1");
            const sizeB = Number(a.sizeBytes ?? a.size_bytes ?? 0);
            return `<tr>
              <td class="sticky-col"><strong>${esc(a.id || a.name || "—")}</strong></td>
              <td>${esc(ver.startsWith("v") ? ver : `v${ver}`)}</td>
              <td class="num">${sizeB > 0 ? `${(sizeB / 1048576).toFixed(1)} MB` : "—"}</td>
              <td><code>${esc(a.url || a.path || "—")}</code></td>
            </tr>`;
          }).join("")
        : `<tr><td colspan="4" class="empty-box">No published files found.</td></tr>`;
    }
  }

  function renderUpdatePreview() {
    const pre = document.getElementById("rcPolicyPreview");
    if (!pre) return;
    const minV = Number.parseInt(document.getElementById("rcMinVersion")?.value || "1", 10);
    const recV = Number.parseInt(document.getElementById("rcRecVersion")?.value || "1", 10);
    const autoPrompt = (document.getElementById("rcOptionalAutoPrompt")?.value || "true") === "true";
    const coolHrs = Number.parseInt(document.getElementById("rcOptionalCooldownHours")?.value || "24", 10);
    if (!Number.isInteger(minV) || minV < 1 || !Number.isInteger(recV) || recV < minV || !Number.isInteger(coolHrs) || coolHrs < 0 || coolHrs > 720) {
      pre.textContent = "Check values: Minimum >= 1, Recommended >= Minimum, Wait 0 to 720 hours.";
      return;
    }
    document.querySelectorAll(".preset-card").forEach((c) => c.classList.remove("is-selected"));
    if (minV > 1) document.querySelector('[data-preset="force"]')?.classList.add("is-selected");
    else if (autoPrompt) document.querySelector('[data-preset="gentle"]')?.classList.add("is-selected");
    else document.querySelector('[data-preset="silent"]')?.classList.add("is-selected");

    const lines = [];
    const waitTxt = coolHrs === 0 ? "asks again on next open" : `waits ${coolHrs}h after dismissal`;
    if (minV > 1) {
      lines.push(`• Builds below ${minV}: Users MUST update from Google Play to keep using PaySpeak.`);
      const aff = (lastVersions?.by_version || []).filter((v) => v.app_version_code > 0 && v.app_version_code < minV).reduce((a, b) => a + b.users, 0);
      if (aff > 0) lines.push(`  (${fmtInt(aff)} active device${aff === 1 ? "" : "s"} reporting build numbers will be blocked.)`);
    } else {
      lines.push("• No user is blocked on launch.");
    }
    if (recV > minV) {
      const rangeLbl = recV - 1 === minV ? `Build ${minV}` : `Builds ${minV}–${recV - 1}`;
      lines.push(`• ${rangeLbl}: Show a dismissible reminder (${waitTxt}).`);
    }
    lines.push(autoPrompt
      ? `• Newer Play releases (${Math.max(minV, recV)}+): Gentle dismissible reminder (${waitTxt}).`
      : `• Newer Play releases (${Math.max(minV, recV)}+): Silent — no popup on launch.`);
    pre.textContent = lines.join("\n");
  }

  // CSV Exports (formula-injection safe)
  function downloadCsv(filename, headers, rows) {
    const safeCell = (v) => {
      let s = String(v == null ? "" : v);
      if (/^[=+\-@\t\r]/.test(s)) s = "'" + s;
      return `"${s.replace(/"/g, '""')}"`;
    };
    const csv = [headers.map(safeCell).join(","), ...rows.map((r) => r.map(safeCell).join(","))].join("\n");
    const blob = new Blob([csv], { type: "text/csv;charset=utf-8;" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(() => URL.revokeObjectURL(a.href), 1500);
  }
  document.getElementById("btnExportVersions")?.addEventListener("click", () => {
    const rows = (lastVersions?.by_version || []).map((v) => [
      v.label, v.app_version, v.app_version_code, v.status, v.users, v.share_pct, v.free_users, v.pro_users, v.ad_fail_pct, v.last_seen_day,
    ]);
    downloadCsv(`payspeak-versions-${selectedDays}d.csv`, ["Label", "Version", "BuildCode", "Status", "Users", "SharePct", "Free", "Pro", "AdFailPct", "LastSeen"], rows);
  });
  document.getElementById("btnExportUsers")?.addEventListener("click", () => {
    const rows = getFilteredPeople().map((u) => [
      u.user_id_short, u.city, u.location_source, u.version_label || u.app_version, u.channel, u.plan_tier, u.voice_lang, u.active_days, u.today_impressions, u.total_impressions, u.ad_load_failed, u.credit_rupees, u.last_seen_day,
    ]);
    downloadCsv(`payspeak-people-${selectedDays}d.csv`, ["ID", "City", "CitySource", "Version", "Source", "Plan", "Language", "ActiveDays", "AdsToday", "TotalAds", "AdFails", "ShopINR", "LastSeen"], rows);
  });
  document.getElementById("btnExportAreas")?.addEventListener("click", () => {
    const rows = (lastOverview?.areas || []).map((a) => [a.city, a.pincode, a.region, a.active_users, a.reporting_shops, a.total_ad_impressions, a.avg_daily_credit_rupees_per_shop, a.total_credit_rupees]);
    downloadCsv(`payspeak-cities-${selectedDays}d.csv`, ["City", "Pincode", "State", "People", "ShopsSharing", "AdsShown", "AvgINRPerDayPerShop", "TotalINR"], rows);
  });

  // Event bindings
  document.getElementById("rangePills")?.addEventListener("click", (e) => {
    const btn = e.target.closest(".seg-btn");
    if (!btn) return;
    selectedDays = Number(btn.dataset.days || 30);
    document.querySelectorAll("#rangePills .seg-btn").forEach((b) => {
      const m = b === btn;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-pressed", m ? "true" : "false");
    });
    loadAllData();
  });
  document.getElementById("chartMetricPills")?.addEventListener("click", (e) => {
    const btn = e.target.closest(".seg-btn");
    if (!btn) return;
    activeChartMetric = btn.dataset.metric || "dau";
    document.querySelectorAll("#chartMetricPills .seg-btn").forEach((b) => {
      const m = b === btn;
      b.classList.toggle("is-active", m);
      b.setAttribute("aria-pressed", m ? "true" : "false");
    });
    renderSummaryChart();
  });
  document.getElementById("btnRefresh")?.addEventListener("click", loadAllData);
  document.getElementById("btnRetryGlobal")?.addEventListener("click", loadAllData);

  ["userSearch", "userVersionFilter", "userTierFilter", "userAudienceFilter", "userSort"].forEach((id) => {
    document.getElementById(id)?.addEventListener(id === "userSearch" ? "input" : "change", renderPeopleTable);
  });
  document.getElementById("areaSearch")?.addEventListener("input", renderCitiesTable);
  document.getElementById("toggleProAdvanced")?.addEventListener("change", renderSystem);

  document.getElementById("reportStatusPills")?.addEventListener("click", (e) => {
    const btn = e.target.closest(".seg-btn");
    if (!btn) return;
    activeReportStatus = btn.dataset.rstatus || "ALL";
    document.querySelectorAll("#reportStatusPills .seg-btn").forEach((b) => b.classList.toggle("is-active", b === btn));
    refreshReportsOnly();
  });
  document.getElementById("shopStatusPills")?.addEventListener("click", (e) => {
    const btn = e.target.closest(".seg-btn");
    if (!btn) return;
    activeShopStatus = btn.dataset.sstatus || "ALL";
    document.querySelectorAll("#shopStatusPills .seg-btn").forEach((b) => b.classList.toggle("is-active", b === btn));
    refreshShopOnly();
  });

  document.getElementById("btnArchiveTrained")?.addEventListener("click", async () => {
    const cnt = Number(lastReportCounts.TRAINED || 0) + Number(lastReportCounts.TRAINED_AND_PUBLISHED || 0);
    if (!cnt) return;
    const ok = await askModal({
      title: `Move ${cnt} trained report${cnt === 1 ? "" : "s"} to log?`,
      body: "Waiting, Approved, and Rejected reports stay untouched.",
      confirmLabel: "Move to Log",
    });
    if (!ok) return;
    const res = await fetch(`${API_BASE}/admin/reports/archive-trained`, { method: "POST", headers: authHeaders(), body: "{}" });
    const data = await res.json().catch(() => ({}));
    showToast(res.ok ? `Moved ${data.archived_count || 0} trained report(s) to log.` : (data.error || "Move failed."));
    await refreshReportsOnly();
  });

  document.querySelectorAll(".preset-card").forEach((card) => {
    card.addEventListener("click", () => {
      const p = card.dataset.preset;
      const minInp = document.getElementById("rcMinVersion");
      const recInp = document.getElementById("rcRecVersion");
      const autoSel = document.getElementById("rcOptionalAutoPrompt");
      const latestCode = Math.max(2, Number(lastVersions?.target?.latest_seen_version_code || lastRemoteConfig?.recommended_version_code || 6));
      if (p === "gentle") { if (minInp) minInp.value = "1"; if (autoSel) autoSel.value = "true"; }
      if (p === "silent") { if (minInp) minInp.value = "1"; if (autoSel) autoSel.value = "false"; }
      if (p === "force") { if (minInp) minInp.value = String(latestCode); if (recInp && Number(recInp.value) < latestCode) recInp.value = String(latestCode); }
      renderUpdatePreview();
    });
  });
  ["rcMinVersion", "rcRecVersion", "rcOptionalAutoPrompt", "rcOptionalCooldownHours"].forEach((id) => {
    document.getElementById(id)?.addEventListener("input", renderUpdatePreview);
    document.getElementById(id)?.addEventListener("change", renderUpdatePreview);
  });
  document.getElementById("btnSaveRemoteConfig")?.addEventListener("click", async () => {
    const minVal = Number.parseInt(document.getElementById("rcMinVersion")?.value || "", 10);
    const recVal = Number.parseInt(document.getElementById("rcRecVersion")?.value || "", 10);
    const autoPrompt = (document.getElementById("rcOptionalAutoPrompt")?.value || "true") === "true";
    const coolVal = Number.parseInt(document.getElementById("rcOptionalCooldownHours")?.value || "", 10);
    if (!Number.isInteger(minVal) || minVal < 1 || !Number.isInteger(recVal) || recVal < minVal || !Number.isInteger(coolVal) || coolVal < 0 || coolVal > 720) {
      showToast("Please check the build numbers and wait hours.");
      return;
    }
    const ok = await askModal({
      title: "Save update popup rules?",
      body: `Minimum required: Build ${minVal}\nRecommended: Build ${recVal}\nPopup reminder: ${autoPrompt ? `Yes (${coolVal}h wait)` : "No (silent)"}${minVal > 1 ? "\n\nMake sure that build is already live on Google Play before requiring it." : ""}`,
      confirmLabel: "Save Rules",
      danger: minVal > 1,
    });
    if (!ok) return;
    const btn = document.getElementById("btnSaveRemoteConfig");
    const fb = document.getElementById("rcFeedback");
    if (btn) btn.disabled = true;
    try {
      const fresh = await fetch(`${API_BASE}/models/remote_config.json`, { cache: "no-store" });
      if (!fresh.ok && fresh.status !== 404) { if (fb) fb.textContent = "Could not read current settings."; return; }
      const baseCfg = fresh.ok ? await fresh.json() : { version: 1, feature_flags: { worker_mode_enabled: true, onnx_ner_enabled: true, auto_telemetry_enabled: true, rewarded_ads_enabled: true }, parser_hotfix: { extra_blocked_packages: [], extra_allowed_packages: [], extra_non_payment_veto_phrases: [] }, announcement_banner: { id: "", title: "", message: "", action_url: "" } };
      const merged = {
        ...baseCfg,
        version: (Number.parseInt(String(baseCfg.version || 1), 10) || 1) + 1,
        updated_at: new Date().toISOString().slice(0, 10),
        min_supported_version_code: minVal,
        recommended_version_code: recVal,
        optional_update_auto_prompt: autoPrompt,
        optional_update_cooldown_hours: coolVal,
      };
      const put = await fetch(`${API_BASE}/admin/ota/remote_config.json`, {
        method: "PUT",
        headers: authHeaders(),
        body: JSON.stringify(merged, null, 2),
      });
      if (!put.ok) { if (fb) fb.textContent = "Could not save rules. Try signing in again."; return; }
      lastRemoteConfig = merged;
      renderSystem();
      if (fb) fb.textContent = `Saved (v${merged.version}).`;
      showToast("Update rules saved.");
    } catch {
      if (fb) fb.textContent = "Network error. Please retry.";
    } finally { if (btn) btn.disabled = false; }
  });

  // Resize listener (keep SVGs crisp with zero distortion)
  let resizeT = null;
  window.addEventListener("resize", () => {
    clearTimeout(resizeT);
    resizeT = setTimeout(renderChartsOnly, 120);
  });

  // Boot & Hash Deep-Links
  const hash = (window.location.hash || "").replace("#", "");
  if (hash === "shop-names") switchSection("inbox", { sub: "shopnames", skipHash: true });
  else if (SECTION_META[hash]) switchSection(hash, { skipHash: true });

  if (getSessionToken()) { showDashboard(); loadAllData(); }
  else showLogin();
})();
