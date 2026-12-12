#!/usr/bin/env node
/**
 * Deterministic 30fps Responsive Onboarding Video Renderer for PaySpeak
 *
 * Uses local Google Chrome Headless CDP (zero third-party SaaS, zero watermarks,
 * zero paid Remotion seats, native macOS HarfBuzz/CoreText shaping for all 7 Indian scripts)
 * paired with PaySpeak's OWN commercial-safe neural narration audio WAVs and ffmpeg.
 *
 * Usage:
 *   node ml/videos/render_responsive_videos.mjs [--langs en,hi,mr,gu,bn,kn,te]
 */

import { spawn, execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, "..", "..");
const SCENE_HTML = path.join(__dirname, "scene.html");
const SCRIPTS_JSON = path.join(__dirname, "onboarding_scripts.json");
const AUDIO_DIR = path.join(__dirname, "cache", "neural_audio");
const DIST_DIR = path.join(__dirname, "dist");
const CHROME_BIN = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const FPS = 30;
const WIDTH = 720;
const HEIGHT = 900;

const LOCALIZED_UI = {
  en: {
    brand: "PaySpeak",
    liveTag: "VOICE GUIDE",
    qrTitle: "Scan & Pay UPI",
    qrPaid: "₹500 Paid!",
    now: "now",
    speaking: "SPEAKING ALOUD",
    alerts: [
      { app: "PhonePe", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "Received ₹500 from Rahul", sub: "₹500 received on PhonePe" },
      { app: "Google Pay", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "Received ₹1,250 from Priya", sub: "₹1,250 received on Google Pay" },
      { app: "Paytm", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "Received ₹280 from Amit", sub: "₹280 received on Paytm" }
    ],
    todayLabel: "TODAY'S RECEIVED",
    inCount: "14 IN",
    sentSummary: "Sent ₹1,800 (3)",
    analyticsLink: "Analytics →",
    chartTitle: "Cashflow",
    netBadge: "Net +₹11,150",
    noLogin: "No Login Needed · Private",
    permHead: "2 Easy Steps",
    perm1: "Read Payment Alerts",
    perm1Sub: "PhonePe · GPay · Paytm",
    perm2: "Keep Active All Day",
    perm2Sub: "24/7 Screen-Off Alerts",
    readyTitle: "Smart Soundbox Ready!",
    readySub: "+₹500 · Instant Voice",
    continueBtn: "Continue →",
    floatLeft: "+₹500 PhonePe",
    floatRight: "Smart Soundbox"
  },
  hi: {
    brand: "पेस्पीक",
    liveTag: "आवाज़ गाइड",
    qrTitle: "UPI स्कैन करें",
    qrPaid: "₹500 भुगतान हुआ!",
    now: "अभी",
    speaking: "ज़ोर से बोल रहा है",
    alerts: [
      { app: "फोनपे", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "राहुल से ₹500 प्राप्त हुए", sub: "फोनपे पर ₹500 प्राप्त हुए" },
      { app: "गूगल पे", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "प्रिया से ₹1,250 प्राप्त हुए", sub: "गूगल पे पर ₹1,250 प्राप्त हुए" },
      { app: "पेटीएम", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "अमित से ₹280 प्राप्त हुए", sub: "पेटीएम पर ₹280 प्राप्त हुए" }
    ],
    todayLabel: "आज प्राप्त राशि",
    inCount: "14 प्राप्त",
    sentSummary: "भेजे ₹1,800 (3)",
    analyticsLink: "विवरण →",
    chartTitle: "लेन-देन",
    netBadge: "शुद्ध +₹11,150",
    noLogin: "बिना लॉगिन · सुरक्षित",
    permHead: "बस 2 आसान कदम",
    perm1: "पेमेंट अलर्ट पढ़ें",
    perm1Sub: "फोनपे · गूगल पे · पेटीएम",
    perm2: "दिन भर सक्रिय रहें",
    perm2Sub: "स्क्रीन बंद होने पर भी अलर्ट",
    readyTitle: "साउंडबॉक्स तैयार है!",
    readySub: "+₹500 · तुरंत आवाज़",
    continueBtn: "जारी रखें →",
    floatLeft: "+₹500 फोनपे",
    floatRight: "स्मार्ट साउंडबॉक्स"
  },
  mr: {
    brand: "पेस्पीक",
    liveTag: "आवाज मार्गदर्शक",
    qrTitle: "UPI स्कॅन करा",
    qrPaid: "₹500 मिळाले!",
    now: "आत्ताच",
    speaking: "मोठ्याने बोलत आहे",
    alerts: [
      { app: "फोनपे", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "राहुलकडून ₹500 प्राप्त झाले", sub: "फोनपेवर ₹500 प्राप्त झाले" },
      { app: "गूगल पे", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "प्रियाकडून ₹1,250 प्राप्त झाले", sub: "गूगल पेवर ₹1,250 प्राप्त झाले" },
      { app: "पेटीएम", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "अमितकडून ₹280 प्राप्त झाले", sub: "पेटीएमवर ₹280 प्राप्त झाले" }
    ],
    todayLabel: "आज मिळालेले",
    inCount: "14 आले",
    sentSummary: "पाठवले ₹1,800 (3)",
    analyticsLink: "तपशील →",
    chartTitle: "व्यवहार",
    netBadge: "निव्वळ +₹11,150",
    noLogin: "लॉगिन नाही · सुरक्षित",
    permHead: "फक्त २ सोपे टप्पे",
    perm1: "पेमेंट अलर्ट वाचा",
    perm1Sub: "फोनपे · गूगल पे · पेटीएम",
    perm2: "दिवसभर सुरू ठेवा",
    perm2Sub: "स्क्रीन बंद असतानाही आवाज",
    readyTitle: "साउंडबॉक्स तयार आहे!",
    readySub: "+₹500 · त्वरित आवाज",
    continueBtn: "पुढे जा →",
    floatLeft: "+₹500 फोनपे",
    floatRight: "स्मार्ट साउंडबॉक्स"
  },
  gu: {
    brand: "પેસ્પીક",
    liveTag: "અવાજ ગાઇડ",
    qrTitle: "UPI સ્કેન કરો",
    qrPaid: "₹500 ચૂકવાયા!",
    now: "હમણાં",
    speaking: "મોટેથી બોલે છે",
    alerts: [
      { app: "ફોનપે", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "રાહુલ તરફથી ₹500 મળ્યા", sub: "ફોનપે પર ₹500 મળ્યા" },
      { app: "ગૂગલ પે", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "પ્રિયા તરફથી ₹1,250 મળ્યા", sub: "ગૂગલ પે પર ₹1,250 મળ્યા" },
      { app: "પેટીએમ", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "અમિત તરફથી ₹280 મળ્યા", sub: "પેટીએમ પર ₹280 મળ્યા" }
    ],
    todayLabel: "આજે મળેલા",
    inCount: "14 મળ્યા",
    sentSummary: "મોકલ્યા ₹1,800 (3)",
    analyticsLink: "વિગત →",
    chartTitle: "હિસાબ",
    netBadge: "કુલ +₹11,150",
    noLogin: "લોગિન વગર · સુરક્ષિત",
    permHead: "ફક્ત 2 સરળ પગલાં",
    perm1: "પેમેન્ટ એલર્ટ વાંચો",
    perm1Sub: "ફોનપે · ગૂગલ પે · પેટીએમ",
    perm2: "આખો દિવસ ચાલુ રાખો",
    perm2Sub: "સ્ક્રીન બંધ હોય ત્યારે પણ અવાજ",
    readyTitle: "સાઉન્ડબોક્સ તૈયાર છે!",
    readySub: "+₹500 · તરત અવાજ",
    continueBtn: "આગળ વધો →",
    floatLeft: "+₹500 ફોનપે",
    floatRight: "સ્માર્ટ સાઉન્ડબોક્સ"
  },
  bn: {
    brand: "পেস্পিক",
    liveTag: "ভয়েস গাইড",
    qrTitle: "UPI স্ক্যান করুন",
    qrPaid: "₹500 পেমেন্ট হয়েছে!",
    now: "এখনই",
    speaking: "জোরে বলছে",
    alerts: [
      { app: "ফোনপে", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "রাহুল থেকে ₹500 প্রাপ্ত", sub: "ফোনপে-তে ₹500 পাওয়া গেছে" },
      { app: "গুগল পে", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "প্রিয়া থেকে ₹1,250 প্রাপ্ত", sub: "গুগল পে-তে ₹1,250 পাওয়া গেছে" },
      { app: "পেটিএম", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "অমিত থেকে ₹280 প্রাপ্ত", sub: "পেটিএম-এ ₹280 পাওয়া গেছে" }
    ],
    todayLabel: "আজকের আয়",
    inCount: "14 প্রাপ্ত",
    sentSummary: "পাঠানো ₹1,800 (3)",
    analyticsLink: "হিসাব →",
    chartTitle: "লেনদেন",
    netBadge: "নিট +₹11,150",
    noLogin: "লগইন ছাড়াই · নিরাপদ",
    permHead: "মাত্র ২টি সহজ ধাপ",
    perm1: "পেমেন্ট অ্যালার্ট পড়ুন",
    perm1Sub: "ফোনপে · গুগল পে · পেটিএম",
    perm2: "সারাদিন চালু রাখুন",
    perm2Sub: "স্ক্রিন বন্ধ থাকলেও আওয়াজ",
    readyTitle: "সাউন্ডবক্স প্রস্তুত!",
    readySub: "+₹500 · তাৎক্ষণিক ভয়েস",
    continueBtn: "এগিয়ে যান →",
    floatLeft: "+₹500 ফোনপে",
    floatRight: "স্মার্ট সাউন্ডবক্স"
  },
  kn: {
    brand: "ಪೇಸ್ಪೀಕ್",
    liveTag: "ಧ್ವನಿ ಮಾರ್ಗದರ್ಶಿ",
    qrTitle: "UPI ಸ್ಕ್ಯಾನ್ ಮಾಡಿ",
    qrPaid: "₹500 ಪಾವತಿಯಾಗಿದೆ!",
    now: "ಈಗ",
    speaking: "ಜೋರಾಗಿ ಹೇಳುತ್ತಿದೆ",
    alerts: [
      { app: "ಫೋನ್‌ಪೇ", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "ರಾಹುಲ್ ಅವರಿಂದ ₹500 ಬಂದಿದೆ", sub: "ಫೋನ್‌ಪೇಯಲ್ಲಿ ₹500 ಬಂದಿದೆ" },
      { app: "ಗೂಗಲ್ ಪೇ", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "ಪ್ರಿಯಾ ಅವರಿಂದ ₹1,250 ಬಂದಿದೆ", sub: "ಗೂಗಲ್ ಪೇಯಲ್ಲಿ ₹1,250 ಬಂದಿದೆ" },
      { app: "ಪೇಟಿಎಂ", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "ಅಮಿತ್ ಅವರಿಂದ ₹280 ಬಂದಿದೆ", sub: "ಪೇಟಿಎಂನಲ್ಲಿ ₹280 ಬಂದಿದೆ" }
    ],
    todayLabel: "ಇಂದು ಬಂದ ಹಣ",
    inCount: "14 ಬಂದಿದೆ",
    sentSummary: "ಕಳುಹಿಸಿದ್ದು ₹1,800 (3)",
    analyticsLink: "ವಿವರ →",
    chartTitle: "ವಹಿವಾಟು",
    netBadge: "ನಿವ್ವಳ +₹11,150",
    noLogin: "ಲಾಗಿನ್ ಇಲ್ಲ · ಸುರಕ್ಷಿತ",
    permHead: "ಕೇವಲ 2 ಸರಳ ಹಂತಗಳು",
    perm1: "ಪೇಮೆಂಟ್ ಅಲರ್ಟ್ ಓದಿ",
    perm1Sub: "ಫೋನ್‌ಪೇ · ಗೂಗಲ್ ಪೇ · ಪೇಟಿಎಂ",
    perm2: "ದಿನವಿಡೀ ಸಕ್ರಿಯವಾಗಿರಿ",
    perm2Sub: "ಸ್ಕ್ರೀನ್ ಆಫ್ ಇದ್ದರೂ ಧ್ವನಿ",
    readyTitle: "ಸೌಂಡ್‌ಬಾಕ್ಸ್ ಸಿದ್ಧವಾಗಿದೆ!",
    readySub: "+₹500 · ತಕ್ಷಣದ ಧ್ವನಿ",
    continueBtn: "ಮುಂದುವರಿಸಿ →",
    floatLeft: "+₹500 ಫೋನ್‌ಪೇ",
    floatRight: "ಸ್ಮಾರ್ಟ್ ಸೌಂಡ್‌ಬಾಕ್ಸ್"
  },
  te: {
    brand: "పేస్పీక్",
    liveTag: "వాయిస్ గైడ్",
    qrTitle: "UPI స్కాన్ చేయండి",
    qrPaid: "₹500 చెల్లించారు!",
    now: "ఇప్పుడే",
    speaking: "గట్టిగా చెబుతోంది",
    alerts: [
      { app: "ఫోన్‌పే", badge: "Pe", color: "#5F259F", amount: "+₹500", title: "రాహుల్ నుండి ₹500 వచ్చింది", sub: "ఫోన్‌పేలో ₹500 వచ్చింది" },
      { app: "గూగుల్ పే", badge: "G", color: "#2563EB", amount: "+₹1,250", title: "ప్రియా నుండి ₹1,250 వచ్చింది", sub: "గూగుల్ పేలో ₹1,250 వచ్చింది" },
      { app: "పేటీఎం", badge: "Pay", color: "#00BAF2", amount: "+₹280", title: "అమిత్ నుండి ₹280 వచ్చింది", sub: "పేటీఎంలో ₹280 వచ్చింది" }
    ],
    todayLabel: "ఈరోజు వచ్చినది",
    inCount: "14 వచ్చాయి",
    sentSummary: "పంపినవి ₹1,800 (3)",
    analyticsLink: "వివరాలు →",
    chartTitle: "లావాదేవీలు",
    netBadge: "నికర +₹11,150",
    noLogin: "లాగిన్ లేదు · సురక్షితం",
    permHead: "కేవలం 2 సులభ దశలు",
    perm1: "పేమెంట్ అలర్ట్ చదవండి",
    perm1Sub: "ఫోన్‌పే · గూగుల్ పే · పేటీఎం",
    perm2: "రోజంతా యాక్టివ్ ఉంచండి",
    perm2Sub: "స్క్రీన్ ఆఫ్‌లో ఉన్నా వాయిస్",
    readyTitle: "సౌండ్‌బాక్స్ సిద్ధంగా ఉంది!",
    readySub: "+₹500 · తక్షణ వాయిస్",
    continueBtn: "కొనసాగండి →",
    floatLeft: "+₹500 ఫోన్‌పే",
    floatRight: "స్మార్ట్ సౌండ్‌బాక్స్"
  }
};

function resolveFfmpeg() {
  const py = path.join(__dirname, ".venv", "bin", "python");
  return execFileSync(py, ["-c", "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())"], { encoding: "utf8" }).trim();
}

function readWavRmsEnvelope(wavPath, fps) {
  const buf = fs.readFileSync(wavPath);
  // Parse standard PCM16 mono/stereo WAV header
  let offset = 12;
  let sampleRate = 24000;
  let channels = 1;
  let dataStart = 44;
  let dataSize = buf.length - 44;
  while (offset + 8 <= buf.length) {
    const id = buf.toString("ascii", offset, offset + 4);
    const sz = buf.readUInt32LE(offset + 4);
    if (id === "fmt ") {
      channels = buf.readUInt16LE(offset + 10);
      sampleRate = buf.readUInt32LE(offset + 12);
    } else if (id === "data") {
      dataStart = offset + 8;
      dataSize = sz;
      break;
    }
    offset += 8 + sz;
  }
  const bytesPerSample = 2 * channels;
  const totalSamples = Math.floor(dataSize / bytesPerSample);
  const durationSec = totalSamples / sampleRate;
  const totalFrames = Math.max(1, Math.ceil(durationSec * fps));
  const envelope = new Array(totalFrames);
  const samplesPerFrame = sampleRate / fps;

  for (let f = 0; f < totalFrames; f++) {
    const s0 = Math.floor(f * samplesPerFrame);
    const s1 = Math.min(totalSamples, Math.floor((f + 1) * samplesPerFrame));
    let sumSq = 0;
    let count = 0;
    for (let s = s0; s < s1; s++) {
      const sample = buf.readInt16LE(dataStart + s * bytesPerSample) / 32768.0;
      sumSq += sample * sample;
      count++;
    }
    envelope[f] = count > 0 ? Math.sqrt(sumSq / count) : 0;
  }
  return { durationSec, totalFrames, envelope };
}

class CdpClient {
  constructor(wsUrl) {
    this.ws = new WebSocket(wsUrl);
    this.nextId = 1;
    this.pending = new Map();
  }
  async connect() {
    await new Promise((resolve, reject) => {
      this.ws.addEventListener("open", resolve, { once: true });
      this.ws.addEventListener("error", reject, { once: true });
    });
    this.ws.addEventListener("message", (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) reject(new Error(msg.error.message));
        else resolve(msg.result);
      }
    });
  }
  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
  close() {
    try { this.ws.close(); } catch {}
  }
}

async function launchChrome(port) {
  const userDataDir = fs.mkdtempSync("/tmp/payspeak-chrome-");
  const proc = spawn(CHROME_BIN, [
    "--headless=new",
    `--remote-debugging-port=${port}`,
    `--user-data-dir=${userDataDir}`,
    "--no-sandbox",
    "--disable-gpu-sandbox",
    "--hide-scrollbars",
    "--mute-audio",
    `--window-size=${WIDTH},${HEIGHT}`,
    "about:blank"
  ], { stdio: ["ignore", "ignore", "pipe"] });

  // Wait for DevTools JSON endpoint
  for (let attempt = 0; attempt < 50; attempt++) {
    await new Promise(r => setTimeout(r, 150));
    try {
      const res = await fetch(`http://127.0.0.1:${port}/json/list`);
      const targets = await res.json();
      const page = targets.find(t => t.type === "page");
      if (page?.webSocketDebuggerUrl) {
        return { proc, userDataDir, wsUrl: page.webSocketDebuggerUrl };
      }
    } catch {}
  }
  proc.kill("SIGKILL");
  throw new Error("Timed out waiting for headless Chrome DevTools");
}

async function renderLanguage(cdp, ffmpegBin, lang, scriptEntry) {
  const wavPath = path.join(AUDIO_DIR, `narration_${lang}.wav`);
  if (!fs.existsSync(wavPath)) {
    throw new Error(`Missing neural narration WAV: ${wavPath}`);
  }
  const { durationSec, totalFrames, envelope } = readWavRmsEnvelope(wavPath, FPS);
  const outMp4 = path.join(DIST_DIR, `onboarding_${lang}.mp4`);
  fs.mkdirSync(DIST_DIR, { recursive: true });

  // Distribute 4 captions proportionally across actual narration duration
  const rawCaps = scriptEntry.captions || [];
  const capWeights = [0.23, 0.33, 0.23, 0.21];
  let cursor = 0;
  const captions = rawCaps.map((c, idx) => {
    const start = cursor;
    const end = idx === rawCaps.length - 1 ? durationSec + 0.5 : cursor + durationSec * (capWeights[idx] || 0.25);
    cursor = end;
    return { start, end, text: c.text };
  });

  const cfg = {
    lang,
    duration: durationSec,
    captions,
    ui: LOCALIZED_UI[lang] || LOCALIZED_UI.en
  };

  await cdp.send("Runtime.evaluate", {
    expression: `window.initScene(${JSON.stringify(cfg)})`,
    awaitPromise: false
  });

  const ff = spawn(ffmpegBin, [
    "-y",
    "-f", "image2pipe",
    "-vcodec", "mjpeg",
    "-framerate", String(FPS),
    "-i", "pipe:0",
    "-i", wavPath,
    "-c:v", "libx264",
    "-profile:v", "main",
    "-level:v", "3.1",
    "-pix_fmt", "yuv420p",
    "-crf", "22",
    "-preset", "medium",
    "-c:a", "aac",
    "-b:a", "128k",
    "-ar", "44100",
    "-ac", "1",
    "-movflags", "+faststart",
    "-shortest",
    outMp4
  ], { stdio: ["pipe", "ignore", "pipe"] });

  let ffErr = "";
  ff.stderr.on("data", d => { ffErr += d.toString(); });

  const t0 = Date.now();
  for (let f = 0; f < totalFrames; f++) {
    const t = f / FPS;
    const rms = envelope[f] || 0;
    await cdp.send("Runtime.evaluate", {
      expression: `window.renderFrame(${t.toFixed(4)}, ${rms.toFixed(4)})`
    });
    const shot = await cdp.send("Page.captureScreenshot", {
      format: "jpeg",
      quality: 94,
      optimizeForSpeed: true,
      fromSurface: true
    });
    const jpgBuf = Buffer.from(shot.data, "base64");
    if (!ff.stdin.write(jpgBuf)) {
      await new Promise(resolve => ff.stdin.once("drain", resolve));
    }
  }
  ff.stdin.end();

  await new Promise((resolve, reject) => {
    ff.on("close", code => code === 0 ? resolve() : reject(new Error(`ffmpeg exited ${code}: ${ffErr.slice(-500)}`)));
  });

  const kb = (fs.statSync(outMp4).size / 1024).toFixed(1);
  const elapsed = ((Date.now() - t0) / 1000).toFixed(1);
  console.log(`[VIDEO OK] ${lang}: ${totalFrames} frames (${durationSec.toFixed(1)}s) -> ${outMp4} (${kb} KB) in ${elapsed}s`);
}

async function renderWorker(workerIdx, queue, scripts, ffmpegBin) {
  const port = 9333 + workerIdx;
  const { proc, userDataDir, wsUrl } = await launchChrome(port);
  try {
    const cdp = new CdpClient(wsUrl);
    await cdp.connect();
    await cdp.send("Page.enable");
    await cdp.send("Emulation.setDeviceMetricsOverride", {
      width: WIDTH,
      height: HEIGHT,
      deviceScaleFactor: 1,
      mobile: false
    });
    await cdp.send("Page.navigate", { url: `file://${SCENE_HTML}` });
    await new Promise(r => setTimeout(r, 500));

    while (queue.length > 0) {
      const lang = queue.shift();
      await renderLanguage(cdp, ffmpegBin, lang, scripts[lang]);
    }
    cdp.close();
  } finally {
    proc.kill("SIGKILL");
    fs.rmSync(userDataDir, { recursive: true, force: true });
  }
}

async function main() {
  const args = process.argv.slice(2);
  let langs = ["en", "hi", "mr", "gu", "bn", "kn", "te"];
  const idx = args.indexOf("--langs");
  if (idx >= 0 && args[idx + 1]) {
    langs = args[idx + 1].split(",").map(s => s.trim()).filter(Boolean);
  }
  const concurrency = Math.min(langs.length, 3);
  const scripts = JSON.parse(fs.readFileSync(SCRIPTS_JSON, "utf8")).languages;
  const ffmpegBin = resolveFfmpeg();
  const queue = [...langs];
  await Promise.all(
    Array.from({ length: concurrency }, (_, i) => renderWorker(i, queue, scripts, ffmpegBin))
  );
  process.exit(0);
}

main().catch(err => {
  console.error(err);
  process.exit(1);
});
