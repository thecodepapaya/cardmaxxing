#!/usr/bin/env python3
"""Fetch every website and index source in the registry and record what answered.

    python3 db/seeds/issuers/check_urls.py                  report only
    python3 db/seeds/issuers/check_urls.py --write          also record the results in registry.json
    python3 db/seeds/issuers/check_urls.py --only ID ...    just these issuers

One plain GET per URL with the scraper's own user agent (`cardmaxxing-scraper/1.0`), through
`curl`, following redirects. Nothing is done to look like a browser: a page that refuses
this request will refuse the scraper too, and that is what the record is for. A source is
`verified` only when the answer is HTTP 200, is still on one of the issuer's domains and is
not a bot-challenge page; anything else is seeded inactive (0310_issuer_registry.sql).

With --write, each index source gets `http_status`, `result`, `verified` and `checked_on`,
and each issuer gets `website_result`. Then run `python3 db/seeds/build.py`.
Not run by build.py or by any test: it needs the network.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import html
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))

import registry as reg  # noqa: E402

USER_AGENT = "cardmaxxing-scraper/1.0"  # scraper/scraper/core/config.py DEFAULT_USER_AGENT
# Titles of pages that answer 200 (or an error) with a challenge instead of the content.
CHALLENGE_TITLE = re.compile(r"(?i)just a moment|attention required|radware|access denied|request rejected|captcha")
# Titles of error pages some sites serve with HTTP 200.
NOT_FOUND_TITLE = re.compile(r"(?i)page not found|\b404\b")


def classify(http_status: int | None, final_url: str, title: str, domains: list[str]) -> tuple[str, bool]:
    """(result, verified) for one answer. `http_status` None means no answer at all."""
    if http_status is None:
        return "no answer", False
    if CHALLENGE_TITLE.search(title or ""):
        return "refused (bot challenge)", False
    host = urlsplit(final_url).hostname if final_url else None
    if 300 <= http_status < 400:
        return "redirect loop", False
    if http_status in (401, 403, 429, 503):
        return f"refused ({http_status})", False
    if http_status != 200:
        return f"http {http_status}", False
    if host not in domains:
        return f"redirected off the issuer's domains ({host})", False
    if NOT_FOUND_TITLE.search(title or ""):
        return "not found (error page with http 200)", False
    return "ok", True


def fetch(url: str, timeout: int = 40) -> tuple[int | None, str, str]:
    """(status or None, final URL, page title)."""
    with tempfile.NamedTemporaryFile(suffix=".html") as body:
        r = subprocess.run(
            ["curl", "-sS", "-L", "--max-redirs", "8", "-m", str(timeout), "--compressed", "-A", USER_AGENT,
             "-o", body.name, "-w", "%{http_code} %{url_effective}", url],
            capture_output=True, text=True, check=False)
        parts = r.stdout.strip().split(" ", 1)
        status = int(parts[0]) if parts and parts[0].isdigit() and parts[0] != "000" else None
        final = parts[1] if len(parts) > 1 else url
        text = Path(body.name).read_text(encoding="utf-8", errors="replace")
    m = re.search(r"(?is)<title[^>]*>(.*?)</title>", text)
    title = html.unescape(" ".join(m.group(1).split())) if m else ""
    return status, final, title


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--registry", type=Path, default=reg.REGISTRY_JSON)
    ap.add_argument("--write", action="store_true", help="record the results in the registry file")
    ap.add_argument("--only", nargs="+", metavar="ID", help="check only these issuers")
    args = ap.parse_args(argv)
    registry = reg.load_registry(args.registry)
    today = datetime.date.today().isoformat()
    issuers = [i for i in registry["issuers"] if not args.only or i["id"] in args.only]
    urls = list(dict.fromkeys([i["website"] + "/" for i in issuers]
                              + [s["url"] for i in issuers for s in i.get("index_sources", [])]))
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        answers = dict(zip(urls, pool.map(fetch, urls), strict=True))

    failed = 0
    for i in issuers:
        # An entry with no domains (not an issuer) is judged on its website's own host.
        domains = i["domains"] or [urlsplit(i["website"]).hostname]
        status, final, title = answers[i["website"] + "/"]
        result, ok = classify(status, final, title, domains)
        print(f"{i['id']}: website {result}")
        if args.write:
            i["website_result"] = result
        for s in i.get("index_sources", []):
            status, final, title = answers[s["url"]]
            result, ok = classify(status, final, title, domains)
            failed += not ok
            moved = "" if final.rstrip("/") == s["url"].rstrip("/") else f" -> {final[:100]}"
            print(f"    {'ok ' if ok else 'NO '} {s['url']}{moved}  [{result}] {title[:60]}")
            if args.write:
                s.update(http_status=status, result=result, verified=ok, checked_on=today)
    if args.write:
        if not args.only:
            registry["checked"] = {"on": today, "user_agent": USER_AGENT}
        args.registry.write_text(json.dumps(registry, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"check_urls.py: wrote {args.registry}; run python3 db/seeds/build.py")
    print(f"check_urls.py: {failed} index source(s) did not verify")
    return 0


if __name__ == "__main__":
    sys.exit(main())
