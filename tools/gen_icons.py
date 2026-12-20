#!/usr/bin/env python3
"""Generates the bear launcher icon: adaptive layers (vector XML), a themed
monochrome layer, and legacy PNGs. Output is committed, so this only needs
re-running when the artwork changes:  python3 tools/gen_icons.py

Requires Pillow (PNG output only).
"""
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "android/app/src/main/res"

BROWN, EAR_IN, MUZZLE = "#8B5A2B", "#E8A9A0", "#F3D9B8"
DARK, CHEEK, WHITE = "#2A1A0F", "#F4A6A0", "#FFFFFF"

# (cx, cy, r, color, alpha) in a 108 x 108 adaptive-icon viewport.
CIRCLES = [
    (38, 38, 7.5, BROWN, 1.0), (70, 38, 7.5, BROWN, 1.0),      # ears
    (38, 38, 4.0, EAR_IN, 1.0), (70, 38, 4.0, EAR_IN, 1.0),
    (54, 57, 22, BROWN, 1.0),                                    # head
    (54, 64, 9.5, MUZZLE, 1.0),                                  # muzzle
    (40, 62, 3.6, CHEEK, 0.6), (68, 62, 3.6, CHEEK, 0.6),        # cheeks
    (46.5, 53, 2.4, DARK, 1.0), (61.5, 53, 2.4, DARK, 1.0),      # eyes
    (47.3, 52.2, 0.8, WHITE, 1.0), (62.3, 52.2, 0.8, WHITE, 1.0),
    (54, 60.5, 3.2, DARK, 1.0),                                  # nose
]
MOUTH = [(54, 63.5, 54, 66.0), ]                                  # philtrum line
MOUTH_CURVE = ((50.8, 66.5), (54, 69.8), (57.2, 66.5))            # quad curve


def circle_path(cx, cy, r, reverse=False):
    sweep = 1 if reverse else 0
    return (f"M{cx - r:g},{cy:g}a{r:g},{r:g} 0 1,{sweep} {2 * r:g},0"
            f"a{r:g},{r:g} 0 1,{sweep} {-2 * r:g},0z")


def alpha_hex(a):
    return f"{round(a * 255):02X}"


def write(path: Path, text: str):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def foreground_xml():
    paths = []
    for cx, cy, r, color, a in CIRCLES:
        fill = color if a >= 1 else f"#{alpha_hex(a)}{color[1:]}"
        paths.append(f'    <path android:fillColor="{fill}" android:pathData="{circle_path(cx, cy, r)}"/>')
    for x1, y1, x2, y2 in MOUTH:
        paths.append(f'    <path android:strokeColor="{DARK}" android:strokeWidth="1.1" '
                     f'android:strokeLineCap="round" android:pathData="M{x1:g},{y1:g}L{x2:g},{y2:g}"/>')
    (p0, p1, p2) = MOUTH_CURVE
    paths.append(f'    <path android:strokeColor="{DARK}" android:strokeWidth="1.1" android:strokeLineCap="round" '
                 f'android:pathData="M{p0[0]:g},{p0[1]:g}Q{p1[0]:g},{p1[1]:g} {p2[0]:g},{p2[1]:g}"/>')
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            + "\n".join(paths) + "\n</vector>\n")


def monochrome_xml():
    solid = [c for c in CIRCLES if c[3] in (BROWN, MUZZLE) and c[2] > 5]
    solid = [c for c in solid if c[3] == BROWN]            # head + ears silhouette
    holes = [c for c in CIRCLES if c[3] == DARK]            # eyes + nose punched out
    d = "".join(circle_path(cx, cy, r) for cx, cy, r, _, _ in solid)
    d += "".join(circle_path(cx, cy, r, reverse=True) for cx, cy, r, _, _ in holes)
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            f'    <path android:fillColor="#000000" android:pathData="{d}"/>\n'
            f'    <path android:strokeColor="#000000" android:strokeWidth="1.1" android:strokeLineCap="round" '
            f'android:pathData="M50.8,66.5Q54,69.8 57.2,66.5"/>\n'
            '</vector>\n')


def background_xml():
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            '    <path android:pathData="M0,0h108v108h-108z">\n'
            '        <aapt:attr name="android:fillColor">\n'
            '            <gradient android:startX="0" android:startY="0" android:endX="108" android:endY="108"\n'
            '                android:startColor="#FFE3BC" android:endColor="#F2B26B"/>\n'
            '        </aapt:attr>\n'
            '    </path>\n'
            '</vector>\n')


def stat_icon_xml():
    solid = [c for c in CIRCLES if c[3] == BROWN]
    holes = [c for c in CIRCLES if c[3] == DARK]
    d = "".join(circle_path(cx, cy, r) for cx, cy, r, _, _ in solid)
    d += "".join(circle_path(cx, cy, r, reverse=True) for cx, cy, r, _, _ in holes)
    return ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp" android:height="24dp"\n'
            '    android:viewportWidth="56" android:viewportHeight="56">\n'
            '    <group android:translateX="-26" android:translateY="-26">\n'
            f'        <path android:fillColor="#FFFFFF" android:pathData="{d}"/>\n'
            '    </group>\n'
            '</vector>\n')


ADAPTIVE = ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
            '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
            '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
            '</adaptive-icon>\n')


def hex2rgb(h):
    return tuple(int(h[i:i + 2], 16) for i in (1, 3, 5))


def render_png(size, round_shape):
    ss = 4
    S = size * ss
    zoom = 1.32  # legacy icons have no safe-zone padding, so enlarge the bear

    def tx(v):
        return S * (0.5 + (v - 54) * zoom / 108)

    def tr(r):
        return S * r * zoom / 108

    # gradient background
    bg = Image.new("RGBA", (S, S))
    px = bg.load()
    c0, c1 = hex2rgb("#FFE3BC"), hex2rgb("#F2B26B")
    for y in range(S):
        for x in range(S):
            t = (x + y) / (2 * S)
            px[x, y] = tuple(int(c0[i] + (c1[i] - c0[i]) * t) for i in range(3)) + (255,)
    art = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(art, "RGBA")
    for cx, cy, r, color, a in CIRCLES:
        d.ellipse([tx(cx) - tr(r), tx(cy) - tr(r), tx(cx) + tr(r), tx(cy) + tr(r)],
                  fill=hex2rgb(color) + (round(a * 255),))
    w = max(1, round(tr(1.1)))
    for x1, y1, x2, y2 in MOUTH:
        d.line([tx(x1), tx(y1), tx(x2), tx(y2)], fill=hex2rgb(DARK) + (255,), width=w)
    (p0, p1, p2) = MOUTH_CURVE
    pts = []
    for i in range(21):
        t = i / 20
        x = (1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * p1[0] + t ** 2 * p2[0]
        y = (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * p1[1] + t ** 2 * p2[1]
        pts.append((tx(x), tx(y)))
    d.line(pts, fill=hex2rgb(DARK) + (255,), width=w, joint="curve")
    bg.alpha_composite(art)
    mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(mask)
    if round_shape:
        md.ellipse([0, 0, S - 1, S - 1], fill=255)
    else:
        md.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=255)
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    out.paste(bg, (0, 0), mask)
    return out.resize((size, size), Image.LANCZOS)


def main():
    write(RES / "drawable/ic_launcher_foreground.xml", foreground_xml())
    write(RES / "drawable/ic_launcher_background.xml", background_xml())
    write(RES / "drawable/ic_launcher_monochrome.xml", monochrome_xml())
    write(RES / "drawable/ic_stat_bear.xml", stat_icon_xml())
    write(RES / "mipmap-anydpi-v26/ic_launcher.xml", ADAPTIVE)
    write(RES / "mipmap-anydpi-v26/ic_launcher_round.xml", ADAPTIVE)
    for name, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
        for fname, rnd in (("ic_launcher.png", False), ("ic_launcher_round.png", True)):
            p = RES / f"mipmap-{name}" / fname
            p.parent.mkdir(parents=True, exist_ok=True)
            render_png(px, rnd).save(p, optimize=True)
    docs = ROOT / "docs"
    docs.mkdir(exist_ok=True)
    render_png(512, False).save(docs / "icon-512.png", optimize=True)
    print("icons written under", RES)


if __name__ == "__main__":
    main()
