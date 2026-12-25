# SubBeam

SubBeam is an Android TV app that displays synchronized SRT subtitles over video playing in another app. It does not play or provide video. A phone on the same home Wi-Fi network can control subtitle timing, visibility, and appearance.

Created by [Mustafa Akmal](https://github.com/mustafakmal).

## Features

- Load an SRT file from TV storage or send one from your phone to the TV.
- Display subtitles over another app, subject to Android TV and playback app behavior.
- Sync subtitles manually or follow supported playback sessions reported by the TV.
- Control the subtitle clock and appearance from a phone browser on the same local network.
- Save sync adjustments with the selected subtitle file.

## Build the Android TV app

Open the `android` folder in Android Studio, or build from a terminal in that folder with:

```sh
./gradlew :app:assembleDebug
```

Each successful GitHub Actions build uploads a debug APK named `subbeam-debug-<run number>`. Open the run from the [Android build workflow](https://github.com/mustafakmal/subbeam/actions/workflows/android.yml), then download its artifact from the run summary. Artifacts are retained for 14 days. The APK is signed for testing; signed public releases are built separately.

## Releases

Pull requests and pushes to `main` produce downloadable debug APK artifacts for testing. The current app version is `0.1.1` (version code `49`); the first signed release uses tag `v0.1.1`. See [docs/RELEASING.md](docs/RELEASING.md) for the artifact download and release steps.

## Phone remote

Start **Phone remote** in SubBeam on the TV. Open the address shown on a phone connected to the same trusted Wi-Fi, then enter the 8-digit pairing code shown on the TV. Pairing is rate-limited, and the code can only be used once. The control session is restricted to the local IP address that paired. The remote stops after 30 minutes without activity; stopping it manually ends the session immediately. The server also limits concurrent connections.

To get a subtitle through OpenSubtitles without connecting SubBeam to its API, open OpenSubtitles.com from the phone remote, sign in and download an SRT in the phone browser, then return to SubBeam and choose the downloaded file to send it to the TV. SubBeam does not receive OpenSubtitles login details. The phone-to-TV transfer uses the same paired local-network connection as the remote.

## Permissions and playback compatibility

SubBeam asks the user to allow display over other apps and, for automatic playback sync, notification access. These permissions are used for the subtitle overlay and playback session information. Android TV devices and streaming apps can restrict overlays or playback data, so behavior may differ by device and app. Phone pairing and control use unencrypted HTTP on the local network, so someone monitoring Wi-Fi traffic could capture an active session token. Use a trusted private Wi-Fi network and stop the phone remote when finished. Do not expose port 8765 to the internet or use the remote on public Wi-Fi.

## Project contents

- `android/` — Android TV app (primary project)
- Root-level Electron files — earlier desktop prototype

## License

SubBeam is licensed under Apache-2.0. See [LICENSE](LICENSE).

The SubBeam logo and app icon were created for this project and are included under the same license. Product names and trademarks mentioned in the app, including Netflix, Prime Video, and Max, belong to their respective owners; SubBeam is not affiliated with or endorsed by them.
