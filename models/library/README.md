# The model library

Each `<id>.json` here is one translation model the app offers. The app reads this folder on `master` (once a day,
and when Settings › Subtitles opens), so a change here reaches devices with no new app version.

- **All versions stay here**, side by side: the user picks one in Settings. Nothing on a device is ever replaced
  or deleted because of a change here.
- **`"name"`** is the generation's, the same in every language: `Alice` (int8 per tensor), `Dracula` (int8 per
  channel), `Nemo` (with a tag step), `Van Helsing` (Nemo's, with the tag step in one model), `Odin` (that translator averaged with Dracula's, with a tag model that reads a whole scene). The first four are characters old enough to
  be in the public domain, each later in the alphabet than the one before; from Odin on, gods of the old myths. For experiments: Frankenstein, Jekyll. Latin letters only.
- **Our own models** are the ones whose English credits say `natilab ©`: the app's credit line in About takes their names from
  their cards, so a new name needs no new app.
- **`"recommended": true`**, one per language, is the version marked in Settings, and the one a device with no
  model for the language gets. To recommend another, or go back to an older one, move the mark.
- **`"experimental": true`** marks a version as such in Settings. It is never the recommended one, and comes last.
- **`"label"`** is any other short text to show in a version's window (up to 0.7.1: in the list too), by UI language, English for the rest:
  `"label": {"en": "For strong computers", "he": "למחשבים חזקים"}`. Up to 30 letters each.
- **`"about"`** is what it does, by UI language too, in a few sentences (up to 600 letters): the window that opens before a
  download shows it, with the size and the number, `OpusSubPilot Gen <version>`. Apps up to 0.6.0 have no such window.
- **`"credits"`** follows it there, above the download button: who made what the model is built of, `part: name, by whom`,
  a line each (up to 8 lines, 500 letters). The licenses in full stay in `models/licenses` and Settings › About.
- All three come from `models/texts.json`, by the generation's name; after a change there run `python models/cards.py texts`.
  Say only what was measured.
- **A model with a tag step** has `"engine": 2`, `"steps": ["translate", "tags"]` and a `"tagger"` with its own `"id"`,
  `"release"` and `"files"`: a second model reads the English around each line, finds who is speaking to whom and the
  show's own words, and those lines are translated again. Models that name the same tagger share one copy on the
  device. Apps before engine 2 (0.5 and older) leave such a card out. Its files: `tag.ort`, `mlm.ort`, `bpe.txt`, `names.txt`, `words.txt`.
- **A tag step in one model** has `"engine": 3` and, in its `"tagger"`, `tags.ort` in place of `tag.ort` and `mlm.ort`
  (one model for both: who speaks to whom, and what fits a hidden word). Apps before 0.8.0 leave such a card out;
  a card with `tags.ort` and an engine below 3 is a bad one. `models/cards.py` writes it when `<tagger>-tags.ort` is there.
- **A tag step on another base** has `"engine": 4` and `"base": "ultrabert"` in its `"tagger"`: other token ids, its own `bpe.txt`, and up to
  256 lines read together (`TagBase` in `core`). Without `"base"`: ModernBERT, 32 lines. Apps before engine 4 (0.8 and older) leave such a card out,
  and a `"base"` an app does not know makes the card a bad one: read the wrong way, a tagger gives nonsense.
- **`"steps"`** are what runs for a translation, in order, and nothing else does: the app loads a step's models only when its
  card has it. They start with `"translate"`; a step an app does not know, or one twice, makes the card a bad one.
- **A LoRA step** has `"engine": 5`, `"steps": ["translate", "tags", "lora"]`, `"lora": {"from": 0.2}` and the adapter
  `lora.onnx_adapter` among its files, beside a decoder made to take one (with no adapter on, it is the plain decoder).
  After the tag step, a line it left as it was, with a side scored from `"from"` up to that tag's threshold and that side's
  gender showing in the Hebrew, is translated again with the adapter on and the side marked on its English. It needs the
  tag step before it. Apps before engine 5 leave such a card out.
- **A file another model already has** (same name, size and checksum in that model's card, e.g. Loki's encoder is Odin's)
  is copied on the device, not downloaded again; a copy that fails its check is downloaded.
- **`"from"`** in a `"tagger"`: the score each tag counts from, as measured for that tagger: she speaks, to a woman, to
  several, e.g. `[0.86, 0.81, 0.72]`. Without it, and in 0.6.0, which doesn't read it: 0.901, 0.825, 0.737.
- **`"strength"`** is how good a model is beside its language's others, a whole number; without it, the version counts.
  A translation kept on a device or on the server by a weaker model is made again, while it plays, on a device that
  has a stronger one. Give a new model a lower strength than its version when it is not better than the one before.
- **A new model:** `models/cards.py` writes its card, without the mark.
- **Taking a card out** only stops new downloads; who has the model keeps it.

Never change the files of a released model: a new model gets a new id (`he3`) and a new release. Never delete a
release: app versions up to 0.4.12 download from `opus-mt-1` and `opus-mt-2` too.
