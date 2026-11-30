"""Mobium's banner and featured image (1920x1080): a storage-room diorama rendered from the vanilla 26.3 textures, a
stone title, the tagline in Minecraft's font and the README's benchmark numbers (ROWS: keep them equal to the README's
Performance table).

    python3 media/banner/banner.py    # writes media/mobium-banner.png and media/mobium-featured.png

Needs Pillow and Loom's 26.3 client jar (any Fabric build of the 26.3 target caches it, and MC_JAR overrides the path)."""
import os
import math
import random
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFilter

import models as M
from mcr import Billboard, Camera, Font, Quad, render, tex

W, H = 1920, 1080
SS = 2  # supersampling for the 3D scene
FONT = Font()

LABELS_BACK = ["Diamonds", "Iron", "Gold", "Redstone", "Emeralds", "Food", "Wood"]
LABELS_LEFT = ["Stone", "Ores", "Mob drops", "Farming"]
FRAMES_BACK = ["diamond", "iron_ingot", "gold_ingot", "redstone", "emerald", "bread", "stick"]
FRAMES_LEFT = ["apple", "raw_iron", "bone", "wheat"]


def sign_text(label):
    """Sign front overlay at 8x texel scale (192x96): black text, 3 image px per font px, centred."""
    img = Image.new("RGBA", (192, 96))
    s = 4
    w = FONT.width(label) * s
    FONT.draw(img, label, (192 - w) // 2, 48 - 4 * s - 2, scale=s, color=(0, 0, 0), shadow=False)
    return img


def shadow_quad(x, z, r):
    """Vanilla-like round entity shadow lying on the floor."""
    n = 64
    im = Image.new("RGBA", (n, n))
    d = ImageDraw.Draw(im)
    d.ellipse((4, 4, n - 4, n - 4), fill=(0, 0, 0, 90))
    im = im.filter(ImageFilter.GaussianBlur(4))
    return Quad((x - r, 0.05, z - r), (2 * r, 0, 0), (0, 0, 2 * r), im, (0, 1, 0), shade=1.0, bias=-6.0)


def scene_quads(nx=7, nz=5, rows=2, with_entities=True, seed=7):
    rnd = random.Random(seed)
    q = []
    # floor: one block thick, stone bricks with a few cracked and mossy ones
    for x in range(nx):
        for z in range(nz):
            name = rnd.choices(["stone_bricks", "cracked_stone_bricks", "mossy_stone_bricks"], [8, 1, 1])[0]
            q += M.block((x * 16, -16, z * 16), name, faces=("up", "south", "east"))
    # back wall of chests (z = 0, facing south) and left wall (x = 0, facing east)
    for r in range(rows):
        for x in range(nx):
            q += M.chest((x * 16, r * 16, 0), "south")
        for z in range(1, nz):
            q += M.chest((0, r * 16, z * 16), "east")
    # a checkerboard of labels: signs on the lower row, item frames on the upper row, bare chests between
    for i, x in enumerate(range(1, nx)):
        if i % 2 == 1:
            q += M.wall_sign((x * 16, 0, 16), "south", sign_text(LABELS_BACK[i // 2]))
        elif rows > 1:
            q += M.item_frame((x * 16, 16, 16), "south", FRAMES_BACK[i // 2])
    for i, z in enumerate(range(1, nz)):
        if i % 2 == 1:
            q += M.wall_sign((16, 0, z * 16), "east", sign_text(LABELS_LEFT[i // 2]))
        elif rows > 1:
            q += M.item_frame((16, 16, z * 16), "east", FRAMES_LEFT[i // 2])
    if not with_entities:
        return q
    # mobs
    q += M.creeper((54, 0, 46), yaw=15, head_yaw=-12)
    q.append(shadow_quad(54, 46, 5))
    q += M.zombie((90, 0, 30), yaw=-35, head_yaw=10, walk=0.35)
    q.append(shadow_quad(90, 30, 5))
    q += M.pig((36, 0, 62), yaw=-50, head_yaw=15, walk=0.25)
    q.append(shadow_quad(36, 62, 7))
    # dropped items scattered over the front of the floor
    items = ["diamond", "iron_ingot", "gold_ingot", "emerald", "redstone", "rotten_flesh", "bone", "arrow",
             "gunpowder", "lapis_lazuli", "copper_ingot", "raw_gold", "diamond", "emerald", "gold_ingot"]
    placed = [(54, 46), (90, 30), (40, 66)]
    k = 0
    tries = 0
    while k < 15 and tries < 4000:
        tries += 1
        x, z = rnd.uniform(60, 108), rnd.uniform(44, 77)
        if any((x - a) ** 2 + (z - b) ** 2 < (11 if (a, b) in placed[:3] else 8.5) ** 2 for a, b in placed):
            continue
        placed.append((x, z))
        q.append(Billboard((x, rnd.uniform(1.5, 4.0), z), tex(f"item/{items[k]}"), 8.5))
        q.append(shadow_quad(x, z, 2.6))
        k += 1
    return q


def fit_camera(quads, box, yaw=40, pitch=30):
    """Scale and place the camera so the scene's projection fills `box` (x0, y0, x1, y1)."""
    cam = Camera(yaw, pitch, 1.0, (0, 0))
    xs, ys = [], []
    for it in quads:
        if isinstance(it, Quad):
            for p in (it.o, tuple(it.o[i] + it.a[i] for i in range(3)), tuple(it.o[i] + it.b[i] for i in range(3)),
                      tuple(it.o[i] + it.a[i] + it.b[i] for i in range(3))):
                x, y = cam.project(p)
                xs.append(x)
                ys.append(y)
    bw, bh = max(xs) - min(xs), max(ys) - min(ys)
    s = min((box[2] - box[0]) / bw, (box[3] - box[1]) / bh)
    cx = (box[0] + box[2]) / 2 - s * (min(xs) + max(xs)) / 2
    cy = (box[1] + box[3]) / 2 - s * (min(ys) + max(ys)) / 2
    return Camera(yaw, pitch, s, (cx, cy))


def render_scene(quads, box, size):
    cam = fit_camera(quads, tuple(v * SS for v in box))
    layer = Image.new("RGBA", (size[0] * SS, size[1] * SS))
    render(layer, cam, quads)
    return layer.resize(size, Image.LANCZOS)


# ------------------------------------------------------------------------------------------------------- title
GLYPHS = {
    "M": ["X...X", "XX.XX", "X.X.X", "X...X", "X...X"],
    "O": [".XXX.", "X...X", "X...X", "X...X", ".XXX."],
    "B": ["XXXX.", "X...X", "XXXX.", "X...X", "XXXX."],
    "I": ["XXX", ".X.", ".X.", ".X.", "XXX"],
    "U": ["X...X", "X...X", "X...X", "X...X", ".XXX."],
}


def brightness(img, f):
    r, g, b, a = img.split()
    return Image.merge("RGBA", [c.point(lambda v: min(255, int(v * f))) for c in (r, g, b)] + [a])


def tiled(texture, size, texel):
    t = texture.resize((texture.width * texel, texture.height * texel), Image.NEAREST)
    out = Image.new("RGBA", size)
    for y in range(0, size[1], t.height):
        for x in range(0, size[0], t.width):
            out.paste(t, (x, y))
    return out


def title(text, cell=30, gap=1, depth=12, texel=6):
    cols = sum(len(GLYPHS[c][0]) for c in text) + gap * (len(text) - 1)
    pad = 24
    w, h = cols * cell + 2 * pad, 5 * cell + depth + 2 * pad
    mask = Image.new("L", (w, h))
    d = ImageDraw.Draw(mask)
    x = pad
    for c in text:
        g = GLYPHS[c]
        for r, row in enumerate(g):
            for k, ch in enumerate(row):
                if ch == "X":
                    d.rectangle((x + k * cell, pad + r * cell, x + (k + 1) * cell - 1, pad + (r + 1) * cell - 1),
                                fill=255)
        x += (len(g[0]) + gap) * cell
    stone = tiled(tex("block/stone"), (w, h), texel)
    # extruded side: the mask pushed down `depth` px, darker stone
    side = Image.new("L", (w, h))
    for k in range(1, depth + 1):
        side = ImageChops.lighter(side, ImageChops.offset(mask, 0, k))
    out = Image.new("RGBA", (w, h))
    # outline around face + side
    both = ImageChops.lighter(side, mask)
    outline = both.filter(ImageFilter.MaxFilter(9))
    out.paste(Image.new("RGBA", (w, h), (16, 16, 18, 235)), (0, 0), outline)
    out.paste(brightness(stone, 0.42), (0, 0), side)
    face = brightness(stone, 1.18)
    # bevel: lighter top and left rims, darker bottom and right rims of every stroke
    top = ImageChops.subtract(mask, ImageChops.offset(mask, 0, 4))
    left = ImageChops.subtract(mask, ImageChops.offset(mask, 4, 0))
    bottom = ImageChops.subtract(mask, ImageChops.offset(mask, 0, -4))
    right = ImageChops.subtract(mask, ImageChops.offset(mask, -4, 0))
    out.paste(face, (0, 0), mask)
    out.paste(brightness(stone, 1.45), (0, 0), ImageChops.lighter(top, left))
    out.paste(brightness(stone, 0.85), (0, 0), ImageChops.lighter(bottom, right))
    return out


# ------------------------------------------------------------------------------------------------------- panel
ROWS = [  # README Performance table: (scene, without, with)
    ("1,000 dropped items", 83, 239),
    ("1,000 chests and 300 signs", 300, 586),
    ("500 mobs with Fresh Animations", 101, 136),
]
GREEN = (85, 255, 85)
GRAY = (170, 170, 170)


def nine_slice(sprite, border, size):
    """Minecraft's nine_slice GUI scaling with stretched edges and centre."""
    w, h = size
    sw, sh = sprite.size
    b = border
    out = Image.new("RGBA", (w, h))
    cols = [(0, b, 0, b), (b, sw - b, b, w - b), (sw - b, sw, w - b, w)]
    rows = [(0, b, 0, b), (b, sh - b, b, h - b), (sh - b, sh, h - b, h)]
    for sx0, sx1, dx0, dx1 in cols:
        for sy0, sy1, dy0, dy1 in rows:
            piece = sprite.crop((sx0, sy0, sx1, sy1)).resize((dx1 - dx0, dy1 - dy0), Image.NEAREST)
            out.paste(piece, (dx0, dy0))
    return out


def tooltip_box(img, box, s=4):
    """The vanilla tooltip (gui/sprites/tooltip background + frame) at s screen px per GUI px. The sprites carry an
    8 px transparent margin, so the drawn box is the sprite area minus that margin."""
    x0, y0, x1, y1 = box
    m = 8
    gw, gh = (x1 - x0) // s + 2 * m, (y1 - y0) // s + 2 * m
    bg = nine_slice(tex("gui/sprites/tooltip/background"), 9, (gw, gh))
    bg.alpha_composite(nine_slice(tex("gui/sprites/tooltip/frame"), 10, (gw, gh)))
    bg = bg.resize((gw * s, gh * s), Image.NEAREST)
    img.alpha_composite(bg, (x0 - m * s, y0 - m * s))


def bar(img, x, y, w, h, color, s=4):
    d = ImageDraw.Draw(img)
    dark = tuple(int(c * 0.45) for c in color) + (255,)
    light = tuple(min(255, int(c * 1.15 + 20)) for c in color) + (255,)
    d.rectangle((x, y, x + w - 1, y + h - 1), fill=dark)
    d.rectangle((x + s, y + s, x + w - 1 - s, y + h - 1 - s), fill=tuple(color) + (255,))
    d.rectangle((x + s, y + s, x + w - 1 - s, y + 2 * s - 1), fill=light)


def draw_runs(img, runs, x, y, scale):
    """Text in several colours on one line."""
    for text, color in runs:
        FONT.draw(img, text, x, y, scale=scale, color=color)
        x += (FONT.width(text) + (4 if text.endswith(" ") else 1)) * scale
    return x


def panel(img, x0, y0, width):
    s = 4
    pad = 8 * s
    barh = 4 * s
    numw = 22 * s
    rows_y = y0 + pad + 15 * s
    row_h = 11 * s + barh + 2 * s + barh + 8 * s  # label, gap, two bars, gap: the loop below
    height = (rows_y - y0) + row_h * len(ROWS) - 8 * s + pad
    tooltip_box(img, (x0, y0, x0 + width, y0 + height), s)
    x = x0 + pad
    draw_runs(img, [("FPS ", (255, 255, 255)), ("without ", GRAY), ("\u2192 ", (255, 255, 255)),
                    ("with Mobium", GREEN)], x, y0 + pad, 4)
    y = rows_y
    barw = width - 2 * pad - numw
    for label, before, after in ROWS:
        FONT.draw(img, label, x, y + 2, scale=3, color=(255, 255, 255))
        gain = f"+{round((after / before - 1) * 100)} %"
        FONT.draw(img, gain, x0 + width - pad - FONT.width(gain) * 4, y - 2, scale=4, color=GREEN)
        y += 11 * s
        wb = int(barw * before / after)
        bar(img, x, y, wb, barh, (120, 120, 120), s=2)
        FONT.draw(img, f"{before}", x + wb + 2 * s, y - 2, scale=2, color=GRAY)
        y += barh + 2 * s
        bar(img, x, y, barw, barh, (64, 210, 40), s=2)
        FONT.draw(img, f"{after}", x + barw + 2 * s, y - 2, scale=2, color=(255, 255, 255))
        y += barh + 8 * s
    return height


CARD_ROWS = ["dropped items", "chests and signs", "mobs with Fresh Animations"]  # same order as ROWS


def card_panel(img, x0, y0, width):
    """The gains alone, big: Modrinth's search card shows the featured image at about 750 px wide, where the banner's
    bars and small numbers blur together."""
    s = 5
    pad = 8 * s
    num, lab = 10, 5
    row_h = 8 * num + 9 * lab + 6 * s
    height = pad + 12 * 6 + row_h * len(ROWS) - 6 * s + pad
    tooltip_box(img, (x0, y0, x0 + width, y0 + height), s)
    x = x0 + pad
    draw_runs(img, [("FPS ", (255, 255, 255)), ("with Mobium", GREEN)], x, y0 + pad, 6)
    y = y0 + pad + 12 * 6
    for (label, before, after), short in zip(ROWS, CARD_ROWS):
        FONT.draw(img, f"+{round((after / before - 1) * 100)} %", x, y, scale=num, color=GREEN)
        FONT.draw(img, short, x, y + 8 * num, scale=lab, color=(255, 255, 255))
        y += row_h
    return height


def save_gif(img, path):
    """A single-frame GIF: Modrinth serves GIFs as uploaded, where a PNG or WebP gets a 350 px wide copy for cards."""
    img.convert("RGB").quantize(colors=256, method=Image.Quantize.LIBIMAGEQUANT, dither=Image.Dither.NONE).save(
        path, optimize=True)


# --------------------------------------------------------------------------------------------------- background
def background():
    """A wall of chests seen head-on, far out of focus and dimmed, with a few warm torch glows."""
    q = []
    for r in range(-2, 22):
        for x in range(-8, 30):
            q += M.chest((x * 16, r * 16, 0), "south")
    layer = Image.new("RGBA", (W, H), (10, 9, 9, 255))
    cam = Camera(12, 6, 4.0, (W * 0.18, H * 0.95))
    render(layer, cam, q)
    layer = layer.filter(ImageFilter.GaussianBlur(14))
    layer = brightness(layer, 0.22)
    glow = Image.new("RGBA", (W, H))
    d = ImageDraw.Draw(glow)
    rnd = random.Random(5)
    for _ in range(10):
        gx, gy, r = rnd.uniform(0, W), rnd.uniform(H * 0.15, H * 0.9), rnd.uniform(20, 55)
        d.ellipse((gx - r, gy - r, gx + r, gy + r), fill=(255, 150, 50, 45))
    glow = glow.filter(ImageFilter.GaussianBlur(45))
    layer.alpha_composite(glow)
    vig = Image.new("L", (W, H), 0)
    ImageDraw.Draw(vig).ellipse((-W * 0.2, -H * 0.3, W * 1.2, H * 1.3), fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(170))
    return Image.composite(layer, Image.new("RGBA", (W, H), (0, 0, 0, 255)), vig)


def main(out, featured=None):
    bg = background()
    img = bg.copy()
    place_scene(img, scene_quads(), (110, 300, 1000, 1050))
    panel(img, 1060, 500, 780)
    t = title("MOBIUM")
    img.alpha_composite(t, ((W - t.width) // 2, 36))
    tag = "Faster chests, signs, mobs and dropped items"
    FONT.draw(img, tag, (W - FONT.width(tag) * 5) // 2, 232, scale=5)
    img.convert("RGB").save(out, optimize=True)
    if featured:
        # Modrinth's card crops the picture to about 2:1, so everything stays inside y 70..1010
        img = bg.copy()
        place_scene(img, scene_quads(), (30, 90, 1090, 1000))
        h = card_panel(img, 1130, 0, 750)
        img = bg.copy()
        place_scene(img, scene_quads(), (30, 90, 1090, 1000))
        card_panel(img, 1130, (H - h) // 2, 750)
        img.convert("RGB").save(featured, optimize=True)
        save_gif(img, os.path.splitext(featured)[0] + ".gif")


def place_scene(img, quads, box):
    scene = render_scene(quads, box, (W, H))
    sh = scene.split()[3].filter(ImageFilter.GaussianBlur(18))
    shadow = Image.new("RGBA", (W, H))
    shadow.paste(Image.new("RGBA", (W, H), (0, 0, 0, 160)), (12, 24), sh)
    img.alpha_composite(shadow)
    img.alpha_composite(scene)


if __name__ == "__main__":
    media = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
    main(sys.argv[1] if len(sys.argv) > 1 else os.path.join(media, "mobium-banner.png"),
         sys.argv[2] if len(sys.argv) > 2 else os.path.join(media, "mobium-featured.png"))
