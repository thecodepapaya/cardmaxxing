"""Block and challenge pages that answer 200 instead of the page asked for."""

from __future__ import annotations

import re

# A block page says little. A page with more text than this is taken for the real one
# whatever its source holds: banks' ordinary pages carry these vendors' scripts too.
MAX_CHALLENGE_TEXT = 1500

# Radware's script on an ordinary page names validate.perfdrive.com too, but not as a URL.
_MARKERS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("Cloudflare", re.compile(r"<title>\s*(just a moment|attention required!)|_cf_chl_opt", re.I)),
    (
        "Radware",
        re.compile(
            r"https?://validate\.perfdrive\.com/|<title>\s*radware (captcha|bot|page)", re.I
        ),
    ),
    ("Imperva", re.compile(r"incapsula incident id|<title>\s*pardon our interruption", re.I)),
    ("F5", re.compile(r"<title>\s*request rejected\s*</title>", re.I)),
    ("access denied", re.compile(r"<title>\s*access denied\s*</title>", re.I)),
)

# Block pages that are a plain "no": running their scripts leads nowhere.
FINAL = frozenset({"F5", "access denied"})


def challenge_in(html: str, text: str) -> str | None:
    """Whose block page `html` is (`text` is its main text), or None for a real page."""
    if len(text) > MAX_CHALLENGE_TEXT:
        return None
    return next((name for name, marker in _MARKERS if marker.search(html)), None)
