# Skyworth TV test build 1.0.12 (15)

Base is v1.0.11, commit fef252f9a3905590929e0bde0d11c3e493275161. The default repository branch was still at v1.0.10 at checkout.

## Installation and comparison

Use Jellyfin-TV-1.0.12-optimized-test.apk for the performance comparison. The test launcher is Jellyfin TV Test. The package com.modealpha88.jellyfintv.tvtest keeps sign-in, cached files and device preferences separate from the installed public client. Sign in with the same profile to see its server-side history. Playing media can update that account's progress normally. No server configuration changes are needed.

The diagnostics APK replaces the optimized test app under the same test ID. Both use the local Android test key. Use the diagnostic build only to identify bottlenecks. Its debug overhead changes performance. The production ID remains unchanged in normal builds. To build locally, run Gradle with -PtvSideBySide=true and tasks testDebugUnitTest assembleRelease assembleDebug. The packaged copies also use a test label in staging.

## Findings from the client

- Home already published successes independently in v1.0.11. It still queued all 12 catalog rows plus extra library rows. This build starts with 3, then requests up to 3 at a time near the visible end. Continue Watching, Next Episode, featured content and library navigation remain separate priority work. A shared limit of 4 applies to Home jobs, not every underlying HTTP request. Existing in-flight request sharing, image caches and the 15-minute catalog refresh remain in use. Playback progress stays fresh.
- Home parsing and filtering run off the TV UI thread. The hero indicator updates a graphics layer. Disabled backdrop motion no longer starts an infinite animation. Loaded TV cards stop shimmering, scale artwork requests to display pixels and avoid redundant focus effects. No explicit Home blur filter was found to remove.
- Codec capability discovery reuses one decoder list. Library provider discovery overlaps WebView setup, and teardown stops outstanding WebView loading. Hardware decoding remains preferred by default. Existing Media3 buffer thresholds, HLS timestamp handling and the audio clock were retained because no measured starvation or discontinuity justified changing them.

## Playback routes and sync

- TV library playback normally tries WebPlaybackActivity first. Eligible server embeds use WebView. The direct catalog chooser includes Viduki, Vidora for numeric IDs, VidSpark and VidSrc. This differs from the generic server resolver, which excludes Viduki and One Pace. One Pace has no dedicated Android decoder. Inspect the actual native or web route for the selected item.
- AnimePlaybackActivity hosts an Anixo iframe. The separate full Jellyfin Web client controls its own playback. Provider progress and start parameters cannot shift audio separately. Exit provider fullscreen and use Menu → Audio Sync to reload, switch sources or try native playback where offered. Anime reload can require a manual seek.
- Jellyfin player, SyncPlay, local files, native HLS and ticketed external playback use Media3. Open Menu → Audio Sync. Audio earlier delays the picture relative to audio. Left/right changes timing live by 50 ms within ±5000 ms. Reset restores zero. Large changes can hold or skip frames. PCM stereo or preferred software audio disables encoded output. Offload requires compatible Android 10+ hardware and media. AudioTrack initialization/write failures trigger one automatic decoded retry per controller until settings change.

## Physical verification still needed

1. Compare three cold starts and three warm returns on each build. Time first usable row, first D-pad response, 10 rapid focus moves and first video frame. Scroll to the final library and back. Check retries, layout, profile switching and focus restoration.
2. On the diagnostic build capture adb logcat -v time TVPerf:D TVAudioSync:D AudioTrack:W AudioTrackPositionTracker:W '*:S'. TVPerf reports main-window frame duration, DNS, connection setup, time to headers, WebView load and first accepted progress. WebView iframe traffic is outside OkHttp. First progress is not first frame. Compare the same server over existing LAN and proxy URLs only where both are already available. Header timing includes network, proxy and server work. It cannot prove proxy overhead alone.
3. Compare the identical provider, rendition, audio track and timecode across devices using the TV's built-in speakers. Check startup, forward/back seeks, Continue Watching resume, pauses, rebuffering, HLS boundaries, provider changes, fullscreen and 5/15/30-minute playback. Repeat with AAC, AC-3 and E-AC-3, changing only one output setting at a time. Log audible lag against a known flash/click reference. Test TV sound processing independently.
4. TVAudioSync reports decoder and AudioTrack configuration, underruns, frame drops, buffering time and timestamp samples. Input PTS includes queued audio and different time origins can apply. These values cannot directly measure post-processing delay inside the speakers.

No physical TV was attached. No exact hardware, network, proxy or audio root cause and no speedup percentage have been verified.
