# Plugin compatibility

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
| MegaPlay Web | In-app embeds on TV, plus native and Jellyfin Web options | TV Play opens the preferred Android embed when available. Use **Jellyfin player** from the embed toolbar to switch to the native player. The toolbar and pointer hide while idle. Press Menu or move the pointer to the top and press Up to bring back the toolbar. Provider playback and watch-progress sync require device verification. |
| MegaPlay YouTube | Adapter required if API is exposed | Discoverable content and external playback |
| OnePace | Audit required | Library, episodes, and playback |
| Stremio Add-ons | Adapter required if API is exposed | Catalog and playable stream resolution |
| Synthetiq Bridge | Audit required | API, metadata, and playback behavior |

Each release must update this file with the tested Jellyfin server version, plugin versions, test date, and pass/fail evidence.



