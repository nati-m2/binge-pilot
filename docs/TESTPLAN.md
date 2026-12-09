# Automated device test plan (Shield over ADB)

A runbook for an unattended test session on the TV, a few hours long. Claude runs it with `scripts/tv.sh`. The plan is written so each step has a command, a pass condition and something saved as evidence.

**Time:**

| Part | Phases | Time |
|---|---|---|
| Core | 0–6 | ~3 hours |
| Everything | 0–9 | ~4.5 hours |
| Fixing what breaks, with re-checks | extra | 1–2 hours |

If time is short, run the phases in order and stop after phase 6.

## Quick run (~2 hours): the default

The user has watched for hours without trouble, so skip what daily use already covers, and test only what was never checked on the device or is a known risk.

| Order | What | From | Time |
|---|---|---|---|
| 1 | Setup: prefs-save, debug install, pick V2/V3 (4K HDR, Dolby Vision) and V5 (TrueHD/DTS) | Phase 0, steps 1–4 | 10 min |
| 2 | Memory: release build, `stress.sh player 10`, 4K HDR for 5 min with `mem` each minute. The 235MB reading is the known risk | Phase 6, steps 1, 3, 5 | 30 min |
| 3 | Server streaming: play V5 with conversion, 3 seeks, resume from 20 min, Next, no leftover session | Phase 4, steps 1–3 | 20 min |
| 4 | Subtitles: manual delay (log + position moving), re-download then delay, auto sync timing and sections vs the reference | Phase 5, steps 3–5 | 25 min |
| 5 | HDR and refresh rate: V2 and V3, one stats screenshot and `display` each | Phase 2, V2/V3 only | 15 min |
| 6 | Audio: V5 with `speakers=6` (AC3 from the server) and `speakers=2` (no conversion) | Phase 3, two rows | 10 min |
| 7 | Wrap up: restore, report | Phase 9 | 10 min |

**Skipped in the quick run:**

- The smoke test and the interface screenshots: used daily.
- Formats the user already plays: H.264, AV1, EAC3, AC3.
- VLC repeats, the network test, and random keys.

Fixing what breaks comes after, and the user decides.

## Ground rules

- **Before starting:** the TV and the Sonos are on, and nobody uses the remote.
  - Check with `tv.sh top`: if `PlayerActivity` is in front, the user is watching, so ask before starting.
- **Never do these:**
  - Mark watched or unwatched, delete, or refresh metadata on the user's items. Context-menu actions are tested only up to opening the menu.
  - Sign out or change the server.
  - Run `adb shell monkey` on browse screens: it can reach Delete and confirm it.
  - Random keys are sent **only inside the player** (Back leaves the player, and the run stops there).
- **Settings:** `tv.sh prefs-save` first; `tv.sh prefs-restore` last, even after a failure.
- **Resume points:** note `tv.sh resume-get <id>` for every item before playing it, and put it back with `tv.sh resume-set <id> <ms>` at the end. Playing even 20 seconds moves the server's resume point.
- **Plex calls:**
  - Set `PLEX_URL` (the server's LAN address, `http://<ip>:32400`) and `PLEX_TOKEN` in the environment. Never print, log or commit the token.
  - If no token is available, skip the server-side checks (`sessions`, `resume-*`) and say so in the report.
- **Known before the run (2026-12-09):** in playback the debug build measured 235MB PSS (native 49, java 33, GPU 73) on an H.264 1080p episode with E-AC3 passthrough. That is above the target, so check it in phase 6.
- **Evidence:** everything goes to `test-results/<date>/` (git-ignored): screenshots, logs, a `report.md`.
- **On a failure:** save the log (`tv.sh log > $OUT/<test>.log`), a screenshot and the item id. Keep going: one broken item must not stop the run. Fix bugs after the run unless one blocks the rest.

## Phase 0: setup (10 min)

1. Run `scripts/tv.sh connect` and `tv.sh top`. Confirm nobody is watching.
2. Run `tv.sh prefs-save`.
3. Install a debug build with `install.bat`. Needed for the test hooks `test_play` and `test_prefs` in `MainActivity`.
4. **Pick the test items** from the server, one of each where the library has it. Query `/library/sections`, then `/library/sections/<id>/all?type=1` (movies) and `type=4` (episodes), looking at `Media` (`videoCodec`, `audioCodec`, `audioChannels`, `videoDynamicRange` / `DOVIPresent`, `container`, `videoResolution`).

   | # | Kind | Known example |
   |---|---|---|
   | V1 | H.264 1080p, AAC 5.1, PGS subtitle | 17421 (Sherlock & Daughter S01E08) |
   | V2 | HEVC 4K HDR10 | find |
   | V3 | Dolby Vision (profile 5 or 8) | find |
   | V4 | AV1 | 2060 (3 Body Problem) |
   | V5 | TrueHD or DTS-HD surround | find |
   | V6 | EAC3 (DD+) 5.1 | find |
   | V7 | AC3 5.1 | find |
   | V8 | Stereo AAC / MP3 | find |
   | V9 | MPEG-2 or VC-1 (DVD / old remux), if any | find |
   | V10 | Styled ASS subtitles (anime) | find |

5. Record each item's resume point with `resume-get`. Write the table into `report.md`.

## Phase 1: smoke (10 min)

1. Cold start: `tv.sh start`.
   - **Pass:** the home screen appears in under 4s (`TotalTime`), and the screenshot `home` shows library tiles.
2. Navigate with keys: home → a library → a show → an episode page → Back ×3. Take a screenshot at each step.
   - **Pass:** no crash (`tv.sh crashes` is empty), and focus is visible on every screen.
3. Long OK on an episode opens the context menu: screenshot it, then Back. **Do not pick anything in it.**

## Phase 2: playback by format, Media3 (60 min)

For each item V1–V10:

1. Start with a clean log: `tv.sh log-mark`.
2. Play from 10 minutes in: `tv.sh play <id> 600000`. Wait 15s.
3. Gather evidence:
   - Screenshot `fmt-Vn-osd`.
   - Open stats with `key MENU` and screenshot `fmt-Vn-stats`, then `key MENU` again to close.
   - Run `tv.sh display` and `tv.sh audio`.
4. Seek: `key DPAD_RIGHT 3`, `key MEDIA_FAST_FORWARD`, `key DPAD_LEFT 2`. Wait 5s, then take a screenshot.
5. Run `tv.sh log "Media3Engine|BingePilot|Exo|error"` and save it.
6. Back out with `key BACK 3`.

**Pass:**

- Picture plays (the stats show the decoder and a rising frame count), and frames dropped are under 1%.
- For 24p and 25p content, the display mode changed to match.
- For HDR, the stats `Display:` line shows HDR, and `display` shows an HDR mode.
- Seeking resumes within 3s.
- Nothing in `crashes`.

**Expected limits** (record them, not failures): V9 may fail on Media3, and V10 will show plain text styling. A file that fails on the device should switch to server conversion with a toast (VLC was removed 2026-12-09).

## Phase 3: audio routes (30 min)

The Sonos gets HDMI ARC. This phase checks what leaves the Shield; the user checks by ear later.

| Setting (`test_prefs`) | Item | Expected on HDMI (`tv.sh audio`, stats "Audio") |
|---|---|---|
| `speakers=6,surroundVia=server` | V7 AC3 | AC3 passthrough |
| same | V6 EAC3 | EAC3 passthrough |
| same | V5 TrueHD/DTS | server converts audio only, AC3 5.1 passthrough, video direct stream; `tv.sh sessions` shows audio transcode, video copy |
| same | V1 AAC 5.1 | AC3 5.1 from the server |
| `speakers=2` | V5, V1 | no server conversion (`sessions` empty); PCM stereo |
| `speakers=2` | V8 | PCM stereo |

Pref keys are the stored names, not the Kotlin ones: `speakers` (2 / 6), `surroundVia` (`server` / `device`), `lang` (`en` / `iw`). Check `app/data/Prefs.kt` for others. Restore the user's values afterwards.

**Pass:** each row matches, and no conversion session is left on the server 30s after leaving the player.

## Phase 4: server streaming (HLS) (30 min)

With conversion forced (`speakers=6,surroundVia=server`, item V5 or V1):

1. Play from 0. Seek +60s, −30s and +10 min with `key DPAD_RIGHT` / `MEDIA_FAST_FORWARD`. Take a screenshot after each.
2. Leave, then play again with resume from 20 min: `tv.sh play <id> 1200000`.
3. On an episode, press Next (`key MEDIA_NEXT`) and wait for the next episode.
4. Pause for 3 minutes, then play.

**Pass:**

- Every seek resumes in under 3s, at the right time (the OSD shows the time).
- Audio stays in sync after seeks (check the stats, and note it for the user to confirm by ear).
- After leaving, `tv.sh sessions` shows no leftover session.
- The log has no HTTP 400 or 404 from `/transcode`.

## Phase 5: subtitles (45 min)

Item V1 (17421), which has an embedded English PGS track as a timing reference.

1. **Menu:** open the subtitles button (focus on the last OSD button and press OK). Screenshot the menu. Use Previous/Next and check the name notice. Use Off.
2. **Download:** Download subtitles → Hebrew. Screenshot the dialog and pick the first result.
   - Then the log shows `side subtitle side:N: <n> lines, drawn here`.
3. **Manual delay:** open the delay bar and press right ×10.
   - The log shows `subtitle delay 1000ms, drawn here`, and the playback position keeps moving the whole time (no pause, no reload).
   - Take screenshots at 0 and +1.0s on the same line, showing the change.
4. **Re-download:** download another Hebrew result, so the server deletes the first file. Press the delay again.
   - The log shows `SubtitleGone` being handled and the new file loaded, and the delay still works.
5. **Auto sync:**
   - On a file with an embedded text subtitle (Vikings S5E4, 16853), download Hebrew and run Auto sync.
   - Log: `ref sync: track …`, `auto sync true in …ms`, `sync sections …`.
   - **Pass:** done in under 3s; sections −43s, then −30s after about 10:12.
   - On a file without an embedded text subtitle (Dark Matter 10834, or PGS only: 17416): the menu has no "Auto sync".
6. **Look:** screenshot subtitles with the OSD up (lifted above the bar) and down. Change font, color and edge in settings, then screenshot.
7. **Server conversion:** play with `--ez test_fail true` (debug): after 3 s it switches to server conversion; check one subtitle line only (none burned into the video).
8. **Sync to English:** on 17421 (English PGS only inside) and 10834 (MP4, no subtitles inside), subtitles menu > "Sync to English subtitles" > Automatic. Logcat `en sync`: 17421 one try, "via image" z above 4, sections about -4 s then +23 s then +28 s. Afterwards the server must have the user's Hebrew selected again and no English left (check the item's streams). Pick a result by hand too.

## Phase 6: memory and leaks, release build (45 min)

1. Install release with `install.bat -Release`.
   - **Note:** the test hooks are debug only. Release runs navigate with keys (`scripts/stress.sh`), from a show or episode page.
2. Browse: home, then each library, scrolling to the end with `key DPAD_DOWN 30 0.2`. Run `tv.sh mem` after each.
   - **Target:** under 120MB.
3. Run `scripts/stress.sh player 20` (open, play 12s, leave; 20 times).
   - **Pass:** PSS after leaving stays flat (the growth over 20 runs is under 10MB), and playback stays under 160MB (180MB at 4K).
4. Run `scripts/stress.sh next 6` in an episode: quick Next presses.
   - **Pass:** only one player survives, and memory comes back.
5. Play a 4K HDR item (V2) for 10 min and run `tv.sh mem` every minute.
   - **Pass:** flat after the first 2 minutes.
6. Run auto sync during playback (debug build) and run `tv.sh mem` while it works.
   - **Pass:** under +15MB while it runs, and back afterwards.
7. Reinstall debug when done.

## Phase 7: stability (30 min)

1. **Player:** 10 minutes of random player keys (OK, arrows, ⏪/⏩, up/down panels, Menu), with no Back. Run `tv.sh top` every 50 keys; if the player is gone, record what happened before.
   - **Pass:** no crash and no ANR.
2. **Rapid open and close:** `tv.sh play` the same item 10 times without waiting.
   - **Pass:** one player and no leftover session.
3. **Network:** start playback, then stop and start the server's network if the user allows it (ask first; skip otherwise). The app should show an error and recover, not hang.

## Phase 8: interface (30 min)

1. In English (`lang=en`), screenshot: home, a library (grid, sort and filter open), a show, an episode, a person, Watchlist, Settings (each category), the player OSD, the tracks panel, the subtitles menu, the download dialog, and the delay bar.
2. Repeat in Hebrew (`lang=iw`).
3. Check each pair for these problems:
   - Cut or overlapping text.
   - Wrong direction (titles use `TextDirection.Content`; the seek bar is always LTR).
   - Missing translations (English words in Hebrew mode).
   - Focus that cannot be seen.

## Phase 9: wrap up (15 min)

1. Restore with `tv.sh prefs-restore`, put back every resume point with `resume-set`, and check `tv.sh sessions` is empty.
2. Leave the app on the home screen.
3. Write `report.md`:
   - A table of tests with pass/fail and an evidence link.
   - Bugs found, with steps to reproduce.
   - Memory numbers.
   - What needs the user's eyes and ears: HDR picture, lip sync, Sonos input format, subtitle timing by eye.
4. Copy the open bugs into `docs/SPEC.md`.
