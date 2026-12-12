# Builds the Windows icon from docs/mockups/icon-concept.jpg (same art as the TV icon): the .ico of the
# installer and the .exe, and the window's own pictures.
# python scripts/make_desktop_icon.py
from pathlib import Path
from PIL import Image, ImageDraw
root = Path(__file__).resolve().parent.parent
im = Image.open(root / 'docs/mockups/icon-concept.jpg').convert('RGB')
cx, cy = 686, 378  # middle of the art, about 404 x 460

def icon(size):
    # Small ones show the art bigger, or it can't be read
    half = 250 if size <= 48 else 285
    art = im.crop((cx - half, cy - half, cx + half, cy + half)).resize((1024, 1024), Image.LANCZOS)
    mask = Image.new('L', (1024, 1024), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 1023, 1023), 200, fill=255)
    art.putalpha(mask)
    return art.resize((size, size), Image.LANCZOS)

sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
icons = [icon(s) for s in sizes]
out = root / 'desktop/src/main/resources/icon'
out.mkdir(parents=True, exist_ok=True)
for s, i in zip(sizes, icons): i.save(out / f'{s}.png', optimize=True)
icons[-1].save(root / 'desktop/icon.ico', sizes=[(s, s) for s in sizes], append_images=icons[:-1])
