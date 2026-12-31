# opus-mt models for on-device translation

Binge Pilot translates English subtitles on the device with opus-mt (Helsinki-NLP, University of Helsinki).
This folder holds what is needed to rebuild the app's model files from the original models, and to check them.
The model files themselves are not in git (about 95 MB per language): they are assets of GitHub releases of this
repo (`opus-mt-1` to `opus-mt-6`): regular public releases, never marked Latest, so the app updater
(`releases/latest`, which looks for the APK) never takes one for an app version.
What the app offers is the folder [`library`](library): a small card per model, with its release, sizes and
SHA-256. The app reads the folder itself and downloads `<id>-<file>` from the card's release. How to add or
recommend one: [`library/README.md`](library/README.md).

## Files

| File | What |
|---|---|
| `languages.json` | Language -> Hugging Face repo, pinned commit, target-language token |
| `build.py` | Builds one language (steps below) |
| `add_argmax.py` | Adds the greedy pick to the decoder graph |
| `cards.py` | Writes a new model's card into `library`, and `SHA256SUMS` |
| `texts.json` | What the app says of each generation, in its languages; `cards.py` puts it in the cards |
| `library/` | The cards of the models on offer |
| `SHA256SUMS` | Checksums of the release assets |
| `licenses/` | License texts of the original models; `Nemo.txt`, `VanHelsing.txt`, `Odin.txt`, `Loki.txt`: theirs, part by part |

## Languages

| App | Model | Card license | Token |
|---|---|---|---|
| he | Helsinki-NLP/opus-mt-en-he | Apache-2.0 | |
| es | Helsinki-NLP/opus-mt-en-es | Apache-2.0 | |
| fr | Helsinki-NLP/opus-mt-en-fr | Apache-2.0 | |
| de | Helsinki-NLP/opus-mt-en-de | CC-BY-4.0 | |
| ru | Helsinki-NLP/opus-mt-en-ru | Apache-2.0 | |
| ar | Helsinki-NLP/opus-mt-en-ar | Apache-2.0 | `>>ara<<` |
| pt | Helsinki-NLP/opus-mt-en-ROMANCE | Apache-2.0 | `>>pt_BR<<` (Brazilian, like the UI; `>>pt<<` gives European) |
| he2 | Helsinki-NLP/opus-mt-en-he (same as he) | Apache-2.0 | Hebrew version 2, the recommended one: int8 per channel (`per_channel`), release `opus-mt-2` |
| es2, fr2, de2, ru2, ar2, pt2 | same as the language's first | same | Version 2, int8 per channel as `he2`, release `opus-mt-3` |
| he3 | Nemo: a translator based on Helsinki-NLP/opus-mt-en-he, and a tag step based on answerdotai/ModernBERT-base | CC BY-NC 4.0 for the two trained models, others for the rest: [`licenses/Nemo.txt`](licenses/Nemo.txt) | Release `opus-mt-4`; not built by `build.py`. No longer offered: its card was taken out, and who has it keeps it |
| he4 | Van Helsing: Nemo's translator, and a tag step in one model (`tags.ort`: who speaks to whom and the show's own words) based on answerdotai/ModernBERT-base | CC BY-NC 4.0 for the two trained models, others for the rest: [`licenses/VanHelsing.txt`](licenses/VanHelsing.txt) | Release `opus-mt-5`; engine 3; not built by `build.py`. No longer offered: its card was taken out, and who has it keeps it |
| he5 | Odin: a translator whose weights are the average of Helsinki-NLP/opus-mt-en-he's and Van Helsing's translator's, and a tag step in one model that reads up to 256 lines together, based on dmis-lab/UltraBERT-150M | CC BY-NC 4.0 for the two trained models, others for the rest: [`licenses/Odin.txt`](licenses/Odin.txt) | Release `opus-mt-6`; engine 4; not built by `build.py`. No longer offered: its card was taken out, and who has it keeps it; Loki's files and tag model are in its release too |
| he6 | Loki Classic: Odin's translator and tag step, and a LoRA adapter on its decoder that writes a line with no gender when the tag step is unsure who speaks or to whom | CC BY-NC 4.0 for the trained models and the adapter, others for the rest: [`licenses/Loki.txt`](licenses/Loki.txt) | Release `opus-mt-7`; engine 5; not built by `build.py` |
| he7 | Loki: Odin's translator and tag step, and Loki Classic's adapter trained again with many orders worded as people say them | CC BY-NC 4.0 for the trained models and the adapter, others for the rest: [`licenses/Loki.txt`](licenses/Loki.txt) | Release `opus-mt-8`; engine 5; not built by `build.py` |

The OPUS-MT project releases its models under CC-BY 4.0. Both licenses allow changing and redistributing
the models, with credit and a note that they were changed: the app shows "opus-mt © Helsinki-NLP" in
Settings › About, and this file lists the changes.

## Changes made to the original models

In Alice and Dracula the weights are the original ones; nothing was retrained. Nemo's translator was trained further, on
subtitle lines with marks for who speaks to whom, and then went through the same steps; its licenses and credits, part by
part, are in [`licenses/Nemo.txt`](licenses/Nemo.txt), which is also in its release. Van Helsing has the same translator and
one tag model for both of Nemo's (its word-guessing layer trained to guess as ModernBERT's own): [`licenses/VanHelsing.txt`](licenses/VanHelsing.txt). Odin's translator is that one
and the original averaged, weight by weight, half and half: it still follows the marks, and its wording is closer to the original's. Its tag model
is new, built on UltraBERT: [`licenses/Odin.txt`](licenses/Odin.txt).

1. **Vocabulary cut per side.** The original shares one vocabulary (58–66k pieces) between the encoder and
   the decoder. The encoder keeps only the pieces of `source.spm` (plus the target-language token), the
   decoder and output layer only those of `target.spm` (about 32k each). New ids: 0 EOS, 1 UNK, 2 PAD
   (also the decoder start). Greedy output is checked to be identical to the original on 300 subtitle lines.
2. **Export to ONNX** with Optimum (`text2text-generation-with-past`, merged decoder with key/value cache).
3. **int8** weights (`quantize_dynamic`, MatMul and Gather; one scale per tensor, or per output channel for an entry with `"per_channel": true`).
4. **Greedy pick in the graph:** the decoder returns the next id (`am_idx`) instead of the logits.
5. **ORT format** for ARM (`--optimization_style Fixed`), loaded by the app from a mapped file.

`src.vocab` is `piece<TAB>score<TAB>id` per line, from `source.spm`; a first line `>>xx<<<TAB>0<TAB>id`
is the token put before every input. `tgt.vocab` is one piece per id.

How close each version stays to the uncompressed model (greedy, 1,500 lines of 7 episodes; same text / mean chrF):

| | es | fr | de | ru | ar | pt |
|---|---|---|---|---|---|---|
| Alice (per tensor) | 67.9% / 91.1 | 62.6% / 86.9 | 62.4% / 87.3 | 60.5% / 86.3 | 63.7% / 88.3 | 39.3% / 79.3 |
| Dracula (per channel) | 76.1% / 93.3 | 74.5% / 91.7 | 76.5% / 92.2 | 72.0% / 90.9 | 75.1% / 92.7 | 57.1% / 86.5 |

## Rebuild

```
python -m venv venv && venv/bin/pip install torch transformers sentencepiece optimum[onnxruntime] onnx onnxruntime
venv/bin/python -I models/build.py <lang> <work dir> <english lines.txt>   # per language, ~1-2 min
venv/bin/python -I models/cards.py <work dir>/out          # after the files are in a release
```

`build.py` keeps the downloaded originals in `<work>/src/<lang>` (a backup in case they leave Hugging Face),
stops if the cut model differs from the original, prints int8-vs-fp32 samples, and writes
`<work>/out/<lang>-<file>`. It also writes `<work>/build/<lang>/fixture`, for
`OPUS_FIXTURE=<that dir> gradlew -PplexOnly :core:test` (the app's tokenizer against Python's).
New files go to a new release, never over the old assets: older app versions check the old checksums.
A new model needs an id of its own in `languages.json` (`<lang><version>`, e.g. `he3`) with its `"release"`
(`opus-mt-1` when missing). Order: build, create the release (`--latest=false`) with the files, then the card.
`"engine"` in a card is the engine it needs (`ModelLibrary.ENGINE`): older apps do not show a newer one. `cards.py` sets
it: 1, or 2 for a model with a tag step (`"tagger": {"id": ..., "release": ..., "from": [...]}` in its `languages.json` entry, with
the files `<tagger id>-<file>` in `<work dir>/out` beside the model's). 5 for a LoRA step (`"lora": {"from": ...}` with a tagger, and `<id>-lora.onnx_adapter` in `<work dir>/out`).
