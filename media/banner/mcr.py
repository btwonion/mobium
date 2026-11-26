"""A tiny orthographic renderer for Minecraft geometry: model-part cubes with Minecraft's box UV layout, block-model
faces and billboards, drawn back to front with Pillow's affine transform (nearest sampling, so texels stay crisp)."""
import io
import json
import math
import os
import zipfile

from PIL import Image, ImageDraw, ImageFilter

# Textures, font and models come straight from the client jar Loom caches for the 26.3 target.
JAR = os.environ.get("MC_JAR", os.path.expanduser("~/.gradle/caches/fabric-loom/26.3/minecraft-client.jar"))
_jar = zipfile.ZipFile(JAR)

_tex_cache = {}


def asset(path):
    """Bytes of assets/minecraft/<path> in the client jar."""
    return _jar.read("assets/minecraft/" + path)


def tex(path):
    """RGBA texture from assets/minecraft/textures/<path>.png."""
    if path not in _tex_cache:
        _tex_cache[path] = Image.open(io.BytesIO(asset("textures/" + path + ".png"))).convert("RGBA")
    return _tex_cache[path]


# ---------------------------------------------------------------------------------------------------------- math
def mat_mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)] for i in range(3)]


def mat_vec(m, v):
    return (m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
            m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
            m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2])


def rot_x(a):
    c, s = math.cos(a), math.sin(a)
    return [[1, 0, 0], [0, c, -s], [0, s, c]]


def rot_y(a):
    c, s = math.cos(a), math.sin(a)
    return [[c, 0, s], [0, 1, 0], [-s, 0, c]]


def rot_z(a):
    c, s = math.cos(a), math.sin(a)
    return [[c, -s, 0], [s, c, 0], [0, 0, 1]]


IDENT = [[1, 0, 0], [0, 1, 0], [0, 0, 1]]


class Xform:
    """world = m * p + t (units: model pixels, 16 per block)."""

    def __init__(self, m=IDENT, t=(0, 0, 0)):
        self.m, self.t = m, t

    def apply(self, p):
        q = mat_vec(self.m, p)
        return (q[0] + self.t[0], q[1] + self.t[1], q[2] + self.t[2])

    def then(self, other):
        """other ∘ self."""
        return Xform(mat_mul(other.m, self.m), other.apply(self.t))


# --------------------------------------------------------------------------------------------------------- camera
class Camera:
    def __init__(self, yaw_deg, pitch_deg, scale, origin):
        th, ph = math.radians(yaw_deg), math.radians(pitch_deg)
        self.r = (math.cos(th), 0.0, -math.sin(th))
        self.v = (math.sin(th) * math.cos(ph), math.sin(ph), math.cos(th) * math.cos(ph))
        self.u = (-math.sin(th) * math.sin(ph), math.cos(ph), -math.cos(th) * math.sin(ph))
        self.scale, self.origin = scale, origin

    def project(self, p):
        x = p[0] * self.r[0] + p[1] * self.r[1] + p[2] * self.r[2]
        y = p[0] * self.u[0] + p[1] * self.u[1] + p[2] * self.u[2]
        return (self.origin[0] + self.scale * x, self.origin[1] - self.scale * y)

    def depth(self, p):
        return p[0] * self.v[0] + p[1] * self.v[1] + p[2] * self.v[2]


def shade_for(n):
    """Minecraft's diffuse face shade (up 1.0, down 0.5, north/south 0.8, east/west 0.6), blended for tilted faces."""
    nx, ny, nz = n
    up = 1.0 if ny > 0 else 0.5
    return min(1.0, nx * nx * 0.6 + ny * ny * up + nz * nz * 0.8)


# ---------------------------------------------------------------------------------------------------------- quads
class Quad:
    """A parallelogram: o is the corner at texture (0, 0), a runs along texture u, b along texture v."""

    def __init__(self, o, a, b, img, normal, shade=None, bias=0.0, tint=None, glow=False):
        self.o, self.a, self.b, self.img, self.n = o, a, b, img, normal
        self.shade = shade_for(normal) if shade is None else shade
        self.bias, self.tint, self.glow = bias, tint, glow

    def centre(self):
        return tuple(self.o[i] + 0.5 * self.a[i] + 0.5 * self.b[i] for i in range(3))


def region(img, u1, v1, u2, v2, scale_to=None):
    """Texture region (u1, v1) -> (u2, v2) in texels; reversed bounds flip the region, as Minecraft's UVs do."""
    x0, x1 = sorted((u1, u2))
    y0, y1 = sorted((v1, v2))
    r = img.crop((int(round(x0)), int(round(y0)), int(round(x1)), int(round(y1))))
    if u2 < u1:
        r = r.transpose(Image.FLIP_LEFT_RIGHT)
    if v2 < v1:
        r = r.transpose(Image.FLIP_TOP_BOTTOM)
    return r


def quad_from_poly(verts, u1, v1, u2, v2, img, normal, xf, **kw):
    """Minecraft's Polygon: verts[1] gets (u1, v1), verts[0] (u2, v1), verts[2] (u1, v2), verts[3] (u2, v2)."""
    p = [xf.apply(v) for v in verts]
    o = p[1]
    a = tuple(p[0][i] - o[i] for i in range(3))
    b = tuple(p[2][i] - o[i] for i in range(3))
    n = mat_vec(xf.m, normal)
    ln = math.sqrt(sum(c * c for c in n)) or 1.0
    n = tuple(c / ln for c in n)
    return Quad(o, a, b, region(img, u1, v1, u2, v2), n, **kw)


def cube(img, u, v, x0, y0, z0, w, h, d, xf, inflate=0.0, mirror=False, skip=(), **kw):
    """ModelPart.Cube: box (x0, y0, z0) + (w, h, d) with texture offset (u, v), transformed by xf."""
    minx, miny, minz = x0 - inflate, y0 - inflate, z0 - inflate
    maxx, maxy, maxz = x0 + w + inflate, y0 + h + inflate, z0 + d + inflate
    if mirror:
        minx, maxx = maxx, minx
    v0, v1_ = (minx, miny, minz), (maxx, miny, minz)
    v2, v3 = (maxx, maxy, minz), (minx, maxy, minz)
    v4, v5 = (minx, miny, maxz), (maxx, miny, maxz)
    v6, v7 = (maxx, maxy, maxz), (minx, maxy, maxz)
    f4, f5, f6 = u + d, u + d + w, u + d + w + w
    f7, f8 = u, u + d + w + d
    f9, f10, f11 = v, v + d, v + d + h
    mx = -1 if mirror else 1
    faces = {
        "down": ([v5, v4, v0, v1_], f4, f9, f5, f10, (0, -1, 0)),
        "up": ([v2, v3, v7, v6], f5, f10, f6, f9, (0, 1, 0)),
        "west": ([v0, v4, v7, v3], f7, f10, f4, f11, (-1 * mx, 0, 0)),
        "north": ([v1_, v0, v3, v2], f4, f10, f5, f11, (0, 0, -1)),
        "east": ([v5, v1_, v2, v6], f5, f10, f8, f11, (1 * mx, 0, 0)),
        "south": ([v4, v5, v6, v7], f8, f10, f8 + w, f11, (0, 0, 1)),
    }
    out = []
    for name, (vs, a1, b1, a2, b2, n) in faces.items():
        if name in skip:
            continue
        if abs(a2 - a1) < 1e-6 or abs(b2 - b1) < 1e-6:
            continue
        out.append(quad_from_poly(vs, a1, b1, a2, b2, img, n, xf, **kw))
    return out


class Part:
    """ModelPart: pivot, rotation (Minecraft order: z, then y, then x applied to the vertex first), cubes, children."""

    def __init__(self, pivot=(0, 0, 0), rot=(0, 0, 0), cubes=(), children=()):
        self.pivot, self.rot, self.cubes, self.children = pivot, rot, list(cubes), list(children)

    def quads(self, img, parent):
        m = mat_mul(rot_z(self.rot[2]), mat_mul(rot_y(self.rot[1]), rot_x(self.rot[0])))
        local = Xform(m, self.pivot).then(parent)
        out = []
        for c in self.cubes:
            c = dict(c)
            uv = c.pop("uv")
            box = c.pop("box")
            out += cube(img, uv[0], uv[1], *box, xf=local, **c)
        for ch in self.children:
            out += ch.quads(img, local)
        return out


def entity_xf(pos, yaw_deg=0.0, scale=1.0):
    """LivingEntityRenderer: scale(-1, -1, 1), translate(0, -1.501, 0), rotated by 180 - bodyYaw.
    yaw 0 faces south (+z); pos is the feet position in model pixels."""
    flip = [[-scale, 0, 0], [0, -scale, 0], [0, 0, scale]]
    lift = Xform(flip, (0, 24.016 * scale, 0))
    r = rot_y(math.radians(180 - yaw_deg))
    return lift.then(Xform(r, pos))


# --------------------------------------------------------------------------------------------------------- blocks
def block_faces(pos, top, side, bottom=None, faces=("up", "north", "south", "east", "west", "down"), size=(16, 16, 16),
                offset=(0, 0, 0), **kw):
    """A full (or partial) cube block with block-model UVs: side textures upright, top unrotated."""
    x, y, z = pos[0] + offset[0], pos[1] + offset[1], pos[2] + offset[2]
    w, h, d = size
    bottom = bottom or top
    q = []
    def crop(img, uw, vh):
        return img.crop((0, 0, max(1, int(round(uw))), max(1, int(round(vh)))))
    if "up" in faces:
        q.append(Quad((x, y + h, z), (w, 0, 0), (0, 0, d), crop(top, w, d), (0, 1, 0), **kw))
    if "down" in faces:
        q.append(Quad((x, y, z + d), (w, 0, 0), (0, 0, -d), crop(bottom, w, d), (0, -1, 0), **kw))
    if "south" in faces:
        q.append(Quad((x, y + h, z + d), (w, 0, 0), (0, -h, 0), crop(side, w, h), (0, 0, 1), **kw))
    if "north" in faces:
        q.append(Quad((x + w, y + h, z), (-w, 0, 0), (0, -h, 0), crop(side, w, h), (0, 0, -1), **kw))
    if "east" in faces:
        q.append(Quad((x + w, y + h, z + d), (0, 0, -d), (0, -h, 0), crop(side, d, h), (1, 0, 0), **kw))
    if "west" in faces:
        q.append(Quad((x, y + h, z), (0, 0, d), (0, -h, 0), crop(side, d, h), (-1, 0, 0), **kw))
    return q


# ------------------------------------------------------------------------------------------------------ rendering
def _upscale(img, k):
    return img.resize((img.width * k, img.height * k), Image.NEAREST)


def _pad(img):
    """Replicate the border by one pixel so neighbouring faces meet without hairline cracks."""
    w, h = img.size
    out = Image.new("RGBA", (w + 2, h + 2))
    out.paste(img, (1, 1))
    out.paste(img.crop((0, 0, w, 1)), (1, 0))
    out.paste(img.crop((0, h - 1, w, h)), (1, h + 1))
    out.paste(out.crop((1, 0, 2, h + 2)), (0, 0))
    out.paste(out.crop((w, 0, w + 1, h + 2)), (w + 1, 0))
    return out


def _shaded(img, s, tint=None):
    if s >= 0.999 and tint is None:
        return img
    r, g, b, a = img.split()
    tr, tg, tb = tint if tint else (1, 1, 1)
    r = r.point(lambda c: int(c * s * tr))
    g = g.point(lambda c: int(c * s * tg))
    b = b.point(lambda c: int(c * s * tb))
    return Image.merge("RGBA", (r, g, b, a))


def draw_quad(canvas, cam, q, upscale=8):
    o = cam.project(q.o)
    pa = cam.project(tuple(q.o[i] + q.a[i] for i in range(3)))
    pb = cam.project(tuple(q.o[i] + q.b[i] for i in range(3)))
    ax, ay = pa[0] - o[0], pa[1] - o[1]
    bx, by = pb[0] - o[0], pb[1] - o[1]
    det = ax * by - ay * bx
    if abs(det) < 0.5:
        return
    xs = [o[0], pa[0], pb[0], pa[0] + bx]
    ys = [o[1], pa[1], pb[1], pa[1] + by]
    x0, y0 = int(math.floor(min(xs))) - 1, int(math.floor(min(ys))) - 1
    x1, y1 = int(math.ceil(max(xs))) + 1, int(math.ceil(max(ys))) + 1
    src = _pad(_upscale(_shaded(q.img, q.shade, q.tint), upscale))
    tw, th = q.img.width * upscale, q.img.height * upscale
    # inverse of [a b]
    i00, i01 = by / det, -bx / det
    i10, i11 = -ay / det, ax / det
    cx, cy = x0 - o[0], y0 - o[1]
    data = (tw * i00, tw * i01, tw * (i00 * cx + i01 * cy) + 1,
            th * i10, th * i11, th * (i10 * cx + i11 * cy) + 1)
    w, h = x1 - x0, y1 - y0
    if w <= 0 or h <= 0:
        return
    patch = src.transform((w, h), Image.AFFINE, data, resample=Image.NEAREST, fillcolor=(0, 0, 0, 0))
    # clip to the canvas
    if x0 < 0 or y0 < 0 or x1 > canvas.width or y1 > canvas.height:
        cx0, cy0 = max(0, -x0), max(0, -y0)
        cx1, cy1 = min(w, canvas.width - x0), min(h, canvas.height - y0)
        if cx1 <= cx0 or cy1 <= cy0:
            return
        patch = patch.crop((cx0, cy0, cx1, cy1))
        x0, y0 = x0 + cx0, y0 + cy0
    canvas.alpha_composite(patch, (x0, y0))


class Billboard:
    """A sprite facing the camera, anchored at its bottom centre (world), size in model pixels."""

    def __init__(self, pos, img, size, bias=0.0, shadow=True, glow=None):
        self.pos, self.img, self.size, self.bias, self.shadow, self.glow = pos, img, size, bias, shadow, glow

    def centre(self):
        return (self.pos[0], self.pos[1] + self.size / 2, self.pos[2])


def draw_billboard(canvas, cam, bb):
    p = cam.project(bb.centre())
    s = int(round(bb.size * cam.scale))
    sprite = bb.img.resize((s, s), Image.NEAREST)
    if bb.glow:
        g = Image.new("RGBA", (s * 3, s * 3))
        a = sprite.split()[3].resize((s, s))
        col = Image.new("RGBA", (s, s), bb.glow + (255,))
        layer = Image.new("RGBA", (s * 3, s * 3))
        layer.paste(col, (s, s), a)
        layer = layer.filter(ImageFilter.GaussianBlur(s * 0.35))
        canvas.alpha_composite(layer, (int(p[0] - 1.5 * s), int(p[1] - 1.5 * s)))
    canvas.alpha_composite(sprite, (int(round(p[0] - s / 2)), int(round(p[1] - s / 2))))


def render(canvas, cam, items):
    """Painter's algorithm over quads and billboards; back faces culled."""
    drawables = []
    for it in items:
        if isinstance(it, Quad):
            if it.n[0] * cam.v[0] + it.n[1] * cam.v[1] + it.n[2] * cam.v[2] <= 1e-4:
                continue
        drawables.append((cam.depth(it.centre()) + it.bias, it))
    drawables.sort(key=lambda t: t[0])
    for _, it in drawables:
        if isinstance(it, Quad):
            draw_quad(canvas, cam, it)
        else:
            draw_billboard(canvas, cam, it)


# ------------------------------------------------------------------------------------------------------------ font
class Font:
    """Minecraft's default bitmap font (ascii.png + nonlatin_european.png), advance = glyph width + 1, space 4."""

    def __init__(self):
        self.glyphs = {}
        providers = json.loads(asset("font/include/default.json"))["providers"]
        for p in providers:
            if p.get("type") != "bitmap":
                continue
            img = tex(p["file"].split(":")[1].removesuffix(".png"))
            rows = p["chars"]
            cw, ch = img.width // len(rows[0]), img.height // len(rows)
            height = p.get("height", 8)
            for r, row in enumerate(rows):
                for c, char in enumerate(row):
                    if char in ("\u0000", " ") or char in self.glyphs:
                        continue
                    g = img.crop((c * cw, r * ch, (c + 1) * cw, (r + 1) * ch))
                    if g.getbbox() is None:
                        continue
                    alpha = g.split()[3]
                    width = 0
                    for x in range(cw - 1, -1, -1):
                        if any(alpha.getpixel((x, y)) for y in range(ch)):
                            width = x + 1
                            break
                    s = height / ch
                    g = g.crop((0, 0, width, ch))
                    if s != 1:
                        g = g.resize((max(1, round(width * s)), height), Image.NEAREST)
                    self.glyphs[char] = (g, round(width * s) + 1, p.get("ascent", 7))

    def width(self, text):
        return sum(4 if ch == " " else self.glyphs.get(ch, self.glyphs["?"])[1] for ch in text) - 1

    def draw(self, img, text, x, y, scale=1, color=(255, 255, 255), shadow=True, shadow_color=None, alpha=255):
        """Draw at (x, y) = top-left of the line box, every font pixel scale×scale."""
        layer = Image.new("RGBA", ((self.width(text) + 2) * scale, 10 * scale))
        sc = shadow_color or tuple(int(c * 0.25) for c in color)
        for pass_, (dx, col) in enumerate(((1, sc), (0, color))):
            if pass_ == 0 and not shadow:
                continue
            cx = 0
            for ch in text:
                if ch == " ":
                    cx += 4
                    continue
                g, adv, ascent = self.glyphs.get(ch, self.glyphs["?"])
                mask = g.split()[3].resize((g.width * scale, g.height * scale), Image.NEAREST)
                solid = Image.new("RGBA", mask.size, col + (alpha,))
                layer.paste(solid, ((cx + dx) * scale, (7 - ascent + dx) * scale), mask)
                cx += adv
        img.alpha_composite(layer, (int(x), int(y)))
        return self.width(text) * scale
