# Jellyfin: Binge Pilot for Jellyfin servers

Status: phase 1 in code (branch `jellyfin`, 2026-12-15): the `jellyfin/` module and the sign-in screen. Checked against Jellyfin 10.11.5 in Docker (desktop screenshots of sign-in, library wizard and Home), not yet on the Shield. The assessment below was written before any code. The plan items live in `docs/SPEC2.md` section 1 (Jellyfin, decided to go in); this file is the fuller picture behind them. It records what already fits, what needs work and what we must build ourselves. API details about Jellyfin are from memory and must be checked against a real server (marked **verify**).

## Why
- **Jellyfin is where Plex users go.** People leave Plex over the 2025 price rise, remote streaming that now needs a paid pass, the app redesign, the push toward ads and Discover, and privacy incidents. Jellyfin is free, open source, and needs no cloud account.
- **Jellyfin's weak spot is its clients, Android TV above all.** The project put its effort into the server. The clients feel like web pages, transcode more than they should, and handle subtitles poorly. Many people use Kodi with an add-on just to get good playback.
- **Binge Pilot is built for exactly that gap:** smooth direct play on weak hardware (Media3 + FFmpeg), a UI made for the remote, and SubPilot.
- **Positioning:** not "Plex or Jellyfin" but "the same player and the same SubPilot, on whatever server you have". The rule from `CLAUDE.md` holds on every server: only your library, no Discover, no ads, no streaming-service suggestions.

## Where the code stands
The architecture is ready for this.
- `core/MediaServer` was written with Jellyfin in mind: `ServerKind.Jellyfin` and `ListKind.Favorites` already exist, and `PersonalList` covers favorites.
- Screens hide what a server lacks through `Features`. They never ask which server it is.
- Outside the `plex/` module, only these files know about Plex:
  - `AppContainer`: builds `PlexMediaServer`; the saved prefs and tokens assume Plex.
  - `LoginScreen`: plex.tv/link.
  - `ServersScreen`: GDM discovery and plex.tv resources.
  - `ProfilesScreen` and `ServerMenu`: Plex Home.
- These don't know which server they talk to, and need nothing new:
  - The player: Media3, FFmpeg, mpv, the TS fix, track choice.
  - SubPilot, sync and translation.
  - Reports, Crumbs, WatchNext.

## Works almost as is (a matter of mapping API calls)
| Feature | Jellyfin |
|---|---|
| Libraries, browse, sort, genres, filter by person | `/Items` with `SortBy`, `GenreIds`, `PersonIds` |
| Continue watching | `/UserItems/Resume` + `/Shows/NextUp`, merged by us (Plex gives one list) |
| Recently added, similar, search, people | `/Items/Latest`, `/Items/{id}/Similar`, `searchTerm`, `/Persons` |
| Seasons and episodes | `/Shows/{id}/Seasons`, `/Shows/{id}/Episodes` |
| Watched, progress, now playing | `/UserPlayedItems`, `/Sessions/Playing`, `/Progress`, `/Stopped` |
| Favorites (instead of the Watchlist) | `IsFavorite`; `PersonalList` already fits. Every entry is local. |
| Server-resized images, with blur | `/Items/{id}/Images/{type}?fillWidth&fillHeight&blur` |
| Direct play | `/Videos/{id}/stream?static=true`; supports Range |
| Theme music | `/Items/{id}/ThemeSongs` (only when theme files exist) |
| Delete, refresh | `DELETE /Items/{id}`, `POST /Items/{id}/Refresh`; need admin rights |

## Works unchanged
These read the file over HTTP Range. They only need `fileUrl` and work against any server that serves the file itself.
- `MkvCues`: subtitle times and text read from inside the MKV, for sync.
- `ServerAudio`: the audio referee.
- On-device translation (Opus-MT).

## Needs work, the way is clear
1. **Sign-in.**
   - **Quick Connect:** the TV shows a code and the user approves it from a phone or browser. It is the same experience as plex.tv/link.
   - **Username and password** as a fallback.
   - **Verify:** whether Quick Connect is on by default.
2. **Finding servers.**
   - **Local network:** Jellyfin answers a UDP broadcast on port 7359 ("who is JellyfinServer?"). It takes the place of GDM.
   - **By address:** typed in by hand, as with Plex today. Per `CLAUDE.md` we stay on the home network (no relay), and Jellyfin has no cloud that lists servers anyway.
3. **Profiles.**
   - Public users (`/Users/Public`) take the place of Plex Home.
   - Switching user means signing in again, with a password and no PIN.
4. **Auth on URLs.**
   - Media3 and mpv can take the token as a header: `StreamSource.headers` covers that.
   - `ServerAudio` and `MkvCues` read plain URLs.
   - **Decide:** token in the query vs. headers everywhere. **Verify** which forms the current server version still accepts.
5. **`AppContainer` and saved state.**
   - Save the server kind next to the address and token.
   - Build the matching `MediaServer`.
   - Keep per-server settings keyed by server id, as today.
6. **Server conversion** (AC3 audio, AV1 the device can't decode).
   - `POST /Items/{id}/PlaybackInfo` with a DeviceProfile returns an HLS `TranscodingUrl`.
   - `stopStream` is `DELETE /Videos/ActiveEncodings`.
   - It works, but it is a different model from Plex's, so this part is written from scratch.
   - Per `CLAUDE.md` it stays a fallback, never the default.
7. **Seek previews (trickplay).**
   - Jellyfin (10.9+) stores tile sheets (a grid of frames per JPEG), not BIF.
   - Needs a new `PreviewIndex` that cuts one frame out of a tile, without decoding whole sheets more often than needed on a 2GB device.
   - Only there when the admin turned trickplay on for the library.
8. **Letter jump (`letters`).**
   - No endpoint counts titles per first letter.
   - Either build it from a light name list (fields trimmed), or return empty and the UI hides it.

## There, but only with server plugins
- **Skip intro / credits:**
  - The API exists: Media Segments, 10.10+.
  - The data comes from a plugin such as Intro Skipper.
  - Without it, `Features.markers` is false and the button doesn't show.
- **Remembered audio/subtitle per item:**
  - Jellyfin doesn't keep this per item the way Plex does.
  - Remember it on the device, in `LocalStore`, keyed by server and item.

## What we build ourselves: SubPilot on the device
SubPilot is far more than downloading:
- It picks human subtitles first.
- It syncs them against embedded subtitles, an English subtitle or the audio itself.
- When no subtitle exists in the user's language, it translates one on the device.

Only the first step, search and download, depends on the server.

**Today (Plex):**
- Plex searches OpenSubtitles under its own agreement.
- It saves the file next to the video and returns a new track.
- SubPilot uses this heavily: it downloads several candidates, compares their sync and removes the losers.

**On Jellyfin this can't be relied on:**
- Subtitle search exists only if the admin installed the OpenSubtitles plugin and set it up with their own OpenSubtitles account.
- Downloads count against that account's daily quota.
- Saving needs subtitle-management rights and write access to the media folder.

**So SubPilot talks to OpenSubtitles directly from the device:**
- It searches with the app's API key, as today (search only).
- It downloads **only with the user's own OpenSubtitles account** (decided 2026-12-15). The app key never downloads; the `CLAUDE.md` rule from 2026-12-13 stands.
- It keeps the files in a local subtitle cache.
- It side-loads them into the player (Media3 `SubtitleConfiguration`, mpv `sub-add`).
- It still uses subtitles that already sit next to the file on the server, and embedded ones, before downloading anything.
- The same piece serves the planned local-folder source ([LOCAL_SERVER.md](LOCAL_SERVER.md)) and SMB, so it pays off for every source without a subtitle service of its own.

**Quotas are not a reason to drop any of this.**
- Sync against embedded subtitles or the audio costs no downloads.
- Translation usually needs one English subtitle per episode.
- To save downloads:
  - Prefer hash matches (`perfectMatch`), which are usually right the first time.
  - Cache what was downloaded.
  - Try fewer candidates when the quota runs low.
- The quota is the user's own account's. Someone who binges past the free limit buys VIP; there is nothing for us to do about it.
- **Verify:** the daily download limit of a free account, and how long a login token lasts.

**OpenSubtitles sign-in (new):**
- Settings › Subtitles gets an "OpenSubtitles account" row: username and password, sign in, signed-in name, sign out.
- The app calls `/login` with the app key and the user's credentials and keeps the token in `TokenStore` (Keystore AES-GCM on the TV).
  - The password is kept only if the token expires and must be renewed without asking again. **Decide** after checking the token's lifetime; if kept, encrypted like the token.
  - On the desktop, `SavedPrefs` is plain text today (TODO: DPAPI). That TODO has to be done before a password is stored there.
- Typing with the TV remote is slow. Keep it to one screen with two fields. The desktop has a keyboard.
- Show what is left of today's quota (the API returns it with each download), so a user knows why SubPilot stopped downloading.
- **Without an account on Jellyfin**, SubPilot still:
  - Uses subtitles already next to the file or inside it.
  - Syncs them.
  - Translates from an English text subtitle inside the file.

  It only can't download. The subtitle window says so once, with a pointer to the account row.
- **On Plex nothing changes:** Plex keeps downloading through its own agreement. The account matters only for sources without a subtitle service: Jellyfin, local folders, SMB.

## Not doing
- **The official Jellyfin Kotlin SDK.** It brings Ktor and more weight. A hand-written module in the style of `plex/` (about 1,200 lines there) stays light on a 2GB Shield and uses the OkHttp + kotlinx.serialization we already ship.
- **Copying Plex-only ideas.** Plex Home PINs and Watchlist entries "not in library" have no Jellyfin counterpart; `Features` and `PersonalList` already hide them.
- **Discover, suggestions, anything from outside the library.**

## Order
1. **`jellyfin/` module.** Quick Connect and password sign-in, discovery, browse, direct play, progress reporting, favorites. This alone is a usable product.
2. **SubPilot on the device.** OpenSubtitles direct, a local subtitle cache, side-loading, and the OpenSubtitles account sign-in that downloads need. This is the feature that sets us apart, and it is reused by local folders and SMB.
3. **Then:** server conversion, trickplay, Media Segments, and remembered tracks kept on the device.
4. **Emby.** Its API is close to Jellyfin's (Jellyfin started as its fork), so much of the module carries over.

## Testing
- Run a Jellyfin server in Docker on the VM with a few sample files (MKV with text and PGS subtitles, a .ts rip, HEVC/HDR, AV1).
- Run the desktop `RealServerTest`-style tests against it, as we do with Plex.
- Then check on the Shield: sign-in by Quick Connect, direct play, SubPilot end to end, memory during translation.

## Phase 1: what was built and checked (2026-12-15)
- **Module:** `jellyfin/` (`JellyfinAuth`, `JellyfinApi`, `JellyfinDiscovery`, `JellyfinMediaServer`, `Models`), about 700 lines, OkHttp + kotlinx.serialization only.
- **App:** a "Use a Jellyfin server" button on the Plex sign-in screen opens `JellyfinScreen`: servers found on the network, or an address (port 8096 by default), then the Quick Connect code with "Use a password" as the fallback (public users fill the name with one press). `Prefs.serverKind` remembers which server type is connected; sign out clears it.
- **Features on Jellyfin:** delete and refresh only for an administrator (or a user allowed to delete); no remembered tracks (the file's default track counts as selected); no server conversion yet, so a file the device can't play shows the error instead of falling back; no subtitle search yet, so SubPilot uses only what is inside or beside the file.
- **"Watchlist" reads "Favorites"** on Jellyfin (`listRes` in `ui/Components.kt`), in all eight languages.
- **Letter jump:** built on the device from a list of sort names (no images, no user data).
- **`.ts` files:** the direct-play URL ends in the file's extension (`/Videos/{id}/stream.ts`), so `TsContinuity` still applies.
- **Verified against 10.11.5:** Quick Connect is **on by default**; `ApiKey=` in the query is accepted (Range requests with no headers return 206); `/UserViews`, `/UserItems/Resume`, `/UserPlayedItems`, `/UserFavoriteItems`, `/MediaSegments` all answer; the `Authorization: MediaBrowser ... Token=` header works.
- **Not checked yet:** LAN discovery (the Docker server was not on the host network), Media Segments with real data (needs a plugin), playback on the Shield.

## Open questions
- **Quick Connect:** on by default (checked on 10.11.5). When it is off, the screen opens on the password form.
- **One app or two connections (decided 2026-12-15):** both, one active at a time. Every sign-in is saved on the device; the profiles screen lists everyone from every server (Plex Home profiles live from plex.tv, Jellyfin users signed in here) with the server under each name, and "Add a server". Picking someone on another server connects to it without signing out. Only users already signed in here are shown (no user list fetched from each server), and Jellyfin users have no local PIN.
- **Decided 2026-12-15:** downloads only with the user's OpenSubtitles account (see above); the app key stays search-only.
- **The OpenSubtitles plugin:** when it is installed on the server, do we use it or ignore it in favor of direct search?
