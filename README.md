# Binge Pilot

A light Plex client for **Android TV / Google TV** (Android 11 or newer). It runs on any Android TV device: tested on an NVIDIA Shield 2019 (2GB RAM) and a CHiQ TV, and tuned to stay light on low-memory boxes.

**Install:** download the APK from [Releases](https://github.com/nati-m2/binge-pilot/releases) and sideload it (for example `adb install binge-pilot-0.1.0.apk`, or with a file manager on the TV).
Package: `app.bingepilot` (renamed from `app.playlon` on 2026-12-09; folder `binge-pilot`).

It shows **only your own content**: no Discover, no free movies or Live TV from Plex, and no streaming-service suggestions. The Watchlist is the only exception, and items not on your server show "Not in library". Playback is **home network only**: local connections only, with no relay.

![Home screen](docs/screenshots/home.jpg)

<table>
<tr><td width="50%"><img src="docs/screenshots/show.jpg" alt="Show page: seasons, cast, theme music"><br><sub>Show page: seasons, cast, theme music</sub></td><td width="50%"><img src="docs/screenshots/episode.jpg" alt="Episode page: tech details, audio and subtitles, season row"><br><sub>Episode page: tech details, audio and subtitles, season row</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/player.jpg" alt="Player: chapters, intro/credits skip, next episode"><br><sub>Player: chapters, intro/credits skip, next episode</sub></td><td width="50%"><img src="docs/screenshots/context-menu.jpg" alt="Context menu (long OK or Menu)"><br><sub>Context menu (long OK or Menu)</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/tv-series.jpg" alt="Library grid with filter, sort and A–Z jump"><br><sub>Library grid with filter, sort and A–Z jump</sub></td><td width="50%"><img src="docs/screenshots/search.jpg" alt="Search across movies, shows, episodes and actors"><br><sub>Search across movies, shows, episodes and actors</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/profiles.jpg" alt="Plex Home profiles ("Who is watching?")"><br><sub>Plex Home profiles ("Who is watching?")</sub></td><td width="50%"><img src="docs/screenshots/settings.jpg" alt="Settings"><br><sub>Settings</sub></td></tr>
</table>

## Features

- **Sign in** with a plex.tv PIN, then pick a server: found on the network (GDM), from your account, or added by address.
- **Library setup wizard:** choose and order the libraries shown on the home screen.
- **Screens:** home (libraries, continue watching, recently added), library grid (sort and filter), show, episode, cast member, watchlist, settings.
- **Context menu** (long OK or Menu): mark watched/unwatched, playback settings, refresh metadata, delete (with confirmation), go to show or library.
- **Theme music** on show pages.
- **Interface languages:** English (default) and Hebrew (RTL), chosen inside the app.
- **Player**, with two engines picked in settings:
  - **Media3** (main, default): ExoPlayer with FFmpeg audio through NextLib. New player features land here.
  - **libVLC** (fallback): for files Media3 cannot play (styled ASS, Hi10P, ISO/VOB). It gets fixes, not new features.
- **Player features:** intro/credits markers, chapters, next/previous episode, refresh-rate matching, and a stats overlay (decoder, HDR, display, memory).
- **Subtitles:**
  - Search and download through the server.
  - A PM4K-style subtitles button: download, delay, previous/next, off.
  - Look settings: font, color, edge.
  - Delay applies instantly, without pausing.
  - **Automatic sync** against a text subtitle inside the file (see below).

## Audio

Tuned for a soundbar or amp on HDMI ARC.

- Dolby Digital and DD+ go out as **passthrough**.
- Stereo in other codecs is decoded on the device to PCM.
- Surround in a codec the receiver does not take (TrueHD, DTS, AAC 5.1): the server converts **only the audio** to AC3 5.1, and the video streams as is.
- With a 2.0 speaker setup, or "decode on device", the server never converts audio.

## Subtitle auto sync

Downloaded subtitles are often made for another release, so their timing is off: a few seconds off, a different frame rate, or a different offset in each part when the edit differs.

1. **Reference from the file.** A Matroska file made by mkvmerge lists every subtitle line in its index (Cues), with start and length. The app reads only the header and the index with HTTP range requests (about 100KB). The server does no work.
2. **Alignment.** Only line times are compared. FFT cross-correlation over the whole file finds the frame-rate ratio and overall shift; a per-line path then follows drift and cuts; each section is tuned to 10ms.
3. **Confidence.** The peak must stand out (z ≥ 4) and the lines must overlap well, or nothing changes.
4. **Drawing.** Each line is drawn with its own section's offset. The manual delay still adds on top.

About one second on the Shield. "Auto sync" shows only when the file has an embedded text subtitle (not forced); image subtitles (PGS/VobSub) and non-MKV files are not covered. Code: `core/MkvCues.kt`, `core/RefSync.kt`.

## Remote in the player

| Key | Action |
|---|---|
| OK | Show the controls; OK again (on Play) pauses |
| ← / → | −10 / +10 seconds |
| ⏪ / ⏩ | −30 / +60 seconds |
| ↑ | Audio and subtitle tracks |
| ↓ | Show the controls (subtitles: the last button) |
| Menu / Info | Stats overlay |
| Back | Hide the controls, or exit |

## Project layout

| Module | What it holds |
|---|---|
| `core/` | Pure Kotlin: the neutral model (`Item`, `MediaVersion`, `Track`…), the `MediaServer` interface, `AudioPolicy`, `TrackMatcher`, `RefSync`, `MkvCues`. Screens and player talk only to `MediaServer`. |
| `plex/` | Pure Kotlin: the Plex implementation. Covers plex.tv sign-in, GDM discovery, local connection picking, the server API and HLS conversion. |
| `app/` | Android TV app: Compose for TV screens, players (`player/`), diagnostics (`diag/`). Manual DI in `AppContainer`. |
| `docs/` | `SPEC.md` (open work), `SPEC2.md` (future), `TRANSLATIONS.md`, mockups. |
| `scripts/` | `install.ps1` (build, keep, install over ADB), `make_icons.py`. |

**Stack:** Kotlin 2.2, AGP 8.13, minSdk 30, compile/target 36. Libraries: Compose for TV, Media3 1.11 + NextLib FFmpeg, libVLC 3.7, OkHttp, kotlinx.serialization, Coil 3. The build is 32-bit (`armeabi-v7a`), which most Android TV devices run (the Shield runs only 32-bit apps); a device that is 64-bit only would need an `arm64-v8a` build.

**Memory budget:** under 120MB PSS while browsing and 160MB while playing. To stay there:

- Coil's image cache is capped at 24MB, with hardware bitmaps.
- The server scales images down.
- No `largeHeap` and no DI framework.

## Build and install (Windows)

Requirements:

- Android Studio, for the SDK and JBR.
- On the TV: Developer options → **Network debugging** (Shield) or **Wireless debugging** (Android 11+: pair once with `adb pair`).

```bat
install.bat                 :: build debug, install on the TV, launch
install.bat -Release        :: R8 build, closest to real memory use
install.bat -List           :: builds kept in dist\
install.bat -Apk dist\<file>.apk
install.bat -NoBuild        :: reinstall the last APK
install.bat -Logcat         :: install, then follow the app log
install.bat -Mem            :: app memory (PSS) while running
install.bat -Device 192.168.0.20
```

Each build is kept in `dist\` with a timestamp. The version code is the build time in minutes, so every new build installs over the last one. Installs use `-r -d`, so going back to an older debug build works. The first time, accept the ADB prompt on the TV.

Tests (no Android needed):

```bat
gradlew -PplexOnly :core:test :plex:test
```
