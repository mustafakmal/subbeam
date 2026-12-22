# Releasing SubBeam

The app currently declares version name `0.1.1` and version code `49` in `android/app/build.gradle.kts`. A release tag must match the version name exactly, so the first release tag will be `v0.1.1`. Version code `49` is kept above the codes used by existing test installs so the release can update them. Increase both values for each later release; Android version code must always increase.

## Set up signing once

Android updates need the same signing key. Create and back up a dedicated upload key somewhere private:

```sh
keytool -genkeypair -v -keystore subbeam-upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias subbeam-upload
```

Do not commit the keystore. Add these repository secrets under **Settings → Secrets and variables → Actions**:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded contents of `subbeam-upload.jks` (`base64 -i subbeam-upload.jks | tr -d '\n'` on macOS)
- `ANDROID_KEYSTORE_PASSWORD` — keystore password
- `ANDROID_KEY_ALIAS` — `subbeam-upload` (or the alias you chose)
- `ANDROID_KEY_PASSWORD` — key password

The release workflow writes the decoded keystore to the temporary runner directory, builds the signed APK, and removes the runner after the job. Keep a secure backup of the keystore and its passwords; losing them prevents signing compatible app updates.

## Publish a release

1. Merge the changes to `main` and make sure the four signing secrets are configured.
2. Confirm `versionName` and `versionCode` in `android/app/build.gradle.kts` are the intended release version.
3. Create and push an annotated tag matching `versionName`. For the current version:

   ```sh
   git switch main
   git pull --ff-only
   git tag -a v0.1.1 -m "SubBeam v0.1.1"
   git push origin v0.1.1
   ```

4. GitHub Actions validates the tag, builds a signed release APK, calculates its SHA-256 checksum, and publishes both files with generated release notes on the GitHub Releases page.

The release workflow is tag-triggered and does not run for pull requests. The existing CI continues to publish short-lived debug APK artifacts for testing.
