# Releasing SubBeam

The current app version is `0.1.1` with Android version code `49`. The first signed release tag is `v0.1.1`. The tag version must match `versionName` in `android/app/build.gradle.kts`; increase both `versionName` and `versionCode` before preparing a later release. Android version codes must always increase.

## Download a test APK

Pull requests and pushes to `main` run the **Android build** workflow. A successful run uploads a debug APK artifact named `subbeam-debug-<run number>` and keeps it for 14 days.

1. Open the [Android build workflow](https://github.com/mustafakmal/subbeam/actions/workflows/android.yml).
2. Select a successful run for the branch or commit you want to test.
3. On the run summary page, download the `subbeam-debug-<run number>` artifact. GitHub downloads it as a ZIP; extract it to get `app-debug.apk`.
4. Sideload `app-debug.apk` on the Android TV for testing.

The latest main-branch build at the time these instructions were updated is [run 51206234872](https://github.com/mustafakmal/subbeam/actions/runs/51206234872). Its artifact is `subbeam-debug-12` and was available when checked.

Debug APKs use a test signing key. They cannot be installed as an update over the signed release APK. To switch from a debug build to a signed release, uninstall the debug build first; Android may remove its private app data.

## Set up signing once

Signed releases need a dedicated Android keystore. Create one and store it somewhere private:

```sh
keytool -genkeypair -v -keystore subbeam-upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias subbeam-upload
```

Back up the keystore and its passwords securely. Losing them prevents signing compatible app updates. Never commit the keystore or its passwords.

In the GitHub repository, open **Settings → Secrets and variables → Actions** and add these repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded keystore contents. On macOS, run `base64 -i subbeam-upload.jks | tr -d '\n'` and copy the output directly into the secret.
- `ANDROID_KEYSTORE_PASSWORD` — keystore password.
- `ANDROID_KEY_ALIAS` — `subbeam-upload`, unless you chose a different alias.
- `ANDROID_KEY_PASSWORD` — key password.

The release workflow checks that all four secrets exist, writes the keystore into the temporary GitHub runner directory, builds the signed APK, and removes the runner after the job.

## Publish the first signed release

1. Merge the release-ready code and documentation into `main`.
2. Confirm all four signing secrets are configured and confirm that `versionName` is `0.1.1` and `versionCode` is `49` in `android/app/build.gradle.kts`.
3. Make sure tag `v0.1.1` has not already been created. Then create and push it:

   ```sh
   git switch main
   git pull --ff-only
   git tag -a v0.1.1 -m "SubBeam v0.1.1"
   git push origin v0.1.1
   ```

4. Open **Actions → Android release** and check the run triggered by the tag. A successful run publishes `SubBeam-v0.1.1.apk` and its SHA-256 checksum on the GitHub Releases page.
5. Download the APK from the release and verify it against the checksum file before sharing it.

If the release workflow fails, fix the reported issue before retrying. To rebuild after a workflow-only failure, delete the failed tag remotely and locally, then recreate and push the tag after confirming the signing secrets and source are correct. Do not reuse a release tag after a release has been published.

## Build locally

From the `android` directory:

```sh
./gradlew :app:assembleDebug
```

The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`. Local release signing uses the same `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` environment variables as the GitHub workflow.
