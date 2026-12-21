# NepType Voice (नेप-टाइप)

**100% offline Nepali voice typing for Android** — a lightweight, Nepali-flag-inspired floating hold-to-talk overlay powered by **Indic-Transcribe-Flex** (`transcribe.cpp` + `ggml`) and **AI4Bharat Cadence-Fast** automatic punctuation restoration.

No cloud servers, no subscriptions, no typing latency — everything runs locally on your phone with **ARM KleidiAI (`I8MM` / `dotprod`) + Vulkan mobile GPU acceleration**, prime-core scheduling, and live pause-pipelined dictation.

---

## Features

- **3 Nepali Output Modes (switchable in <1 ms right on the overlay):**
  - **`Mix` (मिश्रित — `-l ne`)**: Mixed Devanagari + English loanwords & numerals
  - **`शुद्ध` (Pure — `-l ne --no-itn`)**: Pure Devanagari script
  - **`Rom` (Latin — `-l ne-Latn`)**: Romanized Nepali with automatic chandrabindu cleanup
- **Automatic Punctuation Included Out of the Box:**
  - Release APKs bundle **`cadence-fast-q8_0.gguf`** (AI4Bharat Cadence-Fast Gemma-3-270M, ~282 MB, zero-copy `mmap`, ~20–30 ms per sentence) so punctuation (`।`, `?`, `,`, `.`, `!`) works immediately with no extra download.
  - Tunable **Punctuation Sensitivity** (`Conservative` / `Balanced` / `Expressive`), **Silence-Pause Clause Splitting** (`Off` / `500 ms` / `650 ms` / `900 ms`), and a grammar-aware **Nepali Polisher** that avoids false `?` marks on statements/exclamations containing `के/कहाँ/कति/कस्तो/किन/होइन`.
- **High-Speed Offline Engine (v1.1.0):**
  - **ARM KleidiAI (`I8MM` / `SMMLA`)** runtime-dispatched weight repacking (4-thread parallel load) — cuts 3-second Conformer encoding to **~155–210 ms** on modern ARMv9 flagships while staying 100% compatible with older ARMv8.2 phones.
  - **2-D `Q8_0` Pointwise-Conv Optimization**: eliminates `transcribe.cpp`'s 403 MB `F16 → F32` CPU expansion at load time, saving **~296 MB RAM** on the stock Hugging Face GGUF.
  - **Vulkan 1.3 Mobile GPU Backend** with **`Auto (Fastest)`** routing (automatically picks KleidiAI `I8MM` CPU on Mali/Immortalis GPUs or Vulkan GPU where faster, plus manual `Vulkan GPU` / `CPU` toggle in **Setup**).
  - **Live Pause-Pipelined Dictation & KV Cache Reuse**: transcribes completed sentences in the background while you pause mid-hold so text pops in almost instantly on release.
- **Smart Floating Overlay & Mobile QoL:**
  - Appears **only when your keyboard is active** (auto-nudges cleanly above the keyboard so it never covers your suggestion bar) **or when summoned via App Intent, Quick Settings Tile, or Home Shortcut**.
  - **Hold-to-talk** with live 12-ray Surya amplitude halo, haptic feedback, **slide-left to cancel**, tap-to-abort while transcribing, and automatic **audio focus** (pauses music/videos while holding the mic and resumes on release).
  - **Verified direct text insertion** at the cursor (with smart placeholder-hint filtering for WhatsApp/chat boxes + automatic clipboard-paste & clipboard-restore fallback).
  - **Personal Dictionary** to auto-replace names, places, slang, or recurring misheard terms.
  - **Android 15/16/17 16 KB page-size compliant** (`arm64-v8a`).

---

## Quick Start (Install & Download Model)

### Step 1 — Install NepType Voice APK
1. Go to the **[Releases](https://github.com/sujansujan/neptype_voice/releases)** page and download the latest `NepType-Voice-v*-arm64-v8a.apk` (~300 MB — includes `Cadence-Fast` punctuation pre-bundled).
2. Install the APK on your Android phone (`arm64-v8a`, Android 8.0+ / recommended 6 GB+ RAM).
3. Open **NepType Voice** once — the bundled `Cadence-Fast` punctuator extracts automatically in the background.

### Step 2 — Download the Indic-Transcribe-Flex GGUF Model (~1.41 GB)
Because the speech recognition model is **1.41 GB**, it is downloaded separately so app updates stay fast and you can swap in newer or smaller quantizations anytime:

1. On your phone (or PC), open **[TheAnimatrix/indic-transcribe-flex-gguf on Hugging Face](https://huggingface.co/TheAnimatrix/indic-transcribe-flex-gguf/tree/main)** *(or tap **Download Indic-Transcribe-Flex GGUF** inside the app's **Setup** tab)*.
2. Download **`indic-transcribe-flex-Q8_0.gguf`** (~1.41 GB) to your phone's `Downloads` folder.

### Step 3 — Import the Model into NepType Voice
1. Open **NepType Voice** → tap the **Setup** tab at the bottom.
2. Under **GGUF Model**, tap **Import .gguf**.
3. Pick **`indic-transcribe-flex-Q8_0.gguf`** from your `Downloads` folder and wait a few seconds for the progress bar to copy it into app storage (safe for zero-copy `mmap`).
   - *Power user / ADB alternative:* Push directly via USB or wireless ADB without copying inside the app:
     ```powershell
     .\scripts\push-model.ps1 -ModelPath "path\to\indic-transcribe-flex-Q8_0.gguf" -SkipInstall
     ```
     *(Target folder on phone: `/sdcard/Android/data/com.neptype.voice/files/models/`)*
4. Once imported, you can safely delete the duplicate copy from your `Downloads` folder to reclaim 1.41 GB of storage.

### Step 4 — Grant Permissions
In the **Dictate** or **Setup** tab:
1. Grant **Microphone** permission (and **Notifications** on Android 13+).
2. Enable **NepType Voice Overlay** in **Android Accessibility Settings** (enables automatic keyboard detection and direct text insertion).
   - *Android 13+ tip:* If Android grays out the Accessibility toggle for a sideloaded APK, open **App Info → ⋮ (top right) → Allow restricted settings**, then return to Accessibility Settings.
3. *(Optional)* Allow **Display Over Other Apps** if you want the App Intent overlay fallback even when Accessibility is off.
4. Tap **Warm Up** at the top right — the banner will show **`Ready · CPU · ... · Punct`**. Tap the test box on the **Dictate** tab to open your keyboard and hold the crimson mic button to speak!

---

## App Intents & Automation

Bring the floating overlay forward even when no keyboard is open (works with **Tasker**, **MacroDroid**, side-button remappers, launchers, Quick Settings Tile, or pinned home shortcut):

| Action | Intent / Deep Link |
| --- | --- |
| Show Overlay | `com.neptype.voice.ACTION_SHOW_OVERLAY` |
| Toggle Overlay | `com.neptype.voice.ACTION_TOGGLE_OVERLAY` |
| Hide Overlay | `com.neptype.voice.ACTION_HIDE_OVERLAY` |
| Cycle Nepali Mode | `com.neptype.voice.ACTION_CYCLE_MODE` |
| Deep Link | `neptype://overlay/show?mode=romanized&autoHide=true` |

Optional Intent extras:
- `extra_mode`: `"mixed"` \| `"pure"` \| `"romanized"`
- `extra_auto_hide_after_dictation`: `true` \| `false`

ADB test examples:
```powershell
adb shell am start -a com.neptype.voice.ACTION_SHOW_OVERLAY
adb shell am start -a com.neptype.voice.ACTION_SHOW_OVERLAY --es extra_mode romanized --ez extra_auto_hide_after_dictation true
adb shell am broadcast -a com.neptype.voice.ACTION_TOGGLE_OVERLAY -n com.neptype.voice/.intent.OverlayIntentReceiver
```

---

## Building From Source

### Prerequisites
- JDK 17
- Android SDK (API 35), NDK `28.2.13676358`, CMake `3.22.1`
- Python 3.10+ with `numpy` (only needed if converting `Cadence-Fast` yourself)

### Steps
```powershell
git clone --recursive https://github.com/sujansujan/neptype_voice.git
cd neptype_voice

# 1. Apply the Indic-Transcribe-Flex + KleidiAI + Vulkan patches to third_party/transcribe.cpp
.\scripts\setup-third-party.ps1

# 2. (Optional) Convert ai4bharat/Cadence-Fast into app/src/main/assets/models/cadence-fast-q8_0.gguf
# Download config.json, tokenizer.json, model.safetensors from https://huggingface.co/ai4bharat/Cadence-Fast
python .\scripts\convert_cadence_gguf.py --src path\to\cadence_src --out .\app\src\main\assets\models\cadence-fast-q8_0.gguf

# 3. Run unit tests and build arm64-v8a APK
# (Optional: set NEPTYPE_VULKAN_HPP_DIR + NEPTYPE_HOST_CC + NEPTYPE_HOST_CXX to bundle Vulkan GPU support;
#  otherwise CMake builds cleanly with ARM KleidiAI CPU acceleration.)
.\gradlew.bat testDebugUnitTest assembleRelease
```

---

## Licenses & Credits

NepType Voice source code is licensed under the **[MIT License](LICENSE)**. See [THIRD-PARTY-LICENSES.md](THIRD-PARTY-LICENSES.md) for model and library attributions (`Bodhan AI / AI4Bharat`, `handy-computer/transcribe.cpp`, `TheAnimatrix/indic-canary`, and `ggml`).
