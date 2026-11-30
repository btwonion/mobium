"""Vanilla model geometry (box UVs and pivots as Minecraft's LayerDefinitions build them)."""
import math

from PIL import Image

from mcr import Part, Quad, Xform, cube, entity_xf, region, rot_y, tex, block_faces

HALF_PI = math.pi / 2


def block_rot(facing):
    """Rotation about the block centre for a model built facing south."""
    return {"south": 0, "east": 90, "north": 180, "west": 270}[facing]


def in_block(pos, facing):
    """Block-local (0..16) to world, rotated about the block centre like ChestRenderer / blockstate y rotations."""
    a = math.radians(block_rot(facing))
    centre = Xform(rot_y(a), (8, 0, 8))
    return Xform([[1, 0, 0], [0, 1, 0], [0, 0, 1]], (-8, 0, -8)).then(centre).then(
        Xform([[1, 0, 0], [0, 1, 0], [0, 0, 1]], (pos[0], pos[1], pos[2])))


def chest(pos, facing="south", texture="entity/chest/normal", bias=0.0):
    """ChestModel: bottom (0,19) box(1,0,1,14,10,14), lid (0,0) box(1,0,0,14,5,14) at (0,9,1),
    lock (0,0) box(7,-2,14,2,4,1) at (0,9,1). The model is built y-up, front (lock) at +z."""
    img = tex(texture)
    xf = in_block(pos, facing)
    lid = Xform(t=(0, 9, 1)).then(xf)
    q = cube(img, 0, 19, 1, 0, 1, 14, 10, 14, xf, bias=bias)
    q += cube(img, 0, 0, 1, 0, 0, 14, 5, 14, lid, bias=bias)
    q += cube(img, 0, 0, 7, -2, 14, 2, 4, 1, lid, bias=bias + 0.5)
    return q


def wall_sign(pos, facing, text_img=None, wood="oak"):
    """template_wall_sign: from (0, 4.33, 0.33) to (16, 12.33, 1.67) in the sign's block, attached to the block
    behind it (north for a south-facing sign). South face uv (0,1)-(12,7) of a 32x32 texture (x2 for texels)."""
    img = tex(f"block/{wood}_sign")
    xf = in_block(pos, facing)
    y0, y1, z0, z1 = 4.33333, 12.33333, 0.33333, 1.66667
    front = region(img, 0, 2, 24, 14)
    if text_img is not None:
        front = front.resize((front.width * 8, front.height * 8), Image.NEAREST)
        front.alpha_composite(text_img.resize(front.size, Image.NEAREST) if text_img.size != front.size else text_img)
    q = []
    def add(o, a, b, im, n):
        po = xf.apply(o)
        pa = xf.apply((o[0] + a[0], o[1] + a[1], o[2] + a[2]))
        pb = xf.apply((o[0] + b[0], o[1] + b[1], o[2] + b[2]))
        from mcr import mat_vec
        q.append(Quad(po, tuple(pa[i] - po[i] for i in range(3)), tuple(pb[i] - po[i] for i in range(3)), im,
                      mat_vec(xf.m, n), bias=1.0))
    add((0, y1, z1), (16, 0, 0), (0, y0 - y1, 0), front, (0, 0, 1))
    add((0, y1, z0), (16, 0, 0), (0, 0, z1 - z0), region(img, 0, 0, 24, 2), (0, 1, 0))
    add((16, y1, z1), (0, 0, z0 - z1), (0, y0 - y1, 0), region(img, 24, 2, 26, 14), (1, 0, 0))
    add((0, y1, z0), (0, 0, z1 - z0), (0, y0 - y1, 0), region(img, 24, 16, 26, 28), (-1, 0, 0))
    return q


def creeper(pos, yaw=0.0, head_yaw=0.0, leg_swing=0.0):
    """CreeperModel (64x32): head (0,0) box(-4,-8,-4,8,8,8) at (0,6,0), body (16,16) box(-4,0,-2,8,12,4) at (0,6,0),
    legs (0,16) box(-2,0,-2,4,6,4) at (±2,18,±4)."""
    img = tex("entity/creeper/creeper")
    xf = entity_xf(pos, yaw)
    s = leg_swing
    root = Part(children=[
        Part((0, 6, 0), (0, math.radians(head_yaw), 0), [dict(uv=(0, 0), box=(-4, -8, -4, 8, 8, 8))]),
        Part((0, 6, 0), (0, 0, 0), [dict(uv=(16, 16), box=(-4, 0, -2, 8, 12, 4))]),
        Part((-2, 18, 4), (s, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 6, 4))]),
        Part((2, 18, 4), (-s, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 6, 4))]),
        Part((-2, 18, -4), (-s, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 6, 4))]),
        Part((2, 18, -4), (s, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 6, 4))]),
    ])
    return root.quads(img, xf)


def zombie(pos, yaw=0.0, head_yaw=0.0, walk=0.0, texture="entity/zombie/zombie"):
    """HumanoidModel.createMesh (64x64, the left limbs mirroring the right ones) with the zombie's raised arms."""
    img = tex(texture)
    xf = entity_xf(pos, yaw)
    hy = math.radians(head_yaw)
    root = Part(children=[
        Part((0, 0, 0), (0, hy, 0), [dict(uv=(0, 0), box=(-4, -8, -4, 8, 8, 8)),
                                     dict(uv=(32, 0), box=(-4, -8, -4, 8, 8, 8), inflate=0.5)]),
        Part((0, 0, 0), (0, 0, 0), [dict(uv=(16, 16), box=(-4, 0, -2, 8, 12, 4))]),
        Part((-5, 2, 0), (-HALF_PI + 0.08, 0.1, 0.05), [dict(uv=(40, 16), box=(-3, -2, -2, 4, 12, 4))]),
        Part((5, 2, 0), (-HALF_PI - 0.05, -0.1, -0.05), [dict(uv=(40, 16), box=(-1, -2, -2, 4, 12, 4), mirror=True)]),
        Part((-1.9, 12, 0), (walk, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 12, 4))]),
        Part((1.9, 12, 0), (-walk, 0, 0), [dict(uv=(0, 16), box=(-2, 0, -2, 4, 12, 4), mirror=True)]),
    ])
    return root.quads(img, xf)


def skeleton(pos, yaw=0.0, head_yaw=0.0, walk=0.0):
    """SkeletonModel (64x32): humanoid with 2x12x2 limbs, left limbs mirrored."""
    img = tex("entity/skeleton/skeleton")
    xf = entity_xf(pos, yaw)
    hy = math.radians(head_yaw)
    root = Part(children=[
        Part((0, 0, 0), (0, hy, 0), [dict(uv=(0, 0), box=(-4, -8, -4, 8, 8, 8))]),
        Part((0, 0, 0), (0, 0, 0), [dict(uv=(16, 16), box=(-4, 0, -2, 8, 12, 4))]),
        Part((-5, 2, 0), (-walk * 0.8, 0, 0.1), [dict(uv=(40, 16), box=(-1, -2, -1, 2, 12, 2))]),
        Part((5, 2, 0), (walk * 0.8, 0, -0.1), [dict(uv=(40, 16), box=(-1, -2, -1, 2, 12, 2), mirror=True)]),
        Part((-2, 12, 0), (walk, 0, 0), [dict(uv=(0, 16), box=(-1, 0, -1, 2, 12, 2))]),
        Part((2, 12, 0), (-walk, 0, 0), [dict(uv=(0, 16), box=(-1, 0, -1, 2, 12, 2), mirror=True)]),
    ])
    return root.quads(img, xf)


def block(pos, name, top=None, faces=("up", "north", "south", "east", "west"), **kw):
    side = tex(f"block/{name}")
    t = tex(f"block/{top}") if top else side
    return block_faces(pos, t, side, faces=faces, **kw)


FACE_N = {"south": (0, 0, 1), "north": (0, 0, -1), "east": (1, 0, 0), "west": (-1, 0, 0), "up": (0, 1, 0),
          "down": (0, -1, 0)}


def element(fr, to, faces, xf, bias=0.0):
    """A block-model element: per-face uv (0..16 units) into its texture, FaceBakery's default orientation."""
    from mcr import mat_vec
    x0, y0, z0 = fr
    x1, y1, z1 = to
    corners = {  # origin (texture top-left), u edge end, v edge end
        "south": ((x0, y1, z1), (x1, y1, z1), (x0, y0, z1)),
        "north": ((x1, y1, z0), (x0, y1, z0), (x1, y0, z0)),
        "east": ((x1, y1, z1), (x1, y1, z0), (x1, y0, z1)),
        "west": ((x0, y1, z0), (x0, y1, z1), (x0, y0, z0)),
        "up": ((x0, y1, z0), (x1, y1, z0), (x0, y1, z1)),
        "down": ((x0, y0, z1), (x1, y0, z1), (x0, y0, z0)),
    }
    out = []
    for name, (uv, img) in faces.items():
        o, ue, ve = (xf.apply(p) for p in corners[name])
        k = img.width / 16
        r = region(img, uv[0] * k, uv[1] * k, uv[2] * k, uv[3] * k)
        out.append(Quad(o, tuple(ue[i] - o[i] for i in range(3)), tuple(ve[i] - o[i] for i in range(3)), r,
                        mat_vec(xf.m, FACE_N[name]), bias=bias))
    return out


OPPOSITE = {"south": "north", "north": "south", "east": "west", "west": "east"}


def item_frame(pos, facing, item=None):
    """template_item_frame turned to face `facing` (its back against the block behind), the item at half scale."""
    import json
    from mcr import asset
    els = json.loads(asset("models/block/template_item_frame.json"))["elements"]
    texs = {"#wood": tex("block/birch_planks"), "#back": tex("block/item_frame")}
    xf = in_block(pos, OPPOSITE[facing])
    q = []
    for e in els:
        faces = {k: (v["uv"], texs[v["texture"]]) for k, v in e["faces"].items()}
        q += element(e["from"], e["to"], faces, xf, bias=1.0)
    if item is not None:
        # the item lies flat on the back plate, facing out (the template's north side), 8 px wide
        img = tex(f"item/{item}")
        q += element((4, 4, 15.4), (12, 12, 15.45), {"north": ((0, 0, 16, 16), img)}, xf, bias=1.5)
    return q


def pig(pos, yaw=0.0, head_yaw=0.0, walk=0.0):
    """QuadrupedModel.createBodyMesh(6) as PigModel builds it (64x64, classic layout in the upper half): head (0,0)
    box(-4,-4,-8,8,8,8) with snout (16,16) box(-2,0,-9,4,3,1) at (0,12,-6), body (28,8) box(-5,-10,-7,10,16,8) at
    (0,11,2) turned xRot pi/2, legs (0,16) box(-2,0,-2,4,6,4) at (±3,18,7) and (±3,18,-5)."""
    img = tex("entity/pig/pig_temperate")
    xf = entity_xf(pos, yaw)
    leg = [dict(uv=(0, 16), box=(-2, 0, -2, 4, 6, 4))]
    root = Part(children=[
        Part((0, 12, -6), (0, math.radians(head_yaw), 0), [dict(uv=(0, 0), box=(-4, -4, -8, 8, 8, 8)),
                                                            dict(uv=(16, 16), box=(-2, 0, -9, 4, 3, 1))]),
        Part((0, 11, 2), (HALF_PI, 0, 0), [dict(uv=(28, 8), box=(-5, -10, -7, 10, 16, 8))]),
        Part((-3, 18, 7), (walk, 0, 0), leg),
        Part((3, 18, 7), (-walk, 0, 0), leg),
        Part((-3, 18, -5), (-walk, 0, 0), leg),
        Part((3, 18, -5), (walk, 0, 0), leg),
    ])
    return root.quads(img, xf)
