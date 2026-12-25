# NepType Voice (नेप-टाइप)

**100% offline Nepali voice typing for Android.** Speak naturally in Nepali (or mixed Nepali + English), let go of the button, and watch clean, punctuated text appear right where you're typing — with **no internet required, no cloud servers, and no subscriptions**.

---

## What It Does

- **4 Typing Styles (tap the badge to switch instantly):**
  - **`Mix` (मिश्रित):** Everyday Nepali in Devanagari with English words kept clean (e.g., `मेरो phone ready छ।`)
  - **`शुद्ध` (Pure):** Pure Devanagari Nepali
  - **`Rom` (Smart Romanized):** Uses the sharper Nepali engine and converts cleanly to natural English letters (`Ma ghar janchhu.`), keeping English words intact and always using regular full stops (`.`)
  - **`EN` (English):** Dedicated English mode tuned for Nepali & South Asian accents using the exact same offline model (zero extra download) with regular English punctuation
- **Automatic Punctuation Built Right In:**
  - Automatically adds full stops (`।` in Devanagari, `.` in Romanized — and `.` whenever a mixed sentence ends with an English word), commas (`,`), question marks (`?`), and exclamation marks (`!`) — no extra punctuation download needed.
  - Smart Nepali grammar rules avoid wrong `?` marks on normal sentences containing `के`, `कहाँ`, `कति`, `कस्तो`, `किन`, or `होइन`.
  - **Pause-to-Split:** Pause briefly between sentences while still holding the button, and the app starts transcribing your finished sentence in the background so the text appears almost instantly when you let go.
  - **Quiet-Speech Auto Boost:** Gently lifts soft or whispered speech so it still transcribes cleanly without amplifying background silence.
- **Learns Your Words Automatically (100% Private):**
  - If you fix a misheard name or custom word twice right after voice typing, NepType Voice automatically remembers it in your **Personal Dictionary** (tagged `Auto`) so it spells it right next time.
  - Everything stays strictly on your phone — nothing is ever uploaded, and you can delete any word or turn auto-learning off in **Setup**.
- **Fast & Battery-Friendly:**
  - Runs completely on your phone using modern phone processor & graphics acceleration with prime-core scheduling — typically under **half a second** per sentence on modern Android phones.
  - Built-in **one-tap on-device model optimizer (`Q4_0`)** shrinks your imported voice model right on your phone in seconds, saving ~540 MB of storage and ~500 MB of active RAM.
  - Zero-copy built-in punctuation (no duplicate 282 MB extraction on disk), **0% CPU when idle**, and automatically frees memory after 2 minutes of inactivity (customizable in Setup).
- **Thoughtful Floating Mic Button:**
  - Appears automatically **only when your keyboard opens**, stays cleanly above your keyboard without covering suggestions, and disappears right away when your keyboard closes.
  - Gently **dims after 3 seconds** while you type manually (wakes up instantly on touch) and smoothly **snaps to the left or right edge** when you drag it.
  - **Hold to speak**, **slide left to cancel**, or tap while transcribing to stop.
  - Automatically pauses your music/video while you hold the mic and resumes when you let go.
  - Works in WhatsApp, Messenger, Notes, Chrome, and any other app — with instant popup and instant hide right alongside your keyboard.

---

## How to Install & Set Up (3 Minutes)

### Step 1 — Install the App
1. Open the **[Releases](https://github.com/sujansujan/neptype_voice/releases)** page and download the latest `NepType-Voice-v*-arm64-v8a.apk` (~318 MB — the punctuation model is already built in).
2. Tap the APK to install it on your Android phone (Android 8.0+ / 64-bit ARM, 6 GB+ RAM recommended).
3. Open **NepType Voice** once so it can finish setting up the built-in punctuation engine.

### Step 2 — Download the Nepali Voice Model (One-Time Download, ~1.41 GB)
To keep app updates small and let you upgrade to newer voice models in the future, the main voice model is downloaded once separately:

1. On your phone, open **[Indic-Transcribe-Flex on Hugging Face](https://huggingface.co/TheAnimatrix/indic-transcribe-flex-gguf/tree/main)** *(or just tap **Download Indic-Transcribe-Flex GGUF** inside the app's **Setup** tab)*.
2. Download **`indic-transcribe-flex-Q8_0.gguf`** (~1.41 GB).

### Step 3 — Import (and Optionally Optimize) the Model
1. Open **NepType Voice** → tap the **Setup** tab at the bottom.
2. Tap **Import .gguf** and select the `indic-transcribe-flex-Q8_0.gguf` file you downloaded.
3. Wait a few seconds while it imports. After that, you can delete the copy from your `Downloads` folder to free up space.
4. *(Optional, Recommended)* Tap **Optimize for Phone (Q4_0)** right in Setup — converts the model on your phone in ~5–10 seconds to save ~540 MB of storage, cut active RAM in half, and speed up transcription!

### Step 4 — Turn On Permissions
In the **Dictate** or **Setup** tab:
1. Allow **Microphone** (and **Notifications** on Android 13+).
2. Turn on **NepType Voice Overlay** inside Android **Accessibility Settings** (this lets the floating mic appear with your keyboard and type directly into your apps).
   - *Android 13+ note:* If Android blocks the toggle for a manually installed APK, go to **App Info → ⋮ (top right) → Allow restricted settings**, then come back and turn it on.
3. Tap **Warm Up** (top right) and try holding the crimson mic button in the test box — you're all set!

---

## Shortcuts & Automation (Optional)

Want to bring up the floating mic even when your keyboard isn't open (e.g., from your Quick Settings panel, Home Screen, Tasker, MacroDroid, or a side-button shortcut)?

- **Quick Settings Tile:** Pull down your notification shade, edit tiles, and add **NepType Voice**.
- **Home Shortcut:** Tap **Pin Shortcut** in the app.
- **Automation Intents:**
  - Show: `com.neptype.voice.ACTION_SHOW_OVERLAY`
  - Toggle: `com.neptype.voice.ACTION_TOGGLE_OVERLAY`
  - Hide: `com.neptype.voice.ACTION_HIDE_OVERLAY`
  - Switch Mode: `com.neptype.voice.ACTION_CYCLE_MODE`
  - Deep link: `neptype://overlay/show?mode=romanized&autoHide=true`

---

## For Developers (Building From Source)

### Requirements
- JDK 17, Android SDK (API 35), NDK `28.2.13676358`, CMake `3.22.1`
- Python 3.10+ with `numpy` (only if regenerating the bundled Cadence-Fast GGUF)

### Build Commands
```powershell
git clone --recursive https://github.com/sujansujan/neptype_voice.git
cd neptype_voice

# 1. Apply Indic-Transcribe-Flex + performance & Vulkan patches to third_party/transcribe.cpp
.\scripts\setup-third-party.ps1

# 2. (Optional) Convert ai4bharat/Cadence-Fast into app/src/main/assets/models/cadence-fast-q8_0.gguf
python .\scripts\convert_cadence_gguf.py --src path\to\cadence_src --out .\app\src\main\assets\models\cadence-fast-q8_0.gguf

# 3. Run unit tests and build the arm64-v8a APK
# Optional env vars for Vulkan GPU support: NEPTYPE_VULKAN_HPP_DIR, NEPTYPE_HOST_CC, NEPTYPE_HOST_CXX
.\gradlew.bat testDebugUnitTest assembleRelease
```

---

## Licenses & Credits

NepType Voice source code is released under the **[MIT License](LICENSE)**. See [THIRD-PARTY-LICENSES.md](THIRD-PARTY-LICENSES.md) for model and library credits (`Bodhan AI / AI4Bharat`, `handy-computer/transcribe.cpp`, `TheAnimatrix/indic-canary`, and `ggml`).
