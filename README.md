# VOTube

Independent YouTube web wrapper for Android and iPadOS with the [VOT voice-over engine](https://github.com/ilyhalight/voice-over-translation). Russian is the default target language. This personal project is unaffiliated with YouTube, Google, Yandex, SponsorBlock or Apple.

## Install and update

- **Android 8 or later** — open the APK from [Releases](https://github.com/Kanoel7/votube-android/releases/latest). Version 1.1.0 and newer use the same release certificate. VOTube checks for releases at launch, at most once every six hours. You can also check in the VOT sheet. Android asks before installing an update.
- **iPadOS 17 or later** — the unsigned IPA requires signing on your device. Install [SideStore](https://docs.sidestore.io/) or [AltStore Classic](https://faq.altstore.io/), then add the URL below in Sources and select VOTube. Updates appear in the store when a new release is published, and VOTube shows a notice at launch. With a free Apple ID the signing period is seven days. Refresh the signature before it expires. Refreshing a signature and installing a new version are separate operations.

```text
https://github.com/Kanoel7/votube-android/releases/latest/download/source.json
```

## Controls

- Open a video and use the VOT overlay to translate. Choose the source language manually if detection is wrong. The floating VOT button opens native settings. On iPad reload the page to apply new translation defaults.
- SponsorBlock is off by default. Enable it for timeline markers, choose categories and optionally turn on automatic skipping. Tap **Отменить** to replay a skipped section. Coverage depends on community contributions and the player's web layout. Native full-screen controls may not display markers.
- An optional outline makes the YouTube Skip button easier to find. You must still press it yourself. VOTube does not block YouTube ads or force a seek through them.
- On Android, swipe down on a video or press Back to keep watching while browsing. Drag the mini player to move it, pinch to resize it and tap to expand. The play/pause button controls playback and the close button stops it.
- Picture in Picture and background audio are independent Android settings. With Picture in Picture enabled, going Home during playback opens a floating video on supported devices. To listen with the screen locked, enable background audio.
- Picture in Picture, background audio and sign-in depend on the OS, WebView and service policies. Some videos and accounts may not work. Android also accepts YouTube links via Share and supports updating the VOT script from its upstream release.

## Privacy and terms

YouTube receives normal web requests. VOT can send the video URL, metadata and, for client-assisted translation, audio to the translation provider (Yandex) or a configured proxy. Only use it with content you are authorized to process. On Android the native bridge can attach YouTube cookies to YouTube player requests. On iPad the native transport uses an ephemeral session without WebKit cookies. GitHub hosts updates. No account credentials or Apple signing keys are required in this repository.

When enabled, SponsorBlock sends a four-character SHA-256 prefix of the video ID and selected categories to sponsor.ajay.app. Matching happens locally. The server still sees your IP. Uses [SponsorBlock community data](https://sponsor.ajay.app/) under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). The data license is separate from the source code license. See [database terms](https://sponsor.ajay.app/database).

Review [YouTube's terms](https://www.youtube.com/static?template=terms) and the terms of each service before use. Source licenses do not grant rights to third-party services or media. No guarantee of platform approval or legal compliance in any particular jurisdiction is made.

## iPad build

On macOS install Xcode and XcodeGen, then run `cd ios && xcodegen generate`. The [workflow](.github/workflows/ipad.yml) builds the device IPA, generates the matching source manifest and runs a WebKit smoke test on a local HTML fixture in an iPad simulator. For releases, keep the version in sync with Android, download the VOTube-iPad artifact from the successful run and publish both its IPA and source.json alongside the signed Android APK under the matching vX.Y.Z tag. Keep all three files in each latest release.

## Android build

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
