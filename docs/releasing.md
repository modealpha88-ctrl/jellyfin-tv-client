# Releasing

## Local verification

```powershell
gradle check lintDebug assembleDebug
```

## GitHub release

1. Update the app version and `CHANGELOG.md`.
2. Update `docs/plugin-compatibility.md` with tested server/plugin versions.
3. Merge the change into `main` through a pull request.
4. Create and push an annotated tag, for example `v0.4.0`.
5. The Android TV client workflow validates the commit, builds the release APK, and creates the GitHub Release.

## Signing secrets

Configure repository or environment secrets named `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`.

If the keystore secret is absent, the release build remains unsigned for internal testing. Never commit a keystore, server URL, API token, or plugin credential.

## Rollback

Use the previous GitHub Release APK for sideload rollback. If a tag is invalid, publish a corrected higher version code rather than reusing a released version.
