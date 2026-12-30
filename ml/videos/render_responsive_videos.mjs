#!/usr/bin/env node
/**
 * Deterministic 30fps Option B Onboarding Video Renderer for PaySpeak
 *
 * Combines photorealistic AI shopkeeper scenes + fingertip-masked phone cutout +
 * 3D push-in match-cut into localized PaySpeak Google-Blue Light-Mode UI
 * (Home 3-Dot Video Ad Top-Up -> 7 Days Free -> Pro ₹99/mo & ₹499/yr) +
 * reverse pull-back to closing thumbs-up smile, paired with PaySpeak's OWN
 * HD neural voice narration WAVs.
 *
 * Usage:
 *   node ml/videos/render_responsive_videos.mjs [--langs en,hi,mr,gu,bn,kn,te]
 */

import { spawn, execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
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
    listeningShort: "Listening",
    sevenDaysFree: "7 Days Free",
    phonePe: "PhonePe",
    speaking: "SPEAKING ALOUD",
    qrSpoken: "₹500 received on PhonePe",
    homeListening: "Listening for Payments",
    homeSub: "Announcing incoming payments",
    voiceOn: "Voice ON",
    chipNotif: "Notifications",
    chipSms: "Bank SMS",
    getSevenFree: "Get 7 Days Free",
    watchSub: "Watch 3 short video ads to activate",
    badgeSevenFree: "7 DAYS FREE",
    sevenDaysActive: "7d 0h Left",
    topupAnytime: "Add +1 Free Day anytime",
    badgeActive: "ACTIVE",
    hint0: "Watch 3 short video ads to unlock 7 days free",
    hint1: "Awesome! Watch 2 more video ads -> 7 days free",
    hint2: "Almost there! Just 1 more video ad left",
    unlockedMsg: "Congratulations! 7 full days unlocked free!",
    watchBtnFmt: "▶ Watch Video Ad ({n}/3)",
    watchBtnRepeat: "▶ Add +1 Free Day (0/3)",
    goProStrip: "★ Zero ads? Go Pro from ₹99/mo or ₹499/yr",
    proTitle: "Zero Ads · Pro Soundbox",
    proSub: "Lowest price for Indian shops & drivers",
    planMonthly: "Monthly",
    planYearly: "Yearly",
    perMonth: "/ month",
    perYear: "/ year",
    bestValue: "SAVE 58%",
    proB1: "100% Ad-Free Uninterrupted Alerts",
    proB2: "Studio HD Male & Female Voices + Loud Mode",
    proB3: "Monthly/Yearly Analytics & CSV Statements",
    continueBtn: "Continue →"
  },
  hi: {
    brand: "पेस्पीक",
    listeningShort: "सक्रिय",
    sevenDaysFree: "7 दिन मुफ़्त",
    phonePe: "फोनपे",
    speaking: "ज़ोर से बोल रहा है",
    qrSpoken: "फोनपे पर ₹500 प्राप्त हुए",
    homeListening: "पेमेंट सुन रहा है",
    homeSub: "आने वाले पेमेंट की आवाज़ चालू",
    voiceOn: "आवाज़ चालू",
    chipNotif: "नोटिफिकेशन",
    chipSms: "बैंक SMS",
    getSevenFree: "7 दिन मुफ़्त पाएँ",
    watchSub: "शुरू करने के लिए 3 छोटे विज्ञापन देखें",
    badgeSevenFree: "7 दिन मुफ़्त",
    sevenDaysActive: "7 दिन 0 घंटे बचे",
    topupAnytime: "कभी भी +1 मुफ़्त दिन जोड़ें",
    badgeActive: "सक्रिय",
    hint0: "3 छोटे वीडियो विज्ञापन देखें -> 7 दिन मुफ़्त पाएँ",
    hint1: "बधाई! 2 और वीडियो विज्ञापन देखें -> 7 दिन मुफ़्त",
    hint2: "बस 1 आखिरी वीडियो विज्ञापन बाकी है!",
    unlockedMsg: "बधाई हो! 7 पूरे दिन मुफ़्त मिल गए!",
    watchBtnFmt: "▶ वीडियो विज्ञापन देखें ({n}/3)",
    watchBtnRepeat: "▶ +1 मुफ़्त दिन जोड़ें (0/3)",
    goProStrip: "★ विज्ञापन नहीं चाहिए? Pro ₹99/माह या ₹499/वर्ष",
    proTitle: "बिना विज्ञापन · प्रो साउंडबॉक्स",
    proSub: "दुकानों और ड्राइवरों के लिए सबसे कम कीमत",
    planMonthly: "मासिक",
    planYearly: "वार्षिक",
    perMonth: "/ महीना",
    perYear: "/ वर्ष",
    bestValue: "58% बचत",
    proB1: "100% बिना किसी विज्ञापन के अलर्ट",
    proB2: "स्टूडियो HD पुरुष/महिला आवाज़ें + लाउड मोड",
    proB3: "मासिक/वार्षिक रिपोर्ट और CSV स्टेटमेंट",
    continueBtn: "जारी रखें →"
  },
  mr: {
    brand: "पेस्पीक",
    listeningShort: "सुरू आहे",
    sevenDaysFree: "7 दिवस मोफत",
    phonePe: "फोनपे",
    speaking: "मोठ्याने बोलत आहे",
    qrSpoken: "फोनपेवर ₹500 प्राप्त झाले",
    homeListening: "पेमेंट ऐकत आहे",
    homeSub: "आलेले पेमेंट मोठ्याने सांगत आहे",
    voiceOn: "आवाज सुरू",
    chipNotif: "नोटिफिकेशन",
    chipSms: "बँक SMS",
    getSevenFree: "7 दिवस मोफत मिळवा",
    watchSub: "सुरू करण्यासाठी 3 छोट्या जाहिराती पहा",
    badgeSevenFree: "7 दिवस मोफत",
    sevenDaysActive: "7 दिवस 0 तास बाकी",
    topupAnytime: "केव्हाही +1 मोफत दिवस वाढवा",
    badgeActive: "सुरू",
    hint0: "3 छोट्या व्हिडिओ जाहिराती पहा -> 7 दिवस मोफत",
    hint1: "अभिनंदन! अजून 2 जाहिराती पहा -> 7 दिवस मोफत",
    hint2: "फक्त 1 शेवटची जाहिरात बाकी आहे!",
    unlockedMsg: "अभिनंदन! 7 पूर्ण दिवस मोफत मिळाले!",
    watchBtnFmt: "▶ व्हिडिओ जाहिरात पहा ({n}/3)",
    watchBtnRepeat: "▶ +1 मोफत दिवस वाढवा (0/3)",
    goProStrip: "★ जाहिराती नकोत? Pro ₹99/महिना किंवा ₹499/वर्ष",
    proTitle: "जाहिरातीशिवाय · प्रो साउंडबॉक्स",
    proSub: "दुकानदार व चालकांसाठी सर्वात कमी दर",
    planMonthly: "मासिक",
    planYearly: "वार्षिक",
    perMonth: "/ महिना",
    perYear: "/ वर्ष",
    bestValue: "58% बचत",
    proB1: "100% जाहिरातीशिवाय अखंड आवाज",
    proB2: "स्टुडिओ HD पुरुष/महिला आवाज + लाउड मोड",
    proB3: "मासिक/वार्षिक हिशोब व CSV स्टेटमेंट",
    continueBtn: "पुढे जा →"
  },
  gu: {
    brand: "પેસ્પીક",
    listeningShort: "સક્રિય",
    sevenDaysFree: "7 દિવસ મફત",
    phonePe: "ફોનપે",
    speaking: "મોટેથી બોલે છે",
    qrSpoken: "ફોનપે પર ₹500 મળ્યા",
    homeListening: "પેમેન્ટ સાંભળી રહ્યું છે",
    homeSub: "આવતા પેમેન્ટનો અવાજ ચાલુ",
    voiceOn: "અવાજ ચાલુ",
    chipNotif: "નોટિફિકેશન",
    chipSms: "બેંક SMS",
    getSevenFree: "7 દિવસ મફત મેળવો",
    watchSub: "શરૂ કરવા 3 નાની જાહેરાતો જુઓ",
    badgeSevenFree: "7 દિવસ મફત",
    sevenDaysActive: "7 દિવસ 0 કલાક બાકી",
    topupAnytime: "ગમે ત્યારે +1 મફત દિવસ ઉમેરો",
    badgeActive: "ચાલુ",
    hint0: "3 નાની વીડિયો જાહેરાતો જુઓ -> 7 દિવસ મફત",
    hint1: "અભિનંદન! વધુ 2 જાહેરાતો જુઓ -> 7 દિવસ મફત",
    hint2: "ફક્ત 1 છેલ્લી જાહેરાત બાકી છે!",
    unlockedMsg: "અભિનંદન! 7 આખા દિવસ મફત મળી ગયા!",
    watchBtnFmt: "▶ વીડિયો જાહેરાત જુઓ ({n}/3)",
    watchBtnRepeat: "▶ +1 મફત દિવસ ઉમેરો (0/3)",
    goProStrip: "★ જાહેરાત વગર? Pro ₹99/માસ કે ₹499/વર્ષ",
    proTitle: "જાહેરાત વગર · પ્રો સાઉન્ડબોક્સ",
    proSub: "દુકાનદારો અને ડ્રાઇવરો માટે સૌથી ઓછી કિંમત",
    planMonthly: "માસિક",
    planYearly: "વાર્ષિક",
    perMonth: "/ મહિનો",
    perYear: "/ વર્ષ",
    bestValue: "58% બચત",
    proB1: "100% જાહેરાત વગર સતત એલર્ટ",
    proB2: "સ્ટુડિયો HD પુરુષ/મહિલા અવાજો + લાઉડ મોડ",
    proB3: "માસિક/વાર્ષિક હિસાબ અને CSV સ્ટેટમેન્ટ",
    continueBtn: "આગળ વધો →"
  },
  bn: {
    brand: "পেস্পিক",
    listeningShort: "চালু আছে",
    sevenDaysFree: "7 দিন ফ্রি",
    phonePe: "ফোনপে",
    speaking: "জোরে বলছে",
    qrSpoken: "ফোনপে-তে ₹500 পাওয়া গেছে",
    homeListening: "পেমেন্ট শুনছে",
    homeSub: "আগত পেমেন্টের ভয়েস চালু",
    voiceOn: "ভয়েস চালু",
    chipNotif: "নোটিফিকেশন",
    chipSms: "ব্যাংক SMS",
    getSevenFree: "7 দিন ফ্রি পান",
    watchSub: "শুরু করতে 3টি ছোট বিজ্ঞাপন দেখুন",
    badgeSevenFree: "7 দিন ফ্রি",
    sevenDaysActive: "7 দিন 0 ঘণ্টা বাকি",
    topupAnytime: "যেকোনো সময় +1 ফ্রি দিন যোগ করুন",
    badgeActive: "চালু",
    hint0: "3টি ছোট ভিডিও বিজ্ঞাপন দেখুন -> 7 দিন ফ্রি",
    hint1: "অভিনন্দন! আরও 2টি বিজ্ঞাপন দেখুন -> 7 দিন ফ্রি",
    hint2: "আর মাত্র 1টি বিজ্ঞাপন বাকি!",
    unlockedMsg: "অভিনন্দন! 7 পুরো দিন ফ্রি চালু হয়েছে!",
    watchBtnFmt: "▶ ভিডিও বিজ্ঞাপন দেখুন ({n}/3)",
    watchBtnRepeat: "▶ +1 ফ্রি দিন যোগ করুন (0/3)",
    goProStrip: "★ বিজ্ঞাপন ছাড়া? Pro ₹99/মাস বা ₹499/বছর",
    proTitle: "বিজ্ঞাপন ছাড়া · প্রো সাউন্ডবক্স",
    proSub: "দোকানদার ও চালকদের জন্য সবচেয়ে কম দাম",
    planMonthly: "মাসিক",
    planYearly: "বার্ষিক",
    perMonth: "/ মাস",
    perYear: "/ বছর",
    bestValue: "58% সাশ্রয়",
    proB1: "100% বিজ্ঞাপন ছাড়া নিরবচ্ছিন্ন অ্যালার্ট",
    proB2: "স্টুডিও HD পুরুষ/মহিলা ভয়েস + লাউড মোড",
    proB3: "মাসিক/বার্ষিক হিসাব ও CSV স্টেটমেন্ট",
    continueBtn: "এগিয়ে যান →"
  },
  kn: {
    brand: "ಪೇಸ್ಪೀಕ್",
    listeningShort: "ಸಕ್ರಿಯ",
    sevenDaysFree: "7 ದಿನ ಉಚಿತ",
    phonePe: "ಫೋನ್‌ಪೇ",
    speaking: "ಜೋರಾಗಿ ಹೇಳುತ್ತಿದೆ",
    qrSpoken: "ಫೋನ್‌ಪೇಯಲ್ಲಿ ₹500 ಬಂದಿದೆ",
    homeListening: "ಪಾವತಿಗಳನ್ನು ಆಲಿಸುತ್ತಿದೆ",
    homeSub: "ಬರುವ ಪಾವತಿಗಳ ಧ್ವನಿ ಚಾಲನೆಯಲ್ಲಿದೆ",
    voiceOn: "ಧ್ವನಿ ಆನ್",
    chipNotif: "ನೋಟಿಫಿಕೇಶನ್",
    chipSms: "ಬ್ಯಾಂಕ್ SMS",
    getSevenFree: "7 ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ",
    watchSub: "ಶುರು ಮಾಡಲು 3 ಚಿಕ್ಕ ಜಾಹೀರಾತು ನೋಡಿ",
    badgeSevenFree: "7 ದಿನ ಉಚಿತ",
    sevenDaysActive: "7 ದಿನ 0 ಗಂಟೆ ಬಾಕಿ",
    topupAnytime: "ಯಾವಾಗ ಬೇಕಾದರೂ +1 ಉಚಿತ ದಿನ ಸೇರಿಸಿ",
    badgeActive: "ಸಕ್ರಿಯ",
    hint0: "3 ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ -> 7 ದಿನ ಉಚಿತ ಪಡೆಯಿರಿ",
    hint1: "ಅಭಿನಂದನೆ! ಇನ್ನೂ 2 ಜಾಹೀರಾತು ನೋಡಿ -> 7 ದಿನ ಉಚಿತ",
    hint2: "ಇನ್ನೂ ಕೇವಲ 1 ಜಾಹೀರಾತು ಬಾಕಿ ಇದೆ!",
    unlockedMsg: "ಅಭಿನಂದನೆಗಳು! 7 ಪೂರ್ತಿ ದಿನ ಉಚಿತವಾಗಿ ಸಿಕ್ಕಿದೆ!",
    watchBtnFmt: "▶ ವಿಡಿಯೋ ಜಾಹೀರಾತು ನೋಡಿ ({n}/3)",
    watchBtnRepeat: "▶ +1 ಉಚಿತ ದಿನ ಸೇರಿಸಿ (0/3)",
    goProStrip: "★ ಜಾಹೀರಾತು ಬೇಡವೇ? Pro ₹99/ತಿಂಗಳು ಅಥವಾ ₹499/ವರ್ಷ",
    proTitle: "ಜಾಹೀರಾತು ರಹಿತ · ಪ್ರೊ ಸೌಂಡ್‌ಬಾಕ್ಸ್",
    proSub: "ಅಂಗಡಿ ಮತ್ತು ಚಾಲಕರಿಗೆ ಅತಿ ಕಡಿಮೆ ದರ",
    planMonthly: "ಮಾಸಿಕ",
    planYearly: "ವಾರ್ಷಿಕ",
    perMonth: "/ ತಿಂಗಳು",
    perYear: "/ ವರ್ಷ",
    bestValue: "58% ಉಳಿತಾಯ",
    proB1: "100% ಜಾಹೀರಾತು ರಹಿತ ನಿರಂತರ ಅಲರ್ಟ್",
    proB2: "ಸ್ಟುಡಿಯೋ HD ಪುರುಷ/ಮಹಿಳಾ ಧ್ವನಿ + ಲೌಡ್ ಮೋಡ್",
    proB3: "ಮಾಸಿಕ/ವಾರ್ಷಿಕ ಲೆಕ್ಕ ಮತ್ತು CSV ಸ್ಟೇಟ್‌ಮೆಂಟ್",
    continueBtn: "ಮುಂದುವರಿಸಿ →"
  },
  te: {
    brand: "పేస్పీక్",
    listeningShort: "యాక్టివ్",
    sevenDaysFree: "7 రోజులు ఉచితం",
    phonePe: "ఫోన్‌పే",
    speaking: "గట్టిగా చెబుతోంది",
    qrSpoken: "ఫోన్‌పేలో ₹500 వచ్చింది",
    homeListening: "పేమెంట్లు వింటోంది",
    homeSub: "వచ్చే పేమెంట్ల వాయిస్ ఆన్‌లో ఉంది",
    voiceOn: "వాయిస్ ఆన్",
    chipNotif: "నోటిఫికేషన్లు",
    chipSms: "బ్యాంక్ SMS",
    getSevenFree: "7 రోజులు ఉచితం పొందండి",
    watchSub: "మొదలుపెట్టడానికి 3 చిన్న ప్రకటనలు చూడండి",
    badgeSevenFree: "7 రోజులు ఉచితం",
    sevenDaysActive: "7 రోజులు 0 గం. మిగిలింది",
    topupAnytime: "ఎప్పుడైనా +1 ఉచిత రోజు జోడించండి",
    badgeActive: "యాక్టివ్",
    hint0: "3 చిన్న వీడియో ప్రకటనలు -> 7 రోజులు ఉచితం",
    hint1: "అభినందనలు! మరో 2 ప్రకటనలు -> 7 రోజులు ఉచితం",
    hint2: "ఇంకో 1 చివరి ప్రకటన మాత్రమే మిగిలింది!",
    unlockedMsg: "అభినందనలు! 7 పూర్తి రోజులు ఉచితంగా వచ్చాయి!",
    watchBtnFmt: "▶ వీడియో ప్రకటన చూడండి ({n}/3)",
    watchBtnRepeat: "▶ +1 ఉచిత రోజు జోడించండి (0/3)",
    goProStrip: "★ ప్రకటనలు వద్దా? Pro ₹99/నెల లేదా ₹499/సం.",
    proTitle: "ప్రకటనలు లేకుండా · ప్రో సౌండ్‌బాక్స్",
    proSub: "దుకాణాలు & డ్రైవర్లకు అతి తక్కువ ధర",
    planMonthly: "నెలవారీ",
    planYearly: "వార్షిక",
    perMonth: "/ నెల",
    perYear: "/ సంవత్సరం",
    bestValue: "58% ఆదా",
    proB1: "100% ప్రకటనలు లేని నిరంతర అలర్ట్లు",
    proB2: "స్టూడియో HD పురుష/మహిళా వాయిస్ + లౌడ్ మోడ్",
    proB3: "నెలవారీ/వార్షిక నివేదిక & CSV స్టేట్‌మెంట్",
    continueBtn: "కొనసాగండి →"
  }
};

function resolveFfmpeg() {
  const py = path.join(__dirname, ".venv", "bin", "python");
  return execFileSync(py, ["-c", "import imageio_ffmpeg; print(imageio_ffmpeg.get_ffmpeg_exe())"], { encoding: "utf8" }).trim();
}

function readWavRmsEnvelope(wavPath, fps) {
  const buf = fs.readFileSync(wavPath);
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

  const rawCaps = scriptEntry.captions || [];
  const capWeights = [0.23, 0.21, 0.36, 0.20];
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
    "-vf", "scale=in_range=full:out_range=limited:out_color_matrix=bt709,format=yuv420p",
    "-pix_fmt", "yuv420p",
    "-color_range", "tv",
    "-colorspace", "bt709",
    "-color_primaries", "bt709",
    "-color_trc", "bt709",
    "-crf", "23",
    "-preset", "medium",
    "-c:a", "aac",
    "-b:a", "128k",
    "-ar", "44100",
    "-ac", "1",
    "-movflags", "+faststart",
    "-shortest",
    outMp4
  ], { stdio: ["pipe", "ignore", "pipe"] });

  ff.stdin.on("error", () => {});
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
      quality: 92,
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
  const port = 9410 + Math.floor(Math.random() * 400) + workerIdx * 7;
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
    await new Promise(r => setTimeout(r, 700));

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
  // Concurrency=2 balances fast 7-language render (~2.5 min) with low temp disk footprint
  const concurrency = Math.min(langs.length, 2);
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
