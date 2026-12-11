# Subtitle engine: how it works inside

This document covers the **engine**: the algorithms, the components and their constants, and the numbers that were measured.
The **behavior** (which subtitle is chosen, what the window shows, what is kept, rules that must not break) is in [`SUBTITLES.md`](SUBTITLES.md).
The planned test bench: [`SYNC_BENCH.md`](SYNC_BENCH.md). What is not done yet: [`SPEC2.md`](SPEC2.md) section 8.

Updated: 2026-12-11.

---

## 1. The big picture

```
                 ┌────────── Reference: the film's timing ──────────┐
                 │ Text subtitle in the file   (MkvCues ← MKV index) │
                 │ English image subtitle      (PGS/VobSub, starts)  │
                 │ Checked English             (entext, on device)   │
                 └────────────────────────┬─────────────────────────┘
                                          │
 Subtitle to check ──► RefSync.align ──► Result(offsets, ratio, score, z) ──► sections in the player / shifted copy
                                          │
            RefPick: which English results to try, and which alignment to trust
            SubMatch: whether a search result belongs to this episode or movie at all
            SubPilot: the whole chain (reference → English → human → machine translation)
            MachineTranslator + SubText: translation on the device (ML Kit)
```

**The principle:** only **line times** are compared, never text or language (the alass idea). That is how a Hebrew subtitle can be synced against an English one, or a subtitle against a file's index, without reading a word.

**Nothing from syncing is saved on the server** [decided]. The device keeps only translations, the checked English, the English sync's choice and the manual delay (`LocalStore`, section 9).

---

## 2. Where the film's timing comes from

### `MkvCues` (core): line times from the Matroska index, without reading the file
- mkvmerge writes a cue point for every subtitle block, and for text subtitles also its duration. Image subtitles (PGS/VobSub) have no duration, so their lines come as zero-length ranges (`start..start`).
- Only the head, Info, Tracks and Cues are read: about 100KB for an episode, in a few Range requests to the server (`MediaServer.subtitleTimes`). A second SeekHead, usually at the end of the file, is read too.
- An index over 16MB is not read (a feature film's is well under 1MB).
- Returns null when the file is not MKV, has no index, or the track is not a subtitle track. **So syncing against a subtitle in the file works only for MKV.**

### `RefSync.references`: which subtitle in the file to use
- **Text** subtitles only (srt, ass, ssa, mov_text, webvtt). A forced (partial) subtitle is never used. SDH comes last.
- Order: the audio's language, then English, then the rest. Up to 3 are tried. One with fewer than 100 lines, or fewer than half the lines of the subtitle being checked, is skipped.
- **Why image subtitles are not a normal reference:** PGS gives only start events (two per line), and Hebrew line starts met them no better at the right shift than at a wrong one (Sherlock & Daughter, 2026-12-09). An **English** image subtitle is still used, but only as a referee for English (`RefSync.starts`, section 3).

### The reference in SubPilot (`SubPilot.reference`)
A text subtitle in the file (100 lines or more). Without one, an English image subtitle (`Ref.image = true`: starts only). Without that either, checked English (section 6).

---

## 3. `RefSync.align`: the alignment

### Step 1: ratio and overall shift (whole file, 50ms grid)
- Each subtitle becomes a "a line is showing" signal on a 50ms grid.
- For each common frame-rate ratio (1.0, 25/23.976, 23.976/25, 24/23.976, 23.976/24, 25/24, 24/25), an **FFT cross-correlation** (`Fft.kt`) over ±120 seconds.
- The highest peak gives the ratio and the overall shift. `z`: how many standard deviations the peak stands above the other shifts.

### Step 2: a shift per line
- For each line, on a 100ms grid around the overall shift (±60 seconds): the shift where it overlaps the reference most.
- One pass over all lines picks a path:
  - Staying at the same shift: no cost.
  - Moving 100ms (drift): a small cost (`DRIFT = 0.05`).
  - Any other jump (a cut, another edit of the film): cost `JUMP = 15`, worth about 15 lines. With 3, the intro and sparse stretches jumped back and forth (2026-12-09).

### Step 3: fine tuning
Each run between jumps is tuned at 10ms. The result: a shift for the start of every line.

### When not to trust the result
- `MIN_SCORE = 0.35`: the mean share of each line that lands on the reference. Below it, the reference does not tell.
- `MIN_Z = 4.0`: unrelated pairs reach up to 3.0, real ones 4.7 and up. Below the threshold `align` returns null.

### "Glued" lines and lines cut differently: by starts
- `glued`: in more than half the lines, each line stays until the next one starts (Amazon WEB-DLs, Leverage S1E2: 747 of 970). The gaps between sentences are gone, so matching whole lines gives a flat result. The starts still tell (z 8.3 there, against 4.0 needed).
- Lines cut differently (one Hebrew line spanning 2–3 English ones, The Ark S3E1): whole lines give a flat match (z 3.7, shift 0), starts a clear one (z 19, −0.2s).
- So when whole lines give no clear peak, alignment is by starts (`starts`: each line becomes 400ms from its start).

### Other RefSync tools
- `starts(times)`: lines as short starts. This is how an image subtitle is compared with a text one in the same language. Tested on 17421 (English text vs English PGS): z between 7.7 and 22, and the file's four sections were found.
- `compose(target, targetToVia, via, viaOffsets)`: chaining. A subtitle aligned to English, with the English aligned to the file: each line also takes the correction of the English line nearest to it.
- `inSync(offsets, 300)`: the subtitle is already in time, meaning at least 90% of lines within 300ms (the per-line pass leaves a few strays). Such a subtitle **stays as it is**.
- `cueTimes(text)`: line times from SRT, WebVTT (also without hours, "00:04.856") and ASS/SSA (centiseconds).
- `shift(text, cues, offsets)`: the text with each line moved, in the same format. A line between two reference lines takes the nearest one's shift.

---

## 4. How the result reaches the screen

- **Sections** (`setSubtitleSections`): the player draws a side-file subtitle itself (`manualId`, `renderManual`), at the position minus the section's shift, plus the manual delay. Checked every 50ms.
- **An engine without sections**, or a subtitle that is kept: a **shifted copy** (`RefSync.shift`).
- **Automatic sync keeps the manual tuning** on top of it. A sync the user asked for starts clean.
- **Progress ring in the corner:**
  - Green with ✓: done.
  - Blue: machine translation.
  - Yellow with "!": translated from English that could not be checked (section 6).
- **Check mode** (after a download, or "Smart sync" at the start of playback): a subtitle that is already `inSync` is not touched.

---

## 5. `RefPick`: sync by English subtitles (when the file has no text subtitle)

About 24% of files have no text subtitle inside. Then the reference is a downloaded English subtitle.

- **Order to try** (`rank`):
  1. A file-hash match (OpenSubtitles' `perfectMatch`). It stays first even when its name says another episode: one file named E08 was really E07.
  2. The release name closest to the file name (`nameScore`): release kind (WEB-DL and WEBRip of one service share timing more often than not), source, release group and episode. A negative score means another episode.
  3. The server's score.
- **How many:** `MAX_TRIES = 3`. Each try is a download on the server, 1–3 seconds. It stops early on a hash match that aligned, or on two results that agree (`done`).
- **What to trust** (`choose`): two results that agree (`agree`: most lines at the same shift, within 300ms), **from different releases** (`release`: two copies of one release prove nothing). Then a hash match. Then the first that aligned, which is a **guess**.
- **Referee from the file:** an English image subtitle in the file. The English is aligned to it by starts, the subtitle to the English, and the two are chained (`compose`).
- **Measured** (2026-12-09, 8 episodes): in each, at least one of the first five English results was timed to the file. The others were another cut or release.
- **The choice is kept** on the device (`enref`) and tried first next time. It does not count as checked by itself, since it may have been a guess. Known case: 10834, a wrong manual choice that was kept.
- **Open** (SPEC section 1): a guess shows green today, like a success. Planned: a yellow ring, and a "persistence" setting (2–5 tries).

---

## 6. `SubPilot`: the whole chain

Runs on any item, with or without a player (the next episode is prepared in the background). Full behavior: [`SUBTITLES.md`](SUBTITLES.md) sections 4–5 and 9.

1. **Reference** (section 2).
2. **Checked English** (`english`), kept in `entext`:
   - An English file next to the video on the server. With a reference it is checked against it; without one it is taken.
   - Otherwise: English search results, minus other titles' (`SubMatch`), in `RefPick.rank` order, with the kept choice first.
     - With a reference: the first that aligns to it.
     - Without one: a hash match, or two different releases with the same times (`inSync` within 500ms).
   - Nothing confirmed: the best ranked English, **unchecked** (`checked = false`; decided 2026-12-10). It is not kept, not used to check human subtitles, and Smart sync does not touch a translation made from it.
3. **A human subtitle in the language:** up to `MAX_TRIES` results (without a reference: only one, which must name the title). The first that aligns to the reference stays, shifted if needed.
4. **Machine translation** from the English, if no human subtitle passed.
5. **Putting the server back** (`restore`): the server keeps one downloaded subtitle per item, so tries replace each other. The user's download comes back, unless a human subtitle was chosen.

**Memory per show and language** (`showsubs`): after 2 episodes in a row with no human subtitle that passed, the search is skipped and it goes straight to translation (`skipHuman`); every 4th episode looks again. A success resets it.

**The next episode** is prepared 4 minutes before the end: a human subtitle stays on the server, and a translation is kept on the device and shown at once.

---

## 7. `SubMatch`: does a result belong to the title

Providers return results tagged to the wrong title, same-name shows, or loose matches when nothing fits.
- `fit` returns Yes, Other or Unknown from the release name. Other: another episode, a series for a movie, or a release name (episode mark or year) without a word of the title.
- In episode names, the words before the episode mark must be mostly the title's: "Killing.Eve.S01E04" is not "I've Been Killing Slimes", and "Secret.Level" is not "Solo Leveling".
- A hash match is always Yes. Names that say little (often Hebrew titles with no mark) are Unknown and are never hidden.
- `arrange`: per the setting, hides other titles' results or moves them to the end, dimmed.
- **Automatic download:** the name must mention the title (`mentionsTitle`). Known case: The 8th Son got a Hebrew subtitle of "tell.me.you.love.me".

---

## 8. Machine translation on the device

- **`MachineTranslator`** (ML Kit): English into the app's interface languages that ML Kit has. Today that is Hebrew; an interface language added to `Languages` gets it automatically.
  - One model per language, 30–40MB, downloaded once into the no_backup folder. It cannot ship inside the app.
  - One translation at a time (the player and the next episode's preparation share it).
  - Measured on the Shield, Hebrew: about 37 seconds an episode.
- **`SubText`:**
  - `parse`: lines with their text, from SRT, WebVTT and ASS/SSA. `toSrt`: back to SRT.
  - `flat`: all lines of a cue as one sentence, so the translator gets a whole sentence.
  - `tidy`: removes the "Untitled:" ("ללא שם:") ML Kit sometimes adds.
  - `ltrOrder`: the punctuation order Hebrew subtitle files use for left-to-right renderers.
  - `wrap`: back to two lines, at the space nearest the middle (42 characters).
- The translation is kept on the device (`mt`, per item and language) with the name of the English it was made from. When the English changes (`useEnglish`), translations made from another English are deleted.

---

## 9. What is kept on the device (`LocalStore`)

Folder `files/store`. Survives updates, removed with the app. One size cap for all of it (a setting); past it, the files least recently used go first.

| Kind | Key | What |
|---|---|---|
| `entext` | item | The checked English (name + SRT on the film's times) |
| `enref` | item | The English sync's choice (may be a guess) |
| `mt` | item-language | A translation, which English it came from, when, and whether it was checked |
| `showsubs` | show-language | Episodes in a row with no human subtitle |
| `subdelay` | file | Manual delay |

"Delete subtitle data" (in the options window): `SubPilot.forget` for one item, `forgetAll` for the whole device.

---

## 10. Unit tests (core, no Android)

`gradlew -PplexOnly :core:test`
- `RefSyncTest`: constant shift, frame-rate ratio, a cut in the middle, real pairs, a glued reference, refusing an unrelated subtitle and a starts-only reference, `compose`, `inSync`, `shift`, `cueTimes`.
- `RefPickTest`: release name parts, ranking, a hash match before another episode's name, SDH only when nothing else, agreement between releases (not one release twice), `choose`, `done`.
- `SubMatchTest`: same episode, another episode, another show with the same episode, a series for a movie, another movie, hash, a Hebrew name, one shared word that is not enough.
- `SubTextTest`: SRT, VTT and ASS, round trip, `ltrOrder`, `tidy`, `wrap`.
- `TrackMatcherTest`: matching the server's tracks to the engine's (language, codec, forced).

**Every failure found on the TV becomes a test.** The known episodes are in the comments next to the constants and in the sections above.

---

## 11. What was removed, and why

- **Sync by speech** (FFT on the dialogue channel, a model per line): removed on 2026-12-09 (`5078c6c`). Syncing against a subtitle in the file or against English is more accurate and cheaper. `Fft.kt` stayed and is used by step 1.
- **A manual "Sync" button in the window:** removed on 2026-12-11. SubPilot and Smart sync sync by themselves, and manual correction is done with the delay.
- **Saving a synced subtitle on the server:** researched and rejected. The user prefers no state on the server.
