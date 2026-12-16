# mt-lab: test bench for on-device translation

A GPU container on pve for translation experiments, with the app's own engine as the judge.
Like the other AI containers on pve it is **off by default** (onboot 0, host RAM is tight): start it for a run,
stop it after, and not next to CT 110 (`ai-models`) without asking the user.

## The container

| | |
|---|---|
| CT | 111 `mt-lab`, Debian 13 minimal (no Open WebUI/postfix: ~20 MB idle), unprivileged |
| Size | 8 cores, 6 GB RAM, 2 GB swap, 40 GB disk |
| GPU | RTX 5060 Ti 16 GB, shared with CT 110; device lines copied from 110's config; NVIDIA userspace 615.78.08 (host's driver, `--no-kernel-module`) |
| Reached | through the relay only: `pct exec 111 -- …` on pve (no SSH) |

`/tmp` in an LXC is RAM: anything large goes to `/opt/mt-lab/tmp` (`TMPDIR`, pip without cache).

## Layout (`/opt/mt-lab`)

| Path | What |
|---|---|
| `bin/mtcli.jar` | The app's engine (`tools/mtcli`): OpusMt + MachineTranslator, the same sources as the TV, CPU |
| `venv/` | torch (cu128, for the 50-series), transformers<5, optimum/onnx, onnxruntime-gpu, sacrebleu |
| `models/release/<lang>/` | The released `.ort` files (`opus-mt-1`), checksums as in `OpusModels.kt` |
| `models/src/<lang>/` | Hugging Face originals (for `hf_translate.py`, fine-tuning, `models/build.py`) |
| `data/` | English test lines (e.g. `he-texts.txt`: 3,500 pieces of 9 episodes) |
| `runs/<date>-<name>/` | One experiment: inputs, outputs, timing, the comparison page |

## Tools

```
java -jar bin/mtcli.jar lines|srt MODELS LANG IN OUT       # our engine: what the TV would show
venv/bin/python -I hf_translate.py MODEL IN OUT --beams 4  # original model on the GPU (beam, fine-tuned)
venv/bin/python -I compare.py IN A B OUT.html --only-diff  # blind page for the user; key in OUT.key.json
```

A candidate model is accepted only after it is built to `.ort` (`models/build.py`) and run through `mtcli`:
the comparison the user judges is always our engine's output, not Python's.

## Moving files

Small files: from claude-dev over the LAN while a temporary `python3 -m http.server --bind 192.168.0.87`
runs there (stopped right after). Models: from the GitHub release / Hugging Face at pinned revisions.
