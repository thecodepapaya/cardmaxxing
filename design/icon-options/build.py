"""Generates the six CardMaxxing icon concepts (SVG layers) and the presentation boards.

Run from anywhere:  python3 design/icon-options/build.py
Needs Google Chrome (headless) for the PNG renders. Fonts: Manrope from app/app/src/main/res/font (embedded as base64).
Adaptive-icon geometry: 108x108 canvas, visible mask region is the central 72 (18..90), safe zone a 66 circle at 54,54.
"""
import base64, math, os, subprocess, urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
FONT_DIR = os.path.join(ROOT, "app", "app", "src", "main", "res", "font")
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

# Palette (docs/specs/ui-design.md section 2, dark)
CANVAS = "#060708"
INK = "#F3F4F6"
MUTED = "#A3A6AE"
OUTLINE = "#5E616A"
S4 = "#4A4D55"
GREY = "#8B8E96"
IRIS = "#A39DFF"
IRIS_DEEP = "#120D5C"
MONO = "#FFFFFF"

K = 0.5523


def f(v):
    return ("%.2f" % v).rstrip("0").rstrip(".")


def rpoly(pts, r):
    """Closed polygon with rounded corners (cubic approximation; works for convex and concave corners).
    r: number or per-vertex list."""
    n = len(pts)
    rs = r if isinstance(r, (list, tuple)) else [r] * n
    segs = []
    for i in range(n):
        p0, v, p1 = pts[i - 1], pts[i], pts[(i + 1) % n]
        din = (v[0] - p0[0], v[1] - p0[1]); lin = math.hypot(*din); uin = (din[0] / lin, din[1] / lin)
        dout = (p1[0] - v[0], p1[1] - v[1]); lout = math.hypot(*dout); uout = (dout[0] / lout, dout[1] / lout)
        rr = min(rs[i], lin / 2, lout / 2)
        a = (v[0] - uin[0] * rr, v[1] - uin[1] * rr)
        b = (v[0] + uout[0] * rr, v[1] + uout[1] * rr)
        c1 = (a[0] + uin[0] * rr * K, a[1] + uin[1] * rr * K)
        c2 = (b[0] - uout[0] * rr * K, b[1] - uout[1] * rr * K)
        segs.append((a, c1, c2, b))
    d = "M%s,%s" % (f(segs[0][3][0]), f(segs[0][3][1]))
    for i in list(range(1, n)) + [0]:
        a, c1, c2, b = segs[i]
        d += " L%s,%s C%s,%s %s,%s %s,%s" % tuple(map(f, (a[0], a[1], c1[0], c1[1], c2[0], c2[1], b[0], b[1])))
    return d + " Z"


def rrect(x, y, w, h, r):
    return rpoly([(x, y), (x + w, y), (x + w, y + h), (x, y + h)], r)


def path(d, fill):
    return '<path d="%s" fill="%s"/>' % (d, fill)


def stroke(d, color, w, cap="round", join="round"):
    return '<path d="%s" fill="none" stroke="%s" stroke-width="%s" stroke-linecap="%s" stroke-linejoin="%s"/>' % (
        d, color, f(w), cap, join)


def poly(pts):
    return "M" + " L".join("%s,%s" % (f(x), f(y)) for x, y in pts)


# ---------------------------------------------------------------- backgrounds
BG_DARK = ('<defs><linearGradient id="bg" x1="54" y1="0" x2="54" y2="108" gradientUnits="userSpaceOnUse">'
           '<stop offset="0" stop-color="#1A1B21"/><stop offset="1" stop-color="#07080A"/></linearGradient></defs>'
           '<rect width="108" height="108" fill="url(#bg)"/>')
BG_IRIS = ('<defs><linearGradient id="bg" x1="54" y1="0" x2="54" y2="108" gradientUnits="userSpaceOnUse">'
           '<stop offset="0" stop-color="#B3AEFF"/><stop offset="1" stop-color="#8F88F5"/></linearGradient></defs>'
           '<rect width="108" height="108" fill="url(#bg)"/>')


# ---------------------------------------------------------------- concepts
# Each concept: fg(c) where c maps role -> colour (mono maps every role to one colour); bbox of the mark for lockups.

def c1_fg(c):
    """Step Stack: three cards rising up and to the right, the top one lit."""
    w, h, r, dx, dy, g = 31, 19.5, 4, 8.5, -8.8, 3.4
    bw, bh = w + 2 * dx, h - 2 * dy
    x1, y1 = 54 - bw / 2, 54 + bh / 2 - h
    out = []
    cols = [c["low"], c["mid"], c["hi"]]
    for i in range(3):
        x, y = x1 + i * dx, y1 + i * dy
        if i == 2:
            out.append(path(rrect(x, y, w, h, r), cols[i]))
        else:
            cy = y + dy + h + g  # bottom of the gap under the card above
            cx = x + dx - g
            pts = [(x, y), (cx, y), (cx, cy), (x + w, cy), (x + w, y + h), (x, y + h)]
            out.append(path(rpoly(pts, [r, 1.6, 3.2, 1.6, r, r]), cols[i]))
    return "".join(out)


def c2_fg(c):
    """Maxed M: a monogram M whose last stroke shoots up-right as an arrow."""
    sw = 8.6
    m = poly([(33, 75), (33, 39), (52, 60), (75.5, 36.5)])
    head = poly([(62.5, 35.5), (76.5, 35.5), (76.5, 49.5)])
    stem = poly([(72, 52), (72, 75)])
    return stroke(m, c["ink"], sw) + stroke(stem, c["ink"], sw) + stroke(head, c["hi"], sw) + \
        stroke(poly([(61, 51), (75.5, 36.5)]), c["hi"], sw)


def c3_fg(c):
    """Card M: a solid card with a bold M cut clean through it."""
    card = rrect(26.5, 36.5, 55, 35, 6.5)
    t, w, hgt = 6.2, 30, 20
    x0, x1, y0 = 54 - w / 2, 54 + w / 2, 54 - hgt / 2
    y1 = y0 + hgt
    dv = 10.6   # depth of the middle vertex below the top
    din = t / math.cos(math.atan2(dv, w / 2 - t)) # vertical thickness of the diagonals
    m = [(x0, y1), (x0, y0), (x0 + t, y0), (54, y0 + dv), (x1 - t, y0), (x1, y0), (x1, y1), (x1 - t, y1),
         (x1 - t, y0 + din), (54, y0 + dv + din), (x0 + t, y0 + din), (x0 + t, y1)]
    m = list(reversed(m))
    d = card + " " + rpoly(m, [0.8] * 12)
    return '<path d="%s" fill="%s" fill-rule="evenodd"/>' % (d, c["hi"])


def c4_fg(c):
    """Slant Meter: four italic level bars, the last one maxed out."""
    bw, gap, sk = 7.4, 4.2, math.tan(math.radians(13))
    hs = [13, 21.5, 30, 41]
    total = 4 * bw + 3 * gap + hs[-1] * sk
    x = 54 - total / 2 - 0.8
    base = 54 + hs[-1] / 2
    cols = [c["low"], c["mid"], c["ink"], c["hi"]]
    out = []
    for hgt, col in zip(hs, cols):
        o = hgt * sk
        pts = [(x + o, base - hgt), (x + o + bw, base - hgt), (x + bw, base), (x, base)]
        out.append(path(rpoly(pts, 2.2), col))
        x += bw + gap
    return "".join(out)


def c5_fg(c):
    """Rank: three stacked chevrons, levelling up."""
    sw, half, rise, step = 7.6, 17, 11, 11.5
    top = 54 - (rise + 2 * step) / 2 - 0.5
    out = []
    cols = [c["hi"], c["mid"], c["low"]]
    for i, col in enumerate(cols):
        y = top + i * step
        out.append(stroke(poly([(54 - half, y + rise), (54, y), (54 + half, y + rise)]), col, sw))
    return "".join(out)


def c6_fg(c):
    """Lift: a solid card whose top-right corner lifts off as an arrow tip."""
    x0, y0, x1, y1, cut = 26, 40.5, 77, 73.5, 21
    off = 5.2
    card = rpoly([(x0, y0), (x1 - cut, y0), (x1, y0 + cut), (x1, y1), (x0, y1)], [5, 2, 2, 5, 5])
    # a chip cut-out so the slab reads as a card, not a folder
    chip = list(reversed([(x0 + 7, y0 + 9.5), (x0 + 18, y0 + 9.5), (x0 + 18, y0 + 17.5), (x0 + 7, y0 + 17.5)]))
    card += " " + rpoly(chip, 2)
    # the corner triangle, shrunk slightly along the cut so the gap reads, then lifted up-right
    s = 1.6
    tri = [(x1 - cut + s + off, y0 - off), (x1 + off, y0 - off), (x1 + off, y0 + cut - s - off)]
    return ('<path d="%s" fill="%s" fill-rule="evenodd"/>' % (card, c["ink"])) + path(rpoly(tri, [1.6, 3, 1.6]), c["hi"])


CONCEPTS = [
    dict(n=1, name="Step Stack", fg=c1_fg, bg=BG_DARK,
         cols=dict(low=S4, mid=GREY, hi=IRIS, ink=INK),
         bbox=(19, 17.5, 70, 73),
         idea="Three cards stacked like a staircase, rising up and to the right; the top card is lit.",
         why=("Says 'cards' and 'climbing' in one shape: your wallet, levelled up. The lit top card is the one "
              "accent, matching the app's monochrome-plus-iris rule.")),
    dict(n=2, name="Maxed M", fg=c2_fg, bg=BG_DARK,
         cols=dict(ink=INK, hi=IRIS, low=S4, mid=OUTLINE),
         bbox=(28, 31, 81, 80),
         idea="A bold monogram M whose last stroke breaks out as an up-right arrow.",
         why=("A letter mark owns the name; the arrow turns the M into 'max'. Strokes are round-capped to feel "
              "friendly rather than corporate.")),
    dict(n=3, name="Card M", fg=c3_fg, bg=BG_DARK,
         cols=dict(ink=INK, hi=IRIS, low=S4, mid=OUTLINE),
         bbox=(26.5, 36.5, 81.5, 71.5), lock_scale=0.8,
         idea="A solid iris card with a bold M cut clean through it.",
         why=("The most literal brand mark: it is a card, and it is yours (M for Maxxing). One shape, one colour, "
              "so it is the calmest on a home screen and the easiest to turn into a VectorDrawable.")),
    dict(n=4, name="Slant Meter", fg=c4_fg, bg=BG_DARK,
         cols=dict(low=S4, mid=GREY, ink=INK, hi=IRIS),
         bbox=(28, 33, 80, 75),
         idea="A level meter at max: four italic bars stepping up, the last one lit.",
         why=("'Maxxing' as a meter pinned at full. The italic slant adds speed and keeps it from reading as "
              "a phone signal icon.")),
    dict(n=5, name="Rank", fg=c5_fg, bg=BG_IRIS,
         cols=dict(hi=IRIS_DEEP, mid="#3A3399", low="#5F58C9", ink=IRIS_DEEP),
         lock_cols=dict(hi=IRIS, mid="#7A73E6", low="#4E47B0", ink=IRIS),
         bbox=(33, 33, 75, 76),
         idea="Three stacked chevrons, like rank stripes: levelling up your benefits tier.",
         why=("The plainest, most legible shape of the six, so it reads at any size. The iris tile makes it "
              "pop on a busy home screen, and the app inside stays dark.")),
    dict(n=6, name="Lift", fg=c6_fg, bg=BG_DARK,
         cols=dict(ink=INK, hi=IRIS, low=S4, mid=OUTLINE),
         bbox=(26, 35.3, 82.2, 73.5), lock_scale=0.82,
         idea="A solid card whose top-right corner has lifted off to become an arrow tip.",
         why=("One move, no extra parts: the card itself points up-right. Reads as a card at 24 px and "
              "carries the 'more out of your card' idea without a chart.")),
]


SCALE = 0.88  # marks are drawn in a ~48 dp box; this sets the final optical size (VectorDrawable: group scale, pivot 54)


def FG(cn, cols=None):
    cols = cols or cn["cols"]
    s = cn.get("scale", SCALE)
    return '<g transform="translate(54 54) scale(%s) translate(-54 -54)">%s</g>' % (f(s), cn["fg"](cols))


def svg(inner, vb="0 0 108 108", size=108):
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="%s" height="%s" viewBox="%s">%s</svg>'
            % (size, size, vb, inner))


def mono_cols(cols):
    return {k: MONO for k in cols}


def write_layers(cn):
    d = os.path.join(HERE, "concept-%d" % cn["n"])
    os.makedirs(d, exist_ok=True)
    fg = FG(cn)
    files = {
        "foreground.svg": svg(fg),
        "background.svg": svg(cn["bg"]),
        "monochrome.svg": svg(FG(cn, mono_cols(cn["cols"]))),
        "full.svg": svg(cn["bg"] + fg),
    }
    for name, s in files.items():
        with open(os.path.join(d, name), "w") as fh:
            fh.write(s + "\n")
    with open(os.path.join(d, "rationale.txt"), "w") as fh:
        fh.write("%d. %s: %s\n%s\n" % (cn["n"], cn["name"], cn["idea"], cn["why"]))
    x0, y0, x1, y1 = cn["bbox"]
    with open(os.path.join(d, "lockup.svg"), "w") as fh:
        h = y1 - y0
        fg = cn["fg"](cn.get("lock_cols", cn["cols"]))
        fh.write('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %s %s">' % (f(h * 7.6), f(h * 1.4)) +
                 '<rect width="100%%" height="100%%" fill="%s"/>' % CANVAS +
                 '<g transform="translate(%s %s)">%s</g>' % (f(h * 0.2 - x0), f(h * 0.2 - y0), fg) +
                 '<text x="%s" y="%s" font-family="Manrope, Avenir Next, Helvetica Neue, sans-serif" font-weight="800" '
                 'font-size="%s" letter-spacing="-0.5" fill="%s">CardMaxxing</text></svg>\n'
                 % (f(h * 0.2 + (x1 - x0) + h * 0.32), f(h * 0.2 + h * 0.76), f(h * 0.72), INK))
    return d


# ---------------------------------------------------------------- masks (in 108 space, region 18..90)
def squircle(n=4.2, steps=96):
    pts = []
    for i in range(steps):
        t = 2 * math.pi * i / steps
        ct, st = math.cos(t), math.sin(t)
        x = 54 + 36 * math.copysign(abs(ct) ** (2 / n), ct)
        y = 54 + 36 * math.copysign(abs(st) ** (2 / n), st)
        pts.append((x, y))
    return poly(pts) + " Z"


MASKS = {
    "circle": "M54,18 A36,36 0 1 1 53.99,18 Z",
    "squircle": squircle(),
    "rounded": rrect(18, 18, 72, 72, 15),
}


def masked(cn, mask, fg=None, bg=None):
    fg = fg if fg is not None else FG(cn)
    bg = bg if bg is not None else cn["bg"]
    inner = ('<defs><clipPath id="m"><path d="%s"/></clipPath></defs><g clip-path="url(#m)">%s%s</g>'
             % (MASKS[mask], bg, fg))
    return svg(inner, "18 18 72 72", 72)


def themed(cn, bgc, fgc):
    fg = FG(cn, {k: fgc for k in cn["cols"]})
    return masked(cn, "circle", fg, '<rect width="108" height="108" fill="%s"/>' % bgc)


def uri(s):
    return "data:image/svg+xml;charset=utf-8," + urllib.parse.quote(s)


def mark_only(cn):
    x0, y0, x1, y1 = cn["bbox"]
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="%s %s %s %s">%s</svg>'
            % (f(x0), f(y0), f(x1 - x0), f(y1 - y0), cn["fg"](cn.get("lock_cols", cn["cols"]))))


# ---------------------------------------------------------------- HTML
def font_css():
    css = ""
    for fn, w in (("manrope_bold.ttf", 700), ("manrope_extrabold.ttf", 800), ("manrope_semibold.ttf", 600)):
        with open(os.path.join(FONT_DIR, fn), "rb") as fh:
            b = base64.b64encode(fh.read()).decode()
        css += "@font-face{font-family:Manrope;font-weight:%d;src:url(data:font/ttf;base64,%s) format('truetype');}" % (w, b)
    for fn, w in (("inter_regular.ttf", 400), ("inter_medium.ttf", 500)):
        with open(os.path.join(FONT_DIR, fn), "rb") as fh:
            b = base64.b64encode(fh.read()).decode()
        css += "@font-face{font-family:Inter;font-weight:%d;src:url(data:font/ttf;base64,%s) format('truetype');}" % (w, b)
    return css


BASE_CSS = """
*{box-sizing:border-box;margin:0;padding:0}
body{background:#060708;color:#F3F4F6;font-family:Inter,sans-serif;-webkit-font-smoothing:antialiased}
.cap{font:500 15px Inter;color:#878A93;margin-top:10px;text-align:center;letter-spacing:.01em}
.wall{background:radial-gradient(120% 90% at 20% 10%,#5B7A8C 0%,#2F4757 45%,#1C2A35 100%)}
.wall-light{background:radial-gradient(120% 90% at 20% 10%,#E7EEF2 0%,#C9D6DE 50%,#AFC0CB 100%)}
canvas.px{image-rendering:pixelated}
.lock{display:flex;align-items:center}
.lock span{font-family:Manrope;font-weight:800;color:#F3F4F6;letter-spacing:-0.025em;white-space:nowrap}
"""

PIX_JS = """
<script>
document.querySelectorAll('canvas[data-src]').forEach(cv=>{
  const s=+cv.dataset.size, k=+cv.dataset.zoom||1; cv.width=s; cv.height=s;
  cv.style.width=(s*k)+'px'; cv.style.height=(s*k)+'px';
  const im=new Image(); im.onload=()=>{cv.getContext('2d').drawImage(im,0,0,s,s)}; im.src=cv.dataset.src;
});
</script>
"""


def pix(src, size, zoom=1):
    return '<canvas class="px" data-src="%s" data-size="%d" data-zoom="%d"></canvas>' % (src, size, zoom)


def lockup_html(cn, height):
    x0, y0, x1, y1 = cn["bbox"]
    th = height
    height = round(height * cn.get("lock_scale", 1))
    mw = height * (x1 - x0) / (y1 - y0)
    return ('<div class="lock"><img src="%s" style="height:%dpx;width:%dpx"><span style="font-size:%dpx;margin-left:%dpx">'
            'CardMaxxing</span></div>' % (uri(mark_only(cn)), height, round(mw), round(th * 0.74), round(th * 0.36)))


def cell(inner, cap, w):
    return '<div style="width:%dpx;display:flex;flex-direction:column;align-items:center">%s<div class="cap">%s</div></div>' % (w, inner, cap)


def sheet_html():
    rows = ""
    for cn in CONCEPTS:
        circ = uri(masked(cn, "circle"))
        sq = uri(masked(cn, "squircle"))
        rr = uri(masked(cn, "rounded"))
        th = uri(themed(cn, "#D3E3EC", "#1E3A4A"))
        smalls = (
            '<div style="display:flex;align-items:flex-end;gap:22px">'
            '<div style="display:flex;flex-direction:column;align-items:center;gap:8px">%s<div class="cap" style="margin:0">48</div></div>'
            '<div style="display:flex;flex-direction:column;align-items:center;gap:8px">%s<div class="cap" style="margin:0">24</div></div>'
            '<div style="display:flex;flex-direction:column;align-items:center;gap:8px">%s<div class="cap" style="margin:0">48 @2x</div></div>'
            '<div style="display:flex;flex-direction:column;align-items:center;gap:8px">%s<div class="cap" style="margin:0">24 @2x</div></div>'
            '</div>' % (pix(circ, 48), pix(circ, 24), pix(circ, 48, 2), pix(circ, 24, 2)))
        mono = ('<div class="wall-light" style="width:180px;height:180px;border-radius:28px;display:flex;align-items:center;'
                'justify-content:center"><img src="%s" width="112" height="112"></div>' % th)
        rows += (
            '<div style="display:flex;align-items:center;gap:36px;padding:34px 60px;border-top:1px solid #1D1E23">'
            '<div style="width:230px"><div style="font:800 64px Manrope;color:#A39DFF;letter-spacing:-0.03em">%d</div>'
            '<div style="font:700 30px Manrope;letter-spacing:-0.02em;margin-top:2px">%s</div>'
            '<div style="font:400 15px Inter;color:#A3A6AE;margin-top:8px;line-height:1.4">%s</div></div>'
            '%s%s%s%s%s%s</div>' % (
                cn["n"], cn["name"], cn["idea"],
                cell('<img src="%s" width="180" height="180">' % circ, "circle", 190),
                cell('<img src="%s" width="180" height="180">' % sq, "squircle", 190),
                cell('<img src="%s" width="180" height="180">' % rr, "rounded square", 190),
                cell(mono, "themed (monochrome)", 200),
                cell(smalls, "true size and 2x zoom, pixel-exact", 330),
                cell('<div style="height:180px;display:flex;flex-direction:column;justify-content:center;gap:34px">%s%s</div>'
                     % (lockup_html(cn, 64), lockup_html(cn, 26)), "wordmark lockup", 640)))
    return ('<!doctype html><html><head><meta charset="utf-8"><style>%s%s</style></head><body style="width:2400px">'
            '<div style="padding:52px 60px 40px"><div style="font:800 54px Manrope;letter-spacing:-0.03em">CardMaxxing &middot; icon options</div>'
            '<div style="font:400 20px Inter;color:#A3A6AE;margin-top:10px">Six concepts. Adaptive icon (108 dp canvas, 66 dp safe zone), '
            'shown under three launcher masks, as an Android 13+ themed icon, at true launcher sizes, and as an in-app lockup in Manrope ExtraBold.</div></div>'
            '%s%s</body></html>' % (font_css(), BASE_CSS, rows, PIX_JS))


PLACEHOLDERS = [("#E8EAED", "#5F6368"), ("#FCE8E6", "#C5221F"), ("#E6F4EA", "#137333"), ("#FEF7E0", "#B06000")]


def placeholder(bg, fg, kind):
    shapes = {
        0: '<circle cx="54" cy="54" r="15" fill="none" stroke="%s" stroke-width="7"/>' % fg,
        1: '<rect x="38" y="38" width="32" height="32" rx="7" fill="%s"/>' % fg,
        2: '<path d="M36,68 L54,36 L72,68 Z" fill="%s" stroke="%s" stroke-width="4" stroke-linejoin="round"/>' % (fg, fg),
        3: '<path d="M38,44 H70 M38,54 H70 M38,64 H60" stroke="%s" stroke-width="6" stroke-linecap="round"/>' % fg,
    }
    inner = ('<defs><clipPath id="m"><path d="%s"/></clipPath></defs><g clip-path="url(#m)"><rect width="108" height="108" fill="%s"/>%s</g>'
             % (MASKS["circle"], bg, shapes[kind]))
    return uri(svg(inner, "18 18 72 72", 72))


def home_row(cn, dark=True):
    names = ["Clock", "Photos", "Maps", "Notes"]
    icons = [(placeholder(b, fg, i), names[i]) for i, (b, fg) in enumerate(PLACEHOLDERS)]
    icons.insert(2, (uri(masked(cn, "circle")), "CardMaxxing"))
    cells = "".join(
        '<div style="width:96px;display:flex;flex-direction:column;align-items:center;gap:8px"><img src="%s" width="60" height="60">'
        '<div style="font:500 13px Inter;color:%s;text-shadow:0 1px 2px rgba(0,0,0,.4)">%s</div></div>'
        % (src, "#FFFFFF" if dark else "#1F2328", name) for src, name in icons)
    return ('<div class="%s" style="width:560px;padding:30px 20px;border-radius:28px;display:flex;justify-content:space-between">%s</div>'
            % ("wall" if dark else "wall-light", cells))


def themed_row(cn):
    names = ["Clock", "Photos", "Maps", "Notes"]
    th_bg, th_fg = "#D3E3EC", "#1E3A4A"
    icons = [(placeholder(th_bg, th_fg, i), names[i]) for i in range(4)]
    icons.insert(2, (uri(themed(cn, th_bg, th_fg)), "CardMaxxing"))
    cells = "".join(
        '<div style="width:96px;display:flex;flex-direction:column;align-items:center;gap:8px"><img src="%s" width="60" height="60">'
        '<div style="font:500 13px Inter;color:#1F2328">%s</div></div>' % (src, name) for src, name in icons)
    return ('<div class="wall-light" style="width:560px;padding:30px 20px;border-radius:28px;display:flex;justify-content:space-between">%s</div>' % cells)


def board_html(cn):
    full = uri(masked(cn, "squircle"))
    circ = uri(masked(cn, "circle"))
    left = ('<div style="display:flex;flex-direction:column;align-items:center">'
            '<img src="%s" width="512" height="512"><div class="cap">512 px, squircle mask</div></div>' % full)
    masks = "".join(cell('<img src="%s" width="150" height="150">' % uri(masked(cn, m)), m.replace("rounded", "rounded square"), 170)
                    for m in ("circle", "squircle", "rounded"))
    layers = (cell('<img src="%s" width="150" height="150" style="border-radius:8px;outline:1px dashed #3A3C44">'
                   % uri(svg(cn["bg"] + FG(cn) +
                             '<circle cx="54" cy="54" r="33" fill="none" stroke="#FF7A70" stroke-width="0.6" stroke-dasharray="2 2"/>'
                             '<rect x="18" y="18" width="72" height="72" fill="none" stroke="#FFB84D" stroke-width="0.5" stroke-dasharray="2 2"/>')),
                   "108 dp canvas, safe zone", 170) +
              cell('<div style="background:repeating-conic-gradient(#202127 0 25%%,#15161A 0 50%%) 0 0/16px 16px;border-radius:8px">'
                   '<img src="%s" width="150" height="150"></div>' % uri(svg(FG(cn), "18 18 72 72")), "foreground layer", 170) +
              cell('<div style="background:repeating-conic-gradient(#202127 0 25%%,#15161A 0 50%%) 0 0/16px 16px;border-radius:8px">'
                   '<img src="%s" width="150" height="150"></div>' % uri(svg(FG(cn, mono_cols(cn["cols"])), "18 18 72 72")), "monochrome layer", 170))
    smalls = ('<div style="display:flex;align-items:flex-end;gap:26px">%s%s%s%s</div>' % (
        cell(pix(circ, 48), "48", 60), cell(pix(circ, 24), "24", 40),
        cell(pix(circ, 48, 3), "48 @3x", 150), cell(pix(circ, 24, 3), "24 @3x", 80)))
    right = (
        '<div style="display:flex;flex-direction:column;gap:38px">'
        '<div style="display:flex;gap:18px">%s</div>'
        '<div style="display:flex;gap:18px">%s</div>'
        '<div style="display:flex;gap:40px;align-items:flex-end">%s'
        '<div style="display:flex;flex-direction:column;gap:22px;padding-bottom:30px">%s%s</div></div>'
        '</div>' % (masks, layers, smalls, lockup_html(cn, 56), lockup_html(cn, 24)))
    bottom = ('<div style="display:flex;gap:40px;margin-top:44px">%s%s</div>'
              '<div style="display:flex;gap:40px;margin-top:20px"><div class="cap" style="width:560px">dark wallpaper</div>'
              '<div class="cap" style="width:560px">Android 13+ themed icons</div></div>' % (home_row(cn), themed_row(cn)))
    return ('<!doctype html><html><head><meta charset="utf-8"><style>%s%s</style></head><body style="width:1700px;padding:56px 70px">'
            '<div style="display:flex;align-items:baseline;gap:22px;margin-bottom:40px"><div style="font:800 60px Manrope;color:#A39DFF">%d</div>'
            '<div style="font:800 46px Manrope;letter-spacing:-0.03em">%s</div>'
            '<div style="font:400 20px Inter;color:#A3A6AE">%s</div></div>'
            '<div style="display:flex;gap:70px">%s%s</div>%s%s</body></html>'
            % (font_css(), BASE_CSS, cn["n"], cn["name"], cn["idea"], left, right, bottom, PIX_JS))


def shoot(html, png, w, h):
    tmp = png + ".html"
    with open(tmp, "w") as fh:
        fh.write(html)
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
                    "--virtual-time-budget=4000", "--window-size=%d,%d" % (w, h), "--screenshot=%s" % png,
                    "file://" + tmp], check=True, capture_output=True)
    os.remove(tmp)


if __name__ == "__main__":
    import sys
    only = sys.argv[1:]
    for cn in CONCEPTS:
        write_layers(cn)
    if not only or "sheet" in only:
        shoot(sheet_html(), os.path.join(HERE, "options.png"), 2400, 1860)
    for cn in CONCEPTS:
        if not only or str(cn["n"]) in only:
            shoot(board_html(cn), os.path.join(HERE, "concept-%d.png" % cn["n"]), 1700, 1180)
    print("ok")
