# Binge Pilot

A light **Plex and Jellyfin** client for **Android TV / Google TV** (Android 11 or newer), **Android phones** (beta) and Windows. It runs on any Android TV device: tested on an NVIDIA Shield 2019 (2GB RAM) and a CHiQ TV, and tuned to stay light on low-memory boxes.

**Install on the TV (no computer needed):**
1. Install **Downloader** (by AFTVnews) from the Play Store on the TV.
2. In Downloader, type the code **`6232092`** (or the full address: `https://github.com/nati-m2/binge-pilot/releases/latest/download/binge-pilot.apk`).
3. Allow Downloader to install apps when Android asks, then press Install. You can delete the downloaded file afterwards.

Or download the APK from [Releases](https://github.com/nati-m2/binge-pilot/releases) and install it with a file manager or `adb install`. After that the app **updates itself**: on start it offers a newer release, and Settings › Diagnostics has "Check for updates", and the update channel: Stable, or Beta for versions that come earlier and may be less stable. Allow "Install unknown apps" for Binge Pilot once (or `adb shell appops set app.bingepilot REQUEST_INSTALL_PACKAGES allow`). On Android 12+ updates install without a question; on Android 11 the system asks to confirm.

**On a phone (beta):** download [`bingepilot-mobile.apk`](https://github.com/nati-m2/binge-pilot/releases/latest/download/bingepilot-mobile.apk) in the phone's browser (Android 11 or newer, 64-bit), open it, and allow the browser to install apps when Android asks. It offers newer versions too: the browser downloads the file, and you open it to install. Downloads for watching offline go on after you leave the app (Android 14 or newer; before it, keep the app open).

**Plex and Jellyfin, at the same time.** Connect a Plex server, a Jellyfin server, or both on the same device. Every profile from every server (Plex Home members and Jellyfin users) is on one "Who's watching?" screen: pick one and you are in its library. The player, subtitles and SubPilot are the same on both, and each profile keeps its own libraries.

It shows **only your own content**: no Discover, no free movies or Live TV from Plex, and no streaming-service suggestions. The Plex Watchlist (or Jellyfin favorites) is the only exception, and items not on your server show "Not in library". Playback is **home network only**: local connections only, with no relay.

![Home screen](docs/screenshots/home.jpg)

<table>
<tr><td width="50%"><img src="docs/screenshots/movie.jpg" alt="Movie page: tech details, audio and subtitles, cast"><br><sub>Movie page: tech details, audio and subtitles, cast</sub></td><td width="50%"><img src="docs/screenshots/subtitles.jpg" alt="Subtitles window: SubPilot, what the player has, downloads"><br><sub>Subtitles window: SubPilot, what the player has, downloads</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/player.jpg" alt="Player: chapters on the timeline, intro/credits skip, next episode"><br><sub>Player: chapters on the timeline, intro/credits skip, next episode</sub></td><td width="50%"><img src="docs/screenshots/context-menu.jpg" alt="Context menu (long OK or Menu)"><br><sub>Context menu (long OK or Menu)</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/library.jpg" alt="Library grid with filter, sort and A–Z jump"><br><sub>Library grid with filter, sort and A–Z jump</sub></td><td width="50%"><img src="docs/screenshots/search.jpg" alt="Search across movies, shows, episodes and actors"><br><sub>Search across movies, shows, episodes and actors</sub></td></tr>
<tr><td width="50%"><img src="docs/screenshots/profiles.jpg" alt="Profiles from all your servers ("Who is watching?")"><br><sub>Profiles from all your servers ("Who is watching?")</sub></td><td width="50%"><img src="docs/screenshots/settings.jpg" alt="Settings"><br><sub>Settings</sub></td></tr>
</table>

**The phone app (beta)**

<table>
<tr><td width="25%"><img src="site/img/phone-home.jpg" alt="Phone: home"><br><sub>Home</sub></td><td width="25%"><img src="site/img/phone-movie.jpg" alt="Phone: movie page"><br><sub>Movie page</sub></td><td width="25%"><img src="site/img/phone-show.jpg" alt="Phone: show page"><br><sub>Show page</sub></td><td width="25%"><img src="site/img/phone-downloads.jpg" alt="Phone: downloads"><br><sub>Downloads</sub></td></tr>
</table>

<sub>The films in the screenshots are Blender Foundation open movies (CC BY).</sub>

## Features

**Browsing**
- **Plex:** sign in with a plex.tv PIN, then pick a server: found on the network, from your account, or added by address.
- **Jellyfin:** the server is found on the network (or added by address); sign in with a Quick Connect code or a user name and password.
- **Both at once:** add as many servers as you like from "Add server". A "Who is watching?" screen shows every profile from all of them (Plex Home members, with a PIN pad, and Jellyfin users); switching profile connects to its server. Settings › Connections lists the servers.
- **Home:** your libraries as tiles, continue watching, recently added. Choose and order the libraries in a setup wizard; each profile keeps its own choice.
- **Library grid** with sort, filter and an A–Z jump bar.
- **Show, episode, movie and cast pages:** tech details, audio and subtitle tracks, cast, "More like this", theme music on show pages.
- **Search** across movies, shows, episodes and actors, with the TV's voice search.
- **Watchlist** from plex.tv (Plex) or favorites (Jellyfin); items not on your server show "Not in library".
- **Context menu** (long OK or Menu): mark watched/unwatched (episode or season), playback settings, subtitles off for a show or season, refresh metadata, delete (with confirmation), go to show or library.
- **Card rows:** a focused card shows its full name, and rows can wrap from the last card back to the first (setting).
- **Play Next** row on the Android TV home screen.
- **Interface languages:** English, Hebrew, Spanish, French, German, Portuguese, Russian and Arabic (Hebrew and Arabic right to left), chosen inside the app.

**Playback**
- **One engine:** Media3 (ExoPlayer) with FFmpeg for what Android can't decode (AV1, 10-bit video, DTS, TrueHD). A file the device still can't play is converted by the server, from the same point (Plex; not yet on Jellyfin).
- **Intro and credits skip**, next/previous episode, and the next episode prepared before the end.
- **Chapters** as a row of pictures above the seek bar, and **seek previews** while scrubbing.
- **Refresh-rate matching**, HDR10 and Dolby Vision, and a stats overlay (decoder, display, HDR, bitrate, memory).
- **Sleep timer** and **night mode** (quieter loud scenes, clearer dialogue), when turned on in Settings.

**Subtitles**
- **SubPilot, automatic subtitles:** for each episode, a human subtitle in your language that is checked against the film's timing; if none fits, an AI translation of an English subtitle that does. The next episode is ready before this one ends, and each show remembers what worked.
- **AI translation on the device** with opus-mt (Helsinki-NLP), into the app's languages: it phrases like a subtitle. ~95 MB a language, downloaded once. No cloud, a few minutes an episode; while it runs it uses up to about 200 MB more memory. Every machine translation carries a short credit line. A finished one is saved on the Plex server too (a setting), for your other devices, and one made by a weaker model than yours is made again while you watch. The opus-mt files are built by `models/` (see `models/README.md`) and served from the `opus-mt-1` release.
- **Automatic sync** of any subtitle file to the film (below), with a small progress ring while it works.
- **One subtitles window** from the player's subtitles button: SubPilot, off, translate, which English to translate from, the subtitles the player has (each tagged with where it comes from) and search results to download. One page per subtitle language.
- **Your own OpenSubtitles account** (Settings › Subtitles › Downloads), signed in once on the device like in Kodi: downloads come from it first, on any server; the server's own search (Plex, or the OpenSubtitles plugin on Jellyfin) is used when it finds nothing.
- **Several subtitle languages**, results of another show or episode hidden or dimmed, and subtitles off per show or season.
- **Look:** font, size, color and edge. **Delay** applies instantly, without pausing, and is kept per file.

## Audio

Tuned for a soundbar or amp on HDMI ARC.

- Dolby Digital and DD+ (including Atmos) go out as **passthrough**. DTS only when you choose "Dolby + DTS".
- Stereo in other codecs is decoded on the device to PCM.
- Surround in a codec the receiver does not take (TrueHD, DTS, AAC 5.1): the server converts **only the audio** to AC3 5.1, and the video streams as is (Plex; not yet on Jellyfin).
- With a 2.0 speaker setup, or "decode on device", the server never converts audio.

## Subtitle sync

Downloaded subtitles are often made for another release, so their timing is off: a few seconds, a different frame rate, or a different offset in each part when the edit differs. Only **line times** are compared, never the text, so a Hebrew subtitle can be synced against an English one.

1. **The film's timing.** A text subtitle inside the file: for a Matroska file the app reads only the file's index (about 100KB with HTTP range requests); the server does no work. Without one, an English subtitle is downloaded and checked, against an English image subtitle in the file, a file-hash match, or two releases that agree.
2. **Alignment.** FFT cross-correlation over the whole file finds the frame-rate ratio and the overall shift; a per-line pass follows drift and cuts; each section is tuned to 10ms.
3. **Confidence.** The match must stand out clearly, or nothing changes. A subtitle already in time is left as it is.
4. **Drawing.** Each line is drawn with its own section's offset, and the manual delay adds on top. Nothing is saved on the server.


## Remote in the player

| Key | Action |
|---|---|
| OK | Show the controls; OK again (on Play) pauses |
| ← / → | −10 / +10 seconds |
| ⏪ / ⏩ | −30 / +60 seconds |
| ↑ | Audio and options (tracks, subtitle delay, sleep timer, night mode, stats) |
| ↓ | Show the controls |
| Subtitles button (last control) | The subtitles window |
| Menu / Info | Stats overlay |
| Back | Hide the controls, or exit |

## Project layout

| Module | What it holds |
|---|---|
| `core/` | Pure Kotlin: the neutral model (`Item`, `MediaVersion`, `Track`…), the `MediaServer` interface, `AudioPolicy`, `TrackMatcher`, and the subtitle engine (`RefSync`, `RefPick`, `MkvCues`, `SubMatch`, `SubText`). Screens and player talk only to `MediaServer`. |
| `plex/` | Pure Kotlin: the Plex implementation. Covers plex.tv sign-in, GDM discovery, local connection picking, the server API and HLS conversion. |
| `jellyfin/` | Pure Kotlin: the Jellyfin implementation (no SDK). Covers Quick Connect and password sign-in, UDP discovery, the server API, favorites, media segments and subtitles through the server's plugin. |
| `app/` | Android TV app: Compose for TV screens, the player and SubPilot (`player/`), diagnostics (`diag/`). Manual DI in `AppContainer`. |
| `mobile/` | Android phone app (beta): its own screens and player window, made for a finger. Everything else is compiled from `app/` as it is (`sharedSources` in `mobile/build.gradle.kts`), so a fix there serves both, and `app/` knows nothing of the phone. |
| `docs/` | `TRANSLATIONS.md` (adding an app language), release notes, mockups. |
| `scripts/` | `install.ps1` (build, keep, install over ADB), `make_icons.py`. |

**Stack:** Kotlin 2.2, AGP 8.13, minSdk 30, compile/target 36. Libraries: Compose for TV, Media3 1.11 + NextLib FFmpeg, OkHttp, kotlinx.serialization, Coil 3. The build is 32-bit (`armeabi-v7a`), which most Android TV devices run (the Shield runs only 32-bit apps); a device that is 64-bit only would need an `arm64-v8a` build.

**Memory budget:** under 120MB PSS while browsing and 160MB while playing. To stay there:

- Coil's image cache is capped at 24MB, with hardware bitmaps.
- The server scales images down.
- The player's buffer (60 to 70 seconds of film) comes on top while playing: half of what Android lets the app use, 64 to 128MB, reached by heavy files only.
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
install.bat -Device 192.168.1.30
```

Each build is kept in `dist\` with a timestamp. The version code is the build time in minutes, so every new build installs over the last one. Installs use `-r -d`, so going back to an older debug build works. The first time, accept the ADB prompt on the TV.

**Signing:** debug and release builds are signed with the project's release key when `~/.gradle/gradle.properties` has `bp.keystore`, `bp.keyAlias` and `bp.keyPass`; otherwise with the machine's debug key, which can't install over a released version.

**Releases:** push a tag `v<version>` and GitHub Actions (`.github/workflows/release.yml`) builds, signs and publishes `binge-pilot-<version>-<versionCode>.apk` (TV) and `bingepilot-mobile-<version>-<versionCode>.apk` (phone) as the latest release; the app's updater reads the versionCode from that name. Notes come from `docs/release-notes/v<version>.md` when it exists. Secrets: `BP_KEYSTORE_B64` (the keystore, base64) and `BP_KEY_PASS`.

Tests (no Android needed):

```bat
gradlew -PplexOnly :core:test :plex:test :jellyfin:test
```

## License

Copyright (C) 2026 natilab. Binge Pilot and SubPilot are free software under the [GNU GPL, version 3](LICENSE): you may use, change and share them, and a version you give to others must come with its source under the same license. It must also keep the credit described in [NOTICE](NOTICE):

> Includes SubPilot, from Binge Pilot by natilab (https://github.com/nati-m2/binge-pilot)
