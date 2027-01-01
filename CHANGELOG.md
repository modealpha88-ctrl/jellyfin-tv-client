# Changelog

## 1.0.38

- Start BingeAPI movies and episodes in Zoom on supported WebViews. Keep Fit and Stretch available in Picture settings.

## 1.0.37

- Prefer Markab on BingeAPI for movies and TV. Keep other servers available for fallback and manual selection.

## 1.0.36

- Allow verified Videasy frames to open without the sandbox that blocks their player. Keep custom sources sandboxed.

## 1.0.35

- Try Videasy after BingeAPI for movies and TV. Keep Yildun first on BingeAPI.
- Prefer Videasy in Anime Hub for mapped episodes and retain alternate sources.

## 1.0.34

- Keep embedded videos with missing Jellyfin runtimes in Continue Watching after pause or exit.
- Clear the saved position on a confirmed playback end. Preserve the existing reporting path for known runtimes.

## 1.0.33

- Prefer BingeAPI with Yildun for movies and episodes. Keep manual selection and fallback.
- Sync verified playback events with Jellyfin and resume from the last saved position.
- Use the server-hosted AniFlow player for compatible anime sources.

## 1.0.32

- Replace the centered CC dialog with compact dark, corner-anchored player controls, scrollable tabs and inline options.
- Consistent focus-visible states for touch and TV remote navigation; no modal video dim.
- Keep existing subtitle cache, timing, appearance, fullscreen and authorization.

## 1.0.31

- Bring the Silvrflix web shared English subtitle cache to eligible Vidora episodes in the Android and TV embed player. Cached tracks are read across accounts; new searches follow server permissions and quota.
- CC Tracks, Timing and Appearance with per-profile preferences, alternate cached tracks, delay, text/background opacity and colors, font/weight/size, edge and position. Captions use the validated player clock and stay above embedded fullscreen.
- Compact scrollable overlay toolbar on both phone and TV, auto-hide after inactivity; keep existing native playback and SyncPlay.
- Physical phone and TV verification pending.

## 1.0.26

- SyncPlay embedded controls now overlay the video, auto-hide after 3.5 seconds of inactivity and return on touch or the TV Menu key.
- Provider fullscreen is enabled without removing the WebView, restarting playback or detaching the group. The established video remains tracked when its layout resizes.
- Solo playback and existing group transport are unchanged. Physical fullscreen verification remains pending.

## 1.0.25

- Allow SyncPlay groups to hand off embed-only titles to a compatible HTML5 player. Group play/pause and seek use the existing Jellyfin SyncPlay server commands and measured video state.
- No media URL extraction in group mode; only direct, seekable video in the selected trusted HTTPS iframe is controllable. Nested or non-controllable providers remain unsupported; switch sources rather than faking readiness.
- Group explicit MegaPlay action uses the shared playback queue; ordinary native and solo embed playback retain their existing paths.
- Both viewers must use a compatible app/player and source; physical two-device provider testing remains pending.

## 1.0.24

- Show a labeled Open in MegaPlay action on phone and tablet movie and episode detail pages, below the existing playback controls.
- Keep the equivalent TV action and existing saved-position behavior.
- Leave normal Play, download, watch state and server authentication unchanged.

## 1.0.22

- Introduce Silvrflix TV with a navy theme, silver wordmark and updated TV and phone artwork.
- Suggest https://silvrflix.devs.surf on first sign-in while retaining saved server addresses.
- Keep the production package and signing configuration for upgrades from v1.0.21.
- Publish one APK for Android phones, tablets, Android TV and Google TV through [silvrflix-app](https://github.com/modealpha88-ctrl/silvrflix-app/releases/latest).

## 1.0.17

- Synchronize Home catalogs with the server, with genre and franchise collections and a watchlist.
- Remove the Next Episode row from Home while retaining Android TV launcher synchronization.
- Preserve the v1.0.16 embedded playback, native handoff, and Continue Watching progress fixes.
- Requires live server and physical TV verification.

## 1.0.13

- On Android TV, the Anime Hub player keeps the Anixo iframe open during provider errors and allows a replacement stream to start without a second Play gesture.
- Press Menu to access the Anixo server picker. Automatic, Sora and Zozo reopen the same episode and audio track. Manual seeking may be needed after reopening.
- Protect the last confirmed position while the provider recovers. Physical Skyworth playback remains unverified.

## 1.0.12

- TV Home loads three catalog rows initially and fetches more as you scroll. Continue Watching and Next Episode retain priority.
- TV artwork requests follow display size. Card shimmer stops after loading, and provider discovery overlaps WebView setup.
- In the native TV player, open Audio Sync to adjust timing in 50 ms steps up to five seconds in either direction. The default is zero. PCM stereo and software audio are optional.
- Embedded player recovery options depend on the source. Independent audio delay is unavailable in cross-origin web players.
- Skyworth speaker timing and performance still need physical device verification.

## Unreleased

- CI validates pull requests and `main` builds.
- Version tags publish Android TV APKs through GitHub Releases.
- Release assets include the installed-plugin compatibility report.
