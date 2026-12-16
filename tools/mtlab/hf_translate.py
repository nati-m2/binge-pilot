"""Translate one text per line with an original (Hugging Face) Marian model on the GPU.

For experiments the app's engine can't do yet (beam search, a fine-tuned checkpoint). The app's own output
comes from mtcli (tools/mtcli); compare the two with compare.py.

    python -I hf_translate.py MODEL IN.txt OUT.txt [--beams N] [--prefix ">>heb<<"]

MODEL: a local folder (e.g. models/src/he) or a Hugging Face repo id. Timing goes to stderr as JSON.
"""
import argparse, json, sys, time

import torch
from transformers import MarianMTModel, MarianTokenizer

ap = argparse.ArgumentParser()
ap.add_argument("model"); ap.add_argument("inp"); ap.add_argument("out")
ap.add_argument("--beams", type=int, default=1)
ap.add_argument("--batch", type=int, default=32)
ap.add_argument("--prefix", default="")
a = ap.parse_args()

dev = "cuda" if torch.cuda.is_available() else "cpu"
tok = MarianTokenizer.from_pretrained(a.model)
model = MarianMTModel.from_pretrained(a.model).to(dev).eval()
lines = open(a.inp, encoding="utf-8").read().split("\n")
if lines and lines[-1] == "":
    lines.pop()
out = [""] * len(lines)
todo = sorted((i for i, s in enumerate(lines) if s.strip()), key=lambda i: len(lines[i]))
t0 = time.time()
with torch.inference_mode():
    for k in range(0, len(todo), a.batch):
        idx = todo[k:k + a.batch]
        enc = tok([a.prefix + lines[i] for i in idx], return_tensors="pt", padding=True, truncation=True, max_length=256).to(dev)
        gen = model.generate(**enc, num_beams=a.beams, max_new_tokens=256)
        for i, s in zip(idx, tok.batch_decode(gen, skip_special_tokens=True)):
            out[i] = s.replace("\n", " ")
ms = int((time.time() - t0) * 1000)
open(a.out, "w", encoding="utf-8").write("\n".join(out) + "\n")
print(json.dumps({"model": a.model, "beams": a.beams, "device": dev, "items": len(lines), "ms": ms}), file=sys.stderr)
