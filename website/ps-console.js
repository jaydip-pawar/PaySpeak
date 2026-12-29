(() => {
  const API_BASE = "https://payspeak-api.payspeak-in.workers.dev";
  const SESSION_TOKEN_KEY = "ps_admin_session_token";
  const SESSION_EXP_KEY = "ps_admin_session_exp";

  // 1. Theme Persistence (matches main site)
  const root = document.documentElement;
  const savedTheme = localStorage.getItem("payspeak-theme");
  const prefersDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const applyTheme = (mode) => {
    root.setAttribute("data-theme", mode);
    const btn = document.getElementById("themeToggle");
    if (btn) btn.textContent = mode === "dark" ? "☀️" : "🌙";
  };
  applyTheme(savedTheme || (prefersDark ? "dark" : "light"));
  document.getElementById("themeToggle")?.addEventListener("click", () => {
    const next = root.getAttribute("data-theme") === "dark" ? "light" : "dark";
    localStorage.setItem("payspeak-theme", next);
    applyTheme(next);
  });

  // 2. State
  let selectedDays = 30;
  let activeChartMetric = "impressions";
  let activeDetailTab = "users";
  let lastOverview = null;
  let lastActions = null;
  let lastHealth = null;
  let lastManifest = null;
  let lastRemoteConfig = null;
  let lastReports = [];

  const LANG_NAMES = {
    en: "English",
    hi: "Hindi (हिंदी)",
    mr: "Marathi (मराठी)",
    gu: "Gujarati (ગુજરાતી)",
    bn: "Bengali (বাংলা)",
    kn: "Kannada (ಕನ್ನಡ)",
    te: "Telugu (తెలుగు)",
  };

  function esc(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function fmtInt(n) {
    return Number(n || 0).toLocaleString("en-IN");
  }

  function fmtInr(n) {
    return "₹" + Number(n || 0).toLocaleString("en-IN");
  }

  function fmtTime(ms) {
    if (!ms) return "—";
    try {
      return new Date(Number(ms)).toLocaleString("en-IN", {
        day: "2-digit",
        month: "short",
        hour: "2-digit",
        minute: "2-digit",
      });
    } catch {
      return "—";
    }
  }

  function getSessionToken() {
    const token = sessionStorage.getItem(SESSION_TOKEN_KEY) || "";
    const exp = Number(sessionStorage.getItem(SESSION_EXP_KEY) || "0");
    if (!token || exp <= Date.now()) {
      clearSession();
      return "";
    }
    return token;
  }

  function saveSession(token, expiresAt) {
    sessionStorage.setItem(SESSION_TOKEN_KEY, token);
    sessionStorage.setItem(SESSION_EXP_KEY, String(expiresAt || Date.now() + 8 * 3600 * 1000));
  }

  function clearSession() {
    sessionStorage.removeItem(SESSION_TOKEN_KEY);
    sessionStorage.removeItem(SESSION_EXP_KEY);
  }

  function authHeaders() {
    const tok = getSessionToken();
    return {
      "Content-Type": "application/json",
      Authorization: `Bearer ${tok}`,
    };
  }

  function showLogin(errorMsg = "") {
    document.getElementById("loginStage").classList.remove("hidden");
    document.getElementById("dashboardStage").classList.add("hidden");
    document.getElementById("sessionBadge").classList.add("hidden");
    document.getElementById("btnLogout").classList.add("hidden");
    const errEl = document.getElementById("loginError");
    if (errorMsg) {
      errEl.textContent = errorMsg;
      errEl.style.display = "block";
    } else {
      errEl.style.display = "none";
    }
  }

  function showDashboard() {
    document.getElementById("loginStage").classList.add("hidden");
    document.getElementById("dashboardStage").classList.remove("hidden");
    document.getElementById("sessionBadge").classList.remove("hidden");
    document.getElementById("btnLogout").classList.remove("hidden");
  }

  function showDashError(msg) {
    const el = document.getElementById("dashError");
    if (!el) return;
    if (msg) {
      el.textContent = msg;
      el.style.display = "block";
    } else {
      el.style.display = "none";
    }
  }

  // 3. Login & Logout Handlers
  document.getElementById("btnTogglePw")?.addEventListener("click", () => {
    const inp = document.getElementById("adminPasswordInput");
    if (!inp) return;
    inp.type = inp.type === "password" ? "text" : "password";
  });

  document.getElementById("btnToggleKey")?.addEventListener("click", () => {
    const inp = document.getElementById("adminKeyInput");
    if (!inp) return;
    inp.type = inp.type === "password" ? "text" : "password";
  });

  async function submitLoginPayload(payload, btn, defaultLabel, clearFn) {
    btn.disabled = true;
    btn.textContent = "Verifying…";
    document.getElementById("loginError").style.display = "none";
    try {
      const res = await fetch(`${API_BASE}/admin/auth/login`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.token) {
        showLogin(data.error || "Invalid admin credentials. Please check and try again.");
        return;
      }
      saveSession(data.token, data.expires_at);
      clearFn();
      showDashboard();
      await loadAllData();
    } catch {
      showLogin("Unable to reach PaySpeak Edge API. Check your internet connection.");
    } finally {
      btn.disabled = false;
      btn.textContent = defaultLabel;
    }
  }

  document.getElementById("loginForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const idInp = document.getElementById("adminLoginIdInput");
    const pwInp = document.getElementById("adminPasswordInput");
    const btn = document.getElementById("btnLoginSubmit");
    const loginId = (idInp?.value || "").trim();
    const password = pwInp?.value || "";
    if (!loginId || !password) {
      showLogin("Enter both your Admin Login ID and Password.");
      return;
    }
    await submitLoginPayload(
      { login_id: loginId, password },
      btn,
      "Sign In to Analytics Dashboard",
      () => { if (pwInp) pwInp.value = ""; }
    );
  });

  document.getElementById("keyLoginForm")?.addEventListener("submit", async (e) => {
    e.preventDefault();
    const inp = document.getElementById("adminKeyInput");
    const btn = document.getElementById("btnKeyLoginSubmit");
    const key = (inp?.value || "").trim();
    if (!key) return;
    await submitLoginPayload(
      { admin_key: key },
      btn,
      "Unlock with Admin Key",
      () => { if (inp) inp.value = ""; }
    );
  });

  document.getElementById("btnLogout")?.addEventListener("click", () => {
    clearSession();
    lastOverview = null;
    lastActions = null;
    showLogin();
  });

  // 4. Data Fetcher
  async function loadAllData() {
    if (!getSessionToken()) {
      showLogin("Session expired. Please sign in again.");
      return;
    }
    showDashError("");
    const refreshBtn = document.getElementById("btnRefresh");
    if (refreshBtn) {
      refreshBtn.disabled = true;
      refreshBtn.textContent = "Loading…";
    }
    try {
      const [ovRes, actRes, repRes, healthRes, manRes, rcRes] = await Promise.all([
        fetch(`${API_BASE}/admin/analytics/overview?days=${selectedDays}`, { headers: authHeaders() }),
        fetch(`${API_BASE}/admin/analytics/actions?days=${selectedDays}`, { headers: authHeaders() }),
        fetch(`${API_BASE}/admin/reports`, { headers: authHeaders() }),
        fetch(`${API_BASE}/health`),
        fetch(`${API_BASE}/models/manifest.json`),
        fetch(`${API_BASE}/models/remote_config.json`, { cache: "no-store" }),
      ]);
      if (ovRes.status === 401 || repRes.status === 401 || actRes.status === 401) {
        clearSession();
        showLogin("Session expired or unauthorized. Please sign in again.");
        return;
      }
      if (!ovRes.ok) {
        showDashError("Could not load analytics overview (HTTP " + ovRes.status + ").");
        return;
      }
      lastOverview = await ovRes.json();
      lastActions = actRes.ok ? await actRes.json() : null;
      lastReports = repRes.ok ? (await repRes.json()).reports || [] : [];
      lastHealth = healthRes.ok ? await healthRes.json() : null;
      lastManifest = manRes.ok ? await manRes.json() : null;
      lastRemoteConfig = rcRes.ok ? await rcRes.json() : null;
      renderAll();
    } catch {
      showDashError("Network error while fetching Cloudflare telemetry.");
    } finally {
      if (refreshBtn) {
        refreshBtn.disabled = false;
        refreshBtn.textContent = "↻ Refresh";
      }
    }
  }

  // 5. Render Executive KPIs
  function renderKpis() {
    const s = lastOverview?.summary || {};
    const activeNer = lastHealth?.active_ner_version || "v1";
    const otaCount = lastHealth?.ota_artifact_count || 0;
    const sub = document.getElementById("dashSubtitle");
    if (sub) {
      sub.textContent = `IST Today: ${s.today_key || "—"} · Range: Last ${s.days || selectedDays} day(s) · Updated ${fmtTime(lastOverview?.generated_at)}`;
    }

    const cards = [
      {
        label: "Active Users (DAU)",
        chip: `Stickiness ${s.stickiness_pct || 0}%`,
        chipGreen: (s.stickiness_pct || 0) >= 20,
        val: fmtInt(s.dau_today),
        sub: `WAU (7d): <b>${fmtInt(s.wau_7d)}</b> · MAU (30d): <b>${fmtInt(s.mau_30d)}</b><br/>Range Active: <b>${fmtInt(s.active_users_in_range)}</b> · Known Devices: <b>${fmtInt(s.total_known_users)}</b>`,
      },
      {
        label: "Today's Ad Impressions",
        chip: "LIVE IST",
        chipGreen: true,
        val: fmtInt(s.today_ad_impressions),
        sub: `Rewards earned today: <b>${fmtInt(s.today_ad_rewards)}</b><br/>Ad load failures today: <b>${fmtInt(s.today_ad_load_failed)}</b>`,
      },
      {
        label: `Total Impressions (${s.days || selectedDays}d)`,
        chip: `Avg ${s.avg_daily_impressions || 0}/day`,
        chipGreen: false,
        val: fmtInt(s.total_ad_impressions),
        sub: `Avg/active day: <b>${s.avg_daily_impressions || 0}</b> · Calendar avg: <b>${s.avg_daily_impressions_calendar || 0}/day</b><br/>Total rewards granted: <b>${fmtInt(s.total_ad_rewards)}</b>`,
      },
      {
        label: "Avg Daily Imp / User",
        chip: `${fmtInt(s.unique_ad_watchers)} watchers`,
        chipGreen: false,
        val: String(s.avg_daily_impressions_per_active_user ?? 0),
        sub: `Per active user-day: <b>${s.avg_daily_impressions_per_active_user ?? 0}</b><br/>Total avg per ad watcher: <b>${s.avg_impressions_per_ad_watcher ?? 0}</b>`,
      },
      {
        label: "Ad Completion & Fill",
        chip: `Fail ${s.ad_fill_failure_rate_pct || 0}%`,
        chipGreen: (s.ad_completion_rate_pct || 0) >= 75,
        val: `${s.ad_completion_rate_pct || 0}%`,
        sub: `Rewards / Impressions: <b>${fmtInt(s.total_ad_rewards)} / ${fmtInt(s.total_ad_impressions)}</b><br/>Load/Show failures: <b>${fmtInt(s.total_ad_load_failed)}</b>`,
      },
      {
        label: "Pro & Free Split",
        chip: `${fmtInt(s.pro_active_leases)} Leases`,
        chipGreen: true,
        val: `${fmtInt(s.pro_active_users)} Pro`,
        sub: `Free active (${s.days || selectedDays}d): <b>${fmtInt(s.free_active_users)}</b><br/>Total app opens recorded: <b>${fmtInt(s.total_app_opens)}</b>`,
      },
      {
        label: "Merchant Volume (INR)",
        chip: `${fmtInt(s.reporting_shops)} shops`,
        chipGreen: true,
        val: fmtInr(s.total_credit_rupees),
        sub: `Avg <b>${fmtInr(s.avg_daily_credit_rupees_per_shop)}/day/shop</b> · <b>${s.avg_daily_txns_per_shop || 0} txns/day/shop</b><br/>Total credits: <b>${fmtInt(s.total_credit_count)}</b> · Debits: <b>${fmtInt(s.total_debit_count)}</b>`,
      },
      {
        label: "Edge Model & Reports",
        chip: `${otaCount} OTA files`,
        chipGreen: (s.pending_reports || 0) === 0,
        val: `ONNX ${esc(activeNer)}`,
        sub: `Pending feedback: <b>${fmtInt(s.pending_reports)}</b> · Approved: <b>${fmtInt(s.approved_reports)}</b><br/>Total reports in D1: <b>${fmtInt(s.total_reports)}</b>`,
      },
    ];

    document.getElementById("kpiGrid").innerHTML = cards
      .map(
        (c) => `
      <div class="kpi-card">
        <div class="kpi-head">
          <span class="kpi-label">${esc(c.label)}</span>
          <span class="kpi-chip ${c.chipGreen ? "green" : ""}">${esc(c.chip)}</span>
        </div>
        <div class="kpi-value">${c.val}</div>
        <div class="kpi-sub">${c.sub}</div>
      </div>`
      )
      .join("");
  }

  // 6. Render Responsive SVG Daily Trend Chart
  function renderChart() {
    const svg = document.getElementById("trendSvg");
    const tooltip = document.getElementById("chartTooltip");
    const series = lastOverview?.daily_series || [];
    if (!svg) return;

    const metaMap = {
      impressions: {
        title: "Daily Ad Impressions & Rewards Trend",
        getPrimary: (d) => d.ad_impressions,
        getSecondary: (d) => d.ad_rewards,
        fmt: (v) => fmtInt(v),
      },
      dau: {
        title: "Daily Active Users (DAU) Trend",
        getPrimary: (d) => d.dau,
        getSecondary: (d) => d.pro_users,
        fmt: (v) => fmtInt(v),
      },
      avg_per_user: {
        title: "Average Daily Impressions per Active User",
        getPrimary: (d) => d.avg_impressions_per_user,
        getSecondary: null,
        fmt: (v) => Number(v || 0).toFixed(2),
      },
      volume: {
        title: "Daily Announced Merchant Payment Volume (₹)",
        getPrimary: (d) => d.credit_rupees,
        getSecondary: null,
        fmt: (v) => fmtInr(v),
      },
    };
    const cfg = metaMap[activeChartMetric] || metaMap.impressions;
    document.getElementById("chartTitle").textContent = cfg.title;

    if (!series.length) {
      svg.innerHTML = `<text x="500" y="130" text-anchor="middle" fill="var(--muted)" font-size="14">No daily records in this window yet.</text>`;
      return;
    }

    const W = 1000;
    const H = 250;
    const padL = 56;
    const padR = 16;
    const padT = 18;
    const padB = 34;
    const plotW = W - padL - padR;
    const plotH = H - padT - padB;

    const vals = series.map((d) => Number(cfg.getPrimary(d) || 0));
    const maxVal = Math.max(1, ...vals);
    const slotW = plotW / Math.max(1, series.length);
    const barW = Math.max(4, Math.min(34, slotW * 0.64));

    let out = "";
    // Horizontal gridlines (4 steps)
    for (let g = 0; g <= 4; g++) {
      const ratio = g / 4;
      const y = padT + plotH * (1 - ratio);
      const tickVal = maxVal * ratio;
      const tickTxt = activeChartMetric === "avg_per_user"
        ? tickVal.toFixed(1)
        : tickVal >= 100000
          ? (tickVal / 100000).toFixed(1) + "L"
          : tickVal >= 1000
            ? (tickVal / 1000).toFixed(1) + "k"
            : String(Math.round(tickVal));
      out += `<line x1="${padL}" y1="${y}" x2="${W - padR}" y2="${y}" stroke="var(--border)" stroke-dasharray="${g === 0 ? "" : "4 4"}" />`;
      out += `<text x="${padL - 8}" y="${y + 4}" text-anchor="end" fill="var(--muted)" font-size="11">${esc(tickTxt)}</text>`;
    }

    const labelStep = series.length > 45 ? 10 : series.length > 20 ? 5 : series.length > 10 ? 2 : 1;
    const secPoints = [];

    series.forEach((d, idx) => {
      const v = Number(cfg.getPrimary(d) || 0);
      const h = (v / maxVal) * plotH;
      const cx = padL + idx * slotW + slotW / 2;
      const x = cx - barW / 2;
      const y = padT + plotH - h;

      out += `<rect class="chart-bar" data-idx="${idx}" x="${x.toFixed(1)}" y="${y.toFixed(1)}" width="${barW.toFixed(1)}" height="${Math.max(2, h).toFixed(1)}" rx="4" fill="var(--blue)" opacity="0.86" style="cursor:pointer" />`;

      if (cfg.getSecondary) {
        const sv = Number(cfg.getSecondary(d) || 0);
        const sy = padT + plotH - (sv / maxVal) * plotH;
        secPoints.push(`${cx.toFixed(1)},${sy.toFixed(1)}`);
      }

      if (idx % labelStep === 0 || idx === series.length - 1) {
        const shortDate = d.day_key.slice(5); // MM-DD
        out += `<text x="${cx.toFixed(1)}" y="${H - 10}" text-anchor="middle" fill="var(--muted)" font-size="11">${esc(shortDate)}</text>`;
      }
    });

    if (secPoints.length > 1) {
      out += `<polyline points="${secPoints.join(" ")}" fill="none" stroke="var(--green)" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" pointer-events="none" />`;
    }

    svg.innerHTML = out;

    svg.querySelectorAll(".chart-bar").forEach((bar) => {
      bar.addEventListener("mouseenter", (ev) => {
        const idx = Number(bar.dataset.idx);
        const d = series[idx];
        if (!d || !tooltip) return;
        bar.setAttribute("opacity", "1");
        tooltip.innerHTML =
          `<b>${esc(d.day_key)}</b><br/>` +
          `DAU: ${fmtInt(d.dau)} (${fmtInt(d.pro_users)} Pro)<br/>` +
          `Ad Imp: ${fmtInt(d.ad_impressions)} · Rewards: ${fmtInt(d.ad_rewards)}<br/>` +
          `Avg Imp/User: ${d.avg_impressions_per_user} · Vol: ${fmtInr(d.credit_rupees)}`;
        tooltip.style.opacity = "1";
        const boxRect = document.getElementById("chartBox").getBoundingClientRect();
        const relX = Math.min(boxRect.width - 210, Math.max(8, ev.clientX - boxRect.left + 12));
        tooltip.style.left = relX + "px";
        tooltip.style.top = "10px";
      });
      bar.addEventListener("mouseleave", () => {
        bar.setAttribute("opacity", "0.86");
        if (tooltip) tooltip.style.opacity = "0";
      });
    });
  }

  // 7. Render Distribution Breakdowns
  function renderBarList(elId, entries, isGreen = false) {
    const el = document.getElementById(elId);
    if (!el) return;
    const filtered = entries.filter(([, v]) => Number(v) > 0).sort((a, b) => b[1] - a[1]);
    const total = filtered.reduce((acc, [, v]) => acc + Number(v), 0);
    if (!filtered.length || total <= 0) {
      el.innerHTML = `<div style="color:var(--muted);font-size:13px;">No data recorded yet.</div>`;
      return;
    }
    el.innerHTML = filtered
      .slice(0, 7)
      .map(([label, val]) => {
        const pct = Math.round((Number(val) / total) * 100);
        return `
        <div class="bd-row">
          <div class="bd-top"><span>${esc(label)}</span><span>${fmtInt(val)} (${pct}%)</span></div>
          <div class="bd-track"><div class="bd-fill ${isGreen ? "green" : ""}" style="width:${Math.max(4, pct)}%"></div></div>
        </div>`;
      })
      .join("");
  }

  function renderBreakdowns() {
    const b = lastOverview?.breakdowns || {};
    renderBarList("bdAdNetwork", Object.entries(b.by_ad_network || {}), false);
    renderBarList(
      "bdLanguage",
      Object.entries(b.by_language || {}).map(([k, v]) => [LANG_NAMES[k] || k.toUpperCase(), v]),
      true
    );
    const passEntries = [
      ...Object.entries(b.by_plan_tier || {}).map(([k, v]) => [`Tier: ${k.toUpperCase()}`, v]),
      ...Object.entries(b.by_pass_status || {}).map(([k, v]) => [k.replace(/_/g, " "), v]),
    ];
    renderBarList("bdPassTier", passEntries, false);
    const chVerEntries = [
      ...Object.entries(b.by_channel || {}).map(([k, v]) => [`Channel: ${k}`, v]),
      ...Object.entries(b.by_app_version || {}).map(([k, v]) => [`App v${k}`, v]),
    ];
    renderBarList("bdChannelVer", chVerEntries, true);
  }

  // 8. Render Detailed Tables
  function renderUsersTable() {
    const tbody = document.getElementById("usersTbody");
    if (!tbody) return;
    const q = (document.getElementById("userSearch")?.value || "").trim().toLowerCase();
    const tier = document.getElementById("userTierFilter")?.value || "all";
    const sortBy = document.getElementById("userSort")?.value || "total_impressions";

    let list = [...(lastOverview?.users || [])];
    if (tier !== "all") list = list.filter((u) => u.plan_tier === tier);
    if (q) {
      list = list.filter((u) =>
        [u.user_id_short, u.city, u.pincode, u.region, u.voice_lang, u.plan_tier, u.app_version, u.channel]
          .join(" ")
          .toLowerCase()
          .includes(q)
      );
    }
    list.sort((a, b) => Number(b[sortBy] || 0) - Number(a[sortBy] || 0));

    if (!list.length) {
      tbody.innerHTML = `<tr><td colspan="13" class="empty-state">No active user records match this filter yet.</td></tr>`;
      return;
    }

    tbody.innerHTML = list
      .map(
        (u) => `
      <tr>
        <td><code>${esc(u.user_id_short)}</code></td>
        <td><b>${esc(u.city)}</b> <span style="color:var(--muted)">(${esc(u.pincode)})</span></td>
        <td>
          <span class="tag ${u.plan_tier === "pro" ? "pro" : ""}">${esc(u.plan_tier.toUpperCase())}</span>
          <span class="tag">${esc(u.pass_status)}</span>
        </td>
        <td><span class="tag">${esc(u.voice_lang.toUpperCase())}</span> <span style="color:var(--muted)">v${esc(u.app_version)} · ${esc(u.channel)}</span></td>
        <td class="num">${fmtInt(u.active_days)}</td>
        <td class="num">${fmtInt(u.today_impressions)}</td>
        <td class="num"><b>${fmtInt(u.total_impressions)}</b></td>
        <td class="num">${Number(u.avg_daily_impressions || 0).toFixed(2)}</td>
        <td class="num">${fmtInt(u.total_rewards)}</td>
        <td class="num">${fmtInt(u.ad_load_failed)}</td>
        <td class="num">${fmtInt(u.credit_count)}</td>
        <td class="num">${fmtInr(u.credit_rupees)}</td>
        <td>${esc(u.last_seen_day)}</td>
      </tr>`
      )
      .join("");
  }

  function renderAreasTable() {
    const tbody = document.getElementById("areasTbody");
    if (!tbody) return;
    const q = (document.getElementById("areaSearch")?.value || "").trim().toLowerCase();
    let list = [...(lastOverview?.areas || [])];
    if (q) {
      list = list.filter((a) =>
        [a.city, a.pincode, a.region].join(" ").toLowerCase().includes(q)
      );
    }
    if (!list.length) {
      tbody.innerHTML = `<tr><td colspan="10" class="empty-state">No area-wise insights collected yet.</td></tr>`;
      return;
    }
    tbody.innerHTML = list
      .map(
        (a) => `
      <tr>
        <td><b>${esc(a.city)}</b></td>
        <td><code>${esc(a.pincode)}</code></td>
        <td>${esc(a.region || "—")}</td>
        <td class="num"><b>${fmtInt(a.active_users)}</b></td>
        <td class="num">${fmtInt(a.reporting_shops)}</td>
        <td class="num">${fmtInt(a.total_ad_impressions)}</td>
        <td class="num">${Number(a.avg_daily_impressions_per_user || 0).toFixed(2)}</td>
        <td class="num"><b>${fmtInr(a.avg_daily_credit_rupees_per_shop)}</b></td>
        <td class="num">${Number(a.avg_daily_txns_per_shop || 0).toFixed(1)}</td>
        <td class="num">${fmtInr(a.total_credit_rupees)}</td>
      </tr>`
      )
      .join("");
  }

  function renderDailyTable() {
    const tbody = document.getElementById("dailyTbody");
    if (!tbody) return;
    const rows = [...(lastOverview?.daily_series || [])].reverse();
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="10" class="empty-state">No daily logs yet.</td></tr>`;
      return;
    }
    tbody.innerHTML = rows
      .map(
        (d) => `
      <tr>
        <td><b>${esc(d.day_key)}</b></td>
        <td class="num"><b>${fmtInt(d.dau)}</b></td>
        <td class="num">${fmtInt(d.free_users)} / <span style="color:var(--blue)">${fmtInt(d.pro_users)}</span></td>
        <td class="num"><b>${fmtInt(d.ad_impressions)}</b></td>
        <td class="num">${fmtInt(d.ad_rewards)}</td>
        <td class="num">${fmtInt(d.ad_load_failed)}</td>
        <td class="num">${Number(d.avg_impressions_per_user || 0).toFixed(2)}</td>
        <td class="num">${fmtInt(d.app_opens)}</td>
        <td class="num">${fmtInt(d.credit_count)}</td>
        <td class="num">${fmtInr(d.credit_rupees)}</td>
      </tr>`
      )
      .join("");
  }

  function renderOtaAndLeases() {
    const leasesTbody = document.getElementById("leasesTbody");
    const leases = lastOverview?.pro_leases || [];
    if (leasesTbody) {
      leasesTbody.innerHTML = leases.length
        ? leases
            .map(
              (l) => `
          <tr>
            <td><code>${esc(l.user_short_id)}</code></td>
            <td><b>${esc(l.device_hint)}</b></td>
            <td><span class="tag pro">${esc(l.plan_id)}</span></td>
            <td><code>${esc(l.token_prefix)}…</code></td>
            <td>${esc(fmtTime(l.updated_at))}</td>
          </tr>`
            )
            .join("")
        : `<tr><td colspan="5" class="empty-state">No active Pro device leases yet.</td></tr>`;
    }

    const otaTbody = document.getElementById("otaTbody");
    const arts = Object.entries(lastManifest?.artifacts || {});
    if (otaTbody) {
      otaTbody.innerHTML = arts.length
        ? arts
            .map(
              ([id, a]) => `
          <tr>
            <td><b>${esc(id)}</b></td>
            <td><span class="tag ok">${esc(a.version)}</span></td>
            <td class="num">${(Number(a.sizeBytes || 0) / 1048576).toFixed(2)} MB</td>
            <td><code>${esc(a.url)}</code></td>
          </tr>`
            )
            .join("")
        : `<tr><td colspan="4" class="empty-state">No OTA artifacts found.</td></tr>`;
    }

    const minInp = document.getElementById("rcMinVersion");
    const recInp = document.getElementById("rcRecVersion");
    const autoSel = document.getElementById("rcOptionalAutoPrompt");
    const coolInp = document.getElementById("rcOptionalCooldownHours");
    const badge = document.getElementById("rcStatusBadge");
    if (lastRemoteConfig) {
      const minV = Math.max(1, Number.parseInt(String(lastRemoteConfig.min_supported_version_code || 1), 10) || 1);
      const recV = Math.max(minV, Number.parseInt(String(lastRemoteConfig.recommended_version_code || minV), 10) || minV);
      const autoPrompt = lastRemoteConfig.optional_update_auto_prompt !== false;
      const rawCool = lastRemoteConfig.optional_update_cooldown_hours;
      const coolHrs = Number.isFinite(Number(rawCool)) ? Math.max(0, Math.min(720, Math.trunc(Number(rawCool)))) : 24;
      if (minInp) minInp.value = String(minV);
      if (recInp) recInp.value = String(recV);
      if (autoSel) autoSel.value = autoPrompt ? "true" : "false";
      if (coolInp) coolInp.value = String(coolHrs);
      if (badge) {
        const modeLabel = minV > 1 ? `Forced <v${minV}` : autoPrompt ? "Normal (Gentle)" : "Normal (Silent)";
        badge.textContent = `v${lastRemoteConfig.version || 1} · ${modeLabel}`;
        badge.className = minV > 1 ? "tag warn" : "tag ok";
      }
      renderUpdatePolicyPreview();
    } else if (badge) {
      badge.textContent = "Not loaded";
      badge.className = "tag";
    }
  }

  function renderUpdatePolicyPreview() {
    const preview = document.getElementById("rcPolicyPreview");
    if (!preview) return;
    const minV = Number.parseInt(document.getElementById("rcMinVersion")?.value || "1", 10);
    const recV = Number.parseInt(document.getElementById("rcRecVersion")?.value || "1", 10);
    const autoPrompt = (document.getElementById("rcOptionalAutoPrompt")?.value || "true") === "true";
    const coolHrs = Number.parseInt(document.getElementById("rcOptionalCooldownHours")?.value || "24", 10);
    if (!Number.isInteger(minV) || minV < 1 || !Number.isInteger(recV) || recV < minV || !Number.isInteger(coolHrs) || coolHrs < 0 || coolHrs > 720) {
      preview.textContent = "Enter valid values: Min >= 1, Recommended >= Min, Cooldown 0..720 hours.";
      return;
    }
    const snoozeText = coolHrs === 0 ? "re-asks on next launch" : `snoozes for ${coolHrs}h if dismissed`;
    const lines = [];
    if (minV > 1) {
      const range = minV === 2 ? "v1" : `v1..v${minV - 1}`;
      lines.push(`🔴 Forced Update (Major): Installs on ${range} get a blocking IMMEDIATE update once Google Play has a newer build live (ignores snooze).`);
    } else {
      lines.push("🟢 No Forced Floor (min=1): No users are blocked on launch.");
    }
    if (recV > minV) {
      const optRange = recV - 1 === minV ? `v${minV}` : `v${minV}..v${recV - 1}`;
      lines.push(`🟡 Recommended Optional Nudge: Installs on ${optRange} get a dismissible FLEXIBLE prompt (${snoozeText}).`);
    }
    if (autoPrompt) {
      lines.push(`🟢 Normal Updates (v${Math.max(minV, recV)}+): Newer Play releases show a dismissible FLEXIBLE prompt (${snoozeText}).`);
    } else {
      lines.push(`⚪ Silent Normal Updates (v${Math.max(minV, recV)}+): Zero auto-popup on launch — users update at their wish via Google Play or Settings → App Updates.`);
    }
    preview.textContent = lines.join("\n");
  }

  function renderReports() {
    const wrap = document.getElementById("reportsList");
    if (!wrap) return;
    if (!lastReports.length) {
      wrap.innerHTML = `<div class="empty-state">No feedback reports submitted yet.</div>`;
      return;
    }
    const intents = ["GENUINE_CREDIT", "DEBIT", "COLLECT_REQUEST", "OTP_OR_INFO", "SPAM_OR_PROMO"];
    wrap.innerHTML = lastReports
      .map((r) => {
        const rid = Number.parseInt(String(r.id), 10) || 0;
        const occ = Number.parseInt(String(r.occurrence_count || 1), 10) || 1;
        const tagClass = r.status === "APPROVED" ? "ok" : r.status === "PENDING" ? "warn" : "";
        return `
        <div class="rep-card">
          <div>
            <b>#${rid}</b>
            <span class="tag ${tagClass}">${esc(r.status)}</span>
            <b>${esc(r.report_type)}</b> (${esc(r.sub_reason)}) · ${esc(r.source)} · ${esc(r.app_name)} ·
            <code>${esc(r.source_identifier || "")}</code> · Seen ${occ}× · ${esc(r.model_version || "")}
          </div>
          <pre class="rep-pre">${esc(r.message_text)}</pre>
          <div class="rep-actions">
            <select class="ops-select" id="rep_intent_${rid}">
              ${intents.map((it) => `<option value="${it}" ${r.target_intent === it ? "selected" : ""}>${it}</option>`).join("")}
            </select>
            <input class="ops-input" id="rep_amt_${rid}" placeholder="Amount" value="${esc(r.target_amount_str || "")}" />
            <input class="ops-input" id="rep_snd_${rid}" placeholder="Sender" value="${esc(r.target_sender_str || "")}" />
            <button class="btn btn-primary btn-sm" data-approve="${rid}" type="button">Approve</button>
            <button class="btn btn-danger btn-sm" data-reject="${rid}" type="button">Reject</button>
          </div>
        </div>`;
      })
      .join("");

    wrap.querySelectorAll("[data-approve]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-approve");
        btn.disabled = true;
        await fetch(`${API_BASE}/admin/reports/${id}/approve`, {
          method: "POST",
          headers: authHeaders(),
          body: JSON.stringify({
            target_intent: document.getElementById(`rep_intent_${id}`)?.value || "SPAM_OR_PROMO",
            target_amount_str: document.getElementById(`rep_amt_${id}`)?.value || "",
            target_sender_str: document.getElementById(`rep_snd_${id}`)?.value || "",
          }),
        });
        await loadAllData();
      });
    });

    wrap.querySelectorAll("[data-reject]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-reject");
        btn.disabled = true;
        await fetch(`${API_BASE}/admin/reports/${id}/reject`, {
          method: "POST",
          headers: authHeaders(),
        });
        await loadAllData();
      });
    });
  }

  function renderActionFunnels() {
    const el = document.getElementById("actionsContent");
    if (!el) return;
    const act = lastActions || { totals: {}, dims: {}, by_voice_lang: [], oem_sdk_health: [] };
    const t = act.totals || {};
    const totalCount = Object.values(t).reduce((a, b) => a + Number(b || 0), 0);
    const kvCard = (title, rows) => `
      <div class="bd-card" style="margin-bottom:14px;">
        <h3>${esc(title)}</h3>
        <div class="table-scroll">
          <table class="ops-table">
            <thead><tr><th>Metric</th><th class="num">Count</th></tr></thead>
            <tbody>
              ${rows.map(([k, v]) => `<tr><td>${esc(k)}</td><td class="num">${esc(String(v))}</td></tr>`).join("")}
            </tbody>
          </table>
        </div>
      </div>`;
    const oemRows = (act.oem_sdk_health || []).map((r) => `
      <tr>
        <td>${esc(r.oem)}</td>
        <td>API ${Number(r.os_sdk || 0)}</td>
        <td class="num">${fmtInt(r.spoken)}</td>
        <td class="num">${fmtInt(r.dropped)}</td>
        <td class="num">${fmtInt(r.nls_disc)}</td>
      </tr>`).join("");
    const notice = totalCount === 0
      ? `<div class="rep-card" style="margin-bottom:16px;font-size:13px;color:var(--muted);">No opt-in action funnel events received yet in the last ${selectedDays} day(s). Events populate automatically once users install the latest app build and opt in to <b>Improve detection</b>.</div>`
      : "";
    el.innerHTML = notice +
      `<div class="breakdowns-grid" style="grid-template-columns:repeat(auto-fit,minmax(280px,1fr));">` +
      kvCard("Onboarding & Consent Funnel", [
        ["Consent Events", fmtInt(t.onb_consent_choice)],
        ["Onboarding Completed", fmtInt(t.onb_complete)],
        ["Permission Guide Opened", fmtInt(t.perm_guide_open)],
        ["Permission Granted", fmtInt(t.perm_grant)],
        ...((act.dims?.onb_consent_choice || []).map((x) => [`Consent: ${x.dim}`, fmtInt(x.count)])),
      ]) +
      kvCard("Alert Health & Latency Buckets", [
        ["Alerts Spoken", fmtInt(t.alert_spoken)],
        ["Alerts Skipped", fmtInt(t.alert_skipped)],
        ["Alerts Dropped", fmtInt(t.alert_dropped)],
        ["NLS Disconnected", fmtInt(t.nls_disconnected)],
        ["NLS Rebind OK / Fail", `${fmtInt(t.nls_rebind_ok)} / ${fmtInt(t.nls_rebind_fail)}`],
        ...((act.dims?.alert_latency_ms || []).map((x) => [`Latency ${x.dim} ms`, fmtInt(x.count)])),
      ]) +
      kvCard("Voice, Ads & Feature Usage", [
        ["Voice Language Switches", fmtInt(t.voice_lang_switch)],
        ["Voice Downloads OK / Fail", `${fmtInt(t.voice_download_ok)} / ${fmtInt(t.voice_download_fail)}`],
        ["Voice Previews", fmtInt(t.voice_preview)],
        ["Replay Last Tap", fmtInt(t.replay_last)],
        ["Daily Summary Tap", fmtInt(t.daily_summary_tap)],
        ["Ad Dismissed (No Reward)", fmtInt(t.ad_dismiss_no_reward)],
        ["Pro Screen / OK / Cancel", `${fmtInt(t.pro_screen_open)} / ${fmtInt(t.pro_purchase_ok)} / ${fmtInt(t.pro_purchase_cancel)}`],
        ...((act.by_voice_lang || []).map((x) => [`Voice lang: ${x.voice_lang}`, fmtInt(x.count)])),
      ]) +
      `</div>` +
      `<div class="bd-card"><h3>OEM / Android SDK Reliability</h3>` +
      (oemRows
        ? `<div class="table-scroll"><table class="ops-table"><thead><tr><th>Brand</th><th>OS</th><th class="num">Spoken</th><th class="num">Dropped</th><th class="num">NLS Disc</th></tr></thead><tbody>${oemRows}</tbody></table></div>`
        : `<div class="empty-state">No OEM/SDK reliability samples yet.</div>`) +
      `</div>`;
  }

  function renderAll() {
    renderKpis();
    renderChart();
    renderBreakdowns();
    renderUsersTable();
    renderActionFunnels();
    renderAreasTable();
    renderDailyTable();
    renderOtaAndLeases();
    renderReports();
  }

  // 9. CSV Export Helper
  function downloadCsv(filename, headers, rows) {
    const csvCell = (v) => `"${String(v == null ? "" : v).replace(/"/g, '""')}"`;
    const lines = [headers.map(csvCell).join(",")];
    rows.forEach((r) => lines.push(r.map(csvCell).join(",")));
    const blob = new Blob([lines.join("\n")], { type: "text/csv;charset=utf-8;" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(() => URL.revokeObjectURL(a.href), 1500);
  }

  document.getElementById("btnExportUsers")?.addEventListener("click", () => {
    const users = lastOverview?.users || [];
    downloadCsv(
      `payspeak_users_${selectedDays}d.csv`,
      ["Anon User", "City", "Pincode", "Region", "Tier", "Pass Status", "Language", "App Version", "Channel", "Active Days", "Today Imp", "Total Imp", "Avg Daily Imp", "Rewards", "Load Fails", "App Opens", "Payments", "Credit INR", "Last Seen"],
      users.map((u) => [
        u.user_id_short, u.city, u.pincode, u.region, u.plan_tier, u.pass_status, u.voice_lang, u.app_version,
        u.channel, u.active_days, u.today_impressions, u.total_impressions, u.avg_daily_impressions,
        u.total_rewards, u.ad_load_failed, u.app_opens, u.credit_count, u.credit_rupees, u.last_seen_day,
      ])
    );
  });

  document.getElementById("btnExportAreas")?.addEventListener("click", () => {
    const areas = lastOverview?.areas || [];
    downloadCsv(
      `payspeak_area_insights_${selectedDays}d.csv`,
      ["City", "Pincode", "Region", "Active Users", "Reporting Shops", "Area Ad Impressions", "Avg Daily Imp / User", "Avg Daily INR / Shop", "Avg Daily Txns / Shop", "Total Credit INR"],
      areas.map((a) => [
        a.city, a.pincode, a.region, a.active_users, a.reporting_shops, a.total_ad_impressions,
        a.avg_daily_impressions_per_user, a.avg_daily_credit_rupees_per_shop, a.avg_daily_txns_per_shop, a.total_credit_rupees,
      ])
    );
  });

  // 10. UI Control Listeners
  document.getElementById("rangePills")?.addEventListener("click", (ev) => {
    const btn = ev.target.closest(".range-pill");
    if (!btn) return;
    selectedDays = Number(btn.dataset.days || 30);
    document.querySelectorAll("#rangePills .range-pill").forEach((b) => b.classList.toggle("active", b === btn));
    loadAllData();
  });

  document.getElementById("chartMetricTabs")?.addEventListener("click", (ev) => {
    const btn = ev.target.closest(".tab-btn");
    if (!btn) return;
    activeChartMetric = btn.dataset.metric || "impressions";
    document.querySelectorAll("#chartMetricTabs .tab-btn").forEach((b) => b.classList.toggle("active", b === btn));
    renderChart();
  });

  document.getElementById("detailTabs")?.addEventListener("click", (ev) => {
    const btn = ev.target.closest(".tab-btn");
    if (!btn) return;
    activeDetailTab = btn.dataset.tab || "users";
    document.querySelectorAll("#detailTabs .tab-btn").forEach((b) => b.classList.toggle("active", b === btn));
    ["users", "actions", "areas", "daily", "ota", "reports"].forEach((t) => {
      document.getElementById(`tab-${t}`)?.classList.toggle("hidden", t !== activeDetailTab);
    });
  });

  document.getElementById("btnRefresh")?.addEventListener("click", () => loadAllData());
  ["rcMinVersion", "rcRecVersion", "rcOptionalAutoPrompt", "rcOptionalCooldownHours"].forEach((id) => {
    const syncAndPreview = () => {
      if (id === "rcMinVersion") {
        const minInp = document.getElementById("rcMinVersion");
        const recInp = document.getElementById("rcRecVersion");
        const minV = Number.parseInt(minInp?.value || "", 10);
        const recV = Number.parseInt(recInp?.value || "", 10);
        if (Number.isInteger(minV) && minV >= 1 && recInp && (!Number.isInteger(recV) || recV < minV)) {
          recInp.value = String(minV);
        }
      }
      renderUpdatePolicyPreview();
    };
    document.getElementById(id)?.addEventListener("input", syncAndPreview);
    document.getElementById(id)?.addEventListener("change", syncAndPreview);
  });

  document.getElementById("btnPresetNormalGentle")?.addEventListener("click", () => {
    const minInp = document.getElementById("rcMinVersion");
    const recInp = document.getElementById("rcRecVersion");
    const autoSel = document.getElementById("rcOptionalAutoPrompt");
    const coolInp = document.getElementById("rcOptionalCooldownHours");
    if (minInp) minInp.value = "1";
    if (recInp) recInp.value = "1";
    if (autoSel) autoSel.value = "true";
    if (coolInp && (!coolInp.value || Number(coolInp.value) === 0)) coolInp.value = "24";
    renderUpdatePolicyPreview();
  });

  document.getElementById("btnPresetNormalSilent")?.addEventListener("click", () => {
    const minInp = document.getElementById("rcMinVersion");
    const recInp = document.getElementById("rcRecVersion");
    const autoSel = document.getElementById("rcOptionalAutoPrompt");
    if (minInp) minInp.value = "1";
    if (recInp) recInp.value = "1";
    if (autoSel) autoSel.value = "false";
    renderUpdatePolicyPreview();
  });

  document.getElementById("btnPresetForceMajor")?.addEventListener("click", () => {
    const minInp = document.getElementById("rcMinVersion");
    const recInp = document.getElementById("rcRecVersion");
    const curMin = Number.parseInt(minInp?.value || "1", 10) || 1;
    const curRec = Number.parseInt(recInp?.value || "1", 10) || 1;
    const suggested = Math.max(curMin, curRec, 2);
    if (minInp) {
      minInp.value = String(suggested);
      minInp.focus();
      minInp.select();
    }
    if (recInp && curRec < suggested) recInp.value = String(suggested);
    renderUpdatePolicyPreview();
  });

  document.getElementById("btnSaveRemoteConfig")?.addEventListener("click", async () => {
    const btn = document.getElementById("btnSaveRemoteConfig");
    const fb = document.getElementById("rcFeedback");
    const minVal = Number.parseInt(document.getElementById("rcMinVersion")?.value || "", 10);
    const recVal = Number.parseInt(document.getElementById("rcRecVersion")?.value || "", 10);
    const autoPrompt = (document.getElementById("rcOptionalAutoPrompt")?.value || "true") === "true";
    const cooldownVal = Number.parseInt(document.getElementById("rcOptionalCooldownHours")?.value || "", 10);
    if (
      !Number.isInteger(minVal) ||
      minVal < 1 ||
      !Number.isInteger(recVal) ||
      recVal < minVal ||
      !Number.isInteger(cooldownVal) ||
      cooldownVal < 0 ||
      cooldownVal > 720
    ) {
      if (fb) fb.textContent = "Please enter valid values: Min >= 1, Recommended >= Min, and Cooldown 0..720 hours.";
      return;
    }
    const modeSummary = minVal > 1
      ? `FORCED update for versionCode < ${minVal} + ${autoPrompt ? `Gentle optional (${cooldownVal}h snooze)` : "Silent optional"} above`
      : autoPrompt
        ? `NORMAL update (Gentle dismissible popup, ${cooldownVal}h snooze)`
        : "NORMAL update (Silent — Play Store / Settings only)";
    const safetyNote = minVal > 1
      ? `\n\n⚠️ ROLLOUT CHECK: Confirm versionCode ${minVal} is already 100% LIVE on Google Play before forcing older users!`
      : "";
    const okConfirm = window.confirm(
      `Confirm updating remote_config.json:\n` +
        `Mode: ${modeSummary}\n` +
        `min_supported_version_code = ${minVal}\n` +
        `recommended_version_code = ${recVal}\n` +
        `optional_update_auto_prompt = ${autoPrompt}\n` +
        `optional_update_cooldown_hours = ${cooldownVal}` +
        safetyNote
    );
    if (!okConfirm) return;
    btn.disabled = true;
    if (fb) fb.textContent = "Fetching latest remote_config.json before merging…";
    try {
      const freshRes = await fetch(`${API_BASE}/models/remote_config.json`, { cache: "no-store" });
      if (!freshRes.ok && freshRes.status !== 404) {
        if (fb) fb.textContent = `Aborted: could not read current remote_config.json (HTTP ${freshRes.status}).`;
        return;
      }
      const baseCfg = freshRes.ok
        ? await freshRes.json()
        : {
            version: 1,
            feature_flags: { worker_mode_enabled: true, onnx_ner_enabled: true, auto_telemetry_enabled: true, rewarded_ads_enabled: true },
            parser_hotfix: { extra_blocked_packages: [], extra_allowed_packages: [], extra_non_payment_veto_phrases: [] },
            announcement_banner: { id: "", title: "", message: "", action_url: "" },
          };
      const merged = {
        ...baseCfg,
        version: (Number.parseInt(String(baseCfg.version || 1), 10) || 1) + 1,
        updated_at: new Date().toISOString(),
        min_supported_version_code: minVal,
        recommended_version_code: recVal,
        optional_update_auto_prompt: autoPrompt,
        optional_update_cooldown_hours: cooldownVal,
      };
      const putRes = await fetch(`${API_BASE}/admin/ota/remote_config.json`, {
        method: "PUT",
        headers: authHeaders(),
        body: JSON.stringify(merged, null, 2),
      });
      if (!putRes.ok) {
        if (fb) fb.textContent = `Save failed (HTTP ${putRes.status}). Please re-authenticate and retry.`;
        return;
      }
      lastRemoteConfig = merged;
      renderOtaAndLeases();
      if (fb) {
        fb.textContent = `Saved! remote_config.json v${merged.version} live (min=${minVal}, rec=${recVal}, autoPrompt=${autoPrompt}, cooldown=${cooldownVal}h).`;
      }
    } catch {
      if (fb) fb.textContent = "Network error while saving remote_config.json.";
    } finally {
      btn.disabled = false;
    }
  });
  document.getElementById("userSearch")?.addEventListener("input", () => renderUsersTable());
  document.getElementById("userTierFilter")?.addEventListener("change", () => renderUsersTable());
  document.getElementById("userSort")?.addEventListener("change", () => renderUsersTable());
  document.getElementById("areaSearch")?.addEventListener("input", () => renderAreasTable());

  // 11. Boot
  if (getSessionToken()) {
    showDashboard();
    loadAllData();
  } else {
    showLogin();
  }
})();
