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

Open the `android` folder in Android Studio, install the Android SDK requested by the project, and build the `app` debug variant.

OpenSubtitles search and download require an OpenSubtitles API application key. Supply it as a private Gradle property named `opensubtitlesAppKey`, for example in your user-level Gradle properties file. Do not commit the key. Without it, the rest of the app can be built and used, but OpenSubtitles integration is unavailable.

## Phone remote

Start **Phone remote** in SubBeam on the TV, then open the address shown by the app on a phone connected to the same trusted Wi-Fi. The remote server runs on the TV's local network and is intended for a trusted home network, not public Wi-Fi. Stop the remote in SubBeam when you finish.

## Permissions and playback compatibility

SubBeam asks the user to allow display over other apps and, for automatic playback sync, notification access. These permissions are used for the subtitle overlay and playback session information. Android TV devices and streaming apps can restrict overlays or playback data, so behavior may differ by device and app.

## Project contents

- `android/` — Android TV app (primary project)
- Root-level Electron files — earlier desktop prototype

## License

SubBeam is licensed under Apache-2.0. See [LICENSE](LICENSE).
