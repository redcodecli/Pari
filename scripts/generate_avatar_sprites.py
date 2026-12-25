#!/usr/bin/env python3
"""
Generate pixel-aligned, anti-aliased layered anime avatar PNG sprites
using only Python stdlib (no PIL/numpy required).

Outputs into: app/src/main/res/drawable-nodpi/
Naming: pari_<character>_<layer>.png

Characters: sakura, midnight, neon, classic
Layers per character:
  body, eyes_open, eyes_closed, eyes_wide,
  brows_neutral, brows_happy, brows_sad,
  mouth_closed, mouth_small, mouth_medium, mouth_wide, mouth_rounded, mouth_smile,
  blush
"""
import math
import os
import struct
import zlib

W, H = 384, 512
OUT_DIR = os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
    "app", "src", "main", "res", "drawable-nodpi"
)


def write_png(path, width, height, rgba_bytes):
    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)

    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)
        row_start = y * stride
        raw.extend(rgba_bytes[row_start:row_start + stride])

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=6)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n")
        f.write(chunk(b"IHDR", ihdr))
        f.write(chunk(b"IDAT", idat))
        f.write(chunk(b"IEND", b""))


def hex_rgba(h, a=255):
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


def lerp_color(c1, c2, t):
    t = max(0.0, min(1.0, t))
    return (
        int(c1[0] + (c2[0] - c1[0]) * t),
        int(c1[1] + (c2[1] - c1[1]) * t),
        int(c1[2] + (c2[2] - c1[2]) * t),
        int(c1[3] + (c2[3] - c1[3]) * t),
    )


class Canvas:
    def __init__(self, w, h):
        self.w = w
        self.h = h
        self.buf = bytearray(w * h * 4)

    def blend(self, x, y, r, g, b, a):
        if x < 0 or y < 0 or x >= self.w or y >= self.h or a <= 0:
            return
        idx = (y * self.w + x) * 4
        sa = a / 255.0
        dr = self.buf[idx]
        dg = self.buf[idx + 1]
        db = self.buf[idx + 2]
        da = self.buf[idx + 3] / 255.0
        oa = sa + da * (1.0 - sa)
        if oa <= 1e-6:
            return
        self.buf[idx] = int(min(255, (r * sa + dr * da * (1.0 - sa)) / oa))
        self.buf[idx + 1] = int(min(255, (g * sa + dg * da * (1.0 - sa)) / oa))
        self.buf[idx + 2] = int(min(255, (b * sa + db * da * (1.0 - sa)) / oa))
        self.buf[idx + 3] = int(min(255, oa * 255.0))

    def fill_ellipse(self, cx, cy, rx, ry, col, top_col=None, soft=1.2):
        x0 = max(0, int(cx - rx - soft - 2))
        x1 = min(self.w - 1, int(cx + rx + soft + 2))
        y0 = max(0, int(cy - ry - soft - 2))
        y1 = min(self.h - 1, int(cy + ry + soft + 2))
        for y in range(y0, y1 + 1):
            dy = (y - cy) / ry
            dy2 = dy * dy
            t = max(0.0, min(1.0, (y - (cy - ry)) / (2 * ry)))
            c = lerp_color(top_col, col, t) if top_col else col
            for x in range(x0, x1 + 1):
                dx = (x - cx) / rx
                d = math.sqrt(dx * dx + dy2)
                edge = (1.0 - d) * min(rx, ry)
                cov = max(0.0, min(1.0, edge / soft + 0.5))
                if cov > 0:
                    self.blend(x, y, c[0], c[1], c[2], c[3] * cov)

    def fill_rounded_poly(self, pts, col, top_col=None, y_min=None, y_max=None):
        n = len(pts)
        min_x = max(0, int(min(p[0] for p in pts)) - 1)
        max_x = min(self.w - 1, int(max(p[0] for p in pts)) + 1)
        min_y = max(0, int(min(p[1] for p in pts)) - 1)
        max_y = min(self.h - 1, int(max(p[1] for p in pts)) + 1)
        gy0 = y_min if y_min is not None else min_y
        gy1 = y_max if y_max is not None else max_y
        span = max(1.0, gy1 - gy0)
        for y in range(min_y, max_y + 1):
            yc = y + 0.5
            xs = []
            for i in range(n):
                x1, y1 = pts[i]
                x2, y2 = pts[(i + 1) % n]
                if (y1 <= yc < y2) or (y2 <= yc < y1):
                    t = (yc - y1) / (y2 - y1)
                    xs.append(x1 + t * (x2 - x1))
            if len(xs) < 2:
                continue
            xs.sort()
            c = lerp_color(top_col, col, (yc - gy0) / span) if top_col else col
            for k in range(0, len(xs) - 1, 2):
                xa, xb = xs[k], xs[k + 1]
                for x in range(max(min_x, int(math.floor(xa))), min(max_x, int(math.ceil(xb))) + 1):
                    cov = max(0.0, min(1.0, min(x + 1, xb) - max(x, xa)))
                    if cov > 0:
                        self.blend(x, y, c[0], c[1], c[2], c[3] * cov)

    def stroke_curve(self, pts, width, col, taper=False):
        for i in range(len(pts) - 1):
            x1, y1 = pts[i]
            x2, y2 = pts[i + 1]
            dist = math.hypot(x2 - x1, y2 - y1)
            steps = max(1, int(dist * 1.8))
            for s in range(steps + 1):
                u = s / steps
                px = x1 + (x2 - x1) * u
                py = y1 + (y2 - y1) * u
                if taper:
                    frac = (i + u) / max(1, len(pts) - 1)
                    r = width * 0.5 * (0.35 + 0.65 * math.sin(frac * math.pi))
                else:
                    r = width * 0.5
                self.fill_ellipse(px, py, max(0.8, r), max(0.8, r), col, soft=0.9)

    def save(self, name):
        path = os.path.join(OUT_DIR, name)
        write_png(path, self.w, self.h, self.buf)


def bezier_pts(p0, p1, p2, p3, n=28):
    out = []
    for i in range(n + 1):
        t = i / n
        mt = 1.0 - t
        x = mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0]
        y = mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]
        out.append((x, y))
    return out


def qbez_pts(p0, p1, p2, n=22):
    out = []
    for i in range(n + 1):
        t = i / n
        mt = 1.0 - t
        x = mt**2 * p0[0] + 2 * mt * t * p1[0] + t**2 * p2[0]
        y = mt**2 * p0[1] + 2 * mt * t * p1[1] + t**2 * p2[1]
        out.append((x, y))
    return out


CHARACTERS = {
    "sakura": {
        "hair_top": "#FFB5DA",
        "hair_mid": "#F27EB8",
        "hair_shadow": "#9F3B74",
        "hair_hi": "#FFE9F4",
        "eye_top": "#5E2B7A",
        "eye_bot": "#FF7BC5",
        "skin": "#FFE7DD",
        "skin_shadow": "#F0BEB2",
        "outfit_top": "#FFF4FA",
        "outfit_bot": "#4B266D",
        "ribbon": "#FF5BA8",
        "accessory": "#FFE38C",
        "outline": "#381B34",
        "blush": "#FF7BA8",
    },
    "midnight": {
        "hair_top": "#6B5CE7",
        "hair_mid": "#3E2F9F",
        "hair_shadow": "#1B134E",
        "hair_hi": "#BFB6FF",
        "eye_top": "#231259",
        "eye_bot": "#8A6BFF",
        "skin": "#FBE3DC",
        "skin_shadow": "#E2B5AB",
        "outfit_top": "#261B49",
        "outfit_bot": "#120B26",
        "ribbon": "#A56BFF",
        "accessory": "#7EE8FF",
        "outline": "#160D2A",
        "blush": "#F28AB2",
    },
    "neon": {
        "hair_top": "#7CF7E4",
        "hair_mid": "#3CC2D8",
        "hair_shadow": "#1B4B80",
        "hair_hi": "#E6FFF9",
        "eye_top": "#1A3273",
        "eye_bot": "#FF7BC5",
        "skin": "#FFE6DC",
        "skin_shadow": "#E9B7AC",
        "outfit_top": "#1D1A36",
        "outfit_bot": "#2F1554",
        "ribbon": "#54F0D0",
        "accessory": "#FF7BC5",
        "outline": "#181432",
        "blush": "#FF80C0",
    },
    "classic": {
        "hair_top": "#573B75",
        "hair_mid": "#352150",
        "hair_shadow": "#1E1133",
        "hair_hi": "#9C7DC2",
        "eye_top": "#2E1547",
        "eye_bot": "#D47BFF",
        "skin": "#FFE8DF",
        "skin_shadow": "#EBC0B4",
        "outfit_top": "#2E1E4A",
        "outfit_bot": "#1B1130",
        "ribbon": "#FF7BC5",
        "accessory": "#FFD98A",
        "outline": "#1E102C",
        "blush": "#FF89B0",
    },
}


def draw_body(cid, p):
    c = Canvas(W, H)
    cx = W / 2.0

    ht = hex_rgba(p["hair_top"])
    hm = hex_rgba(p["hair_mid"])
    hs = hex_rgba(p["hair_shadow"])
    hh = hex_rgba(p["hair_hi"], 210)
    sk = hex_rgba(p["skin"])
    sks = hex_rgba(p["skin_shadow"])
    ot = hex_rgba(p["outfit_top"])
    ob = hex_rgba(p["outfit_bot"])
    rb = hex_rgba(p["ribbon"])
    ac = hex_rgba(p["accessory"])
    ol = hex_rgba(p["outline"])

    # Back hair mass (smooth flowing anime silhouette anchored to lower frame)
    back_hair = (
        bezier_pts((cx, 50), (cx - 105, 52), (cx - 128, 128), (cx - 134, 240))
        + bezier_pts((cx - 134, 240), (cx - 140, 340), (cx - 138, 415), (cx - 126, 472))
        + bezier_pts((cx - 126, 472), (cx - 106, 452), (cx - 94, 418), (cx - 84, 492))
        + bezier_pts((cx - 84, 492), (cx - 48, 468), (cx + 48, 468), (cx + 84, 492))
        + bezier_pts((cx + 84, 492), (cx + 94, 418), (cx + 106, 452), (cx + 126, 472))
        + bezier_pts((cx + 126, 472), (cx + 138, 415), (cx + 140, 340), (cx + 134, 240))
        + bezier_pts((cx + 134, 240), (cx + 128, 128), (cx + 105, 52), (cx, 50))
    )
    c.fill_rounded_poly(back_hair, hs, top_col=hm, y_min=50, y_max=492)

    # Soft inner rim highlights hugging hair curve
    c.stroke_curve(bezier_pts((cx - 98, 134), (cx - 118, 224), (cx - 120, 326), (cx - 108, 424)), 4.5, hex_rgba(p["hair_hi"], 95), taper=True)
    c.stroke_curve(bezier_pts((cx + 98, 134), (cx + 118, 224), (cx + 120, 326), (cx + 108, 424)), 4.5, hex_rgba(p["hair_hi"], 95), taper=True)

    # Smooth curved shoulders & modern anime outfit
    dress = (
        bezier_pts((cx - 32, 286), (cx - 64, 294), (cx - 92, 316), (cx - 102, 360))
        + bezier_pts((cx - 102, 360), (cx - 112, 415), (cx - 108, 468), (cx - 106, 512))
        + [(cx + 106, 512)]
        + bezier_pts((cx + 106, 512), (cx + 108, 468), (cx + 112, 415), (cx + 102, 360))
        + bezier_pts((cx + 102, 360), (cx + 92, 316), (cx + 64, 294), (cx + 32, 286))
    )
    c.fill_rounded_poly(dress, ob, top_col=ot, y_min=286, y_max=512)

    # Stylish V-vest / sailor blouse center + crisp dark outline
    pleat = [(cx - 48, 304), (cx - 30, 512), (cx + 30, 512), (cx + 48, 304)]
    c.fill_rounded_poly(pleat, hex_rgba("#FFFFFF", 228), top_col=ot, y_min=304, y_max=512)
    collar_l = bezier_pts((cx - 28, 288), (cx - 48, 312), (cx - 56, 336), (cx - 22, 354)) + [(cx, 334)]
    collar_r = bezier_pts((cx + 28, 288), (cx + 48, 312), (cx + 56, 336), (cx + 22, 354)) + [(cx, 334)]
    c.fill_rounded_poly(collar_l, rb, top_col=hex_rgba(p["ribbon"], 240))
    c.fill_rounded_poly(collar_r, rb, top_col=hex_rgba(p["ribbon"], 240))
    c.fill_rounded_poly([(cx - 16, 344), (cx - 38, 396), (cx - 15, 384), (cx, 352)], rb)
    c.fill_rounded_poly([(cx + 16, 344), (cx + 38, 396), (cx + 15, 384), (cx, 352)], rb)
    c.fill_ellipse(cx, 342, 10.5, 9.5, ac)
    c.fill_ellipse(cx - 2.8, 339, 3.8, 3.2, hex_rgba("#FFFFFF", 195))
    # subtle garment fold lines
    c.stroke_curve(qbez_pts((cx - 56, 376), (cx - 62, 434), (cx - 58, 502)), 2.0, hex_rgba(p["outline"], 48))
    c.stroke_curve(qbez_pts((cx + 56, 376), (cx + 62, 434), (cx + 58, 502)), 2.0, hex_rgba(p["outline"], 48))

    # Neck
    c.fill_rounded_poly([(cx - 20, 240), (cx - 22, 304), (cx, 318), (cx + 22, 304), (cx + 20, 240)], sk)
    c.fill_ellipse(cx, 258, 22, 19, sks)

    # Ears
    c.fill_ellipse(cx - 72, 198, 12, 19, sk)
    c.fill_ellipse(cx + 72, 198, 12, 19, sk)
    c.fill_ellipse(cx - 71, 199, 6, 11, sks)
    c.fill_ellipse(cx + 71, 199, 6, 11, sks)

    # Face (delicate anime oval with soft chin)
    face_pts = (
        bezier_pts((cx, 104), (cx - 60, 104), (cx - 76, 150), (cx - 72, 200))
        + bezier_pts((cx - 72, 200), (cx - 68, 244), (cx - 28, 274), (cx, 277))
        + bezier_pts((cx, 277), (cx + 28, 274), (cx + 68, 244), (cx + 72, 200))
        + bezier_pts((cx + 72, 200), (cx + 76, 150), (cx + 60, 104), (cx, 104))
    )
    c.fill_rounded_poly(face_pts, sk, top_col=sk)
    c.stroke_curve(face_pts, 2.2, hex_rgba(p["outline"], 160))

    # Subtle nose dot
    c.fill_ellipse(cx, 224, 1.6, 2.2, sks)

    # Side hair locks framing the face smoothly
    lock_l = (
        bezier_pts((cx - 64, 104), (cx - 102, 146), (cx - 108, 246), (cx - 82, 344))
        + bezier_pts((cx - 82, 344), (cx - 70, 298), (cx - 66, 242), (cx - 62, 168))
    )
    lock_r = (
        bezier_pts((cx + 64, 104), (cx + 102, 146), (cx + 108, 246), (cx + 82, 344))
        + bezier_pts((cx + 82, 344), (cx + 70, 298), (cx + 66, 242), (cx + 62, 168))
    )
    c.fill_rounded_poly(lock_l, hm, top_col=ht, y_min=104, y_max=344)
    c.fill_rounded_poly(lock_r, hm, top_col=ht, y_min=104, y_max=344)

    # Seamless crown hair dome + feathered bangs fused as one organic curve
    crown = (
        bezier_pts((cx - 102, 178), (cx - 108, 86), (cx - 48, 50), (cx, 50))
        + bezier_pts((cx, 50), (cx + 48, 50), (cx + 108, 86), (cx + 102, 178))
        + bezier_pts((cx + 102, 178), (cx + 82, 152), (cx + 74, 142), (cx + 64, 168))
        + bezier_pts((cx + 64, 168), (cx + 50, 140), (cx + 44, 134), (cx + 32, 158))
        + bezier_pts((cx + 32, 158), (cx + 22, 134), (cx + 16, 130), (cx + 2, 156))
        + bezier_pts((cx + 2, 156), (cx - 10, 132), (cx - 18, 130), (cx - 30, 158))
        + bezier_pts((cx - 30, 158), (cx - 42, 134), (cx - 50, 138), (cx - 64, 168))
        + bezier_pts((cx - 64, 168), (cx - 74, 142), (cx - 84, 152), (cx - 102, 178))
    )
    c.fill_rounded_poly(crown, hm, top_col=ht, y_min=50, y_max=178)
    # Soft hairline shadow across forehead below bangs
    c.stroke_curve(qbez_pts((cx - 66, 150), (cx, 160), (cx + 66, 150)), 4, hex_rgba(p["hair_shadow"], 50))
    # Subtle strand separation lines
    for bx in (-58, -28, 2, 32, 60):
        c.stroke_curve(qbez_pts((cx + bx * 0.9, 108), (cx + bx, 136), (cx + bx, 156)), 1.6, hex_rgba(p["outline"], 75), taper=True)

    # Glossy anime halo highlight band across hair
    c.stroke_curve(qbez_pts((cx - 68, 108), (cx - 28, 92), (cx - 6, 102)), 7.5, hh, taper=True)
    c.stroke_curve(qbez_pts((cx + 14, 102), (cx + 40, 92), (cx + 68, 108)), 7.5, hh, taper=True)
    c.fill_ellipse(cx + 3, 98, 4.8, 3.2, hh)

    # Star / ribbon hair clip on left side
    sx, sy = cx - 64, 128
    star = []
    for k in range(10):
        ang = -math.pi / 2 + k * math.pi / 5
        rad = 13.5 if k % 2 == 0 else 5.8
        star.append((sx + math.cos(ang) * rad, sy + math.sin(ang) * rad))
    c.fill_rounded_poly(star, ac)
    c.stroke_curve(star + [star[0]], 1.4, ol)

    # Cute ahoge curl on top
    c.stroke_curve(qbez_pts((cx, 54), (cx + 18, 22), (cx + 42, 34)), 7, ht, taper=True)
    c.stroke_curve(qbez_pts((cx + 2, 53), (cx + 18, 26), (cx + 38, 36)), 2.5, hh, taper=True)

    c.save(f"pari_{cid}_body.png")


def draw_eyes(cid, p, mode):
    c = Canvas(W, H)
    cx = W / 2.0
    ey = 196.0
    dx = 33.0
    ol = hex_rgba(p["outline"])
    et = hex_rgba(p["eye_top"])
    eb = hex_rgba(p["eye_bot"])
    white = (255, 252, 255, 255)

    for side in (-1, 1):
        ex = cx + side * dx
        if mode == "closed":
            pts = qbez_pts((ex - 18, ey + 2), (ex, ey + 11), (ex + 18, ey + 2))
            c.stroke_curve(pts, 4.8, ol, taper=True)
            lash = qbez_pts((ex - 16 * side, ey + 3), (ex + 16 * side, ey + 8), (ex + 22 * side, ey - 1))
            c.stroke_curve(lash, 2.2, ol, taper=True)
            continue

        ry = 20.5 if mode == "wide" else 17.5
        rx = 18.0
        # Sclera
        c.fill_ellipse(ex, ey, rx, ry, white, soft=1.0)
        # Iris
        c.fill_ellipse(ex, ey + 1.5, 13.5, ry - 2.2, eb, top_col=et, soft=1.0)
        # Pupil
        c.fill_ellipse(ex, ey + 2.5, 6.2, 7.6, hex_rgba(p["outline"], 235), soft=0.9)
        # Lower luminous crescent
        c.fill_ellipse(ex, ey + ry - 5.5, 9.0, 3.8, lerp_color(eb, white, 0.55), soft=1.2)
        # Main sparkle highlight
        c.fill_ellipse(ex - 5.5, ey - 6.0, 4.8, 5.4, white, soft=0.6)
        c.fill_ellipse(ex + 5.8, ey + 5.0, 2.5, 2.5, white, soft=0.5)
        # Upper lash line
        lash_pts = qbez_pts((ex - 20, ey - 4), (ex, ey - ry - 4), (ex + 20, ey - 2))
        c.stroke_curve(lash_pts, 5.6, ol, taper=True)
        # Subtle lower lash
        low_pts = qbez_pts((ex - 12, ey + ry), (ex, ey + ry + 2.5), (ex + 12, ey + ry))
        c.stroke_curve(low_pts, 1.8, hex_rgba(p["outline"], 130), taper=True)

    c.save(f"pari_{cid}_eyes_{mode}.png")


def draw_brows(cid, p, mood):
    c = Canvas(W, H)
    cx = W / 2.0
    col = hex_rgba(p["hair_shadow"], 220)
    for side in (-1, 1):
        ex = cx + side * 34
        if mood == "neutral":
            pts = qbez_pts((ex - 14, 166), (ex, 161), (ex + 14, 166))
        elif mood == "happy":
            pts = qbez_pts((ex - 14, 163), (ex, 155), (ex + 14, 162))
        else:  # sad
            if side == -1:
                pts = qbez_pts((ex - 14, 168), (ex, 162), (ex + 14, 156))
            else:
                pts = qbez_pts((ex - 14, 156), (ex, 162), (ex + 14, 168))
        c.stroke_curve(pts, 3.6, col, taper=True)
    c.save(f"pari_{cid}_brows_{mood}.png")


def draw_mouth(cid, p, shape):
    c = Canvas(W, H)
    cx = W / 2.0
    my = 246.0
    ol = hex_rgba(p["outline"])
    inside = hex_rgba("#7A2346")
    tongue = hex_rgba("#FF7DA4")
    teeth = (255, 250, 252, 240)

    if shape == "closed":
        pts = qbez_pts((cx - 10, my), (cx, my + 4.5), (cx + 10, my))
        c.stroke_curve(pts, 2.8, ol, taper=True)
    elif shape == "smile":
        pts = qbez_pts((cx - 14, my - 1), (cx, my + 9.0), (cx + 14, my - 1))
        c.fill_rounded_poly(pts + [(cx + 11, my - 1), (cx - 11, my - 1)], inside)
        c.fill_ellipse(cx, my + 4.5, 6.5, 3.0, tongue, soft=1.0)
        c.stroke_curve(pts, 2.8, ol, taper=True)
    elif shape == "small":
        c.fill_ellipse(cx, my + 2, 7.5, 5.5, inside, soft=0.9)
        c.fill_ellipse(cx, my + 4.5, 4.5, 2.5, tongue, soft=0.9)
    elif shape == "medium":
        c.fill_ellipse(cx, my + 3, 12.0, 9.0, inside, soft=0.9)
        c.fill_ellipse(cx, my - 3.5, 8.5, 2.4, teeth, soft=0.8)
        c.fill_ellipse(cx, my + 7.2, 7.5, 4.2, tongue, soft=0.9)
    elif shape == "wide":
        c.fill_ellipse(cx, my + 4, 15.5, 13.0, inside, soft=0.9)
        c.fill_ellipse(cx, my - 5.5, 11.5, 3.0, teeth, soft=0.8)
        c.fill_ellipse(cx, my + 10.0, 10.0, 5.2, tongue, soft=0.9)
    elif shape == "rounded":
        c.fill_ellipse(cx, my + 3, 8.5, 10.5, inside, soft=0.9)
        c.fill_ellipse(cx, my + 8.0, 5.5, 3.8, tongue, soft=0.9)

    c.save(f"pari_{cid}_mouth_{shape}.png")


def draw_blush(cid, p):
    c = Canvas(W, H)
    cx = W / 2.0
    bl = hex_rgba(p["blush"], 125)
    bline = hex_rgba(p["blush"], 165)
    for side in (-1, 1):
        bx = cx + side * 46
        by = 224.0
        c.fill_ellipse(bx, by, 18, 8.5, bl, soft=5.5)
        for off in (-6, 0, 6):
            c.stroke_curve([(bx + off - 2, by + 3), (bx + off + 2, by - 3)], 1.6, bline)
    c.save(f"pari_{cid}_blush.png")


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    for cid, palette in CHARACTERS.items():
        draw_body(cid, palette)
        for eye_mode in ("open", "closed", "wide"):
            draw_eyes(cid, palette, eye_mode)
        for mood in ("neutral", "happy", "sad"):
            draw_brows(cid, palette, mood)
        for mouth in ("closed", "small", "medium", "wide", "rounded", "smile"):
            draw_mouth(cid, palette, mouth)
        draw_blush(cid, palette)
        print(f"Generated 14 layered sprites for character '{cid}'")
    print(f"Done -> {OUT_DIR}")


if __name__ == "__main__":
    main()
