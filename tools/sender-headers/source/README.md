# Where the header data comes from

Last updated: 2026-12-25

| File | What it is |
|---|---|
| `trai-header-portal-2026-12-25.pdf` | A print of the "Query Header" page of TRAI's header portal: the format of a sender id, `XY-ABCDEF-Z`, and its three code tables (access provider, service area, type of commercial communication). |
| `trai-tsp-header-sites-2026-12-25.png` | A screenshot of the portal's page "TSPs Websites for Header Info": each access provider's own header site. |
| `header-list.pdf` | **Not in the repository** (git ignores it). The list `../gen.py` reads; see below. |

Nothing here is edited.

## How each was obtained

- **The print.** By logging in to TRAI's header portal, https://smsheader.trai.gov.in, opening "Query Header" (`query_header.action`) and printing the page on 25 Dec 2026.
- **The screenshot.** Same login, the page "TSPs Websites for Header Info" (https://smsheader.trai.gov.in/header_tsp, login required), on 25 Dec 2026.
- Both show the first name of the account that was logged in, in the page's menu bar. Nothing else personal is in them.
- **The list.** The portal answers one header at a time. The whole register is published by the access providers: the sites of BSNL, MTNL and Vodafone Idea link "List of Headers associated with Principal Entities Registered in DLT as on 25-Dec-2026" at `<site>/header_link_doc/`. `python3 tools/sender-headers/gen.py --download` fetches it from https://www.ucc-bsnl.co.in/header_link_doc/ (no login). It is one PDF: 76 MB, 15,222 pages, 968,169 rows, columns S.No, Header, Entity Name, Purpose. The copies from BSNL and Vodafone Idea had the same rows. SHA-256 of the one used: see `source` in `db/seeds/senders/issuer_headers.json`.

## The providers' header sites, as the screenshot lists them

| Provider | Site |
|---|---|
| Airtel | https://www.airtel.in/business/commercial-communication/help |
| BSNL | https://www.ucc-bsnl.co.in/ |
| MTNL | https://www.ucc-mtnl.in/ |
| QTL | https://pingconnect.in |
| Reliance Jio | https://trueconnect.jio.com/#/listPeHeader |
| Tata Teleservices | https://www.tatateleservices.com/dlt-details |
| VMIPL | https://smartping.live |
| Vodafone Idea | https://www.vilpower.in/ |

## Why the list is not here

It names every business that registered a header, and many principal entities are sole traders registered under a person's name. The repository holds no personal data, so the list stays out, and no file derived from it carries a name other than an issuer's ([../README.md](../README.md)).

## What was here before

TRAI's own list of 16 June 2020 (23,192 rows) and its sheet of prefix codes. Both were removed on 25 Dec 2026: the providers' list is current and forty times as long, and the print has the code tables as they are now.

- Where the tables are written out: docs/specs/phone-data-model.md 8.5, and `SenderPrefixes` in `app/core-parsing`.
- What is derived from the list: [../README.md](../README.md). Only `gen.py` reads it; nothing reads the print or the screenshot.
