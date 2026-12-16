# opus-mt models for on-device translation

Binge Pilot translates English subtitles on the device with opus-mt (Helsinki-NLP, University of Helsinki).
This folder holds what is needed to rebuild the app's model files from the original models, and to check them.
The model files themselves are not in git (about 95 MB per language): they are assets of the GitHub release
`opus-mt-1` of this repo: a regular public release, but not marked Latest, so the app updater
(`releases/latest`, which looks for the APK) never takes it for an app version.
The app downloads `<lang>-<file>` from there and checks size and SHA-256 against `OpusModels.kt`.

## Files

| File | What |
|---|---|
| `languages.json` | Language -> Hugging Face repo, pinned commit, target-language token |
| `build.py` | Builds one language (steps below) |
| `add_argmax.py` | Adds the greedy pick to the decoder graph |
| `gen_kotlin.py` | Writes `app/.../data/OpusModels.kt` (sizes, SHA-256) and `SHA256SUMS` |
| `SHA256SUMS` | Checksums of the release assets |
| `licenses/` | License texts of the original models |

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
| he2 | Helsinki-NLP/opus-mt-en-he (same as he) | Apache-2.0 | Hebrew version 2, on trial: int8 per channel (`per_channel`), release `opus-mt-2` |

The OPUS-MT project releases its models under CC-BY 4.0. Both licenses allow changing and redistributing
the models, with credit and a note that they were changed: the app shows "opus-mt © Helsinki-NLP" in
Settings › Subtitles, and this file lists the changes.

## Changes made to the original models

The weights are the original ones; nothing was retrained.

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

## Rebuild

```
python -m venv venv && venv/bin/pip install torch transformers sentencepiece optimum[onnxruntime] onnx onnxruntime
venv/bin/python -I models/build.py <lang> <work dir> <english lines.txt>   # per language, ~1-2 min
venv/bin/python -I models/gen_kotlin.py <work dir>/out
```

`build.py` keeps the downloaded originals in `<work>/src/<lang>` (a backup in case they leave Hugging Face),
stops if the cut model differs from the original, prints int8-vs-fp32 samples, and writes
`<work>/out/<lang>-<file>`. It also writes `<work>/build/<lang>/fixture`, for
`OPUS_FIXTURE=<that dir> gradlew -PplexOnly :core:test` (the app's tokenizer against Python's).
New files go to a new release, never over the old assets: older app versions check the old checksums.
A model in another release than `opus-mt-1` has `"release"` in `languages.json`; `gen_kotlin.py` writes it to
`OpusModels.RELEASE` and the app downloads its files from there (`OpusMt.url`). `opus-mt-2` holds only `he2-*`.
