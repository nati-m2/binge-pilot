# Builds the launcher icon and TV banner from docs/mockups/icon-concept.jpg.
# python scripts/make_icons.py docs/mockups/icon-concept.jpg app/src/main/res preview.png
import sys
from PIL import Image, ImageDraw, ImageFont, ImageFilter
src, res, preview = sys.argv[1], sys.argv[2], sys.argv[3]
im = Image.open(src).convert('RGB')
W, H = im.size

def gradient(w, h, a=(45, 48, 53), b=(20, 21, 26)):
    g = Image.new('RGB', (w, h)); p = g.load()
    for y in range(h):
        for x in range(w):
            t = (x / w + y / h) / 2
            p[x, y] = tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))
    return g

def feather(w, h, pad):
    m = Image.new('L', (w, h), 0)
    ImageDraw.Draw(m).ellipse((pad, pad, w - pad, h - pad), fill=255)
    return m.filter(ImageFilter.GaussianBlur(pad / 2))

# Icon artwork: content box 484..888 x 148..608, center (686, 378)
cx, cy = 686, 378

# Adaptive-icon foreground, 108dp at 4x = 432px; art ~61% = inside the safe zone
S = 756
fg = gradient(S, S)
art = im.crop((cx - 300, cy - 300, cx + 300, cy + 300))
fg.paste(art, ((S - 600) // 2, (S - 600) // 2), feather(600, 600, 40))
fg = fg.resize((432, 432), Image.LANCZOS)
fg.save(f'{res}/drawable-nodpi/ic_launcher_fg.png', optimize=True)

# TV banner 320x180dp at xhdpi = 640x360
BW, BH = 640, 360
bn = gradient(BW, BH)
side = 620  # source square around the art
art = im.crop((cx - side // 2, cy - side // 2, cx + side // 2, cy + side // 2))
size = 330
art = art.resize((size, size), Image.LANCZOS)
bn.paste(art, (-12, (BH - size) // 2), feather(size, size, 12))
d = ImageDraw.Draw(bn)
font = ImageFont.truetype('C:/Windows/Fonts/segoeuib.ttf', 92)
x = 300
d.text((x, 62), 'Binge', font=font, fill=(237, 237, 237))
d.text((x, 162), 'Pilot', font=font, fill=(242, 140, 40))
bn.save(f'{res}/drawable-xhdpi/banner.png', optimize=True)

# Preview sheet: banner + icon masked as circle and rounded square
pv = Image.new('RGB', (BW + 40 + 432 * 2 // 2 + 40 + 216, 400), (10, 10, 12))
pv.paste(bn, (20, 20))
small = fg.resize((216, 216), Image.LANCZOS)
circ = Image.new('L', (216, 216), 0); ImageDraw.Draw(circ).ellipse((0, 0, 215, 215), fill=255)
pv.paste(small, (BW + 40, 20), circ)
rr = Image.new('L', (216, 216), 0); ImageDraw.Draw(rr).rounded_rectangle((0, 0, 215, 215), 40, fill=255)
pv.paste(small, (BW + 40 + 236, 20), rr)
pv.save(preview)
