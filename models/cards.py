# Writes a model's card, <id>.json, from the files build.py made, and adds them to SHA256SUMS.
# Usage: python cards.py <work dir>/out [id ...]     (no id: every one there without a card)
# The card goes to models/library: from the moment it is on master, the app offers that model beside the others.
# To recommend it, move "recommended": true to it from the language's other card.
import sys, os, re, json, hashlib
HERE = os.path.dirname(os.path.abspath(__file__))
NAMES = ["encoder_model.ort", "decoder_model_merged.ort", "src.vocab", "tgt.vocab"]
ENGINE = 1  # raise with ModelLibrary.ENGINE when a model needs a newer app
out, ids = sys.argv[1], sys.argv[2:]
cfg = json.load(open(f"{HERE}/languages.json"))
has = lambda i: os.path.exists(f"{HERE}/library/{i}.json")
if not ids: ids = [i for i in cfg if not has(i) and all(os.path.exists(f"{out}/{i}-{n}") for n in NAMES)]
sums = dict(reversed(l.split()) for l in open(f"{HERE}/SHA256SUMS")) if os.path.exists(f"{HERE}/SHA256SUMS") else {}
for i in ids:
    # Devices keep what they downloaded: other files need another id
    if has(i): sys.exit(f"{i} has a card already; a new model gets a new id")
    lang, version = re.fullmatch(r"([a-z]+)(\d*)", i).groups()
    files = {}
    for n in NAMES:
        p = f"{out}/{i}-{n}"
        files[n] = {"size": os.path.getsize(p), "sha256": hashlib.sha256(open(p, "rb").read()).hexdigest()}
        sums[f"{i}-{n}"] = files[n]["sha256"]
    card = {"id": i, "lang": lang, "version": int(version or 1), "name": cfg[i].get("name", "Alice"), "engine": ENGINE,
            "release": cfg[i].get("release", "opus-mt-1"), "files": files}
    with open(f"{HERE}/library/{i}.json", "w") as f: f.write(json.dumps(card, indent=2) + "\n")
    print("library/" + i + ".json")
with open(f"{HERE}/SHA256SUMS", "w") as f: f.write("".join(f"{sums[k]}  {k}\n" for k in sorted(sums)))
