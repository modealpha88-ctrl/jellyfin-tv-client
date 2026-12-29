# Silvrflix TV\n\n[Download the Android TV APK](https://silvr.devs.surf/#silvrflix-tv) · [Open Silvrflix](https://silvrflix.devs.surf)

A dedicated native Android TV client for a Jellyfin server with D-pad navigation, Jellyfin API playback, and a documented plugin compatibility layer.

## Build

Run `gradle assembleDebug`. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

On first launch, confirm [Silvrflix](https://silvrflix.devs.surf) or enter your own Jellyfin server URL. Existing profiles keep their saved server. The app is a native Android TV client with D-pad navigation, Jellyfin API playback, and plugin compatibility tracked in `docs/plugin-compatibility.md`.

## Signing

Do not commit a keystore. Add these GitHub Actions secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

The release workflow uses them to sign the APK. All four secrets are required for a tagged release. Main-branch builds produce an unsigned release candidate for inspection.

## GitHub releases

Pull requests and `main` pushes run validation in GitHub Actions. To publish an APK, merge to `main`, then push an annotated version tag such as `v0.4.0`. The tag workflow attaches the APK and plugin compatibility report to a GitHub Release.

See [docs/releasing.md](docs/releasing.md) for signing, tagging, and rollback procedures.

## Artwork\n\nThe navy launcher icon and TV banner use the Silvrflix mark and wordmark. Original app based on PHOENIXA by Hanson.\n