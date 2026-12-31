(() => {
  const prefersReduced = () => window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  // 1. Light / Dark Theme Persistence (mirrors Android C1 Warm Chalk / Deep Spruce OLED)
  const root = document.documentElement;
  const savedTheme = localStorage.getItem("payspeak-theme");
  const paramTheme = new URLSearchParams(window.location.search).get("theme");
  const systemDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const applyTheme = (mode) => {
    root.setAttribute("data-theme", mode);
    const meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute("content", mode === "dark" ? "#0B1415" : "#0E4E53");
  };
  applyTheme(paramTheme === "light" || paramTheme === "dark" ? paramTheme : (savedTheme || (systemDark ? "dark" : "light")));

  const themeBtn = document.getElementById("themeToggle");
  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const next = root.getAttribute("data-theme") === "dark" ? "light" : "dark";
      localStorage.setItem("payspeak-theme", next);
      applyTheme(next);
    });
  }

  // 2. Accessible Mobile Navigation Drawer (<=900px)
  const menuBtn = document.getElementById("mobileMenuBtn");
  const drawer = document.getElementById("mobileDrawer");
  const drawerClose = document.getElementById("mobileDrawerClose");
  const setDrawer = (open) => {
    if (!drawer) return;
    drawer.classList.toggle("open", open);
    drawer.setAttribute("aria-hidden", open ? "false" : "true");
    document.body.classList.toggle("drawer-open", open);
    if (menuBtn) menuBtn.setAttribute("aria-expanded", open ? "true" : "false");
  };
  if (menuBtn) menuBtn.addEventListener("click", () => setDrawer(true));
  if (drawerClose) drawerClose.addEventListener("click", () => setDrawer(false));
  if (drawer) {
    const scrim = drawer.querySelector(".mobile-drawer-scrim");
    if (scrim) scrim.addEventListener("click", () => setDrawer(false));
    drawer.querySelectorAll("a").forEach((a) => a.addEventListener("click", () => setDrawer(false)));
    document.addEventListener("keydown", (ev) => {
      if (ev.key === "Escape" && drawer.classList.contains("open")) setDrawer(false);
    });
  }

  // 3. Real Sarvam Bulbul v4 Flash Audio Demos (₹500 PhonePe × 7 langs) + Web Audio Waveform Visualizer
  const DEMOS = {
    en: { name: "English", app: "PhonePe", text: "500 rupees received on PhonePe", src: "assets/demos/demo_en_500.mp3" },
    hi: { name: "Hindi", app: "फोन पे", text: "फोन पे पर 500 रुपये जमा हुए", src: "assets/demos/demo_hi_500.mp3" },
    mr: { name: "Marathi", app: "फोन पे", text: "फोन पे वर 500 रुपये जमा झाले", src: "assets/demos/demo_mr_500.mp3" },
    gu: { name: "Gujarati", app: "ફોન પે", text: "ફોન પે પર 500 રૂપિયા જમા થયા", src: "assets/demos/demo_gu_500.mp3" },
    bn: { name: "Bengali", app: "ফোন পে", text: "ফোন পে এ 500 টাকা জমা হয়েছে", src: "assets/demos/demo_bn_500.mp3" },
    kn: { name: "Kannada", app: "ಫೋನ್ ಪೇ", text: "ಫೋನ್ ಪೇ ನಲ್ಲಿ 500 ರೂಪಾಯಿ ಜಮಾ ಆಗಿದೆ", src: "assets/demos/demo_kn_500.mp3" },
    te: { name: "Telugu", app: "ఫోన్ పే", text: "ఫోన్ పే లో 500 రూపాయలు జమ అయ్యాయి", src: "assets/demos/demo_te_500.mp3" }
  };

  let activeLang = "en";
  let currentAudio = null;
  let audioCtx = null;
  let rafId = 0;
  let demoTimerId = 0;

  function playBellChime() {
    try {
      const Ctx = window.AudioContext || window.webkitAudioContext;
      if (!Ctx) return;
      audioCtx = audioCtx || new Ctx();
      if (audioCtx.state === "suspended") audioCtx.resume();
      const now = audioCtx.currentTime;
      [{ freq: 880, start: 0.0, dur: 0.20 }, { freq: 1318.5, start: 0.12, dur: 0.30 }].forEach(({ freq, start, dur }) => {
        const osc = audioCtx.createOscillator();
        const gain = audioCtx.createGain();
        osc.type = "sine";
        osc.frequency.setValueAtTime(freq, now + start);
        gain.gain.setValueAtTime(0.001, now + start);
        gain.gain.exponentialRampToValueAtTime(0.18, now + start + 0.02);
        gain.gain.exponentialRampToValueAtTime(0.0001, now + start + dur);
        osc.connect(gain);
        gain.connect(audioCtx.destination);
        osc.start(now + start);
        osc.stop(now + start + dur + 0.02);
      });
    } catch {}
  }

  function animateWaveBars(analyser, bars, stopCb) {
    cancelAnimationFrame(rafId);
    const data = analyser ? new Uint8Array(analyser.frequencyBinCount) : null;
    const t0 = performance.now();
    const tick = () => {
      if (!currentAudio || currentAudio.paused || currentAudio.ended) {
        bars.forEach((b) => { b.style.height = "6px"; });
        if (stopCb) stopCb();
        return;
      }
      if (analyser && data) {
        analyser.getByteFrequencyData(data);
        bars.forEach((b, i) => {
          const val = data[Math.min(data.length - 1, (i + 1) * 3)] || 40;
          const h = Math.max(5, Math.min(22, Math.round((val / 255) * 22)));
          b.style.height = `${h}px`;
        });
      } else {
        const elapsed = (performance.now() - t0) / 140;
        bars.forEach((b, i) => {
          const h = 6 + Math.round((Math.sin(elapsed + i * 1.1) * 0.5 + 0.5) * 14);
          b.style.height = `${h}px`;
        });
      }
      rafId = requestAnimationFrame(tick);
    };
    tick();
  }

  function stopCurrentAudio() {
    clearTimeout(demoTimerId);
    demoTimerId = 0;
    cancelAnimationFrame(rafId);
    if (currentAudio) {
      currentAudio.pause();
      currentAudio.currentTime = 0;
      currentAudio = null;
    }
    const face = document.getElementById("soundboxMockFace");
    if (face) face.classList.remove("ringing");
    document.querySelectorAll("#soundboxWave i").forEach((b) => { b.style.height = "6px"; });
  }

  function playRealDemo(langCode = activeLang) {
    activeLang = DEMOS[langCode] ? langCode : "en";
    const demo = DEMOS[activeLang];
    stopCurrentAudio();

    const appEl = document.getElementById("demoAppLabel");
    const phraseEl = document.getElementById("demoPhraseLabel");
    const pillEl = document.getElementById("mockLangPill");
    const capText = document.getElementById("demoCaptionText");
    const capMeta = document.getElementById("demoCaptionMeta");
    const face = document.getElementById("soundboxMockFace");
    const bars = Array.from(document.querySelectorAll("#soundboxWave i"));

    if (appEl) appEl.textContent = `${demo.app} · Just now`;
    if (phraseEl) phraseEl.textContent = `“${demo.text}”`;
    if (pillEl) pillEl.textContent = activeLang.toUpperCase();
    if (capText) capText.textContent = `“${demo.text}”`;
    if (capMeta) capMeta.textContent = `${demo.name} · Offline natural voice`;
    document.querySelectorAll(".lang-tile").forEach((el) => {
      el.classList.toggle("active", el.dataset.lang === activeLang);
    });

    playBellChime();
    if (face) face.classList.add("ringing");

    demoTimerId = setTimeout(() => {
      try {
        const audio = new Audio(demo.src);
        audio.preload = "auto";
        currentAudio = audio;
        let analyser = null;
        if (!prefersReduced() && (window.AudioContext || window.webkitAudioContext)) {
          try {
            const Ctx = window.AudioContext || window.webkitAudioContext;
            audioCtx = audioCtx || new Ctx();
            const srcNode = audioCtx.createMediaElementSource(audio);
            analyser = audioCtx.createAnalyser();
            analyser.fftSize = 64;
            srcNode.connect(analyser);
            analyser.connect(audioCtx.destination);
          } catch {}
        }
        audio.play().then(() => {
          animateWaveBars(analyser, bars, () => { if (face) face.classList.remove("ringing"); });
        }).catch(() => {
          if (face) face.classList.remove("ringing");
        });
        audio.addEventListener("ended", () => {
          if (face) face.classList.remove("ringing");
          bars.forEach((b) => { b.style.height = "6px"; });
        });
      } catch {
        if (face) face.classList.remove("ringing");
      }
    }, 240);
  }

  const heroDemoBtn = document.getElementById("btnPlayDemo");
  if (heroDemoBtn) heroDemoBtn.addEventListener("click", () => playRealDemo(activeLang));
  const repeatKey = document.getElementById("btnMockRepeat");
  if (repeatKey) repeatKey.addEventListener("click", () => playRealDemo(activeLang));
  const capReplay = document.getElementById("btnCaptionReplay");
  if (capReplay) capReplay.addEventListener("click", () => playRealDemo(activeLang));
  document.querySelectorAll(".lang-tile").forEach((tile) => {
    tile.addEventListener("click", () => playRealDemo(tile.dataset.lang));
  });

  // 4. Single-Ad Free Pass Interactive Simulator inside Soundbox Phone Mockup
  let totalDays = 0;
  const simBtn = document.getElementById("btnSimAdDot");
  const timerEl = document.getElementById("mockTimerTitle");
  const timerSubEl = document.getElementById("mockTimerSub");
  const passBadge = document.getElementById("mockPassBadge");
  if (simBtn) {
    simBtn.addEventListener("click", () => {
      totalDays += totalDays === 0 ? 7 : 1;
      playBellChime();
      if (timerEl) timerEl.textContent = `${totalDays} ${totalDays === 1 ? "Day" : "Days"} Active`;
      if (timerSubEl) timerSubEl.textContent = "Free soundbox running · stack +1 day anytime";
      if (passBadge) passBadge.textContent = "ACTIVE";
      simBtn.textContent = "+ Watch 1 Short Ad (+1 Day)";
    });
  }

  // 5. Smooth FAQ Accordion
  document.querySelectorAll(".faq-q").forEach((btn) => {
    btn.addEventListener("click", () => {
      const item = btn.parentElement;
      const isOpen = item.classList.toggle("open");
      btn.setAttribute("aria-expanded", isOpen ? "true" : "false");
    });
  });

  // 5b. Brand icon monogram fallback if remote R2 PNG fails to load
  document.querySelectorAll("img.brand-icon").forEach((img) => {
    const swapToMono = () => {
      if (img.dataset.fellBack) return;
      img.dataset.fellBack = "1";
      const badge = document.createElement("span");
      badge.className = "brand-mono";
      badge.setAttribute("aria-hidden", "true");
      badge.textContent = img.dataset.mono || "₹";
      if (img.dataset.color) badge.style.background = img.dataset.color;
      img.replaceWith(badge);
    };
    if (img.complete && img.naturalWidth === 0) {
      swapToMono();
    } else {
      img.addEventListener("error", swapToMono, { once: true });
    }
  });

  // 6. Live Search Filter on Supported Apps Page
  const appSearch = document.getElementById("supportedAppsSearch");
  if (appSearch) {
    appSearch.addEventListener("input", () => {
      const q = appSearch.value.trim().toLowerCase();
      document.querySelectorAll("[data-searchable]").forEach((el) => {
        const hit = !q || el.textContent.toLowerCase().includes(q);
        el.style.display = hit ? "" : "none";
      });
      document.querySelectorAll("[data-search-group]").forEach((grp) => {
        const visible = grp.querySelectorAll("[data-searchable]").length > 0 &&
          Array.from(grp.querySelectorAll("[data-searchable]")).some((el) => el.style.display !== "none");
        grp.style.display = !q || visible ? "" : "none";
      });
    });
  }

  // 7. Scroll Reading-Progress Bar (Legal Pages)
  const prog = document.getElementById("readingProgress");
  if (prog) {
    const updateProg = () => {
      const max = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
      const pct = Math.min(100, Math.max(0, (window.scrollY / max) * 100));
      prog.style.width = `${pct}%`;
    };
    window.addEventListener("scroll", updateProg, { passive: true });
    updateProg();
  }

  // 8. IntersectionObserver Editorial Scroll Reveals
  const reveals = document.querySelectorAll(".reveal");
  if (reveals.length > 0 && !prefersReduced() && "IntersectionObserver" in window) {
    const obs = new IntersectionObserver((entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          entry.target.classList.add("in");
          obs.unobserve(entry.target);
        }
      });
    }, { threshold: 0.12 });
    reveals.forEach((el) => obs.observe(el));
  } else {
    reveals.forEach((el) => el.classList.add("in"));
  }

  // 8b. Smooth Sticky-Header-Safe Anchor Scrolling, Arrival Highlight & Active Nav Scroll-Spy
  const sectionNavLinks = Array.from(document.querySelectorAll('a[href^="#"]'));
  const headerNavLinks = Array.from(document.querySelectorAll('.nav-links a[href^="#"], .mobile-drawer-panel nav a[href^="#"]'));

  const setActiveNavHash = (hash) => {
    headerNavLinks.forEach((link) => {
      link.classList.toggle("is-active", link.getAttribute("href") === hash);
    });
  };

  let highlightTimer = 0;
  const flashTargetArea = (targetEl) => {
    const focusBox = targetEl.matches("section")
      ? (targetEl.querySelector(".section-head") || targetEl)
      : targetEl;
    targetEl.querySelectorAll(".reveal").forEach((el) => el.classList.add("in"));
    document.querySelectorAll(".anchor-highlight").forEach((el) => el.classList.remove("anchor-highlight"));
    if (prefersReduced()) return;
    void focusBox.offsetWidth;
    focusBox.classList.add("anchor-highlight");
    clearTimeout(highlightTimer);
    highlightTimer = setTimeout(() => focusBox.classList.remove("anchor-highlight"), 1400);
  };

  const scrollToHash = (hash, updateHistory) => {
    if (!hash || hash === "#") return;
    const id = hash.slice(1);
    const target = document.getElementById(id);
    if (!target) return;
    target.querySelectorAll(".reveal").forEach((el) => el.classList.add("in"));
    if (updateHistory && window.location.hash !== hash) {
      history.pushState(null, "", hash);
    }
    setActiveNavHash(hash);
    requestAnimationFrame(() => {
      const navEl = document.querySelector(".nav");
      const navHeight = navEl ? navEl.getBoundingClientRect().height : 69;
      const extraPad = target.matches("section") ? 0 : 28;
      const top = Math.max(0, window.scrollY + target.getBoundingClientRect().top - navHeight - extraPad);
      window.scrollTo({ top, behavior: prefersReduced() ? "auto" : "smooth" });
      flashTargetArea(target);
    });
  };

  sectionNavLinks.forEach((link) => {
    link.addEventListener("click", (ev) => {
      const hash = link.getAttribute("href");
      if (!hash || hash === "#" || !document.getElementById(hash.slice(1))) return;
      ev.preventDefault();
      scrollToHash(hash, true);
    });
  });

  if (window.location.hash && document.getElementById(window.location.hash.slice(1))) {
    setTimeout(() => scrollToHash(window.location.hash, false), 80);
  }
  window.addEventListener("hashchange", () => {
    if (window.location.hash && document.getElementById(window.location.hash.slice(1))) {
      scrollToHash(window.location.hash, false);
    }
  });

  const spySections = Array.from(document.querySelectorAll("main section[id]"));
  if (spySections.length > 0 && "IntersectionObserver" in window) {
    const firstSectionTop = () => {
      const first = spySections[0];
      return first ? (window.scrollY + first.getBoundingClientRect().top - 180) : 160;
    };
    const visibleRatios = new Map();
    const spy = new IntersectionObserver((entries) => {
      entries.forEach((entry) => {
        if (entry.isIntersecting) {
          visibleRatios.set(entry.target.id, entry.intersectionRatio);
        } else {
          visibleRatios.delete(entry.target.id);
        }
      });
      if (window.scrollY < firstSectionTop()) {
        setActiveNavHash("");
        return;
      }
      let bestId = "";
      let bestScore = 0;
      visibleRatios.forEach((ratio, id) => {
        if (ratio > bestScore) {
          bestScore = ratio;
          bestId = id;
        }
      });
      if (bestId) setActiveNavHash(`#${bestId}`);
    }, { rootMargin: "-76px 0px -45% 0px", threshold: [0.05, 0.2, 0.4, 0.65] });
    spySections.forEach((sec) => spy.observe(sec));
    window.addEventListener("scroll", () => {
      if (window.scrollY < firstSectionTop()) setActiveNavHash("");
    }, { passive: true });
  }

  // 9. Hidden Founder Console Shortcut (5 rapid taps on copyright footer or Ctrl/Cmd+Shift+A)
  let secretTapCount = 0;
  let secretTapTimer = null;
  const brandCopy = document.getElementById("footerCopyright");
  if (brandCopy) {
    brandCopy.addEventListener("click", () => {
      secretTapCount += 1;
      clearTimeout(secretTapTimer);
      if (secretTapCount >= 5) {
        secretTapCount = 0;
        window.location.href = "/ps-console";
        return;
      }
      secretTapTimer = setTimeout(() => { secretTapCount = 0; }, 2500);
    });
  }
  document.addEventListener("keydown", (ev) => {
    if ((ev.ctrlKey || ev.metaKey) && ev.shiftKey && ev.key.toLowerCase() === "a") {
      ev.preventDefault();
      window.location.href = "/ps-console";
    }
  });
})();
