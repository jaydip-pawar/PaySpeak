(() => {
  // 1. Light/Dark Theme Persistence
  const root = document.documentElement;
  const savedTheme = localStorage.getItem("payspeak-theme");
  const prefersDark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const applyTheme = (mode) => {
    root.setAttribute("data-theme", mode);
    const btn = document.getElementById("themeToggle");
    if (btn) btn.textContent = mode === "dark" ? "☀️" : "🌙";
  };
  applyTheme(savedTheme || (prefersDark ? "dark" : "light"));

  const themeBtn = document.getElementById("themeToggle");
  if (themeBtn) {
    themeBtn.addEventListener("click", () => {
      const next = root.getAttribute("data-theme") === "dark" ? "light" : "dark";
      localStorage.setItem("payspeak-theme", next);
      applyTheme(next);
    });
  }

  // 2. Authentic PaySpeak Bell Chime via Web Audio API + Multi-Language Spoken Demo
  const DEMOS = {
    en: { lang: "en-IN", app: "PhonePe", amt: "₹500", text: "500 rupees credited on PhonePe" },
    hi: { lang: "hi-IN", app: "फोन पे", amt: "₹500", text: "फोन पे पर 500 रुपये जमा हुए" },
    mr: { lang: "mr-IN", app: "फोन पे", amt: "₹500", text: "फोन पे वर 500 रुपये जमा झाले" },
    gu: { lang: "gu-IN", app: "ફોન પે", amt: "₹500", text: "ફોન પે પર 500 રૂપિયા જમા થયા" },
    bn: { lang: "bn-IN", app: "ফোন পে", amt: "₹500", text: "ফোন পে এ 500 টাকা জমা হয়েছে" },
    kn: { lang: "kn-IN", app: "ಫೋನ್ ಪೇ", amt: "₹500", text: "ಫೋನ್ ಪೇ ನಲ್ಲಿ 500 ರೂಪಾಯಿ ಜಮಾ ಆಗಿದೆ" },
    te: { lang: "te-IN", app: "ఫోన్ పే", amt: "₹500", text: "ఫోన్ పే లో 500 రూపాయలు జమ అయ్యాయి" }
  };

  let activeLang = "en";
  let audioCtx = null;

  function playPaySpeakBellChime() {
    try {
      const Ctx = window.AudioContext || window.webkitAudioContext;
      if (!Ctx) return;
      audioCtx = audioCtx || new Ctx();
      if (audioCtx.state === "suspended") audioCtx.resume();
      const now = audioCtx.currentTime;
      const notes = [
        { freq: 880, start: 0.0, dur: 0.22 },
        { freq: 1318.5, start: 0.14, dur: 0.34 }
      ];
      notes.forEach(({ freq, start, dur }) => {
        const osc = audioCtx.createOscillator();
        const gain = audioCtx.createGain();
        osc.type = "sine";
        osc.frequency.setValueAtTime(freq, now + start);
        gain.gain.setValueAtTime(0.001, now + start);
        gain.gain.exponentialRampToValueAtTime(0.24, now + start + 0.02);
        gain.gain.exponentialRampToValueAtTime(0.0001, now + start + dur);
        osc.connect(gain);
        gain.connect(audioCtx.destination);
        osc.start(now + start);
        osc.stop(now + start + dur + 0.02);
      });
    } catch {}
  }

  function triggerLiveDemo(langCode = activeLang) {
    activeLang = langCode;
    const demo = DEMOS[langCode] || DEMOS.en;
    const banner = document.getElementById("liveAlertBanner");
    const appEl = document.getElementById("demoAppLabel");
    const amtEl = document.getElementById("demoAmtLabel");
    const phraseEl = document.getElementById("demoPhraseLabel");
    const pillEl = document.getElementById("mockLangPill");

    if (appEl) appEl.textContent = `${demo.app} · Just now`;
    if (amtEl) amtEl.textContent = `+${demo.amt}`;
    if (phraseEl) phraseEl.textContent = `“${demo.text}”`;
    if (pillEl) pillEl.textContent = langCode.toUpperCase();

    document.querySelectorAll(".lang-tile").forEach((el) => {
      el.classList.toggle("active", el.dataset.lang === langCode);
    });

    if (banner) {
      banner.classList.add("ringing");
      setTimeout(() => banner.classList.remove("ringing"), 2600);
    }

    playPaySpeakBellChime();
    if ("speechSynthesis" in window) {
      try {
        window.speechSynthesis.cancel();
        const utt = new SpeechSynthesisUtterance(demo.text);
        utt.lang = demo.lang;
        utt.rate = 0.98;
        setTimeout(() => window.speechSynthesis.speak(utt), 360);
      } catch {}
    }
  }

  const demoBtn = document.getElementById("btnPlayDemo");
  if (demoBtn) demoBtn.addEventListener("click", () => triggerLiveDemo(activeLang));

  document.querySelectorAll(".lang-tile").forEach((tile) => {
    tile.addEventListener("click", () => triggerLiveDemo(tile.dataset.lang));
  });

  // 3. Interactive Single-Ad Free Pass Simulator inside Hero Phone
  // (3-dot counter preserved in comment for future 3-ad mode)
  // const ADS_PER_TOPUP = 3;
  const ADS_PER_TOPUP = 1;
  let dots = 0;
  let totalDays = 0;
  const simBtn = document.getElementById("btnSimAdDot");
  const timerEl = document.getElementById("mockTimerTitle");
  const timerSubEl = document.getElementById("mockTimerSub");
  const dotEls = [document.getElementById("dot1"), document.getElementById("dot2"), document.getElementById("dot3")];
  const lineEls = [document.getElementById("line1"), document.getElementById("line2")];

  if (simBtn) {
    simBtn.addEventListener("click", () => {
      dots++;
      if (dots >= ADS_PER_TOPUP) {
        dots = 0;
        totalDays += totalDays === 0 ? 7 : 1;
        playPaySpeakBellChime();
        if (timerEl) timerEl.textContent = `🎉 ${totalDays} ${totalDays === 1 ? "day" : "days"} Left · Active`;
        if (timerSubEl) timerSubEl.textContent = "Free soundbox active · Tap to add more days";
        simBtn.textContent = "▶ +1 Free Day (1 Video Ad)";
      } else {
        const label = totalDays > 0 ? "+1 Free Day" : "7 Days Free";
        simBtn.textContent = `Watch Video Ad (${dots}/${ADS_PER_TOPUP}) · ${label}`;
      }
      dotEls.forEach((d, idx) => {
        if (!d) return;
        const done = idx < dots;
        d.classList.toggle("done", done);
        d.textContent = done ? "✓" : String(idx + 1);
      });
      lineEls.forEach((l, idx) => l && l.classList.toggle("done", idx < dots));
    });
  }

  // 4. FAQ Accordion
  document.querySelectorAll(".faq-q").forEach((btn) => {
    btn.addEventListener("click", () => {
      btn.parentElement.classList.toggle("open");
    });
  });

  // 5. Hidden Founder Shortcut (5 rapid taps on copyright footer or Ctrl/Cmd+Shift+A)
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
      secretTapTimer = setTimeout(() => {
        secretTapCount = 0;
      }, 2500);
    });
  }
  document.addEventListener("keydown", (ev) => {
    if ((ev.ctrlKey || ev.metaKey) && ev.shiftKey && ev.key.toLowerCase() === "a") {
      ev.preventDefault();
      window.location.href = "/ps-console";
    }
  });
})();
