# Subtitles: behavior and engine

Updated: 2026-12-14 (chain refactored, section 7). Merged with the former engine document, `SUB_ENGINE.md`, 2026-12-12.
How a subtitle is chosen, what is shown, what is kept, and how the engine (reference, alignment, English, translation) works inside.
- **Read before any subtitle change, and update it in the same commit.**
- **[decided]**: set at the user's request. Do not change without asking.
- Future work: `SPEC2.md` section 8. Planned sync test bench: [`SYNC_BENCH.md`](SYNC_BENCH.md).

**Code:**
- `player/`: `PlayerActivity` (flow), `SubWindow` (the subtitles window, downloads), `PilotRunner` (SubPilot's runs, the next episode's preparation), `SubSync` (sync, delay, the ring), `PlayerTracks` (server tracks against the engine), `PlayerSession` (their shared state), `SubPilot` (the chain), `Media3Engine`.
- `data/MachineTranslator` (pieces in, cues out), `data/OpusMt` (opus-mt with ONNX Runtime), `data/OpusModels` (sizes and checksums).
- `core/`: `MkvCues`, `RefSync`, `RefPick`, `SubMatch`, `SubText`, `SentencePiece`, `TrackMatcher`, `Fft`.

- `desktop/` (Windows): `player/MpvPlayback` is the engine, in place of `Media3Engine`. The flow, the window (`PlayerActivity`, `SubWindow` and the other player parts), the chain, the store and the translator are the TV app's own files, compiled there with a few lines rewritten (`sharedSources` in `desktop/build.gradle.kts`): **a change to them changes both apps**, and a new Android call in them needs a stand-in in `desktop/src/main/kotlin/android`. Differences: section 15.

**The principle:** only **line times** are aligned, never text or language (the alass idea). That is how Hebrew is synced against English, or a subtitle against the file's index, without reading a word. **Nothing from syncing is saved on the server. [decided]**

---

## 1. Concepts

### Kinds of subtitle
| Kind | On the server (`Track`) | In the engine |
|---|---|---|
| **Embedded** (inside the file) | `external = false` | A Media3 track, drawn by Media3 |
| **aiSubPilot** (separate container with an AI model; embedded as `aiSubPilot`, default) | `external = false` | A Media3 track |
| **File next to the video** (`.srt`) | `external = true`, `temporary = false` | Side file (`side:N`), drawn by the app |
| **Download** (OpenSubtitles via Plex) | `external = true`, `temporary = true` | Side file |
| **Machine translation** | Not on the server | Local side file (`cache/mt/mt-<ms>.srt`) |
| **Shifted copy** (engine without sections) | Not on the server | Local side file (`cache/synced/`) |

### Plex rules the code relies on
- **One download per item.** A new download replaces the previous one, which is deleted (404).
- A download is kept only while it is **the selected one**. Selecting another subtitle, or off, deletes it.
- So every SubPilot or sync try overwrites the user's download.
- **The server holds what is on screen (the user, 2026-12-14).** After a run, the server has the subtitle being watched, so it is there next time (also in other Plex apps); "Reset this episode's subtitles" undoes it (section 11). In practice:
  - A human subtitle SubPilot chose stays.
  - A translation on screen: no download on the server (the translation and its English are kept on the device).
  - Nothing better found, or stopped: the user's subtitle again, since it is still on screen. **Except a wrong one** (another title, or it did not fit the file's subtitle): it is not downloaded again, and the screen goes off. No download is spent to bring a mistake back.
  - Sync by English uses English kept on the device first, so the user's subtitle is not replaced at all.
  - A subtitle chosen in the player is saved on the server, even when Plex then deletes a download.

### Where downloads come from (2026-12-15)
- **The user's own OpenSubtitles account, when signed in on this device** (Settings › Subtitles › Downloads), on every server: `core/DeviceSubtitles` around the server. It follows the Plex rules above (one download per item, `temporary`, kept while selected), with the files on the device (`noBackupFilesDir/subs`, by file id, so a download again is free). Track ids `os:<item>:<file id>`, `sourceKey` `opensubtitles/<file id>` (so `SubtitleIndex.fileId` reads it), URL `file:`.
- **Else, or when the account finds nothing or its day is used up:** the server's search (Plex's agreement; Jellyfin's plugin, which follows the same rules, see `docs/JELLYFIN.md`).
- **Neither:** `Features.subtitleIssue` says why, and the subtitle window's download page shows it instead of searching.
- The "daily limit" messages (`pilot_refused`, `mark_refused`) no longer say "the server", since the download may be the account's.

### What is kept on the device (`LocalStore`, `files/store`)
Survives updates, removed with the app. One size cap for all of it (a setting); past it, the least recently used files go first.
| Key | Content | Written by |
|---|---|---|
| `mt/<item>-<lang>` | A translation: header line (English name, time, `unchecked`), then SRT | `SubPilot.translate` |
| `entext/<item>` | **Checked** English, already on the film's times (name, then SRT) | `SubPilot.english`, `useEnglish` |
| `enref/<item>` | The English sync's choice: name and times (may be a guess) | `syncToEnglish` |
| `subdelay/<item>` | Manual tuning: file id (no token) and delay | `saveManualDelay` |
| `showsubs/<show>-<lang>` | Episodes in a row with no human subtitle | `SubPilot.noteHuman` |
| `showfam/<show>` | The release family the show's English came from (section 4) | `SubPilot.noteFamily` |
| `enscore/<item>` | Our score (percent) of the English the translations come from: name, tab, percent | `SubPilot.english` |
| `enjudge/<item>` | The English the audio referee chose | `SubPilot.english` |

Deleting: `SubPilot.forget` (one item) and `forgetAll` (everything, section 11).

### Settings (`Prefs`)
- **`subLangs`:** list of languages. The first (`subLang`) is the target of automatic download and translation, and the window's first page. Default from the interface language (its tag in `Languages`, e.g. `iw` → `he`), then en/he. **[decided]**
- **`autoDownloadSub`** ("Automatic SubPilot"): off by default. At an episode's start it runs the same logic as the SubPilot button.
- **`smartSync`** ("Smart sync"): on by default.
- **`otherSubs`:** `hide` (default) or `dim`, for results of another show or episode.
- **Settings › Subtitles**, in three groups:
  - "Look": size (small, medium, large, extra large: 60, 80, 100, 130% of Media3's default), font, color, edge.
  - "Languages": subtitle language, more languages, `otherSubs`.
  - "Automatic (SubPilot)": `autoDownloadSub`, no translation in libraries, `smartSync`, and one row "Machine translation models". That row opens a list of languages: tick = installed, OK downloads or deletes ("downloading…" meanwhile).

### Off for a show, season or library (on the device, per server and id; not on the server)
- **Subtitles off (`Prefs.subsOff`) [2026-12-11]:**
  - In the menu: "Subtitles off for the show" only in the show's own menu; "for the season" in a season's or episode's menu.
  - In such an episode: subtitles are off in the engine. No automatic subtitles, no sync at start, no preparation of the next episode. The server's selection is not changed.
  - The subtitle window shows a note, and a subtitle can be turned on for this episode only.
- **No automatic translation (`Prefs.mtOff`) [2026-12-12]:** SubPilot still looks for and syncs a human subtitle; it just does not translate by itself.
  - In the menu: "for the show" only in the show's menu; "for the season" in a season or episode.
  - Library: Settings › Subtitles, "No automatic translation in these libraries" (movies too).
  - Checked by `libraryId`, and for an episode also `showId` and `parentId`. Result: `SubPilot.run(mt = false)` in automatic subtitles, the SubPilot button and the next-episode preparation.
  - A kept translation is not shown. It is not deleted, and comes back if the block is lifted.
  - The "Machine translation" button still translates: an explicit request.
  - In the window: a note, and the status line "Will find one if there is (no translation here)". No human subtitle found: a message that translation is off here.

---

## 2. The reference: the film's line times

In order (`SubPilot.reference`):
1. **A text subtitle in the file** (`RefSync.references`):
   - srt, ass, ssa, mov_text or webvtt only. No forced; SDH last.
   - Order: the audio's language, English, the rest. Up to 3 tries.
   - Skipped: fewer than 100 lines, or fewer than half the lines of the subtitle being checked.
2. **An English image subtitle** (PGS/VobSub, not forced; `Ref.image`): start times only.
   - As a normal reference it does not work: Hebrew line starts met it no better at the right shift than at a wrong one (Sherlock & Daughter).
   - So it serves only as a referee for English (section 4).
3. **Checked English** (section 7, steps 5 and 8).

**`MkvCues`:** line times from the Matroska index, without reading the file.
- mkvmerge writes a cue point per subtitle block, and for text also its duration. Image subtitles have none, so a line is `start..start`.
- Only the head, Info, Tracks and Cues are read: about 100KB an episode, in a few Range requests (`MediaServer.subtitleTimes`). Also a second SeekHead, usually at the end.
- **The text too (`MkvCues.subtitleText`, `MediaServer.subtitleText`, 2026-12-13):** each cue point also says where its block is (cluster and position in it), so a text track is read line by line: one small Range read a line, ~500 lines in ~1.5–10s on the home network. Plex itself does not serve a subtitle inside the file (`/library/streams/<id>` answers 501). S_TEXT/UTF8, and ASS/SSA as plain dialogue (no styling); zlib and header-stripped tracks are unpacked. Duration from the cue, else from the BlockGroup.
- An index over 16MB is not read.
- Null without MKV, without an index, or when the track is not a subtitle. **So a reference from a subtitle in the file works only for MKV.**

---

## 3. Alignment (`RefSync.align`)

1. **Ratio and overall shift:**
   - Each subtitle becomes a "a line is showing" signal on a 50ms grid.
   - FFT cross-correlation over ±120s, for each common frame-rate ratio: 1.0, 25/23.976, 24/23.976, 25/24 and their inverses.
   - The highest peak gives the ratio and shift. `z`: how many standard deviations the peak stands above the other shifts.
2. **A shift per line:**
   - On a 100ms grid, ±60s around the overall shift.
   - One pass picks a path: same shift costs 0, a 100ms drift `DRIFT = 0.05`, any other jump (a cut, another edit) `JUMP = 15`.
   - With 3, the intro and sparse stretches jumped back and forth.
3. **Fine tuning:** each run between jumps is tuned at 10ms. Result: a shift for every line's start.

**When not to trust it** (`align` returns null):
- `MIN_SCORE = 0.35`: mean share of each line that lands on the reference.
- `MIN_Z = 4.0`: unrelated pairs reach up to 3.0, real ones 4.7 and up.

**By starts (`starts`, each line becomes 400ms from its start)**, when whole lines give no clear peak:
- **"Glued" (`glued`):** in over half the lines, each line stays until the next starts (Amazon WEB-DLs; Leverage S1E2, 747 of 970). Starts still tell: z 8.3.
- **Cut differently:** one Hebrew line over 2–3 English ones (The Ark S3E1). Whole lines z 3.7, starts z 19.

**Other tools:**
- `compose`: chaining. A subtitle aligned to English, the English to the file; each line also takes the correction of the nearest English line.
- `inSync(offsets, 300)`: at least 90% of lines within 300ms. Such a subtitle **stays as it is**.
- `cueTimes`: times from SRT, WebVTT (also without hours) and ASS/SSA.
- `shift`: the text with each line moved, same format. A line between reference lines takes the nearest one's shift.

---

## 4. English: which to try and what to trust (`RefPick`, `SubMatch`)

About 24% of files have no text subtitle inside. Then the reference is a downloaded English subtitle.

**`RefPick.rank` (order to try):** by our score (`SubScore`, below). It drops SDH when anything else is there, and another episode unless it is a hash match (a file named E08 was E07).

**`SubScore`: our guess before any download (2026-12-13).** Each result gets a probability that it is the one timed to this file. Features are added as log-odds, then a logistic gives P. The weights are set by hand; they are to be fitted on SYNC_BENCH (SPEC section 1).

| Feature | Log-odds |
|---|---|
| Hash match (`perfectMatch`) | +3.0 |
| Name fits the title (`SubMatch.fit` Yes) | +0.5 |
| Another title, episode or season (Other) | −4.0 |
| Each `nameScore` point (group 4, source 3, kind 2 or 1) | +0.6 |
| Anime number (" - 09") equals the episode, season 1 only | +0.5 |
| The show's confirmed family | +1.5 |
| Another family, when the show has one | −0.5 |
| A second copy of one release (`RefPick.release`) | −1.0 |
| SDH | −0.5 |
| Partial: "Foreign Parts Only", forced, signs | −3.0 |

- **No popularity (the user, 2026-12-14: a new rule).** How often a subtitle was downloaded says nothing of this file's timing, and it made a score depend on the list it was scored in (Arthdal Chronicles was 13% on the Hebrew page and 18% on SubPilot's page). Copies of one release are judged in the server's order. Scores are still of the whole search (all results of the language), as the window shows them. The corpus (242 episodes) after the change: the Hebrew taken without a reference is the same everywhere; the first English tried changed in 78 episodes (mostly the NF WEBRip before Erai-raws/SubsPlease in Slime S2), the set of three tried in 20.
- **One long shared word is not the title when the name says another one before its mark (2026-12-14, the user agreed).** `mentionsTitle` takes one word of 5 letters or more ("Slime" for "Tensei Shitara Slime Datta Ken - 09"), so "Arthdal.Chronicles.E01.2019" was Unknown for "Seirei Gensouki: Spirit Chronicles" and SubPilot listed it. Now, for a name with no S01E01 mark, the words before its first bare episode ("E01") or year (a season mark like "S3" left out) must name the title as with an episode mark (`leadIsAnother`, in both `fit` and `anotherTitle`, so it is hidden and never tried). The corpus (242 episodes and Seirei): only other shows changed (Arthdal Chronicles, the Korean "Hero" for Sentenced to Be a Hero, "Jiu Liu Overlord" for Overlord); `Overlord.S3.E02` stays.

- **Families (`SubScore.family`):** groups that copy one service's subtitles with its timing count as one: Erai-raws, HorribleSubs, SubsPlease and Crunchyroll are `CR`. Otherwise the family is the source (NF, AMZN...) or the group.
- **The show's family (`showfam`, per show):** written when English is kept as checked (`english`), and when the user picks English by hand (`useEnglish`). Known case: Slime S1E9, where the right one was HorribleSubs (score 264, the lowest), with Erai-raws confirmed in S1E1. Without the family NF is first (62% against 54%); with it HorribleSubs is first (84%).
- **Season from anime names:** `RefPick.episode` also reads "3rd Season - 09", "Season 3 - 09" and "S3 - 09". Known case: Slime S1E9 offered `[Erai-raws] ... 3rd Season - 09`, which was not marked as another episode.
- **Bracket groups:** `RefPick.group` reads "[Erai-raws] Show - 01" as ERAIRAWS.
- **Downloads window:** results are sorted by P, shown as "Fit 84%" before the server's score. Other titles are still hidden or last, per `otherSubs`.
- **SubPilot:** does not try partial results for English, and logs each result's P and features in debug ("english score").
- **Copies are skipped before download:** `rank` keeps one result per release (`RefPick.release`), so the second copy of NF does not use a try that another release could have had.
- **The translation row** in the subtitle window shows what it was translated from: "From: <name> · Fit N% · chosen by the sound" (`machineFrom`; `enscore`, `enjudge`).

**The audio referee (`core/AudioJudge`, `core/SpeechMeter`, `player/ServerAudio`) (2026-12-13).** It **only chooses** between downloaded English; it never shifts or syncs (the user: sync by sound was tried and fails on noisy files). It runs **only when in doubt** (the user): no reference, nothing confirmed (no hash, no agreement), two distinct releases or more were tried, and our score of the first is below `SubScore.SURE` (80%).
- **Sound from the server, not the player** (the user: waiting for playback took too long): three windows of 70 s at 20/50/80% between the end of Plex's intro and the start of its credits (at least 5 minutes between them). Files above `MAX_JUDGE_KBPS` (15000) are skipped, since the picture's bytes come too.
- **`SpeechMeter`:** speech-band energy (250–3500 Hz, one-pole filters, every 4th sample) per 100 ms, as log energy.
- **`AudioJudge.fit`:** "speech" is above the 55th percentile; the fit is the share of speech inside cues minus outside, at shift 0 (the best shift within ±6 s is logged only). Needs 1000 frames in the windows, intro and credits left out. **`pick`:** the top one if it beats the second by `MARGIN` (0.05), and also fits on its own: at least `MIN_FIT` (0.1) at shift 0, and not better by `MARGIN` at another shift (so when all are another episode's, none wins). Else nothing, and the first by score stays, unchecked.
- **The winner** is kept as checked (`entext`), written to `enjudge`, and sets the show's family.
- **Android (`ServerAudio`):** `MediaExtractor` + `MediaCodec`. MKV and MP4: one extractor on the URL, a seek per window. **MPEG-TS** has no index, and the extractor can't seek in it (Slime S1E1 went back to 0 s): each window's byte offset is found from PES timestamps (start at the share of the size, then correct by the local byte rate, up to 6 probes of 1MB; the byte rate there is far from even: 10:29 landed at 8:12 at first), its bytes go to a temp file (a `MediaDataSource` crosses processes in small reads: 28 s a window), and the film time is the window's first audio PTS minus the file's first PTS. Measured on the Shield: 3 windows in 37–39 s (about 0.7 s download and 10 s decode each). No decoder (DTS, TrueHD): no answer.
- **Desktop (`desktop/.../player/ServerAudio.kt`):** a second libmpv with `ao=pcm` to a temp file, untimed, 16 kHz mono, `start`/`end` per window. About 1 s for 3 windows on the VM.
- **Measured, Slime S1E1 (9424):** Shield: Erai-raws 0.344 at 0 (best at +0 ms), NF −0.058 (best at +3.7 s): Erai-raws. Desktop: 0.320 against −0.060.

**How many:** `MAX_TRIES = 3`; each try is a 1–3 second download. Stops early on a hash match that aligned, or two results that agree (`done`).

**What to trust (`choose`), in order:**
1. Two results that agree (most lines at one shift, within 300ms) **from different releases**. Two copies of one release prove nothing.
2. A hash match.
3. The first that aligned. This is a **guess**.

**Referee from the file:** an English image subtitle. The English is aligned to it by starts, the subtitle to the English, then chained (`compose`).

Measured on 8 episodes: in each, at least one of the first five results was timed to the file.

The choice is kept in `enref` and tried first next time. It does not count as checked by itself, since it may have been a guess (known case: 10834).

**Open (SPEC section 1):** a guess shows green today, like a success. Planned: a yellow ring and a "persistence" setting (2–5 tries).

**`SubMatch`: does a result belong to the title:**
- `fit` returns Yes, Other or Unknown from the release name.
  - Other: another episode, a series for a movie, or a name with an episode mark or year and no word of the title.
  - The words before the episode mark must be mostly the title's: "Killing.Eve.S01E04" is not "I've Been Killing Slimes".
  - **Without an episode mark, the name must mention the title:** a long title (3+ words) needs two of its words or one of 5+ letters ("once.upon.a.time" is not Slime, "Tensei Shitara Slime Datta Ken" is). A name that mentions it with the anime number of this episode (" - 09") is Yes.
  - **Release names** (Other when they do not mention the title): an episode mark, a year, an anime number (" - 09"), a short code ("mother.409"; not 480/576/720/264/265), or "Season 04 Episode 03".
  - **And be most of the title, or its start:** two thirds of the title's words, or its first word and at least two of them ("Failure.Frame" for "Failure Frame: I Became the Strongest..."). Two words from elsewhere in a long title are Unknown, never taken unchecked: "Brave.New.World.US" and "Primeval.New.World" were Hebrew picks for "Our Last Crusade or the Rise of a New World" (random-shows corpus, 2026-12-13).
  - **Not yet:** a romaji name with no shared word ("[SubsPlease] Hazurewaku - 01" for Failure Frame, "[Judas] Tensei Shitara Slime Datta Ken - S03E01") is Other; the show's other names would have to be learned (from the user's picks).
  - **Cover enough of the title** (at least 2 of its words, or half): "Time.2021.S02E03" is one word of "That Time I Got Reincarnated as a Slime", and a Hebrew subtitle of Time was taken for Slime S2E3 (2026-12-13).
  - A hash match is always Yes. A name that says nothing (often Hebrew with no mark) is Unknown and never hidden.
- `arrange` hides or dims Other results, per `otherSubs`. **[decided]**
- **OpenSubtitles' list by IMDb id (`core/SubtitleIndex`, 2026-12-13, the user agreed):** Plex's own search can't be given an id and returns other shows' subtitles that share words. `PlexMediaServer.searchSubtitles` asks the OpenSubtitles REST API (search only: no download, no quota, no account) for the files under the item's IMDb id (Plex `Guid` imdb://, the episode's own) and marks each result `listed` true/false by its file number (Plex's `sourceKey` number is the OpenSubtitles `file_id`). No key, no IMDb id or no answer: null, and only names decide.
  - **Jellyfin (2026-12-16):** the server's plugin already keeps only this episode's results (by season and number) or this movie's (by IMDb id), so its results are `listed`. A movie with no IMDb id is searched by name there: not listed.
  - **Listed is Yes**, unless the name is another show's (uploaders tag by hand: `The.Last.of.Us.S01E05` was listed under Our Last Crusade S1E5): then Unknown. **Not listed is at most Unknown.** Score: listed +1.5, not listed −1.5.
  - **The key** is the app's own (one for every user; limit 5 requests a second per IP): `bp.osApiKey` in `~/.gradle/gradle.properties`, secret `OS_API_KEY` in GitHub; Android `BuildConfig.OS_API_KEY`, desktop `-Dbp.osKey`. Not in git. Without it (a build from source) the check is off.
  - **Measured on 8 shows, 242 episodes:** English 582 listed, 90 not (all other shows or other seasons), 46 without an IMDb id (specials); Hebrew 1 listed (the wrong show above) of 1922. SubPilot's first English try is listed in 223 episodes, and never unlisted when a listed one exists.
- **Generic names (`SubMatch.names`, 2026-12-13):** a result is matched against every name of the title, and fits if it fits any: the server's show title and numbers, the show's folder in the file's path (the first folder above the file that is not a season folder; "(2019)", "[tvdb-1]" dropped), and the season and episode the path says ("S02E01", or "Season 02 ... Episode 01"). Known case: a friend's Slime S2E1 got 1% for every English result, because his server numbered or named the show unlike the subtitles.
- **All Other may mean the server's numbers are off (`SubMatch.others`):** when every result would be Other, those that still name the show (by any generic name) are let in: not hidden, no score penalty, `RefPick.rank` keeps them even if all name another episode, and SubPilot tries them. The order and the audio referee decide, and the English stays unchecked unless something confirms it. **Results naming another show stay Other** (`anotherTitle`): 0.3.8 let a lone "Time.2021" result in. Generic names with no word to tell by (a folder "TV") are dropped.
- Automatic download: the name must mention the title (`mentionsTitle`). Known case: The 8th Son got a Hebrew subtitle of "tell.me.you.love.me".

---

## 5. Playback start

In order: `start` → first `Playing` event → `applyServerTracks`.
1. **`start`:** an external subtitle selected on the server is added to the engine at once with `select = true`.
2. **`applyServerTracks`** (once per item):
   - Nothing selected on the server: subtitles off.
   - Selected is external: already selected in step 1.
   - Selected is embedded: `TrackMatcher` finds its counterpart in the engine (language, codec, channels, forced; position only breaks ties).
3. **`autoDownloadSub`** (section 6).
4. **`smartSyncStart`** (section 9).

> **Never** rely on Media3's automatic selection. Selection is always explicit (section 11).

---

## 6. Automatic subtitles (`autoDownloadSub`)

Only when the setting is on, the server can search, and once per item (`autoSubTried`). The first that holds decides:

0. **A subtitle in the language inside the file, aiSubPilot included** (not signs-only: not forced, and no Signs/Songs/Forced/שלטים in the name): it wins. A kept translation is deleted, and if nothing in the language is on screen it is selected in the engine, not saved on the server. **[decided]**
1. **This episode's preparation is still running** (`prefetchJob`: the episode started before it finished): the player **joins it** (`adoptStep`, `adoptLive`). Its stages move the ring, and its translation goes on from where the user is, its lines on screen as they come, as in a run started here (the user, 2026-12-16: "the ring should go on with the translation"). When it ends, the server is read again and the steps below run on that: a kept translation (2) takes over the lines on screen, a human one left on the server (3) is reloaded. **[decided]**
   - Why: read before it ended, its tries on the server looked like "already has one" and SubPilot never ran (Slime S2E16); stopped instead, its work was lost and stopping took up to a minute with nothing on screen.
   - Meanwhile `pilotBusy` is set (the window shows SubPilot working) and no smart sync starts (`waitingPrep`): a sync running made the automatic run skip itself (E20).
   - Before it is joined, its translation goes from the start of the episode (`posMs` 0), and runs beside its human search as in the player (it has a `Live`).
   - Another episode starts while joined: it is let go and goes on for its own item.
2. **A kept translation:** shown **at once**, even if the server has another download in the language. **[decided]**
   - Manually choosing a subtitle in the language deletes the kept translation for it.
   - A translation 6 hours old or more: the chain also runs quietly as an upgrade (`runPilot(quiet, upgrade)`). A human subtitle that passes the check replaces it and deletes it.
3. **The server has a subtitle in the language:** nothing (after a joined preparation: `reloadServerSubtitle`). **Exception:** a download whose name says another title (`SubMatch.fit == Other`) does not count (13405, Georgie & Mandy S2E3).
4. **`autoDownloadNow`:** a kept translation younger than 6 hours is shown at once. Otherwise the chain runs (section 7).
   - An automatic run (`quiet`) gives way only to a sync job that is **active**. The previous episode's run, stopped by the switch, still has `pilotBusy` set while it puts the server back; that is not a reason to skip (it was, and the next episode got nothing). The new run waits for it (`prev.join()`) and then sets `pilotBusy` again, since the stopped one cleared it as it ended.

---

## 7. The SubPilot chain (`SubPilot.run`)

**The goal:** the subtitle whose times fit this file best. A human subtitle in the language always comes before a translation, **and its times are checked too** (the user, 2026-12-13: "human first does not mean its sync is not checked").

**Input:** item, version, language, `human` (`false` only from the "Machine translation" button), `useSaved`, `force`, `mt`, `ready`, and `preview` (only with a player). Also runs without a player (preparation).

**Structure (refactored 2026-12-14):** `run` makes a `Run` for one item. It knows the user's selection before (`orig`), whether a download happened (`touched`), whether a human subtitle was chosen (`keepServer`), and which result the server holds now (`onServer`; the server keeps one download). Every download goes through `Run.download` (returns a `Sub`: result, track, text, line times; under 20 lines is none), and every choice of a human subtitle through `Run.found`, which downloads it again if a later try replaced it. Timing evidence is in one place:
- **A reference** (section 2): `match` aligns to it, with offsets.
- **`confirmed(sub, others)`:** a hash match (`perfectMatch`), or the same times (within 500ms) as one of `others` from a different release (`RefPick.release`). Two copies of one release prove nothing. Line times only, so Hebrew can confirm English and English Hebrew.
- **`judge(subs)`:** the audio referee (section 4) picks one of them, or none. The sound is read once per item (`judgeLevels`, `lastLevels`).

**The steps (`Run.chain`):**
1. **No human search** (`human = false`, or the show's memory skips; `force` from the SubPilot button searches anyway), and a kept translation exists: return it.
2. **Reference** from the file (section 2).
3. **Human results** in the language (`humanTries`): not `Other`; hash matches first, then sure names (`Fit.Yes`), then the rest; up to 3.
4. **Preview (no reference, with a player; the user, 2026-12-14):** the first hash match or sure name is downloaded and shown at once (`preview` → `showPreview`), while the checks below run; **the ring keeps running**, so it is clear it is temporary. A hash match ends the chain here (timed to this very file).
5. **No reference: English** (step 8) is looked for now, **once**. Confirmed English becomes the reference. Unchecked English is not a reference, but its downloads (`English.tried`) take part in the human check.
6. **A human subtitle (`human`):**
   - With a reference: the first that aligns, with offsets if needed (the preview first). None aligns: no human one (they do not fit this file).
   - Without one: the first confirmed (`confirmed` against the English tried and the other human ones): the preview first, then the next results. A name that is not a sure fit is downloaded only when something can check it.
   - Nothing confirmed: the audio referee over the human ones and the English. A human one it picks is checked; English it picks becomes the reference, and the human ones are aligned to it.
   - Still nothing: the first with a sure name, **unchecked** (`Outcome.Human.checked = false`). No sure name: no human one.
   - A human subtitle found **stays selected on the server**, resets the show's counter and deletes a kept translation.
7. **Memory per show and language (`showsubs`):** after 2 episodes in a row with no human subtitle, the search is skipped; every 4th episode looks again. **[decided]** No translation for the language, or `mt = false`: `NoHuman`.
8. **English to translate from (`english`)**, in order:
   - The kept `entext`.
   - **English text inside the file** (`embeddedEnglish`: MKV, srt/ass/ssa, not forced, not signs-only, SDH last), read with `subtitleText`: at least 20 lines. In sync by nature (the best-timed English there is), so kept as checked; it comes before a file next to the video (user, 2026-12-13). Needs no download: OpenSubtitles through Plex has a daily download limit, and once it is spent every download fails (2026-12-13: search still answered, downloads refused everywhere; before this, such an episode ended in `NoEnglish`).
   - An English file next to the video: at least 20 lines, and fits the reference when there is one.
   - English search results by `RefPick.rank`, without `Other`, with `enref` first. Up to 3 downloads. Accepted:
     - With a reference: the first that aligns.
     - Without: `confirmed` (a hash match, or two different releases with the same times; the higher ranked is kept).
     - When in doubt (two releases or more, our score of the first under `SubScore.SURE`): the audio referee.
   - Nothing confirms: the best ranked, **unchecked**. The translation shows a yellow ring with ✓ (no text, the user 2026-12-13; ✓ instead of "!" since 2026-12-15). **[decided]**
     - Not kept, and Smart sync does not touch a translation from it. Checked again next time.
   - No English at all: `NoEnglish`. Looked for already in step 5 and none: not searched again. **Every download refused and none made** (`refused`/`downloaded` in `Run`): `Refused(name)`, "SubPilot tried to download <the first refused>, but the server downloaded nothing: OpenSubtitles' daily limit is probably used up" (the name, at the user's request) (2026-12-14, Seirei Gensouki S1E1: the 92% English was never downloaded, and "no English fits" sent the user looking for a matching problem).
9. **Translation** (section 10). Kept in `mt`, returned as `Machine`.
10. **`ready(outcome)` is called before the server is put back**, so a translation shows at once instead of waiting for server calls.
11. **Putting the server back** (`restore`, in `finally`, not cancellable): the server holds what is on screen (section 1). Only if a download happened (`touched`) or the user's download is `wrong`, and no human subtitle was chosen (`keepServer`).
    - **`wrong`** (from the player, `runPilot`): the download the server holds is another title's (`otherTitle`), or it did not fit the file's subtitle (the SubPilot button on an unchecked file, section 11). It is not put back (`orig` is null): leftover downloads are removed and nothing is saved, and the player turns it off if it is still on screen.
    - `orig` (what was selected) is a download: download the result with the same `sourceKey` again. **Except when the outcome is a translation** (`redownload = false`): that download is usually the English, already kept, so the server stays with no selection. **[2026-12-11]**
    - Otherwise: delete any download left and select `orig` again.
    - Nothing was selected: do not save "off", which would override the server's default.
    - The English sync uses the same (`restoreSub`).

**Shown in the player (`runPilot` → `applyOutcome`):**
- **Preview** (`showPreview`): a local copy in `cache/preview` (the next tries replace it on the server), selected; the ring keeps running. Not over a translation being upgraded (`upgrade`): that stays until something better is sure. **When the run ends with no human subtitle on screen** (none found, an error, or stopped) and the preview is still the selected one, it goes (`showServerChoice`): the server's selection again (it was put back), or off. The same for a `wrong` download still on screen.
- **Human:** the server's file is added and selected (it replaces the preview); offsets applied as sections. Checked: green ✓, counts as checked (SubPilot button "fine"). Unchecked: yellow ring with ✓, and with Smart sync it is synced by English.
- **Machine:** `showMachine` writes to `cache/mt`, adds and selects it. Unchecked: yellow ring with ✓, no text.
- **NoHuman:** nothing when quiet, else a message. **NoEnglish**, **Refused** or an error: a failure message.

---

## 8. Preparing the next episode (`prefetchNext`)

- Runs 4 minutes before the end (not before minute 1), when the setting is on, once per episode.
- If the next episode already has a subtitle in the language, nothing. Here the check does **not** filter another title's download, unlike section 6.3.
- Otherwise `SubPilot.run` without a player:
  - A human subtitle stays on the server.
  - A translation is kept and shown at once when the episode starts (section 6.2).
  - It runs with a relay `Live` and `Step`: nothing is shown until the episode starts; then the player joins it (section 6.1).

---

## 9. Sync and display

- **At playback start (`smartSyncStart`):** 3 seconds in, if the engine can delay subtitles, no download is running, and a subtitle file is on screen.
  - First the file's manual tuning is restored.
  - Machine translation is not synced: it is already on its English's times.
  - Smart sync on: `smartSync`. **[decided]**
- **`smartSync`:** a text subtitle in the file: `autoSync(check = true)`. Otherwise, on a server with search: `syncToEnglish(auto = true)`.
  - **Check mode** (also after a download): an `inSync` subtitle does not move.
  - Sync by English: **first the episode's checked English kept on the device** (`entext`, `SubPilot.keptEnglishTimes`; the user, 2026-12-14): no download, so the user's subtitle is not replaced on the server. Then `enref` in the check, then downloads, with an English image subtitle as referee, and the server put back at the end.
- **How the result reaches the screen:**
  - **Sections** (`setSubtitleSections`): the app draws a side file itself (`manualId`, `renderManual`) at the position minus the section's shift, plus the manual tuning. Checked every 50ms.
  - Engine without sections: a **shifted copy** (`RefSync.shift`).
  - Automatic sync keeps the manual tuning on top. A sync the user asked for starts clean.
- **No manual sync**, only delay. SubPilot syncs a file that was not checked.
- **Progress ring in the corner:**
  - Accent color: working.
  - Green with ✓: succeeded.
  - Violet (`#B388FF`): machine translation, while working and when done. Was blue until 2026-12-12; blue looked too much like the accent's "working".
  - Yellow with "!": unchecked (a human subtitle nothing confirmed, or a translation from unchecked English). No text.
  - Red with "!": nothing found, or a step failed.
  - **No words on the film, ever** (the user, 2026-12-14): no text next to the ring, no toast from SubPilot (stopped, translation kept, English base set). The color says it; why is on SubPilot's page in the subtitles window (`lastFail` on the card, a mark on each row). The delay bar may show the status (the user opened it).

---

## 10. AI translation on the device

**One engine, opus-mt [decided 2026-12-12]** (shown to the user as "AI translation"). `MachineTranslator` turns cues into pieces and back; `OpusMt` translates. One translation at a time (the player and the preparation share it). The model cannot ship inside the app: it is downloaded from Settings › Subtitles › AI translation models, or by SubPilot when it first needs one (the ring shows the download's percent). ML Kit was the first engine (2026-12-10) and a second choice until 2026-12-12, when the user removed it: its sentences often made no sense to a reader without English. It also took 11.6MB of the APK and its models came from Google's servers.

**Hearing-impaired extras are not translated (`SubText.withoutSdh`, 2026-12-13):** before translation, sounds in brackets (`[wind blowing]`, also `[WOMAN]` before the words), a line that is only a parenthesis (`(sighs)`), and speaker names in capitals (`MAN:`, 3+ letters) are removed; a cue left with no words is dropped. Times stay. Common in English inside the file (Closed Captions). A parenthesis inside a sentence and ♪ lyrics stay.

**opus-mt (`OpusMt`, `core/SentencePiece`):** Helsinki-NLP's opus-mt models (Marian, ~78M parameters each; the credit is under the models row) with ONNX Runtime. For every UI language (`OpusModels.LANGS`): `opus-mt-en-he`, `-es`, `-fr`, `-de`, `-ru`, `-ar` (token `>>ara<<`), and `-ROMANCE` for Portuguese (token `>>pt_BR<<`: Brazilian, like the UI; `>>pt<<` writes European Portuguese). Licenses: Apache-2.0, German CC-BY-4.0. Built and checked by `models/` (see `models/README.md`). Only Hebrew was measured on a TV; the others have the same size and shape.
- **Hebrew version 2, on trial (2026-12-16, the user: "don't delete the old one, show it as Hebrew version 2; only Hebrew for now; I'll use it a few days and decide"):** model `he2`, the same original as `he`, compressed per channel (`models/languages.json` `per_channel`; one int8 scale per output channel instead of per tensor). Same size, memory and speed. Through our engine on 4,559 cues of 7 episodes from the user's server, the same text as the uncompressed model on 86.7% of cues (version 1: 81.4%); blind test by the user on 10 differing lines: version 2 better 5, version 1 better 2, equal 3. Not measured on a TV yet (ARM speed).
  - Both versions are separate models: in the models list "Hebrew, version 2" is a row of its own (download/delete apart). Settings › Subtitles "AI translation to Hebrew" (`Prefs.mtHebrewModel`, `he`/`he2`, default `he`) picks the one that translates (`OpusMt.route`, `OpusMt.model`); not on the device yet: SubPilot downloads it when it first needs it, as for any model. `ready`/`download` of `MachineTranslator` are of the model that translates; the list works on model ids (`MachineTranslator.models`, `OpusMt.VARIANTS`).
  - Files in release `opus-mt-2` (only `he2-*`; `OpusModels.RELEASE`), the others stay in `opus-mt-1`.
  - The credit says "OpusSubPilot 2" for version 2 (`MachineTranslator.creditName`), so the user knows which one made a translation. A kept translation is not redone when the choice changes.
- **Phrases like a subtitle.** Blind test by the user on 20 lines against ML Kit (`ML Kit מול opus` page, 2026-12-12): opus better 14, ML Kit 3, equal 3.
- **The model files** (~95MB a language, `no_backup/opus/<lang>`), made on the PC from the original model:
  - Vocabulary cut: the shared vocabulary (58–66k pieces) split into the encoder's English (~32k) and the decoder's target pieces (~32k). Ids: 0 EOS, 1 UNK, 2 PAD (also the decoder's start). Same output as the full model on 300 of 300 pieces; in Spanish 299, where the original wrote `~` and `@`, which its Spanish side does not have (`build.py` stops on any other difference).
  - A multi-target model gets its target-language token before every input: the first line of `src.vocab`, `>>xx<<\t0\tid` (`SentencePiece.prefix`).
  - int8 weights (`quantize_dynamic`, MatMul and Gather, subgraphs included); greedy pick (ArgMax, PAD masked) inside the decoder graph, so 4MB of scores do not cross to Kotlin every step; ORT format for ARM.
  - Files: `encoder_model.ort`, `decoder_model_merged.ort`, `src.vocab` ("piece, score, id"), `tgt.vocab` (a piece per id). Served from the public repo's release `opus-mt-1` as `<lang>-<file>`. **That release is never marked Latest** (a regular public release, `--latest=false`): `Updater` reads `releases/latest` and looks for the APK there. Each file's size and SHA-256 are in the app (`OpusModels`, made by `models/gen_kotlin.py`); a file that does not match is thrown away. New files go to a new release (`opus-mt-2`), never over old assets.
- **Tokens:** `SentencePiece` (unigram, Viterbi; NFKC normalization). The same ids as Python's `MarianTokenizer` on all 3,500 pieces of 9 episodes (`SentencePieceTest`, data outside the repo: `OPUS_FIXTURE`).
- **If opus fails** (a damaged model, no memory), the translation fails like any other SubPilot step: red ring; the reason on SubPilot's card. Downloaded files are checked (size, SHA-256), so a damaged model is unlikely.
- **Download:** lives as long as the app, not the Settings screen (leaving it does not stop it); one per language at a time; a failed one leaves no `.part` files. Progress in `OpusMt.downloading`.
- **Run:** greedy, 16 pieces at a time sorted by length, 3 threads (a core left for playback). Nothing to translate: the model is not loaded. Weights read in place from a mapped file (`use_ort_model_bytes_directly`): clean pages the system can drop. The sessions live for one translation only (`OpusMt.Session`: loaded once, batches one after another).
- **Shown while it is made, like a player's buffer (the user, 2026-12-14; `core/MtBuffer`, `MachineTranslator.stream`, `SubPilot.Live`):** in a player, the translation fills from where the viewer is, forward, and what is ready is on screen at once; nothing waits for the whole file. What was translated stays (a seek back costs nothing); past the end it goes back for what was skipped, so the whole file is saved in the end as before. Order of work (`MtBuffer.next`): nothing ready in the next 10 s (a seek, the start): 4 pieces in time order, so the first line shows soon; the next 60 s not all ready: 16 in time order; the lead covered: the 16 most alike in length among the next 64 (less padding). A line that started 3 s ago still counts.
  - **On screen, from memory (the user, 2026-12-14):** the lines ready so far go straight to the engine (`PlaybackEngine.liveSubtitle(url, cues)`); no file is written per batch. A file in `cache/mt` is written once, so the track exists and can be selected, and once more when the ring is full (the whole translation with its credit; then `liveSubtitle(url, null)` reads it again). Media3: the app draws the in-memory lines (manual mode) and ignores the file while the url is live. mpv: each batch is loaded as a new temp track and the old one removed. The video never reloads: on Media3 the translation goes into the engine's slot (`liveSlot`, section 11), also when it is shown whole without a live start; adding a new side file would rebuild the `MediaItem` and the video jumped as the lines came in (Jellyfin, 2026-12-16).
  - **Starts at once when the English is already there (the user):** English kept for the item, or an embedded English text track: the translation starts beside the search for a human subtitle, not after it. A human subtitle that passes wins and the translation is cancelled. The chain's other steps do not move the ring while it runs. Only with the model already on the device (no 95MB download for a run a human one may win), and its failure does not stop the search: the translation is tried again the usual way after.
  - **Leaving half way throws the buffer away (the user, 2026-12-14):** nothing half done is saved; the next run starts again from where the viewer is. The model is local, so it costs only a few seconds (the Shield: first lines in about 4 s), and a half-built file to go on from only made states to test. A first version kept it (`mtpart`); removed the same day.
  - **The file's English is taken off while it runs:** when SubPilot has nothing yet (`Missing`) and may translate, the current subtitle track is turned off during the run, unless `Prefs.mtShowEnglish`; if the run ends with nothing new on screen (also when a half-made translation is taken off and the server has nothing chosen), it is selected again. `Media3Engine` reports a track it was just asked for until Media3's own list catches up; without that, the English selected a moment before read as "none" and stayed on (Georgie & Mandy, 2026-12-14).
  - **The purple ring is the model's own work (the user):** lines ready of all lines of the English file, whatever their place (`SubSync.syncSet`; it starts from 0 when the model's work starts, unlike the chain's ring, which only grows). No mark on the seek bar (the user: not needed).
  - **Lines not ready yet:** left out; Settings › Subtitles "While AI translation runs: English lines…" (`Prefs.mtShowEnglish`, off by default, the user's choice) shows their English instead.
  - Not live: the next episode's preparation (no viewer) and an upgrade search over a translation on screen; they translate the whole file at once, sorted by length, as before.
  - **Measured on the bedroom TV, while playing (debug, 2026-12-14):** Slime S1E22, the old way: 175 s until any line. S1E23 live: first lines 15 s after the translation started (34 s after playback started), the whole file (310 lines) 132 s; no video reload.
  - **Shield, from memory (debug, 2026-12-14):** Slime S1E24: 339 lines, first lines 3.8 s, all 43 s, the whole autopilot run 50 s.
- **Measured on the bedroom TV** (CHiQ, 4× Cortex-A55, 32-bit, 1.8GB), the same 9 episodes (3,500 pieces): opus 505s (144ms a piece); ML Kit took 789s (225ms). Memory while translating: about 100MB that cannot be dropped, 250MB PSS with the mapped file. Load 1.5s. Not measured on the Shield yet.
- **Decided with the user (2026-12-12):** translating during playback may go up to 100MB over the memory budget for those minutes.
- **ONNX Runtime's telemetry is off:** its `TelemetryInitializer` provider is removed in the manifest (it ran at every launch), and `setTelemetry(false)`.

**Every machine translation carries a credit [decided] (`SubText.withCredit`, added in `SubPilot.translate`):** "תורגם על ידי OpusSubPilot" ("Translated by OpusSubPilot", the words in the subtitle's language). No switch to turn it off (the user's choice, 2026-12-12). 3 seconds, in the first quiet of 4 seconds within the first 10 minutes (before the first line counts), otherwise after the last line; never over a line. In Hebrew and Arabic the name comes first in the text, because subtitle lines are laid out left to right (as `ltrOrder`); it then reads correctly. A translation kept before this has none.

**Credits are not translated (`SubText.isCredit`):** web addresses anywhere, and lines that start like a credit ("Subtitles by…", "Synced and corrected by…", "Captioned by…") stay in English. Credit words inside dialogue ("it was translated by my aunt") are translated. opus made up credits for such lines ("תורגם וסונכרן ע"י…"). 7 of 3,500 pieces, all credits.

**What goes to the translator (`SubText.pieces`, 2026-12-12):** "pieces" instead of one cue at a time.
- **Speakers apart (`speakers`):** "-Where's my wife? -Your wife -- She's gone.", or one line per speaker. Comes back as dashed lines. "--" is a pause, not a speaker.
- **A sentence cut over cues is translated whole:**
  - When: the cue does not end a sentence and the next starts with a small letter, or both meet at "...".
  - Limits: up to 3 cues, under 2 seconds apart, up to 220 characters.
- **All capitals** ("UNDERSTOOD.") become sentence case (`sentenceCase`); ML Kit misread them ("הבין"), and it keeps the engine on familiar ground.
- **Back onto the cues (`assemble`, `split`):** a sentence of several cues is cut at spaces in the share of each cue's English. After a comma or full stop only when close (up to 15% of the text); a full stop further off would move text into the wrong cue.
- **Then:**
  - `wrap`: two lines, at the space nearest the middle (42 characters).
  - `ltrOrder`: the punctuation order of Hebrew subtitle files.
- **Times never change.**

**The translation is kept** in `mt` with the name of the English it came from. When the English changes (`useEnglish`), translations from another English are deleted.

**ML Kit and opus compared on lines (2026-12-12, before ML Kit was removed):** the same English of 9 episodes, 3,631 lines.
- **English left in the Hebrew:** ML Kit 5.1%, with pieces 4.5%. opus 2.0%.
- **Lines cut short:** opus 1.3% (mostly two speakers in one cue), with pieces 0.8%. ML Kit 0.1%.

---

## 11. Engine and player windows

### `Media3Engine`
- **A side file** is added with `addSubtitle(url, select, codec, keep)`: the `MediaItem` is rebuilt with all side files.
  - `keep`: only files still on the server. A deleted file answers 404, and the error turns off all subtitles.
  - With `select`: only the new one has the default flag, and overrides are cleared. **The file is selected explicitly** (`wantSide` → `pickSide`) when it appears in the list. **Never** rely on the flag: a side file has no language, and an embedded one with a language and the flag wins (Apothecary Diaries S3E1).
- **The slot (`liveSlot`, 2026-12-16):** every `MediaItem` gets one extra side file, last (`side:999`, an empty srt in the cache with one dot at 99:00:00). It is not in the track list until a translation is put on it; then it is selected and drawn from memory or from the translation's file. Changing what it holds is a track change, not a new `MediaItem`, so the video does not reload. Being last, leaving it out moves no other track's number. `addSubtitle` keeps it last and never drops it with `keep`; after such a reload it is picked again if it was on screen.
- **Selecting a track number that is not there** (the list is still reloading for a new side file) does nothing: it neither turns subtitles off nor drops the side file waiting to be selected.
- **A selected side file** is drawn by the app (delay, sections, scale). An embedded one is drawn by Media3; delaying it needs a reload.
- **404 on a side file** (`SubtitleGone`): it leaves the list, and the server's selection is reloaded. A translation on screen stays.
- **Matching the server (`subPairs`):**
  - Side files by URL (`subtitleUrl(id)`; a shifted copy by its source).
  - Embedded by language and codec (`TrackMatcher`).
  - **Never by order:** Media3 does not know a side file's language. Known cases: Leverage S1E3, and `X-MEDIA3-CUES` in the list.
- **Names:** a translation has its own ("עברית (תרגום מכונה)", the language isolated for line direction). A file the server no longer knows: "Subtitle file".

### Subtitle window (💬 button: `openSubs` → `buildSubPanel`) **[decided 2026-12-11; pages 2026-12-14]**
The user, 2026-12-14: "I no longer know what I am looking at", then: three pages, one automatic and the others by hand, "so if we look for something automatic we look only there; by hand, in the manual pages". Canvas "חלון כתוביות: הצעה ברורה יותר" (https://claude.ai/artifact/4MHpMzYy6MRjmub6jiMWoB), second row.
- **Pages (‹ ›, `subPages`):** SubPilot's (only where the server searches subtitles; the window opens on it), then one per language in `subLangs`. ‹ › move between them in a loop.
- **SubPilot's page (`buildPilotPanel`)**, for the subtitle language:
  1. **The card (`pilotCard`):** what is on screen and whether its timing was checked (✓ / ! yellow), or what a run will do, or "trying number N" while it runs (stop), or **the last run's failure in red** with "try again" (`lastFail`, until the next run). OK on it is `pilotPress`, only when the card has a button (stop, try again, run); a translation on screen has none. **[2026-12-14]** Its only detail line is the run's status while it works, or the failure's reason; a translation's English is shown as "Source: <name>" (`pilot_card_from`).
  2. **What SubPilot will try, in order (`SubPilot.plan`):** human results in the language (not another show's; the order of `Run.humanTries`), then English to translate (the order of `Run.english`, English sync's choice first), each numbered, with one line: language · name score · what the last run did with it: tries first, queued, queued only if no human one fits, trying now, not downloaded (limit), timing does not fit, downloaded but not confirmed, not tried (name not sure), chosen (✓, with "! not confirmed" when so), not tried. English it needs no download for (kept, inside the file, next to the video) is one row, "ready". Searches only, no download; looked up once per item and language (`plans`).
  3. No notes and no legend on this page (the user: too many explanations). **[2026-12-14]** One exception: an empty list says "Nothing found" (`pilot_nothing`), also when the search failed. The name score is `pct` (localized percent).
  - **Marks (`SubPilot.Mark`)** are set by `Run` as it goes (`mark`, `onMark` redraws the page), per item, this session only, keyed by the result's file number (`sourceKey`): Plex gives a result a new id on every search.
  - Nothing on this page is chosen by hand; rows do nothing on OK.
- **A language page (by hand):** "On screen now" (✓; pressing turns subtitles off), "In the player" (the others in the language; a subtitle in no listed language is on the first language page; a synced copy replaces its source; signs-only last), "<language> subtitles to download" (each with its name fit only; another title's results hidden with a count, or dimmed **[decided]**; results not listed under the IMDb id are not hidden: Hebrew is almost never listed, 1 of 1922), then the Off button and a legend. No SubPilot card and no machine translation here.
- **English page:** each result also has **"Translate"** (`btn_translate_this`) (a second button on the row: → reaches it in reading order, ← returns, past it the next page; `PanelItem.Choice.alt`). It downloads the result, makes it the translation base (`useEnglish`) and translates at once (`pickBaseFor`). Only where SubPilot's language can be translated and translation is not off there.
- **The buttons row is at the bottom:** ↑ and ↓ leave it; when results arrive the focus moves to the first result, not the row.
- **"To download" details:**
  - A note when the server already has a download ("A new download will replace: …").
  - In English, "✓ translated from this" marks the base.
  - When results arrive, rows and focus stay in place.
- **Tags:** "embedded", "on the server", "on the device", ↓.
- **A manual English download becomes the translation base** (`useEnglish`):
  - Shifted to the film's times, replaces `entext`, deletes translations from another English.
  - If the file has a subtitle to check by and the English does not fit it (another episode), it does not become the base (red ring; the reason on SubPilot's card, `fail`).
- **The window stays open while SubPilot works** (`pilotBusy`, separate from `subBusy`):
  - A choice in the window stops it (no message).
  - The new action waits until the server is put back (`prev.join()`).
  - A quiet run never stops another. **[2026-12-11]**

### What the SubPilot button does (`pilotState` → `pilotPress`)
| On screen | What happens |
|---|---|
| SubPilot or sync working | Stops them (server put back), silently. During a manual download: nothing |
| Nothing, another language, or another title's download | A subtitle in the language in the file: switch to it (no toast). A kept translation: shown. Else: the chain with `force` |
| Machine translation | Nothing on the card (no "look for a human one" button, removed 2026-12-14); `upgrade` stays for other callers |
| A file in the language, not checked | Smart sync. Does not fit the file's subtitle: the chain replaces it |
| A subtitle in the language inside the file, or a checked file | Nothing: the card has no button |

"Checked" (`checkedSubs`): a file a sync matched, or a human subtitle the chain checked against a base.

### Options window (↑, or the audio button; `buildTracksPanel`)
- **Audio:** tracks, and below them the route (Passthrough/PCM).
- **Choosing a subtitle (`selectSub`):** stops sync and clears sections. Saved on the server when it matches its track, **even when the server has a download selected** and Plex deletes it (the user, 2026-12-14: the server holds what is watched; until then the download stayed remembered). A translation is not on the server, so choosing it changes nothing there. The item is read again afterwards, so a deleted download leaves the lists.
- **Subtitle delay:** OK opens the bar.
- **Reset this episode's subtitles** (`resetEpisode`, 2026-12-13, the user: a download replaces what the server had, and nothing else undoes it): what is kept on the device (`forget`: translations, English, sync choice, delay), **and every download on the server** (external and temporary; files next to the video and tracks inside it stay). A removed download on screen goes off, without saving "off" on the server. A translation shown stays until exit.
- **Reset all subtitle data** (`forgetAll`):
  - All subtitle `LocalStore`, plus `cache/mt` and `cache/synced`.
  - Except files the player holds: a missing side file turns off all subtitles on the next load.
  - A second press within 5 seconds confirms.
- **Options:** sleep timer, night mode (decoded audio only), stats.

---

## 12. Rules that must not break (check before a change)

1. A kept translation shows at once on entering an episode, even if the server has another download. A subtitle in the language inside the file (aiSubPilot) wins over it.
2. A finished translation shows at once, before the server is put back.
3. A file added with `select` is the one shown, even against an embedded subtitle flagged default.
4. Another show's or episode's download does not count as "a subtitle in the language".
5. Never two chains at once on one item.
6. After tries, the user's server selection comes back, unless a human subtitle was chosen, the outcome is a translation and the selection was a download, or the selection was a wrong download. **The subtitle hidden at the start of a run comes back only when the run put nothing on screen** (`applyOutcome` returns false): right after an outcome is applied the engine is still reloading its list, so "nothing selected" then does not mean nothing came (Jellyfin 2026-12-16: the English came back over the new Hebrew, then both went off).
7. Never save "off" on the server when nothing was selected.
8. The server holds what is on screen after a run, and a choice in the player is saved there (even over a download). A wrong download (another title, or not fitting the file) is never downloaded again.
9. Sync changes nothing on the server, and a subtitle already in time does not move in an automatic check.
10. Machine translation is not synced by Smart sync.
11. Cancelling (leaving the player) is not "not found": `attempt` passes `CancellationException` on.
12. Reading a subtitle file is time-limited (`readUrl`: 10s connect, 15s read).
13. The SubPilot button and "Automatic SubPilot" behave the same. Pressing when the subtitle is fine changes nothing.
14. Side files are matched to the server by URL, not by order.
15. The user's choice in the engine wins over a side file still loading (`wantSide` cleared in `select`).
16. Signs-only is never chosen by itself and never deletes a kept translation.
17. Translation never changes times or loses text: every English cue gets text (`assemble`). The credit is the only line added, and only in `SubPilot.translate`.
18. opus runs only for a language whose four files are all there (`OpusMt.ready`); a part download (`.part`) or a file whose checksum does not match `OpusModels` is not a model.
19. A preview is temporary: while it shows, the ring runs; a run that ends with no human subtitle takes it off the screen.
20. No popularity in any choice or score (the user, 2026-12-14): the number of downloads never ranks a subtitle.
21. SubPilot writes no words on the film (the user, 2026-12-14): only the ring's color. Words are on SubPilot's page, which the user opens.

---

## 13. Tests

**Unit (no Android):** `gradlew -PplexOnly :core:test`
- `SubTextTest.withoutSdh`: sounds, speaker names and a parenthesis line removed; lyrics and a parenthesis in a sentence kept.
- `MkvCuesTest`: a small Matroska file built in the test: line times, text (SRT out), ASS dialogue without styling, a track that is no subtitle.
- `RefSyncTest`:
  - Constant shift, frame-rate ratio, a cut in the middle, real pairs.
  - A glued reference; refusing an unrelated subtitle and a starts-only reference.
  - `compose`, `inSync`, `shift`, `cueTimes`.
- `RefPickTest`:
  - Name parts and ranking; hash before another episode's name.
  - SDH only when nothing else.
  - Agreement between different releases (not one release twice), `choose`, `done`.
- `SubScoreTest`: families; another season from an anime name; Slime S1E9 without and with the show's family; a hash match; generic names (the friend's Slime S2E1: the server's S1E25 or a Japanese title, the path's "Season 02 ... Episode 01"); all Other means the server is off.
- `AudioJudgeTest`: a made-up film whose speech fits one subtitle and not a shifted copy; too little heard gives nothing; with `AUDIO_FIXTURE` (`audio.raw` 16 kHz mono s16, `erai.srt`, `nf.srt`), the real Slime S1E1.
- `SubCorpusTest` (with `SUBS_CORPUS`, a .tsv from `scripts/subs_corpus.py <settings> <show id> <out.tsv>`, search only, no quota): every result's fit, score and reasons, what SubPilot would try in English and take in Hebrew, written to `<out>.report.txt`. Asserts nothing; it is for finding where the matching is wrong. Slime (105 episodes, 2026-12-13) found: other shows sharing one word ("Once Upon a Time", "As Time Goes By"), short codes ("himym404"), "Season 04 Episode 03" names, and anime names of this episode only Unknown. Its cases are in `SubMatchTest.slimeCorpus`; seven random shows (137 episodes) gave `randomShowsCorpus`.
- `SubMatchTest`: same episode, another episode, another show, a series for a movie, hash, a Hebrew name, one shared word that is not enough.
- `SubTextTest`:
  - SRT, VTT and ASS, round trip.
  - `ltrOrder`, `wrap`.
  - `speakers`, `sentenceCase`, `pieces`, `split`/`assemble`, `isCredit`, `withCredit`.
- `SentencePieceTest`: best split, unknown characters, normalization, the `>>xx<<` line; against Python's ids when `OPUS_FIXTURE` is set (per language: `<work>/build/<lang>/fixture` from `models/build.py`).
- `TrackMatcherTest`: matching the server's tracks to the engine's.
- **Every failure found on the TV becomes a test.**
- **Patterns on Android:** Android's regex engine (ICU) refuses some patterns the JVM accepts; a bare `}` crashed the 0.3.8 player. After adding or changing a `Regex`, run `scripts/android-regex-check.sh` (compiles every pattern in core/app/plex on the Shield).

**On the Shield:**
- `am start -n app.bingepilot/.MainActivity --es test_play <id> --el test_offset <ms>`. In the log (debug): `text track id=… selected=…`, `… -> manual=side:N`, `side subtitle side:N: <n> lines, drawn here`.
- The audio referee: `--es test_judge <item id>` (debug) reads `Android/data/app.bingepilot/files/judge/*.srt`, runs the referee on them and logs the fits and "test_judge <id>: N files, picked X". Downloads nothing from OpenSubtitles.
- Translating all kept English: `--es test_mt store` (debug). Writes `<id>.en.srt`, `<id>.mt-he.srt` and `<id>.pieces.tsv` to `Android/data/app.bingepilot/files`, time in logcat (tag `BP-MT`). Delete the files afterwards.
- **Known items:**
  - 16204: Apothecary Diaries S3E1, AV1, embedded English flagged default.
  - 13405: Georgie & Mandy S2E3, another show's download.
  - Solo Leveling S1E8: no human Hebrew, so it goes to translation.
  - Leverage S1E2/S1E3: a glued subtitle, and track names.
- After testing: restore the resume point and the settings (`TESTPLAN.md`).

---

**Desktop:** `gradlew -Pdesktop :desktop:test`
- `SubPilotTest` (no window, no mpv; runs on Linux too): the chain against a made-up server whose downloads replace each other. With a reference: the one that aligns, shifted; none fits: `NoHuman` and the server put back. Without: a hash match ends at once; English with the same times confirms the preview (downloaded again after the English replaced it); nothing confirms: the sure name, unchecked; another human release confirms; confirmed English is the reference; a name that says nothing is not taken unchecked; English is looked for once; the same outcome without a player; a wrong download is not put back; the user's download comes back when nothing better was found; every download refused is `Refused`, not `NoEnglish`.
- `PlayerTest` (real mpv, made-up server): a late subtitle is synced without touching the server; SubPilot skips a subtitle that does not fit and takes the one that does; left-to-right marks; a subtitle turned off while it loads stays off; the delay outlives a retry.
- `JudgeAudioTest` (with `JUDGE_FIXTURE`: `url.txt`, `expect.txt`, `*.srt`): the desktop referee against a real server.
- `OpusTest`: ONNX Runtime loads; translates two lines if the Hebrew model is installed (nothing is downloaded).

---

## 14. What was removed, and why

- **Sync by speech** (2026-12-09, `5078c6c`): syncing against a subtitle in the file or against English is more accurate and cheaper. `Fft.kt` stayed for alignment step 1.
- **A manual "Sync" button** (2026-12-11): SubPilot and Smart sync sync by themselves; manual correction is the delay.
- **Downloading straight from the OpenSubtitles API** (2026-12-13): rejected by the user. The app's key gets 5 downloads a day; more needs each user's own OpenSubtitles account. Not worth the risk to the key. The API is used for search only (`SubtitleIndex`); downloads stay through Plex.
- **Saving a synced subtitle on the server:** researched and rejected. The user prefers no state on the server.
- **ML Kit** (2026-12-12): opus-mt phrases like a subtitle and is faster; ML Kit's literal sentences often made no sense to a reader without English (the user's words). Removing it also took 11.6MB off the APK and Google's servers out of the translation. `SubText.tidy` (its "ללא שם:") went with it.

---

## 15. Desktop (Windows): what differs

The desktop compiles the TV's own `PlayerActivity` (and its parts), `PlayerScreen`, `SubPilot` and settings, so everything above holds there too. Only the engine is its own (`desktop/player/MpvPlayback.kt`):

- **Subtitle files are drawn from local copies**, in `cache/subs`, deleted with the player. The addresses the player sees stay the original ones.
- **Sections:** mpv has one delay and no sections, so `setSubtitleSections` writes a shifted copy (`RefSync.shift`). The delay set by hand is mpv's own, on top.
- **Punctuation:** mpv lays a line out by its first letter, so Hebrew files in the `ltrOrder` convention showed the "?" at the wrong end. Each Hebrew or Arabic line in the copy starts with a left-to-right mark (`MpvPlayback.leftToRight`). ASS files are left as they are. A Hebrew text subtitle **inside** the video is drawn by mpv directly, without the mark.
- **Storage:** `%APPDATA%\BingePilot\store`; models in `%LOCALAPPDATA%\BingePilot\opus`.
- **OpenSubtitles sign-in:** in the settings file, encrypted for the Windows user (DPAPI, `Crypt32Util`).
- **Translation speed:** the ARM-built models run on x64 as they are: 600 short lines (10 different ones, repeated) in 3 seconds, sensible Hebrew (measured 2026-12-12, the developer's PC).
- **Tests:** `PlayerTest` in `desktop/src/test` (real mpv, made-up server).
