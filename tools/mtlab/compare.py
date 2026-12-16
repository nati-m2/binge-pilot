"""A blind side-by-side page of two translations of the same English lines.

    python -I compare.py IN.txt A.txt B.txt OUT.html --title "..." [--only-diff] [--seed N]

Each row shows the English and the two translations in random order (sides 1/2); the reader picks the better
one or "same". Which side was A is kept only in OUT.key.json, next to the page, for scoring afterwards.
The page saves the picks in the browser and exports them as JSON (the "export" button).
"""
import argparse, html, json, random

ap = argparse.ArgumentParser()
ap.add_argument("inp"); ap.add_argument("a"); ap.add_argument("b"); ap.add_argument("out")
ap.add_argument("--title", default="Blind comparison")
ap.add_argument("--only-diff", action="store_true")
ap.add_argument("--seed", type=int, default=7)
x = ap.parse_args()

rd = lambda p: open(p, encoding="utf-8").read().split("\n")
en, A, B = rd(x.inp), rd(x.a), rd(x.b)
rng = random.Random(x.seed)
rows, key = [], []
for i, e in enumerate(en):
    if not e.strip() or i >= len(A) or i >= len(B):
        continue
    if x.only_diff and A[i].strip() == B[i].strip():
        continue
    flip = rng.random() < 0.5
    rows.append((i, e, B[i] if flip else A[i], A[i] if flip else B[i]))
    key.append({"line": i, "side1": "B" if flip else "A"})

tr = "\n".join(
    f'<tr data-i="{i}"><td class="n">{n + 1}</td><td class="en">{html.escape(e)}</td>'
    f'<td class="he" dir="rtl">{html.escape(s1)}</td><td class="he" dir="rtl">{html.escape(s2)}</td>'
    f'<td class="pick"><button data-v="1">1</button><button data-v="=">=</button><button data-v="2">2</button></td></tr>'
    for n, (i, e, s1, s2) in enumerate(rows))
page = f"""<!DOCTYPE html><html lang="he"><head><meta charset="utf-8"><title>{html.escape(x.title)}</title>
<style>body{{font:15px system-ui,sans-serif;margin:24px;background:#fafafa;color:#222}}table{{border-collapse:collapse;width:100%}}
td{{border-bottom:1px solid #ddd;padding:8px;vertical-align:top}}.n{{color:#999;width:2em}}.en{{width:30%;color:#555}}
.he{{font-size:17px}}.pick{{white-space:nowrap}}button{{min-width:2.2em;margin:0 2px;padding:4px;border:1px solid #bbb;background:#fff;border-radius:6px;cursor:pointer}}
button.on{{background:#6b4fd8;color:#fff;border-color:#6b4fd8}}#bar{{position:sticky;top:0;background:#fafafa;padding:8px 0}}</style></head>
<body><div id="bar"><b>{html.escape(x.title)}</b> · {len(rows)} lines · <span id="c"></span> · <button id="ex">export</button></div>
<table>{tr}</table><script>
const K='cmp:'+document.title, s=JSON.parse(localStorage.getItem(K)||'{{}}');
function draw(){{document.querySelectorAll('tr').forEach(r=>r.querySelectorAll('button').forEach(b=>b.classList.toggle('on',s[r.dataset.i]===b.dataset.v)));
document.getElementById('c').textContent=Object.keys(s).length+' picked';}}
document.querySelectorAll('.pick button').forEach(b=>b.onclick=()=>{{s[b.closest('tr').dataset.i]=b.dataset.v;localStorage.setItem(K,JSON.stringify(s));draw();}});
document.getElementById('ex').onclick=()=>navigator.clipboard.writeText(JSON.stringify(s)).then(()=>alert('copied'));draw();
</script></body></html>"""
open(x.out, "w", encoding="utf-8").write(page)
json.dump({"title": x.title, "a": x.a, "b": x.b, "rows": key}, open(x.out.rsplit(".", 1)[0] + ".key.json", "w"), indent=1)
print(f"{len(rows)} rows -> {x.out}")
