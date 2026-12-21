# The model library

Each `<id>.json` here is one translation model the app offers. The app reads this folder on `master` (once a day,
and when Settings › Subtitles opens), so a change here reaches devices with no new app version.

- **All versions stay here**, side by side: the user picks one in Settings. Nothing on a device is ever replaced
  or deleted because of a change here.
- **`"name"`** is the generation's, the same in every language: `Alice` (int8 per tensor), `Dracula` (int8 per
  channel). Characters old enough to be in the public domain, each generation later in the alphabet than the one
  before; next: Nemo, Robin Hood, Sherlock; for experiments: Frankenstein, Jekyll. Latin letters only.
- **`"recommended": true`**, one per language, is the version marked in Settings, and the one a device with no
  model for the language gets. To recommend another, or go back to an older one, move the mark.
- **`"experimental": true`** marks a version as such in Settings. It is never the recommended one, and comes last.
- **`"label"`** is any other short text to show beside a version, by UI language, English for the rest:
  `"label": {"en": "For strong computers", "he": "למחשבים חזקים"}`. Up to 30 letters each.
- **A new model:** `models/cards.py` writes its card, without the mark.
- **Taking a card out** only stops new downloads; who has the model keeps it.

Never change the files of a released model: a new model gets a new id (`he3`) and a new release. Never delete a
release: app versions up to 0.4.12 download from `opus-mt-1` and `opus-mt-2` too.
