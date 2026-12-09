# Jellyfin TV Client

A dedicated Android TV client for a Jellyfin server. It loads the server's Jellyfin Web interface in a full-screen TV app so server-side custom CSS and web plugins can remain available, while keeping TV launcher and remote navigation support.

## Build

Run `./gradlew assembleDebug`. The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

On first launch, set the server URL in the app preferences implementation before release. The initial build is a functional shell for testing WebView compatibility, TV focus, fullscreen, Anime Hub, MegaPlay, and One Pace playback on the Skyworth TV.

## Signing

Do not commit a keystore. Add these GitHub Actions secrets:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

The release workflow uses them to sign the APK.
