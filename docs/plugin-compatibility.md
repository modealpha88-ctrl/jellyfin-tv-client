# Plugin compatibility

Version 1.0.36 allows only validated Videasy URLs to use the new sandbox exception. Version 1.0.35 adds a sandboxed Videasy fallback and uses the MegaPlay Web 0.11.19.0 anime mapping endpoint. An unavailable mapping falls through to existing sources. Audio track availability depends on the embed.

Version 1.0.34 uses Jellyfin user data bookmarks for embedded videos without runtime metadata. Tested against the Silvrflix server with an episode paused at 9 minutes 33 seconds.

Version 1.0.33 targets MegaPlay Web 0.11.14.0 for BingeAPI, Yildun priority and the local AniFlow handoff. The Android and Android TV release shares the original package ID.

Version 1.0.13 uses the existing Anime Hub handoff and launch APIs for Automatic, Sora and Zozo. No plugin update is required for servers already supporting these preferences. Tests cover server URL validation and playback progress during recovery. Live Skyworth playback remains unverified.

Version 1.0.12 retains the v1.0.11 provider contracts. Local tests cover provider routing and progress guards. Live plugin and Skyworth playback were not tested for this release.

This matrix describes the installed Jellyfin server plugins found during the initial audit. A native Android TV client can consume server-side behavior exposed through Jellyfin APIs, media sources, channels, libraries, metadata, chapters, subtitles, or playback URLs. It cannot automatically load server DLLs or apply web-only CSS/JavaScript UI changes.

| Plugin | Initial status | TV validation target |
|---|---|---|
| Authorized Remote Anime | Audit required | Discoverable content and playback |
| Custom Tabs | Web-only / not native | Document unsupported native UI behavior |
| File Transformation | Audit required | Verify transformed media/API responses |
| Gelato | Audit required | Metadata, library, and playback behavior |
| JavaScript Injector | Web-only | Loads through the server’s Jellyfin Web page when opened from the TV playback error dialog. |
| Jellyfin Enhanced | Web-only / not native | Document unsupported native UI behavior |
| Jellyframe | Audit required | Chapters, playback, and metadata |
| JellySeerr | Adapter required if API is exposed | TV-safe request/discovery flow |
| Media Bar | Web-only / not native | Document unsupported native UI behavior |
| MegaPlay Web | In-app embeds on TV, plus native and Jellyfin Web options | TV Play opens the preferred Android embed when available. Use **Jellyfin player** from the embed toolbar to switch to the native player. The toolbar and pointer hide while idle. Press Menu or move the pointer to the top and press Up to bring back the toolbar. v1.0.7 accepts structured playback messages from the active HTTPS iframe, serializes Jellyfin session reports, protects existing resume positions from startup zeroes, and refreshes Continue Watching on return. Providers without real timestamp messages or working seek support cannot guarantee resume; the manual Jellyfin player remains available. Device verification is pending. |
| MegaPlay YouTube | Adapter required if API is exposed | Discoverable content and external playback |
| OnePace | Audit required | Library, episodes, and playback |
| Stremio Add-ons | Adapter required if API is exposed | Catalog and playable stream resolution |
| Synthetiq Bridge | Audit required | API, metadata, and playback behavior |

Each release must update this file with the tested Jellyfin server version, plugin versions, test date, and pass/fail evidence.




## Native discovery follow-up

Adds registered-library Anime Hub and grouped search. Anime is discovered through named anime libraries or Anime metadata. My List uses Jellyfin favorites; History and Continue Watching use Jellyfin user data; Schedule shows library premiere dates, not a live provider schedule. Streaming rows use explicitly named registered streaming libraries. MegaPlayWeb's web-only catalog, watchlist, provider search and schedule endpoints still require a verified server contract. No new provider resolver or playback changes. Device and live server validation pending.

## Audited MegaPlay Web 0.10.5.0 integration (2026-12-11)

Server source audit matched the installed Windows DLL and verified protected route challenges on Jellyfin 12.4.0. Native catalog browse/search, rankings, episode rails, details, airing schedule, profile list/history reads and explicit list/favorite writes now use the documented `/MegaPlayWeb` JSON routes. Unified search adds separate anime, streaming and VidSpark result lanes. Discovery permission denials are not bypassed. Catalog identity stays separate from Jellyfin UUIDs; a remote result with a server-provided ItemId must pass an authenticated library detail lookup before opening the existing player path. Catalog-only episode playback, provider preference sync, profile progress reporting, following writes and explicit episode marks remain pending; no provider URLs are resolved or opened by the catalog client. No authenticated live-device tests have yet been performed. Audit examples include reconstructed source-schema payloads, not live authenticated responses.

## v1.0.9 catalog playback handoff

Merged PR #8 (f0f2370) after successful Android CI run 48865630983: compilation, Gradle checks including unit tests, lint, and APK generation passed. Adds the authenticated MegaPlay Web 0.10.6.0 handoff for eligible whole-number anime episodes, player-only iframe activity, Sub/Dub controls, origin-checked progress events, manual resume seeking and startup position protection. Fractional episodes remain catalog-only. Existing Jellyfin playback is unchanged. The server console supplied by the user shows Jellyfin 12.4 loading MegaPlay Web 0.10.6.0 after launching with the opt-in environment variable. Authenticated handoff, live playback, actual progress callbacks and phone/tablet/TV behavior remain unverified. Server enablement is process-scoped unless separately configured. This is a signed device-testing update, not evidence of live playback compatibility.

## Catalog movie and episode playback

Unlinked Streaming and VidSpark search results open a direct provider chooser. Viduki, VidSpark and VidSrc accept TMDB or IMDb IDs. Vidora requires TMDB. Select season and episode manually for shows. Press Menu, then Change server to switch. These choices are built into the client and do not read per-item MegaPlay settings. No library item is created and no Jellyfin progress is posted. Registered playback and Anime Hub keep their existing rules. Live provider availability and TV playback remain unverified.
