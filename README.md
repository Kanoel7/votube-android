# VOTube

Minimal dark-themed Android WebView wrapper for mobile YouTube (`m.youtube.com`) with built-in real-time voice-over translation powered by the open-source **[VOT — Voice Over Translation](https://github.com/ilyhalight/voice-over-translation)** engine (MIT License).

> **Disclaimer:** VOTube is an independent open-source project for personal use and is not affiliated with Google, YouTube, or Yandex. It does not block ads or download YouTube video files.

## Download

Grab the latest signed APK from **[GitHub Releases](https://github.com/Kanoel7/votube-android/releases/latest)** (Android 8.0+ / API 26+).

## Features

- **Full-screen dark YouTube experience (`#0F0F0F`)** without browser chrome, with clean Google Sign-In support and native landscape fullscreen playback.
- **Built-in VOT engine** via a native Android userscript bridge (`GM_xmlhttpRequest` over OkHttp with cookie forwarding & `@connect` allowlist, `GM_getValue`/`GM_setValue`, `GM_addStyle`, `DOCUMENT_START_SCRIPT`):
  - Real-time voice-over translation (Russian default + 12+ languages).
  - Smart original audio ducking + independent sliders for translation voice and original video volume.
  - Cross-origin `www.youtube.com` audio-extraction bridge + session cookies for better coverage of newly uploaded / uncached videos.
  - Optional translation proxy mode for restricted networks.
- **Mobile portrait-friendly VOT menus**: VOT's `⋮` settings menu and `⚙` dialog expand into full-width scrollable sheets in portrait orientation instead of being clipped by the compact 16:9 mobile player.
- **Background audio playback**: keep listening to translated videos with the screen turned off, complete with lockscreen / notification Play-Pause media controls (toggleable in settings).
- **Picture-in-Picture (PiP)** & **Share from official YouTube** (`Share → VOTube` and direct `youtu.be` / `youtube.com` links with timestamp support).
- **In-app auto-updater**: checks GitHub Releases automatically and downloads/installs updates right inside the app, plus a one-tap VOT userscript updater.

## Build from source

Requires JDK 17 and Android SDK (compileSdk 35).

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew testReleaseUnitTest assembleRelease
```

Optional release signing: create a gitignored `keystore.properties` in the project root (or pass `VOTUBE_KEYSTORE_PATH`, `VOTUBE_KEYSTORE_PASSWORD`, `VOTUBE_KEY_ALIAS`, `VOTUBE_KEY_PASSWORD` env vars):

```properties
storeFile=/path/to/votube-release.jks
storePassword=your-store-password
keyAlias=votube
keyPassword=your-key-password
```

## Licenses

- VOTube source code: [MIT License](LICENSE).
- Bundled `app/src/main/assets/vot-min.user.js`: **MIT License** by [ilyhalight/voice-over-translation](https://github.com/ilyhalight/voice-over-translation) — full license text in [THIRD_PARTY_VOT_LICENSE.txt](THIRD_PARTY_VOT_LICENSE.txt).
