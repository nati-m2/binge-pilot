# Writes a model's card, <id>.json, from the files build.py made, and adds them to SHA256SUMS.
# Usage: python cards.py <work dir>/out [id ...]     (no id: every one there without a card)
# The card goes to models/library: from the moment it is on master, the app offers that model beside the others.
# To recommend it, move "recommended": true to it from the language's other card.
# Its label and what is new in it come from texts.json, by its name. After a change there: python cards.py texts
# (\u200f after a Latin name at the end of a Hebrew or Arabic text: without it the size that follows is drawn before the name.)
# A model with a tag step has "tagger": {"id": ..., "release": ..., "from": [...]} in languages.json, and that id's files in out too;
# one built on UltraBERT also has "base": "ultrabert" there (engine 4; none told: ModernBERT).
# A model with a LoRA step after the tag step has "lora": {"from": ...} there (engine 5), and its adapter in out as <id>-lora.onnx_adapter,
# beside a decoder made to take one.
import sys, os, re, json, hashlib
HERE = os.path.dirname(os.path.abspath(__file__))
NAMES = ["encoder_model.ort", "decoder_model_merged.ort", "src.vocab", "tgt.vocab"]
TAGS = ["tag.ort", "mlm.ort", "bpe.txt", "names.txt", "words.txt"]
# A tagger whose one model does both: its tags.ort is in out instead of tag.ort and mlm.ort
ONE = ["tags.ort", "bpe.txt", "names.txt", "words.txt"]
# The oldest ModelLibrary.ENGINE that runs a model: older apps leave its card out
ENGINE, ENGINE_TAGS, ENGINE_ONE, ENGINE_ULTRA, ENGINE_LORA = 1, 2, 3, 4, 5
LORA = "lora.onnx_adapter"
def write(card):
    card.update(json.load(open(f"{HERE}/texts.json", encoding="utf-8")).get(card["name"], {}))
    # The files last, as before: the words are what people read
    card["files"] = card.pop("files")
    with open(f"{HERE}/library/{card['id']}.json", "w", encoding="utf-8") as f: f.write(json.dumps(card, indent=2, ensure_ascii=False) + "\n")
if sys.argv[1:] == ["texts"]:
    for f in sorted(os.listdir(f"{HERE}/library")):
        if f.endswith(".json"): write(json.load(open(f"{HERE}/library/{f}", encoding="utf-8")))
    sys.exit()
out, ids = sys.argv[1], sys.argv[2:]
cfg = json.load(open(f"{HERE}/languages.json", encoding="utf-8"))
has = lambda i: os.path.exists(f"{HERE}/library/{i}.json")
if not ids: ids = [i for i in cfg if not has(i) and all(os.path.exists(f"{out}/{i}-{n}") for n in NAMES)]
sums = dict(reversed(l.split()) for l in open(f"{HERE}/SHA256SUMS")) if os.path.exists(f"{HERE}/SHA256SUMS") else {}
def parts(i, names):
    d = {}
    for n in names:
        p = f"{out}/{i}-{n}"
        d[n] = {"size": os.path.getsize(p), "sha256": hashlib.sha256(open(p, "rb").read()).hexdigest()}
        # A tagger is shared: its released files never change either
        if sums.get(f"{i}-{n}", d[n]["sha256"]) != d[n]["sha256"]: sys.exit(f"{i}-{n} is not the released file; new files need a new id")
        sums[f"{i}-{n}"] = d[n]["sha256"]
    return d
for i in ids:
    # Devices keep what they downloaded: other files need another id
    if has(i): sys.exit(f"{i} has a card already; a new model gets a new id")
    lang, version = re.fullmatch(r"([a-z]+)(\d*)", i).groups()
    tagger = cfg[i].get("tagger")
    one = bool(tagger) and os.path.exists(f"{out}/{tagger['id']}-tags.ort")
    ultra = bool(tagger) and tagger.get("base", "modernbert") != "modernbert"
    # The app takes such a card for a bad one and shows nothing
    if ultra and not one: sys.exit(f"{tagger['id']}: a tag step on {tagger['base']} is one model, {tagger['id']}-tags.ort is not there")
    lora = cfg[i].get("lora")
    # The adapter reads the tag step's scores
    if lora and not tagger: sys.exit(f"{i}: a LoRA step needs the tag step")
    card = {"id": i, "lang": lang, "version": int(version or 1), "name": cfg[i].get("name", "Alice"),
            "engine": ENGINE_LORA if lora else ENGINE_ULTRA if ultra else ENGINE_ONE if one else ENGINE_TAGS if tagger else ENGINE, "release": cfg[i].get("release", "opus-mt-1")}
    for k in ("strength", "experimental"):
        if k in cfg[i]: card[k] = cfg[i][k]
    if tagger: card.update(steps=["translate", "tags"], tagger={**{k: tagger[k] for k in ("id", "release", "base", "from") if k in tagger}, "files": parts(tagger["id"], ONE if one else TAGS)})
    if lora: card.update(steps=card["steps"] + ["lora"], lora={"from": lora["from"]})
    card["files"] = parts(i, NAMES + ([LORA] if lora else []))
    write(card)
    print("library/" + i + ".json")
with open(f"{HERE}/SHA256SUMS", "w") as f: f.write("".join(f"{sums[k]}  {k}\n" for k in sorted(sums)))
