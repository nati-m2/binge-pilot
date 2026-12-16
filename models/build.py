# Builds the app's opus-mt files for one language from the pinned Hugging Face model.
# Usage: python build.py <lang> <work dir> <english texts, one per line>
# Steps: download (kept as backup) -> cut vocab per side -> ONNX -> int8 -> argmax in graph -> ORT (arm)
#        -> src.vocab/tgt.vocab -> checks -> <work>/out/<lang>-<file> + sha256.
import sys, os, json, shutil, hashlib, subprocess, numpy as np, torch
from huggingface_hub import snapshot_download

HERE = os.path.dirname(os.path.abspath(__file__))
lang, W, texts_path = sys.argv[1], os.path.abspath(sys.argv[2]), sys.argv[3]
cfg = json.load(open(f"{HERE}/languages.json"))[lang]
prefix = cfg["prefix"]
S, D, OUT = f"{W}/src/{lang}", f"{W}/build/{lang}", f"{W}/out"
for p in (D, OUT): os.makedirs(p, exist_ok=True)
PY = sys.executable
EOS, UNK, PAD = 0, 1, 2  # ids after the cut
texts = [l.rstrip("\n") for l in open(texts_path, encoding="utf-8")]
check = [t for t in texts if t.strip()][:300]

# 1. original files, pinned
snapshot_download(cfg["repo"], revision=cfg["revision"], local_dir=S,
                  allow_patterns=["*.json", "*.spm", "pytorch_model.bin", "README.md", "LICENSE*", "*.txt"])

# 2. cut the joint vocab: encoder keeps source.spm pieces (+ target-language token), decoder keeps target.spm pieces
import sentencepiece as spm
from sentencepiece import sentencepiece_model_pb2 as pb
from transformers import MarianMTModel, MarianConfig, MarianTokenizer
v = json.load(open(f"{S}/vocab.json")); oEOS, oUNK, oPAD = v["</s>"], v["<unk>"], v["<pad>"]
def keep(side, extra=()):
    sp = spm.SentencePieceProcessor(model_file=f"{S}/{side}.spm")
    ids = sorted(({v[p] for p in (sp.id_to_piece(i) for i in range(sp.get_piece_size())) if p in v} | set(extra)) - {oEOS, oUNK, oPAD})
    return [oEOS, oUNK, oPAD] + ids
src = keep("source", [v[prefix]] if prefix else [])
tgt = keep("target")
n_src, n_tgt = len(src), len(tgt)
while len(src) < len(tgt): src.append(oUNK)  # transformers needs one size both sides; unused rows
while len(tgt) < len(src): tgt.append(oUNK)  # copies of UNK: argmax picks the first (real) one
print(lang, "pieces src", n_src, "tgt", n_tgt, "rows", len(src))
m = MarianMTModel.from_pretrained(S).eval(); tok = MarianTokenizer.from_pretrained(S)
W0, B0 = m.model.shared.weight.data, m.final_logits_bias.data
pcfg = MarianConfig.from_dict({**m.config.to_dict(), "vocab_size": len(src), "decoder_vocab_size": len(tgt),
       "share_encoder_decoder_embeddings": False, "tie_word_embeddings": False, "pad_token_id": PAD,
       "decoder_start_token_id": PAD, "eos_token_id": EOS, "bos_token_id": EOS, "forced_eos_token_id": EOS, "bad_words_ids": [[PAD]]})
n = MarianMTModel(pcfg).eval()
sd = {k: t for k, t in m.state_dict().items() if not any(s in k for s in ("embed_tokens", "shared", "lm_head", "final_logits_bias", "embed_positions"))}
n.load_state_dict(sd, strict=False)
with torch.no_grad():
    n.model.encoder.embed_tokens.weight.copy_(W0[src]); n.model.decoder.embed_tokens.weight.copy_(W0[tgt])
    n.lm_head.weight.copy_(W0[tgt]); n.final_logits_bias.copy_(B0[:, tgt])
    n.model.encoder.embed_positions.weight.copy_(m.model.encoder.embed_positions.weight)
    n.model.decoder.embed_positions.weight.copy_(m.model.decoder.embed_positions.weight)
n.generation_config.update(pad_token_id=PAD, decoder_start_token_id=PAD, eos_token_id=EOS, bos_token_id=EOS, forced_eos_token_id=EOS, bad_words_ids=[[PAD]])
n.save_pretrained(f"{D}/pt")
s2n = {}
for i, o in enumerate(src): s2n.setdefault(o, i)
def orig_ids(t): return tok((prefix + " " if prefix else "") + t, truncation=True, max_length=256).input_ids
same, ref, odd = 0, [], 0
inv = {i: p for p, i in v.items()}; tset = set(tgt[:n_tgt])
with torch.no_grad():
    for t in check:
        x = orig_ids(t)
        a = m.generate(torch.tensor([x]), num_beams=1, max_new_tokens=200)[0].tolist()
        c = n.generate(torch.tensor([[s2n.get(i, UNK) for i in x]]), num_beams=1, max_new_tokens=200)[0].tolist()
        ref.append([i for i in c if i > PAD]); b = [tgt[i] for i in c]
        if a == b: same += 1; continue
        # Allowed only where the original wrote a piece the target side lacks (shared-vocabulary quirk)
        outside = [inv[i] for i in a if i not in tset]
        print(f"  differs: {t!r}\n    orig {[inv[i] for i in a]}\n    cut  {[inv[i] for i in b]}\n    orig pieces outside target.spm: {outside}")
        odd += not outside
print(lang, "cut model identical to original:", same, "/", len(check), "unexplained:", odd)
assert odd == 0, "cut model differs from the original"
del m

# 3-6. ONNX, int8, argmax, ORT
def run(*a): subprocess.run([PY, *a], check=True)
run("-m", "optimum.commands.optimum_cli", "export", "onnx", "--model", f"{D}/pt", "--task", "text2text-generation-with-past", f"{D}/fp32")
from onnxruntime.quantization import quantize_dynamic, QuantType
os.makedirs(f"{D}/q", exist_ok=True); os.makedirs(f"{D}/ort", exist_ok=True)
for name in ("encoder_model", "decoder_model_merged"):
    # per_channel (he2, release opus-mt-2): a scale per output channel instead of one per tensor; same size and speed
    quantize_dynamic(f"{D}/fp32/{name}.onnx", f"{D}/q/{name}.onnx", weight_type=QuantType.QInt8,
                     per_channel=cfg.get("per_channel", False),
                     op_types_to_quantize=["MatMul", "Gather"], extra_options={"EnableSubgraph": True})
shutil.copy(f"{D}/q/encoder_model.onnx", f"{D}/ort/")
run("-I", f"{HERE}/add_argmax.py", f"{D}/q/decoder_model_merged.onnx", f"{D}/ort/decoder_model_merged.onnx", str(PAD), str(len(tgt)))
run("-m", "onnxruntime.tools.convert_onnx_models_to_ort", f"{D}/ort", "--optimization_style", "Fixed", "--target_platform", "arm")

# 7. vocab files: src.vocab "piece\tscore\tid" (a ">>xx<<" line = token put before every input), tgt.vocab one piece per id
mp = pb.ModelProto(); mp.ParseFromString(open(f"{S}/source.spm", "rb").read())
with open(f"{D}/src.vocab", "w", encoding="utf-8") as f:
    if prefix: f.write(f"{prefix}\t0\t{s2n[v[prefix]]}\n")
    for p in mp.pieces:
        if p.type == 1 and p.piece in v and v[p.piece] in s2n: f.write(f"{p.piece}\t{p.score}\t{s2n[v[p.piece]]}\n")
inv = {i: p for p, i in v.items()}
with open(f"{D}/tgt.vocab", "w", encoding="utf-8") as f:
    for i, o in enumerate(tgt): f.write(("<eos>" if i == 0 else "<unk>" if i == 1 else "<pad>" if i == 2 or i >= n_tgt else inv[o]).replace("\n", " ") + "\n")

# 8. fixture for SentencePieceTest (OPUS_FIXTURE): every text, ids as the app must make them (no prefix)
fx = f"{D}/fixture"; os.makedirs(fx, exist_ok=True); shutil.copy(f"{D}/src.vocab", fx)
with open(f"{fx}/texts.txt", "w", encoding="utf-8") as ft, open(f"{fx}/ids.txt", "w") as fi:
    for t in texts:
        t = t.replace("\n", " "); ft.write(t + "\n")
        fi.write(" ".join(str(s2n.get(i, UNK)) for i in tok(t).input_ids[:-1][:255]) + " 0\n")

# 9. int8 graph against the cut fp32 model, greedy, batch 16 (int8 is expected to differ a little)
import onnxruntime as ort
o = ort.SessionOptions(); o.intra_op_num_threads = 4
enc = ort.InferenceSession(f"{D}/ort/encoder_model.ort", o); dec = ort.InferenceSession(f"{D}/ort/decoder_model_merged.ort", o)
pn = [i.name for i in dec.get_inputs() if i.name.startswith("past")]; on = [x.name for x in dec.get_outputs()]
ids = [[s2n.get(i, UNK) for i in orig_ids(t)] for t in check]
order = sorted(range(len(ids)), key=lambda i: len(ids[i])); got = [None] * len(ids)
for c in range(0, len(order), 16):
    ch = order[c:c + 16]; k = len(ch); L = max(len(ids[i]) for i in ch)
    x = np.full((k, L), PAD, np.int64); mk = np.zeros((k, L), np.int64)
    for r, i in enumerate(ch): x[r, :len(ids[i])] = ids[i]; mk[r, :len(ids[i])] = 1
    h = enc.run(None, {"input_ids": x, "attention_mask": mk})[0]
    past = {p: np.zeros((k, 8, 0, 64), np.float32) for p in pn}; cur = np.full((k, 1), PAD, np.int64)
    res = [[] for _ in range(k)]; done = np.zeros(k, bool)
    for s in range(min(256, 2 * L + 10)):
        r = dec.run(None, {"input_ids": cur, "encoder_attention_mask": mk, "encoder_hidden_states": h, "use_cache_branch": np.array([s > 0]), **past})
        nx = r[0].reshape(k)
        for j in range(k):
            if not done[j]:
                if nx[j] == EOS: done[j] = True
                else: res[j].append(int(nx[j]))
        for name, val in zip(on[1:], r[1:]):
            p = name.replace("present", "past_key_values")
            if s == 0 or ".decoder." in p: past[p] = val
        cur = nx.reshape(k, 1)
        if done.all(): break
    for r, i in enumerate(ch): got[i] = res[r]
tv = open(f"{D}/tgt.vocab", encoding="utf-8").read().split("\n")
def text(ii): return "".join(tv[i] for i in ii if i > PAD).replace("▁", " ").strip()
print(lang, "int8 same as fp32:", sum(a == b for a, b in zip(got, ref)), "/", len(check))
for i in range(0, len(check), 60): print("  ", check[i], "\n   fp32:", text(ref[i]), "\n   int8:", text(got[i]))

# 10. release files
for f in ("encoder_model.ort", "decoder_model_merged.ort"): shutil.copy(f"{D}/ort/{f}", f"{OUT}/{lang}-{f}")
for f in ("src.vocab", "tgt.vocab"): shutil.copy(f"{D}/{f}", f"{OUT}/{lang}-{f}")
for f in sorted(os.listdir(OUT)):
    if f.startswith(lang + "-") and not f.endswith(".sha256"):
        h = hashlib.sha256(open(f"{OUT}/{f}", "rb").read()).hexdigest()
        print(f"{h}  {f}  {os.path.getsize(f'{OUT}/{f}')}")
