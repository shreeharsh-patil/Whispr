# Whispr

**Say it. It’s written.**

Whispr is a private, 100% on-device multilingual voice dictation and translation app for Android. It places a lightweight floating bubble next to your keyboard so you can dictate into any app—switching languages naturally mid-sentence—and insert clean, refined, or translated text directly at the cursor with zero cloud dependency.

![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)
![Native C11](https://img.shields.io/badge/Engine-C11%20%2B%20NEON%20%2F%20AVX2-00599C?logo=c&logoColor=white)
![Offline First](https://img.shields.io/badge/Privacy-100%25%20On--Device-0F766E)

---

## Table of Contents

- [Highlights](#highlights)
- [System Architecture](#system-architecture)
- [Dictation, Detection & Translation Flow](#dictation-detection--translation-flow)
- [Language Detection & Switching Strategy](#language-detection--switching-strategy)
- [Dictation State Machine](#dictation-state-machine)
- [Text Refinement Pipeline](#text-refinement-pipeline)
- [Supported Languages & Models](#supported-languages--models)
- [Project Structure](#project-structure)
- [Download & Install](#download--install)
- [Building from Source](#building-from-source)
- [Privacy & Security](#privacy--security)
- [Third-Party Attributions](#third-party-attributions)

---

## Highlights

- **Works in any app:** A floating accessibility overlay bubble (`DictationAccessibilityService`) appears beside your keyboard or focused text field without requiring `"Display over other apps"` permission. Also integrates with Android's system `RecognitionService` (`WhisprRecognitionService`).
- **Custom C11 inference engine (`libwhispr_engine.so`):** Runs inside an isolated `:engine` process with hand-tuned `ARM64 NEON` (`dotprod`) and `x86_64 AVX2/FMA` quantized GEMM kernels—zero external ML runtime bloat.
- **Automatic language detection & mid-speech switching:** Listen for up to **3 active languages** simultaneously. The whole recording is weighed rather than single moments, so borrowed words and close languages (like Hindi and Marathi) are much less likely to tear a sentence apart.
- **On-device neural translation:** Speak in Hindi, Marathi, Hinglish, Urdu, or any of the 20 supported speech languages and insert clean translated English (or any of 25 target languages) using quantized Mozilla Firefox Translations (Marian SSRU int8) models.
- **Deterministic rule-based refinement (`:refine`):** In English, Hindi and Marathi, removes fillers and repeats, resolves self-corrections (`"Monday, actually Tuesday"` → `"Tuesday"`), expands spoken punctuation/commands (`"new line"`, `"question mark"`, `"नई लाइन"`), formats numbered lists, applies custom dictionary words, and adapts to writing profiles (**General**, **Messages**, **Email**, **Notes**, **Professional**).
- **Privacy by design:** Audio stays in RAM only while dictating and is discarded immediately. Automatically hides on password fields, OTP/number inputs, and banking/payment apps; on Android 13 and later, what you dictate into incognito fields is not kept in the history. Cloud backup is disabled (`allowBackup="false"`), and network access is used solely for SHA-256-verified model downloads.

---

## System Architecture

Whispr isolates native speech and translation inference in a dedicated `:engine` process connected over AIDL and an in-memory 16 kHz PCM pipe. If Android reclaims `:engine` under memory pressure, the main process preserves the buffered audio (`Tape`) and retries once with the same recording.

```mermaid
flowchart TB
    subgraph AppProc["Main App Process (app.whispr)"]
        UI["Jetpack Compose UI - Onboarding, Home, Languages, Translation, History, Dictionary"]
        A11y["DictationAccessibilityService - FieldPolicy, Floating Bubble, Inserter"]
        RecSvc["WhisprRecognitionService - Android SpeechRecognizer API"]
        Ctrl["DictationController - State Machine, Mic Capture, Refine & Translate Pipeline"]
        Ref["Refiner Module (:refine) - Commands, Fillers, Corrections, Profiles, Dictionary"]
        Store["PackStore + Room DB (whispr.db) + DataStore Settings"]
    end

    subgraph EngineProc["Isolated Engine Process (:engine)"]
        EngSvc["EngineService - AIDL Binder, Single Worker Thread, Model Shelf"]
        Dict["Dictation & Transcriber - Two-Pass Live + Full-Context Beam Search"]
        LID["LanguageTrack + LanguageDetector - Languages of the Whole Recording"]
        MT["TranslationModel + SentencePiece Unigram Vocabulary"]
    end

    subgraph Native["Native C11 Engine (libwhispr_engine.so via JNI)"]
        VAD["Silero VAD (ONNX)"]
        TLID["TinyLID Encoder"]
        ASR["TinyASR Encoder, Beam Decoder & End-of-Turn Head"]
        Marian["Marian SSRU Int8 Decoder with Repetition Guard"]
        Kernels["Quantized GEMM Kernels (ARM64 NEON DotProd / x86_64 AVX2)"]
    end

    UI --> Store
    A11y --> Ctrl
    RecSvc --> Ctrl
    Ctrl --> Ref
    Ctrl --> Store
    Ctrl <-->|"AIDL IPC + 16 kHz PCM Pipe"| EngSvc
    EngSvc --> Dict
    EngSvc --> MT
    Dict --> LID
    Dict -->|"JNI"| VAD
    Dict -->|"JNI"| ASR
    LID -->|"JNI"| TLID
    MT -->|"JNI"| Marian
    VAD --> Kernels
    TLID --> Kernels
    ASR --> Kernels
    Marian --> Kernels
```

---

## Dictation, Detection & Translation Flow

Every recording runs a two-pass speech pipeline: a low-latency causal pass for live preview and a full-context beam-search pass at sentence pauses and language boundaries. When translation is active, non-target spoken languages are prioritized first, source punctuation is preserved into the neural MT model, and target-language formatting (dictionary, capitalization, profile/field rules) is applied afterward.

```mermaid
sequenceDiagram
    actor User
    participant Bubble as Bubble / Mic
    participant Ctrl as DictationController
    participant Eng as EngineService (:engine)
    participant Ref as Refiner (:refine)
    participant Field as Focused Text Field

    User->>Bubble: Tap or hold to dictate
    Bubble->>Ctrl: start(TextTarget)
    Ctrl->>Eng: start(orderedLanguages, PCM pipe)

    loop 16 kHz mono audio chunks
        Bubble->>Eng: Stream PCM audio
        Eng->>Eng: Silero VAD + Live causal preview
        Eng->>Eng: LanguageTrack scores every 0.5 s of speech
        alt Another view of which language was spoken where
            Eng->>Eng: Write that stretch again in the right language
        end
        Eng-->>Ctrl: onText(committed, provisional, language)
        Ctrl-->>Bubble: Update live preview & badge (e.g. HI -> EN)
    end

    User->>Bubble: Finish dictation
    Ctrl->>Eng: hurry() + close PCM stream
    Eng->>Eng: Final full-context beam decode
    Eng-->>Ctrl: onResult(SpeechResult with SpeechParts)

    loop For each SpeechPart
        alt Translation enabled & spoken language differs from target
            Ctrl->>Ref: Pre-refine source (punctuation preserved for MT)
            Ctrl->>Eng: translate(source, Marian MT steps)
            Eng-->>Ctrl: Translated text
            Ctrl->>Ref: refineTranslated(target profile, dictionary, capitals)
        else No translation needed
            Ctrl->>Ref: refineFully(language, field, profile)
        end
    end

    Ctrl->>Field: Insert at cursor (IME commitText / setText / clipboard fallback)
    Ctrl-->>Bubble: Show confirmation tick
```

---

## Language Detection & Switching Strategy

A second or two of speech says little about its language: Hindi with a borrowed word sounds like English, and Marathi like Hindi. So Whispr never decides from one piece. [`LanguageTrack`](speech/src/main/kotlin/app/whispr/speech/LanguageTrack.kt) scores overlapping 2 s windows, takes the course through them that explains all of them best (a change of language has a price), and keeps weighing it while the recording runs:

```mermaid
flowchart LR
    Audio["Speech frames (Silero VAD)"] --> Win["Overlapping 2 s windows, every 0.5 s"]
    Win --> LID["TinyLID scores for the chosen languages"]
    LID --> Course["Cheapest course through all windows (close languages count as one)"]
    Course --> Cut["Cut at the pause or quietest frame near a change"]
    Cut --> Close["Close languages (Hindi, Marathi) told apart by the whole stretch"]
    Close --> Agree{"Is the text written in these languages?"}
    Agree -->|"Yes"| Keep["Keep it"]
    Agree -->|"No"| Again["Write that stretch again in the right language"]
```

The live text can therefore change while you talk, and the languages are checked again when the recording ends, before the text is inserted.

---

## Dictation State Machine

The floating bubble and controller lifecycle are governed by a pure, Android-free state machine in [`Machine.kt`](app/src/main/kotlin/app/whispr/dictation/Machine.kt):

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Listening: Event.Start(now, language)
    Listening --> Listening: Event.Heard(transcript, language)
    Listening --> Processing: Event.Stop
    Listening --> Idle: Event.Cancel
    Listening --> Failure: Event.Failed(trouble)
    Processing --> Processing: Event.Heard / Event.Result(non-blank)
    Processing --> Success: Event.Result(blank) [NOTHING_HEARD]
    Processing --> Success: Event.Delivered(how)
    Processing --> Idle: Event.Cancel
    Processing --> Failure: Event.Failed(trouble)
    Success --> Idle: Event.Shown
    Success --> Listening: Event.Start
    Failure --> Idle: Event.Shown
    Failure --> Listening: Event.Start
```

---

## Text Refinement Pipeline

The `:refine` module cleans raw ASR transcripts using deterministic, language-aware rules—no text is ever fabricated or sent off-device:

| Pass | Example Input | Output |
|---|---|---|
| Spoken commands | `Dear team comma new line see you soon exclamation mark` | `Dear team,\nSee you soon!` |
| Fillers & asides | `Um, it was, you know, fine.` | `It was fine.` |
| Slips & repeats | `I want to I want to go to the the shop.` | `I want to go to the shop.` |
| Self-corrections | `Call me at 3 PM, no, 4.` | `Call me at 4 PM.` |
| Numbered lists | `Number one milk, number two eggs and number three bread.` | `1. Milk\n2. Eggs\n3. Bread` |
| Custom dictionary | User word `Whispr` / custom spellings | Exact casing & spelling preserved |
| Profiles & fields | **Messages** drops single-sentence `.`; **Professional** expands `gonna` → `going to` | Context-matched formatting |

When translation is enabled, `Refiner.refineTranslated()` runs only target-safe passes (custom words, writing profile, punctuation/marks, and capitalization) so translated words are never mistakenly deleted by spoken-command or correction rules.

---

## Supported Languages & Models

### Speech Recognition Packs (20 Languages via TinyASR)

| Pack | Languages | Approx. Size |
|---|---|---|
| `en-ru-uk` | English, Russian, Ukrainian | 33 MB |
| `hi-mr-ur` | Hindi (Hinglish & Devanagari), Marathi (mixed & Devanagari), Urdu | 32 MB |
| `en-es-it-pt` | Spanish, Italian, Portuguese | 32 MB |
| `fr-de` | French, German | 32 MB |
| `pl-cs-sk` | Polish, Czech, Slovak | 32 MB |
| `ar` | Arabic | 31 MB |
| `id-ms` | Indonesian, Malay | 31 MB |
| `tr-az` | Turkish, Azerbaijani | 31 MB |
| `en-fa` | Persian | 30 MB |

### On-Device Translation Targets (25 Languages via Firefox Translations)

English, Hindi, Marathi, Gujarati, Bengali, Tamil, Telugu, Kannada, Malayalam, Urdu, Arabic, Azerbaijani, Czech, French, German, Indonesian, Italian, Malay, Persian, Polish, Portuguese, Slovak, Spanish, Turkish, and Ukrainian. Non-English-to-non-English pairs automatically pivot through English locally.

---

## Project Structure

```text
Whispr/
├── app/                              # Android application module (app.whispr)
│   ├── schemas/                      # Exported Room database schemas
│   └── src/main/kotlin/app/whispr/
│       ├── access/                   # DictationAccessibilityService, FieldPolicy, Inserter
│       ├── data/                     # Room DB (whispr.db) & DataStore SettingsStore
│       ├── dictation/                # DictationController, Machine, Microphone, RecordingService
│       ├── overlay/                  # Animated Blob, Bubble window, card UI, gestures
│       ├── packs/                    # Catalog, Translations, SHA-256 PackStore
│       ├── recognition/              # WhisprRecognitionService (Android SpeechRecognizer)
│       └── ui/                       # Compose screens (Onboarding, Home, Languages, Settings, History)
├── speech/                           # Speech & translation library + C11 engine
│   ├── src/main/aidl/app/whispr/     # IPC contracts between app and :engine process
│   ├── src/main/assets/              # Bundled silero_vad.onnx & tinylid.bin
│   ├── src/main/cpp/                 # C11 ASR, VAD, LID, Marian MT, NEON/AVX2 GEMM & JNI
│   ├── src/main/kotlin/app/whispr/   # SpeechEngine, EngineService, Dictation, Transcriber, MT
│   └── tools/                        # Host build script (build-host.sh) & CLI tools
├── refine/                           # Pure Kotlin JVM text refinement library
└── third_party/licenses/             # Open-source license notices
```

---

## Download & Install

Prebuilt signed release APKs are available on [**GitHub Releases**](https://github.com/shreeharsh-patil/Whispr/releases/latest).

1. Download and install the latest `Whispr-v*.apk` on Android 8.0+ (API 26+).
2. Complete onboarding: pick up to 3 spoken languages, grant microphone permission, and enable **Whispr dictation bubble** in Android Accessibility Settings.
3. *(Optional)* Open **Settings → Translate what I say** and select **English** (or any target language) to download the on-device translation models.

---

## Building from Source

### Prerequisites

| Tool | Version |
|---|---|
| JDK | 17 (`JAVA_HOME` configured) |
| Android SDK | `compileSdk = 36`, `minSdk = 26` |
| Android NDK | `28.2.13676358` |
| CMake | `3.22.1` |
| Host GCC *(optional, for desktop engine tests)* | GCC (Linux/macOS or MinGW-w64 on Windows) |

### Build Commands

```bash
# Debug APK (applicationId: app.whispr.debug)
./gradlew :app:assembleDebug

# Minified & resource-shrunk release APK (applicationId: app.whispr)
./gradlew :app:assembleRelease
```

### Release Signing

Release builds read signing credentials from a gitignored `keystore.properties` file in the repository root:

```properties
storeFile=whispr-release.jks
storePassword=your-store-password
keyAlias=whispr
keyPassword=your-key-password
```

Both `*.jks` and `keystore.properties` are excluded in [`.gitignore`](.gitignore) and must never be committed.

### Running Tests

```bash
# Run all JVM unit tests across :refine, :speech, and :app
./gradlew :refine:test :speech:testDebugUnitTest :app:testDebugUnitTest
```

To execute the native engine tests on desktop without a phone, compile the host shared library first. The tests also need the model files in `models-cache/` and, for most speech tests, a folder of WAV clips passed as `-Pwhispr.clips=<folder>`; tests whose files are missing are skipped:

```bash
./speech/tools/build-host.sh
./gradlew :speech:testDebugUnitTest
```

---

## Privacy & Security

- **Zero accounts, telemetry, or third-party trackers.**
- **100% offline speech and translation** once model packs are installed (works in airplane mode).
- **Sensitive field protection:** `FieldPolicy` suppresses the bubble on password inputs, numeric/OTP fields, and banking/payment apps. On Android 13 and later, text dictated into fields that ask keyboards not to learn (incognito) is not kept in the history.
- **No cloud backup:** `android:allowBackup="false"` and strict `data_extraction_rules.xml` keep dictation history and custom dictionary entries strictly local.
- **Pinned SHA-256 verification:** Every downloaded speech pack and translation model is hashed and verified before installation.

---

## Third-Party Attributions

Whispr builds on open-source models and typography—full license texts are included in [`third_party/licenses/`](third_party/licenses/):

- **TinyASR & TinyLID** — Apache License 2.0 ([`tinyasr-LICENSE.txt`](third_party/licenses/tinyasr-LICENSE.txt))
- **Silero VAD** — MIT License ([`silero-vad-LICENSE.txt`](third_party/licenses/silero-vad-LICENSE.txt))
- **Mozilla Firefox Translations Models** — Mozilla Public License 2.0 ([`firefox-translations-LICENSE.txt`](third_party/licenses/firefox-translations-LICENSE.txt))
- **Anek Devanagari Font** — SIL Open Font License 1.1 ([`anek-devanagari-OFL.txt`](third_party/licenses/anek-devanagari-OFL.txt))
