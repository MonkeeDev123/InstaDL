# InstaDL

An open-source, ad-free Android app for downloading Instagram Reels, videos, and photos locally on-device using embedded [`yt-dlp`](https://github.com/yt-dlp/yt-dlp) and `FFmpeg`.

Built with Kotlin, Jetpack Compose (Material 3), WorkManager, and Room — no third-party downloader websites, trackers, or ads.

## Features

- **Manual URL Input & Clipboard Paste** — Paste Instagram links on the Download tab (URLs are automatically extracted from copied/shared text).
- **Android Share Sheet Integration** — Send links directly from Instagram (or any other app) via the system **Share** menu to queue downloads immediately.
- **Reels, Videos & Photos** — Downloads videos and Reels in the best available MP4 quality via embedded `yt-dlp` + `FFmpeg`, with an automatic `OkHttp` fallback for standard photo posts.
- **Background Downloads & Progress Notifications** — Powered by `WorkManager` with Android 14+ `dataSync` foreground service support, live progress/ETA notifications, active download cancellation, and optional completion notifications.
- **Download History & Media Details** — Persisted in a local `Room` database with Coil previews, one-tap gallery playback, retry/delete actions, and a details dialog showing title, description, file size, dimensions, duration, and save location.
- **Flexible File Saving** — Saves to the device gallery by default (`Movies/InstaDL` for videos, `Pictures/InstaDL` for photos), or to any custom folder chosen via Android's Storage Access Framework, with an optional **Randomize file names** setting.
- **Material 3 & Multi-Language UI** — Edge-to-edge interface with Dynamic Color (Android 12+), selectable **System / Light / Dark** themes, and in-app language switching supporting **English, Russian, Spanish, German, French, Portuguese, and Simplified Chinese**.
- **In-App `yt-dlp` Engine Updates** — Update the embedded `yt-dlp` binary without rebuilding the app, with selectable **Nightly** and **Stable** update channels and resilient initialization error handling.
- **Storage & Cache Controls** — Automatic cleanup of stale temporary files on startup, live temporary cache size reporting with safe cache clearing (preserves active downloads), and one-tap history clearing (keeps downloaded files on disk).

## How It Works

1. **Engine Initialization (`InstaApp`)**
   On app launch, stale temporary directories (`dl_*`) older than one hour are removed from the app cache, and `YoutubeDL` + `FFmpeg` binaries are initialized asynchronously on an I/O dispatcher. Initialization status (`Initializing`, `Ready`, `Failed`) is exposed via `StateFlow` so the UI can display errors and offer a one-tap retry if initialization fails.
2. **Queueing (`MainActivity` & `MainViewModel`)**
   Links entered manually, pasted from the clipboard, or received through an `ACTION_SEND` (`text/plain`) intent are parsed for a valid URL, stored as a `QUEUED` entry in Room (`instadl.db`), and scheduled as a tagged `OneTimeWorkRequest` (`dl_<id>`) in `WorkManager`.
3. **Media Retrieval (`DownloadWorker`)**
   - Promotes the worker to a foreground service with a live progress notification.
   - Runs `yt-dlp` into an isolated temporary folder (`cacheDir/dl_<id>`) with `--merge-output-format mp4`, `--write-info-json`, and `--no-playlist`, streaming throttled progress and ETA updates to Room and the notification.
   - **Photo Fallback**: If `yt-dlp` returns no media (such as a photo-only post), `DownloadWorker` uses `OkHttp` to resolve the canonical post URL and shortcode, downloads the full-resolution uncropped image via `/p/<shortcode>/media/?size=l`, and falls back to Open Graph / HTML metadata (`og:image`, `twitter:image`, `display_url`) if needed.
4. **Metadata Extraction & Saving**
   Reads local media metadata (file size, resolution, video duration) and `info.json` details, writes the file either to the user-selected custom SAF folder or into `MediaStore` (`Movies/InstaDL` / `Pictures/InstaDL`), marks the Room record as `COMPLETED`, optionally shows a completion notification, and deletes temporary files in a `finally` block.

## Tech Stack

- **Language:** Kotlin 2.2.10
- **UI:** Jetpack Compose (BOM `2025.02.00`), Material 3, Material Icons Extended, Edge-to-Edge
- **Media Engine:** [`youtubedl-android`](https://github.com/junkfood02/youtubedl-android) (`library` & `ffmpeg` `0.18.1`)
- **Background Work:** AndroidX WorkManager `2.10.0`
- **Persistence:** AndroidX Room `2.8.5` (with KSP `2.3.6`) & `SharedPreferences`
- **Networking & Images:** OkHttp `4.12.0`, Coil Compose `2.7.0`
- **Localization:** AndroidX AppCompat `1.7.0` per-app language preferences (`generateLocaleConfig = true`)
- **Build System:** Android Gradle Plugin `9.5.2`, Gradle `9.6.0`, JVM target 17
- **SDK Levels:** `minSdk = 26` (Android 8.0), `compileSdk = 35` / `targetSdk = 35` (Android 15)

## Project Structure

```text
InstaDL/
├── app/
│   ├── build.gradle.kts                      # App module config, ABI filters, dependencies
│   ├── proguard-rules.pro                    # Keep rules for youtubedl-android
│   └── src/main/
│       ├── AndroidManifest.xml               # Permissions, Share intent filter, foreground & locale services
│       ├── java/com/instadl/app/
│       │   ├── InstaApp.kt                   # Application class: yt-dlp/FFmpeg init & stale cache cleanup
│       │   ├── MainActivity.kt               # Edge-to-edge host, theme wiring, Share intent & permission handling
│       │   ├── data/
│       │   │   ├── DownloadDb.kt             # Room entity, DAO, database & schema migration (v1 -> v2)
│       │   │   └── SettingsRepository.kt     # Settings state (save folder, naming, theme, channel, notifications)
│       │   ├── ui/
│       │   │   ├── InstaDLScreen.kt       # Main scaffold, Download & History tabs, details dialog, init error UI
│       │   │   ├── MainViewModel.kt          # Download queueing/cancellation, yt-dlp updates, settings & cache ops
│       │   │   ├── SettingsScreen.kt         # Settings tab (SAF folder picker, theme, language, engine, storage)
│       │   │   └── theme/Theme.kt            # Material 3 light/dark & Android 12+ dynamic color schemes
│       │   └── worker/
│       │       └── DownloadWorker.kt         # Foreground WorkManager worker: yt-dlp, OkHttp photo fallback, MediaStore/SAF
│       └── res/
│           ├── drawable/ & mipmap-anydpi-v26/ # Adaptive launcher icon
│           ├── values/strings.xml            # Default (English) strings
│           └── values-{de,es,fr,pt,ru,zh-rCN}/ # Localized string resources
├── build.gradle.kts                          # Root Gradle plugins
├── settings.gradle.kts                       # Repositories and module inclusion
├── gradle.properties                         # Gradle & AndroidX flags
└── gradle/wrapper/                           # Gradle wrapper configuration
```

## Getting Started

### Prerequisites

- **Android Studio** (supporting AGP 9.x and Kotlin 2.2)
- **JDK 17**
- **Android SDK 35** (Android 15)
- An Android device running **Android 8.0 (API 26)+** with USB debugging enabled (or an Android emulator)

### 1. Clone the Repository

```bash
git clone https://github.com/MonkeeDev123/InstaDL.git
cd InstaDL
```

### 2. ABI Configuration (Important for Emulators)

To reduce APK size by nearly 3× on modern phones, `app/build.gradle.kts` filters native libraries to `arm64-v8a` by default:

```kotlin
ndk {
    abiFilters += listOf("arm64-v8a")
}
```

If you plan to run the app on an **x86_64 emulator** or a **32-bit ARM** device, add `"x86_64"` and/or `"armeabi-v7a"` to `abiFilters` before building.

### 3. Build & Run in Android Studio

1. Open **Android Studio** → **Open** and select the cloned `InstaDL` directory.
2. Wait for **Gradle Sync** to download Gradle `9.6.0` and all dependencies.
3. Select a connected device or emulator and click **Run** (`Shift + F10`).

### 4. Build & Install via Command Line

> Note: Ensure the Gradle wrapper (`./gradlew` / `gradlew.bat`) or a local Gradle `9.6.0` installation is available, and `ANDROID_HOME` (or `local.properties` with `sdk.dir=...`) points to your Android SDK.

```bash
# Build a debug APK
./gradlew assembleDebug

# Install the debug APK onto a connected device
./gradlew installDebug

# Build a release APK (unsigned unless signingConfigs are configured)
./gradlew assembleRelease
```

On Windows PowerShell / CMD, replace `./gradlew` with `gradlew.bat`. The generated APKs are located in `app/build/outputs/apk/`.

## Permissions

| Permission | Purpose |
| --- | --- |
| `INTERNET` | Download media from Instagram and fetch `yt-dlp` updates |
| `POST_NOTIFICATIONS` | Display download progress and completion notifications (Android 13+) |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | Keep active downloads running reliably in the background (Android 14+) |
| `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`) | Save media to public gallery directories on Android 8–9 |

## Disclaimer

This project is intended for personal and educational use. Please respect content creators' copyrights and comply with Instagram's Terms of Service. Downloading private or restricted content is not supported.

## License

This project is licensed under the **GNU General Public License v3.0** — see the [LICENSE](LICENSE) file for details.
