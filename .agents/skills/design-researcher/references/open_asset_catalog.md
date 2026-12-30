# Verified Commercial-Free Asset Catalog & Evaluated Skill Matrix

> Maintained by `design-researcher`. Last verified via live web research: **2026-12-30**.
> **Rule:** Always re-check an asset's license page before shipping if introducing a new pack or version.

---

## 1. Commercial-Free Icon Families (Android SVG -> VectorDrawable)

| Library | License | Commercial Use | Visible Attribution? | Best Fit & Notes |
|---|---|---|---|---|
| **Lucide** (`lucide.dev`) | **ISC** | Yes | No (keep notice in source if redistributed) | 2,200+ crisp uniform stroke icons; clean modern geometric alternative to default Material icons. |
| **Phosphor Icons** (`phosphoricons.com`) | **MIT** | Yes | No (keep MIT notice in source) | 1,500+ icons in **6 weights** (Thin, Light, Regular, Bold, Fill, Duotone) — Duotone/Bold shines on bold merchant UIs! |
| **Heroicons** (`heroicons.com`) | **MIT** | Yes | No (keep MIT notice in source) | Crisp outline + solid + mini + micro icons; great for compact nav/status rows. |
| **Tabler Icons** (`tabler.io/icons`) | **MIT** | Yes | No (keep MIT notice in source) | Huge catalog (finance, audio, device, store, QR, shield icons) with uniform stroke weight. |
| **Material Symbols** (`fonts.google.com/icons`) | **Apache 2.0** | Yes | No | Variable optical size/weight/grade/fill; best when pairing directly with Material 3 native controls. |
| **Iconify** (`iconify.design`) | **Per-set aggregator** | Check pack! | Check pack! | **Never assume one blanket license.** Always verify the specific underlying icon set's license (MIT/Apache/ISC vs CC-BY). |

## 2. Commercial-Free Illustrations (Vector / SVG / Raster)

| Library | License | Commercial Use | Visible Attribution? | Restrictions / Notes |
|---|---|---|---|---|
| **Open Peeps** (`openpeeps.com`) | **CC0 1.0** | Yes | **No** | Modular hand-drawn human characters; mix-and-match poses for onboarding/empty states. |
| **Humaaans** (`humaaans.com`) | **CC0** | Yes | **No** | Modular flat characters; great for friendly merchant/customer scenes; customize colors to app palette! |
| **unDraw** (`undraw.co`) | Custom free license | Yes | **No** | Live brand-color SVG tinting. **Restrictions:** No bulk redistribution/competing packs; no AI/ML model training. |
| **Storyset** (`storyset.com`) | Freepik License | Yes *with attribution* | **YES (free tier)** | **Requires visible attribution link** unless paid Freepik plan. Escalate via `ASK ME FIRST` before using. |
| **Custom `image-generator` subagent** *(when host supports it)* | App-owned bespoke | Yes | No | Best for 1–2 focal hero artworks ("quiet chrome, rich content"); export compressed WebP (`<= 100 KB`). Fall back to custom VectorDrawable/CC0 SVGs when unavailable. |

## 3. Multi-Script Commercial-Free Fonts (Google Fonts — SIL OFL 1.1)

PaySpeak supports **7 scripts/languages**: English (`en`), Hindi (`hi`), Marathi (`mr`), Gujarati (`gu`), Bengali (`bn`), Kannada (`kn`), Telugu (`te`).

| Family | License | Scripts Covered | Character / Pairing Role |
|---|---|---|---|
| **Anek** per-script families | SIL OFL | `Anek Latin`, `Anek Devanagari`, `Anek Gujarati`, `Anek Bangla`, `Anek Kannada`, `Anek Telugu` | Contemporary multi-script UI backbone with unified optical x-height across language switches; variable width/weight (ship per-script family cuts). |
| **Mukta** (Ek Type) | SIL OFL | `Mukta` (Devanagari/Latin), `Mukta Vaani` (Gujarati); pair `Hind Siliguri` (bn), `Hind Guntur` (te), `Noto Sans Kannada` (kn) | Warm humanist monolinear body/UI across scripts. |
| **Hind** family | SIL OFL | Devanagari (`Hind`), Gujarati (`Hind Vadodara`), Bengali (`Hind Siliguri`), Telugu (`Hind Guntur`) | Clean legibility on budget Android screens with tall counters. |
| **Baloo 2** ecosystem (Ek Type) | SIL OFL | Separate Google Fonts families: `Baloo 2` (Devanagari/Latin), `Baloo Bhai 2` (Gujarati), `Baloo Da 2` (Bengali), `Baloo Tamma 2` (Kannada), `Baloo Tammudu 2` (Telugu) | Friendly rounded display face for bold headlines/hero numerals (verify restraint — not for tiny body copy!). |
| **Noto Sans** (Google) | SIL OFL | Universal (`Devanagari`, `Gujarati`, `Bengali`, `Kannada`, `Telugu`, Latin) | Rock-solid fallback coverage and uniform metrics across every Indian script. |

> **Anti-Slop Rule:** Avoid defaulting reflexively to `Inter` + `Manrope` for every screen. Always justify font choice against domain personality AND verify `fontFeatureSettings="tnum"` (tabular numerals) for aligned currency amounts (`₹1,250.00`) plus line-height clearance for Indic matras/conjuncts.

## 4. Animated Icons, Shapes & Motion (Android-Native First)

| Tool / Library | License | Extra APK Dep? | Best For |
|---|---|---|---|
| **`AnimatedVectorDrawable` (AVD)** + **ShapeShifter** (`shapeshifter.design`) | Framework / Apache 2.0 | **No (0 deps)** | Morphing icons, success checkmarks, mic/sound ripples, onboarding micro-animations. |
| **`androidx.dynamicanimation` (`SpringAnimation`)** | Apache 2.0 | Minimal (check `libs.versions.toml`) | Material 3 Expressive spring physics (press, swipe, sheet bounce, card settle). |
| **Pure Kotlin `Canvas` custom Views** (e.g., `AcousticWaveView`) | App-owned | **No** | Audio waveforms, merchant counters, bespoke progress rings, particle/glow accents. |
| **Line-MD / Material Line Icons** | MIT | **No** (SVG paths; convert keyframe anims to AVD) | Lightweight animated status icons. |
| **useAnimations** (`useanimations.com`) | MIT | Yes (`lottie-android`) | ~300 lightweight animated Lottie UI icons. |
| **`airbnb/lottie-android`** + **LottieFiles Free** | Apache 2.0 (lib); Lottie Simple License (check each file!) | **YES — requires `ToolGate`!** | Complex multi-part vector animations (`dotLottie`/JSON) when AVD is too limiting. |

## 5. Evaluated AI Design Skills & Reference Repositories (16 Sources)

| Source | License | Disposition | How Our Design Team Uses It |
|---|---|---|---|
| [`heydamir/unslop`](https://github.com/heydamir/unslop) | [**CC-BY-4.0**](https://creativecommons.org/licenses/by/4.0/) *(Damir Sokolovsky; adapted)* | **ADAPTED** | Core 9-pass redline order & "Quiet Chrome, Rich Content" doctrine in `design-critic`. |
| `nextlevelbuilder/ui-ux-pro-max-skill` | **MIT** | **ADAPTED** | Design-system-first palette/typography/style exploration before code in `design-director`. |
| `dickwu/apple-design-skill` | **MIT** *(Apple HIG notice)* | **ADAPTED** | Optical hierarchy, tactile feedback & touch clarity in `design-director` / `design-critic` (Android-native chrome only!). |
| `kaankiziltug/logo-design-skill` | **MIT code** *(3rd-party logos EXCLUDED!)* | **ADAPTED** | Brief → concept matrix → human gate → optical SVG overshoot → 16/24px stress test in `design-illustrator`. **Never reuse bundled trademarked logos.** |
| `Appllama/appllama-skills` | **MIT** | **ADAPTED** | High-converting mobile onboarding, paywall & nav patterns translated to native Android Views. |
| `kelvinkn17/skills` | **MIT** | **ADAPTED** | Isometric sticker (`fun-isometric`) & physics particle (`cool-particles`) concepts translated to Android AVD / `Canvas` / `SpringAnimation`. |
| `aidesign.guide` (Romina Kavčić) | Web reference | **ADAPTED** | Agentic design-system token discipline & drift checks in `design-systems`. |
| `aicodedecode/awesome-muse-skills` | **MIT** *(upstream varies!)* | **CATALOG ONLY** | Discovery reference; verify individual skill license & security before borrowing anything. |
| `vikramdevesh/powerapps-modern-ui` | **NO LICENSE** | **SKIP (FORBIDDEN)** | Power Apps YAML (wrong platform) + no open-source license. Never copy. |
| `anthropics/skills` (`frontend-design`) | Reference | **ADAPTED** | Pre-code visual brief + ASCII wireframe + anti-cliché self-critique in `design-director`. |
| `nexu-io/open-design` (`anti-ai-slop.md`) | Reference | **ADAPTED** | Hardline P0 slop blockers (`#6366f1`, 2-stop hero gradients, emoji icons, card-in-card nesting) in `design-critic`. |
| `pbakaus/impeccable` | Reference | **ADAPTED** | Critique steering vocabulary (`bolder`, `quieter`, `polish`, `audit`) in `design-director` / `design-critic`. |
| `nutlope/hallmark` | Reference | **ADAPTED** | Deterministic token/contrast/hardcoded-value lint discipline (`design-systems` + `design-critic`). |
| `android/nowinandroid` | **Apache 2.0** | **REFERENCE** | Official Material 3 tokens, dark mode, dynamic color, adaptive architecture. |
| `android/adaptive-apps-samples` | **Apache 2.0** | **REFERENCE** | Canonical responsive layouts (`Compact`, `Medium`, `Expanded`, list-detail, supporting pane). |
| `material-components/material-components-android` | **Apache 2.0** | **REFERENCE** | Official View/XML Material 3 component specs & theme attributes (`material:1.13.0` installed). |
