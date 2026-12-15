# Local Server: Binge Pilot without Plex

Status: idea (2026-12-14). This is not a technical spec. It records what we want and why, so the design can come later.

## The idea
Binge Pilot on the computer, fed straight from folders on the computer instead of from a Plex server. It keeps the same app, screens, player and subtitle engine. Only the source of the media changes.

## Why
- **Friends want to try it, but they don't have Plex.** Today the first step is "install a Plex server, sign in, set up libraries", and that loses most people. With this, you install Binge Pilot, point it at a folder and start watching.
- **The computer doesn't need a server.** The files are already on the same machine. A server between the app and the files adds setup and adds nothing.
- **It fits the project's principles.** You see only your own content, with no Discover, no ads and no streaming services. Playback problems are solved on the device, not by a server.

## Who it's for
- Mainly the Windows desktop app.
- People with a folder of movies and shows and no media server: friends, testers, first-time users.
- Plex stays as it is. This is a second way in, not a replacement.

## What the user should experience
- **First run** offers a choice: "Plex" or "Folders on this computer". The folders path never asks for an account or a login.
- **Pick one or more folders** (movies, shows, or mixed). The app finds what's in them on its own and keeps up when files are added or removed.
- **It looks like the Plex version:** posters, backdrops, descriptions, cast, genres, seasons and episodes, Continue watching and Recently added.
- **Your own state:** watched/unwatched, resume points and a personal favorites list are all kept on the computer.
- **Everything plays.** mpv plays the files directly, so no conversion is needed.
- **Subtitles work as they do today:** SubPilot, auto sync, and on-device machine translation. Online subtitle search and download go straight to the provider, because there is no Plex in the middle to do it.

## Building blocks (the idea only)
- **A new implementation of the existing `MediaServer` interface.** The screens and the player already talk only to that interface, so they shouldn't need to change.
- **Recognizing files** by their names and folders (movie title and year; show / season / episode).
- **Metadata from an online database** (e.g. TMDB): artwork, descriptions, cast and the IMDb id that SubPilot uses. It is cached on the computer.
- **A small local database** for watched state, progress, favorites and "added" dates.

## What we give up (at least at first)
Some things are computed by Plex today and won't exist at first:
- Intro and credits markers.
- Seek preview thumbnails.
- Theme music.
- The plex.tv Watchlist (replaced by local favorites).

Any of these can come back later as its own feature.

## Open questions
- **Online subtitle downloads** without Plex: the provider's limits, and whether each user needs their own account.
- **The metadata provider's terms** (API key and attribution).
- **How forgiving file recognition must be** with messy names, and what the user does when a title is matched wrong.
- **Folders on a network share** (NAS) as well as local disks, now or later.
- **Later:** the same module on the TV app (e.g. a USB drive). That's not a goal for now.
