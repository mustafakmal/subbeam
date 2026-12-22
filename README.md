# SubBeam

SubBeam is an Android TV app that displays synchronized SRT subtitles over video playing in another app. It does not play or provide video. A phone on the same home Wi-Fi network can control subtitle timing, visibility, and appearance.

Created by [Mustafa Akmal](https://github.com/mustafakmal).

## Features

- Load an SRT from TV storage or download one through OpenSubtitles.
- Display subtitles over another app, subject to Android TV and playback app behavior.
- Sync subtitles manually or follow supported playback sessions reported by the TV.
- Control the subtitle clock and appearance from a phone browser on the same local network.
- Save sync adjustments with the selected subtitle file.

## Build the Android TV app

Open the `android` folder in Android Studio, or build from a terminal in that folder with:

```sh
./gradlew :app:assembleDebug
```

Each successful GitHub Actions build uploads a debug APK named `subbeam-debug-<run number>`. Download it from the run's **Artifacts** section; it is retained for 14 days. This APK is for testing. A signed release build is a separate step.

OpenSubtitles search and download require an OpenSubtitles API application key. Supply it as a private Gradle property named `opensubtitlesAppKey` in your user-level Gradle properties file. Do not commit the key. The key is included in a built app and can be extracted, so use a key intended for a public client. Without it, the rest of the app can be built and used, but OpenSubtitles integration is unavailable.

## Releases

Pull requests and pushes to `main` produce downloadable debug APK artifacts for testing. Signed release APKs are built separately when a `v*` tag is pushed. See [docs/RELEASING.md](docs/RELEASING.md) for signing setup and the release steps. The current app version is `1.39.0` (version code `49`).

## Phone remote

Start **Phone remote** in SubBeam on the TV. Open the address shown on a phone connected to the same trusted Wi-Fi, then enter the 8-digit pairing code shown on the TV. The code is rate-limited and expires when the remote stops. OpenSubtitles sign-in happens on the TV; the phone remote never asks for or sends that password. Stop the remote in SubBeam when you finish.

## Permissions and playback compatibility

SubBeam asks the user to allow display over other apps and, for automatic playback sync, notification access. These permissions are used for the subtitle overlay and playback session information. Android TV devices and streaming apps can restrict overlays or playback data, so behavior may differ by device and app. Phone pairing and control use unencrypted HTTP on the local network; use only a trusted Wi-Fi network.

## Project contents

- `android/` — Android TV app (primary project)
- Root-level Electron files — earlier desktop prototype

## License

SubBeam is licensed under Apache-2.0. See [LICENSE](LICENSE).

The SubBeam logo and app icon were created for this project and are included under the same license. Product names and trademarks mentioned in the app, including Netflix, Prime Video, Max, and OpenSubtitles, belong to their respective owners; SubBeam is not affiliated with or endorsed by them.
