"""Builds the Google Play listing images into fastlane/metadata/android/en-US/images/.

Run from anywhere:  python3 design/store/build.py   (see README.md here for what it needs)
"""
import base64, os, subprocess, tempfile
import xml.etree.ElementTree as ET
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
RES = os.path.join(ROOT, "app", "app", "src", "main", "res")
SHOTS = os.path.join(ROOT, "app", "app", "build", "outputs", "roborazzi")
OUT = os.path.join(ROOT, "fastlane", "metadata", "android", "en-US", "images")
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

A = "{http://schemas.android.com/apk/res/android}"
AAPT = "{http://schemas.android.com/aapt}"

# docs/specs/ui-design.md section 2, light canvas, ink and hairline
CANVAS, INK, EDGE = "#F3F3F5", "#0A0B0D", "#E4E4E8"

# Screenshot test image, caption, rows used; in listing order. One phone screen is 1600 rows, shown at 1:1. A smaller
# number stops above a line the fold would slice through; the rest of the frame is the app's background.
SCREENS = [
    ("home_settled_light", "Your spends, bills and benefits in one place", 1600),
    ("spend_populated_light", "See where your money went", 1600),
    ("benefits_first_screen_light", "Know how many lounge visits you have left", 1600),
    ("cards_populated_light", "All your cards, side by side", 1580),
    ("carddetail_credit_light", "What you owe, and when it’s due", 1480),
    ("onboarding_done_light", "Finds your cards from your bank SMS", 1600),
    ("cards_sheet_light", "Pick your card to see its benefits", 1600),
    ("onboarding_intro_privacy_light", "Private: messages are read on your phone", 1600),
]


def vector_svg(name):
    """The body of a VectorDrawable as SVG (the few features the launcher icon uses)."""
    defs, seq = [], [0]

    def walk(node):
        out = ""
        for el in node:
            if el.tag == "group":
                g = lambda k, d: float(el.get(A + k, d))
                px, py = g("pivotX", 0), g("pivotY", 0)
                out += '<g transform="translate(%g %g) scale(%g %g) translate(%g %g)">%s</g>' % (
                    px + g("translateX", 0), py + g("translateY", 0), g("scaleX", 1), g("scaleY", 1), -px, -py, walk(el))
            elif el.tag == "path":
                fill = el.get(A + "fillColor")
                grad = el.find(AAPT + "attr/gradient")
                if grad is not None:
                    seq[0] += 1
                    fill = "url(#g%d)" % seq[0]
                    stops = "".join('<stop offset="%s" stop-color="%s"/>' % (i.get(A + "offset"), i.get(A + "color")) for i in grad)
                    defs.append('<linearGradient id="g%d" gradientUnits="userSpaceOnUse" x1="%s" y1="%s" x2="%s" y2="%s">%s</linearGradient>' % (
                        seq[0], grad.get(A + "startX"), grad.get(A + "startY"), grad.get(A + "endX"), grad.get(A + "endY"), stops))
                out += '<path fill="%s" d="%s"/>' % (fill, el.get(A + "pathData"))
        return out

    body = walk(ET.parse(os.path.join(RES, "drawable", name + ".xml")).getroot())
    return "<defs>%s</defs>%s" % ("".join(defs), body)


def svg(body, box, style):
    return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="%s" style="display:block;%s">%s</svg>' % (box, style, body)


def font(family, weight, name):
    with open(os.path.join(RES, "font", name + ".ttf"), "rb") as fh:
        data = base64.b64encode(fh.read()).decode()
    return "@font-face{font-family:%s;font-weight:%d;src:url(data:font/ttf;base64,%s)}" % (family, weight, data)


def render(body, w, h):
    css = font("Manrope", 800, "manrope_extrabold") + font("Inter", 400, "inter_regular") + "*{margin:0;box-sizing:border-box}"
    with tempfile.TemporaryDirectory() as tmp:
        page, png = os.path.join(tmp, "p.html"), os.path.join(tmp, "p.png")
        with open(page, "w", encoding="utf-8") as fh:
            fh.write('<!doctype html><meta charset="utf-8"><style>%s</style><body style="width:%dpx;height:%dpx;overflow:hidden">%s' % (css, w, h, body))
        subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
                        "--virtual-time-budget=4000", "--window-size=%d,%d" % (w, h), "--screenshot=" + png, "file://" + page],
                       check=True, capture_output=True)
        with Image.open(png) as im:
            assert im.size == (w, h), im.size
            return im.convert("RGB")


def save(im, *path):
    dest = os.path.join(OUT, *path)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    im.save(dest, optimize=True)
    print(os.path.relpath(dest, ROOT), im.size, im.mode, os.path.getsize(dest))


def icon():
    # A launcher mask shows the central 72 of the 108 canvas; Play gets that square, unmasked.
    body = vector_svg("ic_launcher_background") + vector_svg("ic_launcher_foreground")
    save(render(svg(body, "18 18 72 72", "width:512px;height:512px"), 512, 512).convert("RGBA"), "icon.png")


def feature():
    mark = svg(vector_svg("ic_launcher_foreground"), "30 35 47 38", "width:250px;flex:none")
    save(render(
        '<div style="width:1024px;height:500px;background:linear-gradient(#1A1B21,#07080A);display:flex;align-items:center;'
        'justify-content:center;gap:52px">%s<div><div style="font:800 76px/1 Manrope;letter-spacing:-.04em;color:#F3F4F6">CardMaxxing</div>'
        '<div style="font:400 29px/1.4 Inter;letter-spacing:-.01em;color:#A3A6AE;margin-top:22px">Your cards, spends and benefits,<br>'
        'read from your bank SMS</div></div></div>' % mark, 1024, 500), "featureGraphic.png")


def screens():
    for n, (name, caption, rows) in enumerate(SCREENS, 1):
        with Image.open(os.path.join(SHOTS, name + ".png")) as im:
            assert im.width == 720 and im.height >= 1600, (name, im.size)
            shot = im.convert("RGB").crop((0, 0, 720, rows))
        with tempfile.TemporaryDirectory() as tmp:
            src = os.path.join(tmp, "s.png")
            shot.save(src)
            with open(src, "rb") as fh:
                uri = "data:image/png;base64," + base64.b64encode(fh.read()).decode()
        save(render(
            '<div style="width:1080px;height:1920px;background:%s;position:relative">'
            '<div style="position:absolute;left:90px;right:90px;top:0;height:270px;display:flex;align-items:center;justify-content:center;'
            'text-align:center;text-wrap:balance;font:800 58px/1.18 Manrope;letter-spacing:-.035em;color:%s">%s</div>'
            '<div style="position:absolute;left:177px;top:270px;width:726px;height:1606px;border:3px solid %s;border-radius:40px;overflow:hidden;background:%s;'
            'box-shadow:0 16px 48px rgba(10,11,13,.12)"><img src="%s" width="720" height="%d" style="display:block"></div></div>'
            % (CANVAS, INK, caption, EDGE, CANVAS, uri, rows), 1080, 1920), "phoneScreenshots", "%d.png" % n)


if __name__ == "__main__":
    icon()
    feature()
    screens()
