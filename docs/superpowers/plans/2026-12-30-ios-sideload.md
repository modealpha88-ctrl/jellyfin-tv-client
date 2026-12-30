# Silvrflix native iOS implementation plan

> Required execution skill: executing-plans. Test first, build on macOS, review before release.

Goal: a separate native SwiftUI iPhone/iPad application, with an unsigned device IPA compatible with personal re-signing.
Architecture: shared Foundation-only Jellyfin client and Codable models in SilvrCore, tested with deterministic protocol fixtures; SwiftUI catalog, Keychain session and AVKit player in App; existing provider UI via WKWebView. Generate the native Xcode project reproducibly on macOS.
Tech: Swift 5.9+, iOS 16+, SwiftUI, AVKit, WebKit, Security, URLSession; no third-party runtime packages.
Spec: docs/superpowers/specs/2026-12-30-ios-sideload-design.md

Constraints: HTTPS-only remote server; no secrets in repository or external player URL; profile data and resume per user; do not change Android. Never claim physical device or actual provider playback without evidence.

- [ ] Add XCTest fixture for HTTPS normalization, path escaping, auth and API response, correct resume ticks; run red on CI.
- [ ] Implement Core.swift API and Codable models, including explicit playback negotiation, session reports, favorites, search, seasons, episodes.
- [ ] Implement Keychain session and app UI (login, home, search, library, series details, favorites, settings); use native AVPlayer for server-provided HLS with seek and progress; existing plugin UI in isolated WKWebView.
- [ ] Add native project, icon from Android assets, CI workflow validating Swift tests and building unsigned arm64 IPA; check its Info.plist, executable and bundle structure. Never claim it installs directly unsigned.
- [ ] Keep changes on separate branch, verify CI and publish only verified output. Document free personal signing/refresh steps and remaining limitations.
