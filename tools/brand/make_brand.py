#!/usr/bin/env python3
"""Generates the app's brand resources.

* res/font/song_serif.otf   Noto Serif CJK SC Regular (SIL Open Font License), cut down to the characters
                            of the UI strings (values*/strings.xml). Rerun after editing the strings.
* res/drawable/ic_mark.xml  the logo: two pages leaning apart like an open book, the source language on
                            the first (wen, "writing"), the target language on the second (A), and an arrow
                            rising out of the fold. Colours of the Song painting "A Thousand Li of Rivers and
                            Mountains": azurite and malachite. The two letters are Noto Serif CJK SC Bold.
* res/drawable/ic_launcher_foreground.xml   the mark inside the adaptive-icon safe zone
* res/drawable/ic_launcher_monochrome.xml   one-colour version for themed icons (letters and arrow cut out)

  python tools/brand/make_brand.py --res app/src/main/res --serif /path/NotoSerifCJK-Regular.ttc#2
      # with --bold /path/NotoSerifCJK-Bold.ttc#2
  python tools/brand/make_brand.py --res app/src/main/res --check      # CI: font covers the strings
  python tools/brand/make_brand.py --res app/src/main/res --bold ... --mark-only --preview marks.png

Needs fonttools and skia-pathops; matplotlib for --preview.
"""

import argparse
import math
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

import pathops
from fontTools import subset
from fontTools.pens.basePen import decomposeQuadraticSegment, decomposeSuperBezierSegment
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTCollection, TTFont

PAPER = "#FCFAF5"               # launcher-icon background (values/colors.xml) and light page
INK_GROUND = "#161C20"          # dark page
GLYPH_COLOUR = "#FFFFFF"
VIEWPORT = 100.0
SAFE_RADIUS = 33.0              # adaptive icon: 108 x 108 canvas, content safe within a 66 dp circle
# punctuation used by the strings besides ASCII: middle dot, ellipsis, dashes, CJK punctuation
EXTRA = ("\u00b7\u2026\u2014\u2013\u201c\u201d\u2018\u2019\u00a0"
         "\uff0c\u3002\uff1a\uff1b\uff08\uff09\u3001\uff1f\uff01\u300a\u300b\u300c\u300d")

# (first page, second page, name)
VARIANTS = {
    "a": ("#2F6DB5", "#1FA392", "azurite + malachite"),
    "b": ("#1B7A6C", "#5BB3A4", "malachite + celadon"),
    "c": ("#2F6DB5", "#C8463A", "azurite + cinnabar"),
}
DEFAULT_VARIANT = "a"


# ---------------------------------------------------------------------------------------------
# font subset

def load_face(spec):
    """'path.ttc#2' or 'path.otf' -> TTFont."""
    path, _, index = spec.partition("#")
    if path.endswith(".ttc"):
        return TTCollection(path, lazy=False).fonts[int(index or 0)]
    return TTFont(path)


def is_myanmar_script(ch):
    """True for Unicode Myanmar script blocks, which use the Android system font instead of song_serif.otf."""
    cp = ord(ch)
    return (0x1000 <= cp <= 0x109F) or (0xA9E0 <= cp <= 0xA9FF) or (0xAA60 <= cp <= 0xAA7F)


def ui_characters(res):
    chars = set(chr(c) for c in range(0x20, 0x7F)) | set(EXTRA)
    for f in sorted(res.glob("values*/strings.xml")):
        root = ET.parse(f).getroot()
        is_my = f.parent.name == "values-my"
        for el in list(root.iter("string")) + list(root.iter("item")):
            text = "".join(el.itertext())
            text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m[1], 16)), text)
            el_chars = set(text.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n"))
            if is_my:
                # song_serif.otf is a Noto Serif CJK SC subset with zero Myanmar glyphs; Burmese falls back to system font.
                el_chars = {c for c in el_chars if not is_myanmar_script(c)}
            chars |= el_chars
    return {c for c in chars if not c.isspace() or c == " "}


def missing_glyphs(font, chars):
    cmap = font.getBestCmap()
    return sorted(c for c in chars if ord(c) not in cmap and not c.isspace())


def make_serif_subset(face_spec, res):
    font = load_face(face_spec)
    chars = ui_characters(res)
    missing = missing_glyphs(font, chars)
    if missing:
        sys.exit(f"the serif font has no glyph for: {''.join(missing)!r}")
    opts = subset.Options()
    opts.name_IDs = ["*"]           # keep the copyright and license records
    opts.name_languages = ["*"]
    opts.layout_features = ["kern", "liga", "palt", "vpal", "locl"]
    opts.hinting = False
    sub = subset.Subsetter(opts)
    sub.populate(unicodes=[ord(c) for c in chars])
    sub.subset(font)
    font.recalcTimestamp = False    # reproducible output
    out = res / "font" / "song_serif.otf"
    out.parent.mkdir(exist_ok=True)
    font.save(out)
    print(f"{out}: {len(chars)} characters, {out.stat().st_size // 1024} KB")


def check_font(res):
    font = TTFont(res / "font" / "song_serif.otf")
    missing = missing_glyphs(font, ui_characters(res))
    if missing:
        sys.exit(f"res/font/song_serif.otf lacks {''.join(missing)!r}: rerun tools/brand/make_brand.py with --serif")
    print("song_serif.otf covers every character of the UI strings")


# ---------------------------------------------------------------------------------------------
# the mark

def unit(v):
    n = math.hypot(*v)
    return (v[0] / n, v[1] / n)


def rounded_polygon(pts, radii):
    """Convex polygon (clockwise, y down) whose corners are circular arcs of the given radii."""
    corners = []
    for i, cur in enumerate(pts):
        prev, nxt = pts[i - 1], pts[(i + 1) % len(pts)]
        u1 = unit((prev[0] - cur[0], prev[1] - cur[1]))
        u2 = unit((nxt[0] - cur[0], nxt[1] - cur[1]))
        theta = math.acos(max(-1.0, min(1.0, u1[0] * u2[0] + u1[1] * u2[1])))
        r = radii[i]
        d = r / math.tan(theta / 2)
        k = 4 / 3 * math.tan((math.pi - theta) / 4) * r
        a = (cur[0] + u1[0] * d, cur[1] + u1[1] * d)
        b = (cur[0] + u2[0] * d, cur[1] + u2[1] * d)
        corners.append((a, (a[0] - u1[0] * k, a[1] - u1[1] * k), (b[0] - u2[0] * k, b[1] - u2[1] * k), b))
    p = pathops.Path()
    pen = p.getPen()
    pen.moveTo(corners[0][0])
    for i, (a, c1, c2, b) in enumerate(corners):
        if i:
            pen.lineTo(a)
        pen.curveTo(c1, c2, b)
    pen.closePath()
    return p


def copy(path):
    out = pathops.Path()
    path.draw(out.getPen())
    return out


def stroked(path, width, cap=pathops.LineCap.ROUND_CAP):
    out = copy(path)
    out.stroke(width, cap, pathops.LineJoin.ROUND_JOIN, 4)
    out.convertConicsToQuads()      # round caps and joins come out as conics, which boolean ops reject
    return out


def union(*paths):
    out = paths[0]
    for p in paths[1:]:
        out = pathops.op(out, p, pathops.PathOp.UNION)
    return out


def minus(a, b):
    return pathops.op(a, b, pathops.PathOp.DIFFERENCE)


def glyph(font, char, height, centre):
    """The glyph's outline scaled to [height] and centred on [centre] (y down)."""
    gs = font.getGlyphSet()
    g = gs[font.getBestCmap()[ord(char)]]
    bp = BoundsPen(gs)
    g.draw(bp)
    x0, y0, x1, y1 = bp.bounds
    s = height / (y1 - y0)
    out = pathops.Path()
    g.draw(TransformPen(out.getPen(), (s, 0, 0, -s, centre[0] - s * (x0 + x1) / 2, centre[1] + s * (y0 + y1) / 2)))
    return pathops.simplify(out)


def cubic(p, t):
    """Point and unit tangent of the cubic Bezier p at t."""
    u = 1 - t
    pt = tuple(u**3 * p[0][i] + 3 * u * u * t * p[1][i] + 3 * u * t * t * p[2][i] + t**3 * p[3][i] for i in (0, 1))
    d = tuple(3 * u * u * (p[1][i] - p[0][i]) + 6 * u * t * (p[2][i] - p[1][i]) + 3 * t * t * (p[3][i] - p[2][i])
              for i in (0, 1))
    return pt, unit(d)


def polygon(pts):
    p = pathops.Path()
    pen = p.getPen()
    pen.moveTo(pts[0])
    for q in pts[1:]:
        pen.lineTo(q)
    pen.closePath()
    return p


def arrow():
    """A brush-like arrow rising out of the fold: a pointed tail swelling into the shaft, then the head."""
    curve, n = ARROW, 48
    left, right = [], []
    for i in range(n + 1):
        t = i / n
        (x, y), (dx, dy) = cubic(curve, t)
        w = ARROW_SHAFT / 2 * t ** 0.55
        left.append((x - dy * w, y + dx * w))
        right.append((x + dy * w, y - dx * w))
    shaft = polygon(left + right[::-1])
    e, (dx, dy) = cubic(curve, 1.0)
    half, length = ARROW_HEAD
    base = (e[0] - dx * 0.6, e[1] - dy * 0.6)
    head = polygon([(base[0] - dy * half, base[1] + dx * half), (e[0] + dx * length, e[1] + dy * length),
                    (base[0] + dy * half, base[1] - dx * half)])
    return pathops.simplify(union(shaft, head))


# Two pages leaning apart like an open book: the source language on the first, the target language on the
# second, which lies on top; the arrow rises out of the fold towards the second. Design units, y down; the
# shapes are centred in a 100 x 100 box afterwards.
FIRST_PAGE = ((9, 28), (50, 22), (58, 87), (17, 68))
SECOND_PAGE = ((59, 27), (100, 34), (92, 70), (51, 88))
PAGE_RADII = (8, 8, 6, 8)
FOLD_GAP = 1.4
ARROW = ((46.5, 80.0), (45.0, 67.5), (49.0, 59.5), (57.0, 57.0))    # centre line of the shaft
ARROW_SHAFT = 5.6
ARROW_HEAD = (7.0, 9.0)                                             # half width, length
GLYPHS = (("\u6587", 26.0, (31.5, 47.5)), ("A", 23.5, (77.0, 53.0)))   # wen ("writing") and A


def mark_shapes(font):
    first = rounded_polygon(FIRST_PAGE, PAGE_RADII)
    second = rounded_polygon(SECOND_PAGE, (PAGE_RADII[1], PAGE_RADII[0], PAGE_RADII[3], PAGE_RADII[2]))
    first = minus(first, union(second, stroked(second, 2 * FOLD_GAP)))
    pages = union(first, second)
    marks = union(*(glyph(font, c, h, xy) for c, h, xy in GLYPHS), arrow())
    # centre everything in the 100 x 100 box
    x0, y0, x1, y1 = pages.bounds
    dx, dy = VIEWPORT / 2 - (x0 + x1) / 2, VIEWPORT / 2 - (y0 + y1) / 2
    first, second, marks = (moved(p, dx, dy) for p in (first, second, marks))
    return first, second, marks, minus(union(first, second), marks)


def moved(path, dx, dy):
    out = pathops.Path()
    path.draw(TransformPen(out.getPen(), (1, 0, 0, 1, dx, dy)))
    return out


def launcher_scale(shapes):
    """Scale that keeps the farthest point of the mark inside the adaptive icon's 66 dp safe circle."""
    c = VIEWPORT / 2
    rec = RecordingPen()
    union(shapes[0], shapes[1]).draw(rec)
    far, last = 0.0, None
    for op, pts in rec.value:
        if op == "curveTo":
            pts = [cubic((last, *pts), i / 16)[0] for i in range(17)]
        far = max([far] + [math.hypot(x - c, y - c) for x, y in pts])
        last = pts[-1] if pts else last
    return SAFE_RADIUS / far


def fmt(v):
    return f"{v:.3f}".rstrip("0").rstrip(".")


def svg_path(path):
    pen = SVGPathPen(None, ntos=fmt)
    path.draw(pen)
    return pen.getCommands()


HEAD = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/brand/make_brand.py, do not edit. -->\n'


def vector(width_dp, viewport, body):
    return (HEAD + '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{width_dp}dp" android:height="{width_dp}dp"\n'
            f'    android:viewportWidth="{fmt(viewport)}" android:viewportHeight="{fmt(viewport)}">\n{body}</vector>\n')


def colour_paths(shapes, variant, indent):
    first, second, marks, _ = shapes
    c1, c2 = VARIANTS[variant][:2]
    return "".join(f'{indent}<path android:fillColor="{colour}" android:pathData="{svg_path(p)}" />\n'
                   for colour, p in ((c1, first), (c2, second), (GLYPH_COLOUR, marks)))


def write_mark(font, variant, res):
    shapes = mark_shapes(font)
    s = launcher_scale(shapes)
    t = 54 - s * VIEWPORT / 2
    group = (f'    <group android:scaleX="{fmt(s)}" android:scaleY="{fmt(s)}"\n'
             f'        android:translateX="{fmt(t)}" android:translateY="{fmt(t)}">\n')
    d = res / "drawable"
    d.mkdir(exist_ok=True)
    (d / "ic_mark.xml").write_text(vector(48, VIEWPORT, colour_paths(shapes, variant, "    ")), encoding="utf-8")
    (d / "ic_launcher_foreground.xml").write_text(
        vector(108, 108, group + colour_paths(shapes, variant, "        ") + "    </group>\n"), encoding="utf-8")
    (d / "ic_launcher_monochrome.xml").write_text(
        vector(108, 108, group + f'        <path android:fillColor="#FF000000"\n'
                                 f'            android:pathData="{svg_path(shapes[3])}" />\n    </group>\n'),
        encoding="utf-8")
    print(f"mark variant {variant}: {d}/ic_mark.xml, ic_launcher_foreground.xml, ic_launcher_monochrome.xml")


def preview(font, out):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.patches import Circle, PathPatch
    from matplotlib.path import Path as MPath

    def to_mpl(path, scale=1.0, offset=0.0):
        rec = RecordingPen()
        path.draw(rec)
        verts, codes, start = [], [], None
        for op, pts in rec.value:
            pts = [(x * scale + offset, y * scale + offset) for x, y in pts]
            if op == "moveTo":
                start = pts[0]
                verts.append(pts[0])
                codes.append(MPath.MOVETO)
            elif op == "lineTo":
                verts.append(pts[0])
                codes.append(MPath.LINETO)
            elif op == "curveTo":
                for seg in decomposeSuperBezierSegment(pts):
                    verts += list(seg)
                    codes += [MPath.CURVE4] * 3
            elif op == "qCurveTo":
                for seg in decomposeQuadraticSegment(pts):
                    verts += list(seg)
                    codes += [MPath.CURVE3] * 2
            elif op == "closePath":
                verts.append(start)
                codes.append(MPath.CLOSEPOLY)
        return MPath(verts, codes)

    shapes = mark_shapes(font)
    s = launcher_scale(shapes)
    t = 54 - s * VIEWPORT / 2
    columns = ((PAPER, "launcher"), (INK_GROUND, "in app, dark"), ("#3B3B3B", "themed icon"))
    fig, axes = plt.subplots(len(VARIANTS), 3, figsize=(9, 3 * len(VARIANTS)), dpi=150, squeeze=False)
    for row, variant in zip(axes, VARIANTS):
        c1, c2, name = VARIANTS[variant]
        for ax, (bg, title) in zip(row, columns):
            ax.set_facecolor(bg)
            k, o = (s, t) if title != "in app, dark" else (108 / VIEWPORT * 0.9, 108 * 0.05)
            if title == "themed icon":
                ax.add_patch(PathPatch(to_mpl(shapes[3], k, o), facecolor="#E8E8E8", lw=0))
            else:
                for colour, p in ((c1, shapes[0]), (c2, shapes[1]), (GLYPH_COLOUR, shapes[2])):
                    ax.add_patch(PathPatch(to_mpl(p, k, o), facecolor=colour, lw=0))
            if title != "in app, dark":
                ax.add_patch(Circle((54, 54), SAFE_RADIUS, fill=False, ec="#999999", lw=0.6, ls="--"))
            ax.set_xlim(0, 108)
            ax.set_ylim(108, 0)
            ax.set_aspect("equal")
            ax.set_xticks([])
            ax.set_yticks([])
            ax.set_title(f"{variant}: {name} - {title}", fontsize=7)
    fig.savefig(out, bbox_inches="tight", facecolor="white")
    print(f"preview: {out}")


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--res", required=True, type=Path, help="the app's res directory")
    p.add_argument("--serif", help="Noto Serif CJK SC Regular, as path.otf or path.ttc#index (Debian: "
                                   "/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc#2)")
    p.add_argument("--bold", help="Noto Serif CJK SC Bold for the letters of the logo (Debian: "
                                  "/usr/share/fonts/opentype/noto/NotoSerifCJK-Bold.ttc#2)")
    p.add_argument("--variant", choices=sorted(VARIANTS))
    p.add_argument("--mark-only", action="store_true", help="only regenerate the logo drawables")
    p.add_argument("--font-only", action="store_true", help="only regenerate the serif font subset")
    p.add_argument("--check", action="store_true", help="only check that the font covers the UI strings")
    p.add_argument("--preview", help="render every logo variant to this PNG")
    a = p.parse_args(argv)
    if a.font_only:
        incompatible = any((a.check, a.bold is not None, a.mark_only, a.preview is not None, a.variant is not None))
        if incompatible:
            p.error("--font-only cannot be combined with --check, --bold, --mark-only, --preview, or --variant")
        if not a.serif:
            p.error("--font-only requires --serif <regular-font>")
        make_serif_subset(a.serif, a.res)
        return
    if a.check:
        check_font(a.res)
        return
    if not a.bold:
        sys.exit("--bold is required to draw the logo")
    if not a.mark_only:
        if not a.serif:
            sys.exit("--serif is required to rebuild the font subset (or pass --mark-only)")
        make_serif_subset(a.serif, a.res)
    bold = load_face(a.bold)
    write_mark(bold, a.variant or DEFAULT_VARIANT, a.res)
    if a.preview:
        preview(bold, a.preview)


if __name__ == "__main__":
    main()
