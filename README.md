# SeahorseDL

<p align="center">
  <img src="assets/logo.png" alt="SeahorseDL logo" width="180">
</p>

**Save it. Simply.** A small, focused downloader for public YouTube and Instagram content.
No accounts, no cookies, no sign-in. Five quality presets, a real queue, live progress and
on-device history.

## Stack

- Kotlin 2.0.21 / Jetpack Compose / Material 3
- MVVM + Repository, Coroutines + StateFlow
- Hilt (KSP), Room, DataStore Preferences
- Navigation Compose with type-safe routes
- Coil 3
- [youtubedl-android](https://github.com/yausername/youtubedl-android) 0.18.1 (yt-dlp + ffmpeg + aria2c)
- Foreground service (`dataSync`) with progress notification

- minSdk 24, target/compileSdk 35, package `com.seahorsedl.app`

## Build

```bash
./gradlew :app:assembleDebug
```

or open the folder in Android Studio and press Run.

Requirements: JDK 17, Android SDK 35 (Gradle installs it automatically if missing).
The first build downloads Gradle 8.11.1 and the engine native libraries, so it takes a few
minutes. The debug APK lands in `app/build/outputs/apk/debug/app-debug.apk`.

### Release build

```bash
./gradlew :app:assembleRelease
```

Add a signing config in `app/build.gradle.kts` before shipping. R8 rules for Jackson
(used by youtubedl-android) and the engine live in `app/proguard-rules.pro`.

## Permissions

- `INTERNET`, `ACCESS_NETWORK_STATE` – metadata + downloads
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` – queue survives backgrounding
- `POST_NOTIFICATIONS` – progress/completion alerts (Android 13+, requested once)

No storage permission is required: completed files go to the app's media folder or to a
folder the user picks with the Storage Access Framework.

## How downloads work

1. Home validates the link (`UrlValidator`) and asks yt-dlp for `-J` metadata.
2. The bottom sheet shows the five presets with estimated sizes (video + audio streams).
3. `DownloadRepository` writes `DownloadTaskEntity` rows; `DownloadManager` runs at most
   two yt-dlp processes and leaves the rest `Queued`.
4. Progress/speed/ETA come from the youtubedl-android callback; Room only stores coarse
   state changes, so the UI stays smooth.
5. Pause destroys the process but keeps `.part` files; Resume re-runs with `--continue`.
   Cancel stops the process and wipes the task's scratch folder.
6. On success the file is exported to the chosen destination and recorded in History;
   failures are mapped to plain language with a single Retry action.

## Project layout

```
com.seahorsedl.app
├── SeahorseApp.kt / MainActivity.kt
├── di/                 Hilt modules + qualifiers
├── data/
│   ├── db/             Room entities, DAOs, database
│   ├── datastore/      SettingsRepository (theme, dynamic colour, folder, preset)
│   ├── model/          Presets, statuses, metadata, formatters
│   └── repository/     DownloadRepository, HistoryRepository
├── engine/             YtDlpEngine, PresetMapper, ErrorMapper, UrlValidator, FileExporter
├── service/            DownloadManager, DownloadService, DownloadNotifications
└── ui/                 theme, components, navigation, home, sheet, tasks, playlist,
                        history, settings
```

## Testing checklist

1. Launch on a phone with Android 8+ and accept the notification prompt.
2. Paste a public YouTube video, fetch, pick 720p, download. Watch speed/ETA, background
   the app, pause from the notification, resume from Tasks.
3. Start three downloads at once and confirm exactly two run and one stays Queued.
4. Cancel a download and confirm the `.part` scratch folder is gone
   (`adb shell run-as com.seahorsedl.app ls cache/downloads`).
5. Try a private/deleted video: one plain-language message + one Retry button.
6. Paste a YouTube playlist, select a subset, download, check the total size updates live
   and already-downloaded items are disabled.
7. Open and share an item from History; rotate the device on every screen.
8. Settings → change theme/dynamic colour, folder (SAF), default preset, then
   "Update engine" and confirm the version + snackbar.

## License notes

SeahorseDL wraps yt-dlp, FFmpeg and aria2; respect the terms of service of the platforms
you download from and only save content you have the right to keep.
