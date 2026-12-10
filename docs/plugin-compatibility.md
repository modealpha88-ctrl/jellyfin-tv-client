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
| MegaPlay Web | Native ticket fallback, in-app embed player, and Jellyfin Web option | Check the native ticket and embed paths independently. On TV, choose **MegaPlay embed** on a movie or episode to load a provider advertised for Android. Provider playback and watch-progress sync require device verification. |
| MegaPlay YouTube | Adapter required if API is exposed | Discoverable content and external playback |
| OnePace | Audit required | Library, episodes, and playback |
| Stremio Add-ons | Adapter required if API is exposed | Catalog and playable stream resolution |
| Synthetiq Bridge | Audit required | API, metadata, and playback behavior |

Each release must update this file with the tested Jellyfin server version, plugin versions, test date, and pass/fail evidence.


