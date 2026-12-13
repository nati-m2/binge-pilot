# Pictures of the Windows setup wizard, from docs/mockups/icon-concept.jpg: desktop/installer/*.png
# python scripts/make_installer_art.py
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont
root = Path(__file__).resolve().parent.parent
out = root / 'desktop/installer'
src = Image.open(root / 'docs/mockups/icon-concept.jpg').convert('RGB')
cx, cy = 686, 378
BG, TEAL = (15, 16, 20), (46, 196, 182)

def art(size, half=340):
    """The play sign and the remote, fading into what is behind."""
    a = src.crop((cx - half, cy - half, cx + half, cy + half)).resize((size, size), Image.LANCZOS)
    m = Image.new('L', (size, size), 0)
    pad = size // 14
    ImageDraw.Draw(m).ellipse((pad, pad, size - pad, size - pad), fill=255)
    return a, m.filter(ImageFilter.GaussianBlur(size / 22))

def glow(im, at, r, strength):
    g = Image.new('L', im.size, 0)
    ImageDraw.Draw(g).ellipse((at[0] - r, at[1] - r, at[0] + r, at[1] + r), fill=strength)
    im.paste(Image.new('RGB', im.size, TEAL), (0, 0), g.filter(ImageFilter.GaussianBlur(r * 0.6)))

# First and last page, 164x314 at 100%: made at 4x, so it stays sharp at 250%
W, H = 656, 1256
side = Image.new('RGB', (W, H), BG)
glow(side, (W // 2, 470), 300, 46)
a, m = art(700)
side.paste(a, ((W - 700) // 2, 110), m)
d = ImageDraw.Draw(side)
bold = ImageFont.truetype('C:/Windows/Fonts/segoeuib.ttf', 118)
for text, y, color in (('Binge', 800, (237, 237, 237)), ('Pilot', 920, TEAL)):
    d.text(((W - d.textlength(text, font=bold)) / 2, y), text, font=bold, fill=color)
d.rounded_rectangle((W // 2 - 60, 1100, W // 2 + 60, 1108), 4, fill=TEAL)
side.save(out / 'side.png', optimize=True)

# Corner of the other pages, 58x58 at 100%
Image.open(root / 'desktop/src/main/resources/icon/256.png').save(out / 'corner.png', optimize=True)
