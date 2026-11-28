"""Islet brand assets: app icons (.ico/.png), mark, wordmark, brand sheet.
Run: python make_brand.py  (outputs next to this file)."""
import os, math
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
FONTS = os.environ.get("ISLET_BRAND_FONTS", os.path.join(os.path.dirname(os.path.abspath(__file__)), "fonts"))  # Outfit, Jura, Geist Mono (OFL)
SS = 4  # supersampling

# module accents around the dot: notes, reminders, calendar, quick, timer, to-do
ACCENTS = ["#FFD60A", "#FF9F0A", "#FF453A", "#BF5AF2", "#0A84FF", "#30D158"]
PILL = (245, 245, 247)

def hex2rgb(h): return tuple(int(h[i:i + 2], 16) for i in (1, 3, 5))

def squircle_mask(n, exp=5.0):
    y, x = np.mgrid[0:n, 0:n].astype(np.float32)
    u, v = (x + .5) / n * 2 - 1, (y + .5) / n * 2 - 1
    return Image.fromarray(((np.abs(u) ** exp + np.abs(v) ** exp) <= 1).astype(np.uint8) * 255)

def conic(n):
    y, x = np.mgrid[0:n, 0:n].astype(np.float32)
    a = (np.arctan2(y - n / 2, x - n / 2) / (2 * math.pi) + .25) % 1.0
    cols = np.array([hex2rgb(c) for c in ACCENTS + ACCENTS[:1]], np.float32)
    t = a * len(ACCENTS); i = np.floor(t).astype(int); f = (t - i)[..., None]
    img = Image.fromarray((cols[i] * (1 - f) + cols[i + 1] * f).astype(np.uint8), "RGB")
    return img.filter(ImageFilter.GaussianBlur(n * .06))  # soften the centre pinch

def disc(d):
    m = Image.new("L", (d, d), 0); ImageDraw.Draw(m).ellipse((0, 0, d - 1, d - 1), fill=255); return m

def glyph(width_px, color=None):
    """Supersampled RGBA: dot + capsule (a sideways 'i' / a floating islet)."""
    S = width_px * SS; h = int(S * .30); gap = int(S * .085)
    img = Image.new("RGBA", (S, h), (0, 0, 0, 0))
    img.paste(conic(h) if color is None else Image.new("RGB", (h, h), color), (0, 0), disc(h))
    ImageDraw.Draw(img).rounded_rectangle((h + gap, 0, S - 1, h - 1), radius=h // 2,
                                          fill=PILL if color is None else color)
    return img

def app_icon(n):
    S = n * SS
    t = np.linspace(0, 1, S, dtype=np.float32)[:, None]
    row = np.array([30, 30, 33]) * (1 - t) + np.array([5, 5, 6]) * t
    bg = np.repeat(row[:, None, :], S, axis=1)
    base = Image.fromarray(bg.astype(np.uint8), "RGB").convert("RGBA")
    mask = squircle_mask(S)
    if n >= 48:  # hairline top rim
        inner = squircle_mask(S - 2 * SS)
        hole = Image.new("L", (S, S), 0); hole.paste(inner, (SS, 2 * SS))
        rim = np.clip(np.array(mask, np.int16) - np.array(hole, np.int16), 0, 255).astype(np.float32)
        rim *= np.clip(1.2 - t * 2.4, 0, 1) * .35
        base.paste(Image.new("RGBA", (S, S), (255, 255, 255, 255)), (0, 0), Image.fromarray(rim.astype(np.uint8)))
    g = glyph(int(n * (.64 if n >= 32 else .76)))
    base.alpha_composite(g, ((S - g.width) // 2, (S - g.height) // 2))
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0)); out.paste(base, (0, 0), mask)
    return out.resize((n, n), Image.LANCZOS)

def wordmark(height, color=(255, 255, 255)):
    """'islet' in Outfit Bold; the i's tittle is the brand dot."""
    S = height * SS
    font = ImageFont.truetype(os.path.join(FONTS, "Outfit-Bold.ttf"), S)
    word = "ıslet"  # dotless i
    tmp = ImageDraw.Draw(Image.new("L", (1, 1)))
    l, t, r, b = tmp.textbbox((0, 0), word, font=font)
    il, it, ir, ib = tmp.textbbox((0, 0), "ı", font=font)
    pad = S // 4
    img = Image.new("RGBA", (r - l + 2 * pad, b - t + 2 * pad), (0, 0, 0, 0))
    ox, oy = pad - l, pad - t
    ImageDraw.Draw(img).text((ox, oy), word, font=font, fill=color + (255,))
    d = int((ir - il) * 1.08)
    cx = ox + (il + ir) / 2; cy = oy + it - d * .78
    img.paste(conic(d), (int(cx - d / 2), int(cy - d / 2)), disc(d))
    img = img.crop(img.getbbox())
    return img.resize((max(1, img.width * height // S), max(1, img.height * height // S)), Image.LANCZOS)

def brand_sheet(big):
    W, H = 2400, 1500
    sheet = Image.new("RGB", (W, H), (10, 10, 11)); d = ImageDraw.Draw(sheet)
    thin = ImageFont.truetype(os.path.join(FONTS, "Jura-Light.ttf"), 26)
    mono = ImageFont.truetype(os.path.join(FONTS, "GeistMono-Regular.ttf"), 22)
    M = 120
    d.text((M, M - 10), "ISLET  /  IDENTITY  01", font=thin, fill=(142, 142, 147))
    d.text((W - M, M - 10), "FLOATING WIDGET SYSTEM", font=thin, fill=(72, 72, 74), anchor="ra")
    d.line((M, M + 40, W - M, M + 40), fill=(40, 40, 42), width=1)
    ic = big.resize((560, 560), Image.LANCZOS); sheet.paste(ic, (M, 250), ic)
    wm = wordmark(230); sheet.paste(wm, (M + 720, 250 + 140), wm)
    tag = ImageFont.truetype(os.path.join(FONTS, "Outfit-Regular.ttf"), 46)
    d.text((M + 728, 250 + 140 + wm.height + 60), "Your day, floating.", font=tag, fill=(142, 142, 147))
    x, y = M, 1000
    for s in (256, 128, 64, 48, 32, 16):
        im = app_icon(s); sheet.paste(im, (x, y + 256 - s), im)
        d.text((x, y + 285), str(s), font=mono, fill=(72, 72, 74)); x += s + 64
    names = ["NOTES", "REMIND", "CALENDAR", "QUICK", "TIMER", "TO-DO"]
    px = W - M - 6 * 150 + 50
    for i, (c, nme) in enumerate(zip(ACCENTS, names)):
        cx = px + i * 150
        d.ellipse((cx, y + 156, cx + 100, y + 256), fill=hex2rgb(c))
        d.text((cx + 50, y + 285), nme, font=mono, fill=(72, 72, 74), anchor="ma")
    d.line((M, H - M + 10, W - M, H - M + 10), fill=(40, 40, 42), width=1)
    d.text((M, H - M + 30), "#0B0B0C   #1C1C1E   #2C2C2E   #F5F5F7", font=mono, fill=(72, 72, 74))
    sheet.save(os.path.join(HERE, "brand-sheet.png"))

def main():
    big = app_icon(1024); big.save(os.path.join(HERE, "icon-1024.png"))
    for s in (512, 256): app_icon(s).save(os.path.join(HERE, "icon-%d.png" % s))
    sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
    frames = {s: app_icon(s) for s in sizes}
    frames[256].save(os.path.join(HERE, "icon.ico"), sizes=[(s, s) for s in sizes],
                     append_images=[frames[s] for s in sizes[:-1]])
    g = glyph(512); g.resize((512, g.height // SS), Image.LANCZOS).save(os.path.join(HERE, "mark.png"))
    g = glyph(64, (255, 255, 255)); g.resize((64, g.height // SS), Image.LANCZOS).save(os.path.join(HERE, "tray-mark-white.png"))
    wordmark(160).save(os.path.join(HERE, "wordmark-white.png"))
    wordmark(160, (11, 11, 12)).save(os.path.join(HERE, "wordmark-black.png"))
    brand_sheet(big)
    print("ok")

if __name__ == "__main__":
    main()
