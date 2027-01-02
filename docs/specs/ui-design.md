# UI design system

Last updated: 2027-01-02 ("Is this your account?" in Review, P105; before that the same day: "Other countries" and hiding from a card's own page, P104; before that the same day: "All activity", P100; before that, 2026-12-27: "This was a spend", P98; before that the same day: wallets, P95; before that the same day: money moved to an own card or account, P94; before that, 2026-12-25: payments in other currencies are estimated in rupees, D113; before that the same day: what a card earns nothing on, with merchant codes, and first run without a download, D105 to D107; before that the same day: amounts in other currencies, P62; before that the same day: what is listed as a benefit, "Doesn't earn on" on Card detail; before that the same day: "Privacy policy" in Settings and on the SMS access page; cards of any bank: where a bank is asked, pinned ways out, due dates per bill, no empty expected bill; before that, 2026-12-24: wording, navigation, Home, Spend, Cards, Benefits, onboarding, Settings and Review rewritten for an ordinary cardholder, D90; interaction details, D91, and the shared press, haptic, sheet, amount and scaffold behaviour as polished later that day; brought in line with the code after the fix round that followed). Status: the rewrite, polish and fix round are built, and the unit tests, lint and screenshot renders pass. The debug app has been seen on an emulator in empty states only; nothing has been verified with data on a device, with TalkBack or haptics, or at extreme sizes (320dp width, font scale 2). Before it: dark-first redesign, sharpened to match the Slant Meter icon (D80), the slant as the app's signature (D84). Binding for every screen in `app/` (D58). Code: `dev.thecodepapaya.cardmaxxing.theme` (tokens) and
`dev.thecodepapaya.cardmaxxing.ui.design` (components). If a screen needs something this document does not cover, add it to
the design package first, then use it; do not hand-roll a one-off.

The `Cc` prefix on design-system names (`CcCard`, `CcTheme`, `CcIcons`, ...) is an internal prefix kept from the working name; it is not renamed with the app (CardMaxxing, D73).

## Voice and wording

**The reader is an ordinary cardholder, not an engineer** (owner, 2026-12-24, D90). They want to know what they spent,
what is due and what their cards give them. If a sentence describes what the app did, and not what the user has, owes
or can get, it does not belong on a main screen.

1. Plain everyday English, "you" and "we", sentence case, no exclamation marks.
2. Short sentences, the fewest words that stay clear (owner, 2026-12-23). A second sentence only if it prevents a mistake.
3. The benefit before the ask: "See what it gets you", then "Choose".
4. No machinery words (the "never shown" rows below). A failure says what happened and what the user can do, never the cause.
5. Never claim more than the code does: "Checked 2 hours ago", not "Up to date"; "was due 2 days ago", not "overdue", because
   the app may not have seen the payment; no "nothing ever leaves your phone", because an approved copy does.
6. Real and expected amounts are never added into one figure. A total that may be short says so nearby.
7. An estimate is called "Expected" (a bill), "Estimated" (a balance, a date) or "About" (cashback, points), never "Predicted".
8. Messages that are in no total yet, unread or about an account we don't know is the user's, are "Messages not counted yet". They are optional and never a task or a warning.
9. A notification says what was found and what a tap does. No amounts in it. The one exception is the notice Android
   requires while past messages are being read: it says how far that is, in counts only (see "Reading past messages" in section 8).

| In the code and the other docs | What users see |
|---|---|
| dues, statement | Bills to pay, bill ("Bill of 5 Dec", "Bill details") |
| predicted statement or due | "Expected bill" (on Home's bill rows "Expected"), with `≈`, on Home, Cards and Card detail |
| domestic, international lounge (two benefit types) | "Domestic airport lounge", "International lounge" |
| outstanding balance | "You owe" |
| minimum due met | "Minimum paid" |
| observed or estimated balance | "Updated 2 hours ago"; "Last bank update yesterday" with `≈` and "Estimated" |
| a wallet's balance, always with its day | "Balance as of 12 Dec", never without the day, and with no "Updated" line; `≈` and "Estimated" when payments since were worked in |
| money that came into a wallet | "Added"; "Cashback" for what the provider gave; "expires 3 Jan", after that day "expired 3 Jan". Never "load", "top-up", "credit" or "promotional" |
| unmapped card; map or match to a product | "Which card is this?", "Which Northwind card is this?" |
| a card the list of cards does not have (`unlisted`) | "It's a different Northwind credit card" to say so (`Format.otherCard`); then "We don't have benefits for this card yet." and "Its spending and bills are tracked." Never "unsupported", "unknown", "unmapped", "not listed" or "other" |
| a card whose bank is not known | "Found in your messages" (`Format.FOUND_IN_MESSAGES`) where the bank would be. The sender's id is never shown as a bank's or card's name: it is a code (a bank in another country excepted, "Other countries"). The one other place it is shown is Card detail's "Who tells us about this card", where it is what the user has to recognise |
| every bank the app knows | "Show all banks" |
| two cards that become one | "Make these one card?" |
| a card or bank the list has since gained | "We now list Northwind cards. Is yours one of them?" |
| sender admission, learned sender, structural extractor, issuer key | never shown. A card from a bank nobody listed simply appears, like any other |
| archive, restore | "Hide this card" ("account", "wallet"), the same words in the "Which card is this?" sheet; "Show again". Never "Not my card": hiding says nothing about whose it is. What it does: "Not counted in your spending or benefits." |
| a card or account of a bank in another country | "Other countries". Never "foreign", "abroad", "non-INR" or "excluded" |
| a card or account long silent | "No activity since March 2021" |
| masked digits | "ending 4401"; "Aurora ··4401" where space is tight (see "Card names" in section 8); asked for as "Last 4 digits" |
| quota, entitlement | "of 2 visits left this quarter" |
| log a benefit use | "Mark a visit used" ("a round", "a lesson", else "Mark one used") |
| gate, threshold | "Spend ₹14,000 more by 31 Dec to unlock 1 visit." The section is "Spend to unlock" on Home and Benefits |
| earn cap | "About ₹320 of ₹500 this month" |
| period end | "Use by 31 Dec" |
| rule source, citation | "From Northwind's terms, checked 13 Dec. Confirm before you travel." (not a lounge: "Confirm with your bank."; a source other than the bank: "From published card terms") and "Read the full terms" |
| needs setup | "Add bill date" for bill-cycle benefits, with "Set this card's bill date and we'll start counting." (no mention of Settings: Card detail has "Set bill date" itself); "Needs a detail" for the rest |
| information-only benefit | no status label |
| bill forecast without a baseline | "Your actual bill may be higher." |
| a foreign payment the bank has not put in rupees | "≈ ₹2,418" with "USD 25.00"; in a total "Includes about ₹2,198 we estimated". Never "forex", "markup", "conversion" or "pending" |
| a foreign payment with no rate either | "Not in rupees yet"; beside a total "+ USD 25.00 not in rupees yet". Never "unconverted", "forex" or "pending" (the bank has not said that) |
| rupee value the user typed | "Amount in rupees", "Set by you" |
| rail | "How you paid", "Any payment" |
| a card bill paid from an account, money sent to one's other account | "To your Northwind card", "To your Meridian account"; into a wallet, from an account or a card, "To your Harbour Pay wallet"; "To your own card" or "account" when its bank is not known. Never "self transfer" or "internal" |
| no category | "Other" |
| catalog | never named ("the list" means nothing to someone who has not seen one); in Settings "Update card info" |
| sync | "Update card info", "Checked 2 hours ago"; a failure is "Couldn't check. Tap to try again."; offline, "You're offline. We'll check when you're connected." |
| statement-day override | "Set by you" |
| inbox backfill | "Finding your spending", "past spending" |
| import progress | "Read 1,240 of 3,800 messages", the same words in the app and in the notification |
| review queue | "Messages not counted yet" |
| an account no message has proven to be the user's | "Is this your account?", "Yes, it's my Northwind bank account", "No, it's not mine"; never "unproven", "unverified" or "confirm" |
| scrubbed copy | "a copy with your personal details removed" |
| placeholder | a tinted word where the detail was ("amount", "card number", "date"); the exact copy is one tap away, "See the exact text" |
| upload consent | "Send copy"; in onboarding "Nothing is shared unless you say so" |
| dismiss | "Skip" |
| template, SMS format, parser, scrub, queue, snapshot, server, token, on-device model, confidence, versions, message counts (other than how far reading past messages is, and how many could not be read), reasons and tries | never shown (diagnostics in debug builds excepted) |

**Where the code does not follow this yet** (read on 2026-12-25):

1. The benefits engine's own explanation strings (`core-benefits`) still write `x4401` and "domestic airport lounge
   visit". No screen shows them: the screens write their own plain sentences (Home takes only the "used" count from them).
2. The segmented control's selected block has about 1.2:1 contrast against its track in the dark theme. A visibly
   lighter block is a design choice for the owner (decisions.md Q15).
3. The Spend breakdown fades out and then in when a filter or the view changes (`ContentSwap`), not a true cross-fade.
4. There are only six card face colours, so cards from two banks can share one.
5. Benefits with no cards still says "Go to Cards"; other screens say "Add a card".
6. At 320dp and font scale 2 two older layouts still cut text: Home's "Spend to unlock" card ends its first line in
   an ellipsis ("Spend ₹14,000 more by 31 D…"), and "Which card is this?" keeps its card and search fixed above the
   list and its ways out fixed below, which leaves room for about one row at a time (it scrolls; nothing is lost).
7. A sheet's own window is not drawn by the JVM tests, so "the row opens the sheet" is tested up to the request
   (`CardsScreen(askAbout = …)`, `CardsUiState.asking`), not by looking at the open sheet.

## 1. Principles

Dark-first, premium and calm (user decision of 2026-12-23: dark by default, a slick and smooth UI with CRED as the
quality reference, not copied; no CRED name, artwork, palette or NeoPOP buttons). Sharp and precise rather than
bubbly (D80): tight corners, no pills, heavy display type, and one motif borrowed from the app's mark, the slanted
level-meter bar. That motif is the app's signature (D84), recognisable from a cropped screenshot: an iris slant tick
leads every section header and hero label, "x of y" counts are drawn as stepped meters, progress is a row of slanted
segments, card faces carry the bars, and empty, error and done states are the bars themselves. Always the same few
forms (section 6, "Slant"), never decoration for its own sake.

1. **Money is the content.** The figure the user came for is the largest thing on the screen: display type, tight
   tracking, tabular figures, Indian grouping (`₹1,02,000`). Everything else supports it.
2. **Few things, lots of air.** One idea per surface, generous spacing, a near-black canvas. Hierarchy comes from size,
   weight and tone steps, not from boxes, lines or colour.
3. **Monochrome with one accent.** Ink and greys carry almost everything. The iris accent marks what is interactive,
   selected or "available now"; green, amber and red appear only where they mean something.
4. **Depth from tone, not decoration.** Surfaces step up in lightness from the canvas; a raised surface has a faint
   light-catching top edge in dark. No shadows. Gradients only where section 6 allows them.
5. **Physical motion.** Everything that changes moves with intent (section 7): presses sink and spring back, lists rise
   in once, numbers count, sheets and indicators move on springs. Motion is cheap (draw phase only) and switches off
   with the system's "Remove animations".
6. **Honest.** An estimate always looks like an estimate (`≈` plus "Estimated" or "Expected"). A real amount and an
   expected one are never added into one figure. Where a benefit's terms come from is always one tap away. Re-anchoring a balance is never shown as an alert (D47). Billing-cycle confidence appears only in the diagnostics of debug builds (D23, P15).
   The user can see the exact copy before anything is sent (D42).
7. **Accessible by default.** 48dp touch targets, WCAG AA contrast, survives font scale 1.3 at 360dp width in both
   themes, sensible TalkBack order.

## 2. Colour

Fixed palette; dynamic colour is off (`CardMaxxingTheme(dynamicColor = false)`). Wallpaper colours would break the
meaning of green and amber. **Dark is the primary theme**; light is derived from the same roles. Read Material roles
from `MaterialTheme.colorScheme` and app roles from `CcTheme.colors`. Code: `theme/Color.kt`.

### 2.1 Theme preference

Settings → Appearance → Theme: a `SegmentedControl` with **Dark** (default), **Light** and **System** (follow the
system setting). Stored as `theme_mode` (a `ThemeMode` name) in the `ui` SharedPreferences file
(`ThemePreference`; phone-data-model.md "Preferences"). `MainActivity` reads it synchronously before `super.onCreate`:

- The manifest theme `Theme.CardMaxxing` is dark (window background `#060708`, dark API 31+ splash, light system-bar
  icons), so a dark launch has no light flash. If the choice resolves to light, `Theme.CardMaxxing.Light` is set before
  any view exists. On API 31+ the splash is told the last theme used (`setSplashScreenTheme`), so the next cold start
  matches it. The launch screen holds until the app knows whether to open onboarding or Home (at most 1s).
- `enableEdgeToEdge` with transparent bars (`SystemBarStyle.dark` / `.light`) and the window background are re-applied
  whenever the resolved theme changes; the change is live, no restart.
- Screens read the choice through `LocalThemeController` (only Settings writes it). Previews and screenshots see Dark.
- Switching between dark and light cross-fades the whole window (`ThemeCrossfade`, section 7.2), so there is no
  harsh flash; the segmented block slides on `snappy` underneath.

### 2.2 Roles

| Role | Dark (primary) | Light | Use |
|---|---|---|---|
| background / surface (canvas) | `#060708` | `#F3F3F5` | Screen, top bar, navigation bar |
| `CcTheme.colors.card` (surface 1) | `#101114` | `#FFFFFF` | Cards, grouped lists, sheets |
| surfaceContainer (surface 2) | `#17181C` | `#ECECEF` | Inputs, tiles and chips inside a card, segmented track, skeleton base |
| surfaceContainerHigh (surface 3) | `#1F2025` | `#E3E3E7` | Pressed/selected fills, secondary button, nav indicator, switch track off |
| surfaceContainerHighest (surface 4) | `#292A30` | `#D8D8DD` | Snackbar, segmented block |
| `hairline` (outlineVariant) | `#1D1E23` | `#E4E4E8` | Dividers between rows inside a group only |
| `edgeTop` → `edgeBottom` | white 9% → white 2% | `#E4E4E8` (solid) | The 1dp raised-surface edge (section 6) |
| outline | `#5E616A` | `#85888F` | Input borders, radio rings, drag handle |
| onSurface (ink) | `#F3F4F6` | `#0A0B0D` | Headlines, amounts, body |
| onSurfaceVariant (muted) | `#A3A6AE` | `#55585F` | Labels, supporting text, section overlines |
| `inkFaint` | `#8E919A` | `#60636A` | Captions: provenance, periods, timestamps (12sp+, on canvas, S1, S2 only) |
| primary (accent, "iris") | `#A39DFF` | `#4B3FD6` | Interactive text, selection, progress, "available" |
| onPrimary | `#120D5C` | `#FFFFFF` | Text on accent fills |
| primaryContainer / on | `#1F1D4D` / `#E1DEFF` | `#E7E4FC` / `#1C1470` | Accent chips and tiles, selected choice row, scrub placeholders |
| `primaryAction` / `onPrimaryAction` | ink `#F3F4F6` / canvas | ink `#0A0B0D` / canvas | The primary button (inverted ink) |
| `positive` | `#4ADE9B` | `#086C41` | Money in (`+₹`), goal met, done |
| `positiveContainer` / on | `#0C2119` / `#BDF5D9` | `#DDF3E8` / `#05402A` | Positive chips and banners |
| `warning` | `#FFB84D` | `#895200` | Due within 3 days, needs setup, cap reached |
| `warningContainer` / on | `#221A0E` / `#FFE2B3` | `#FAEED6` / `#4A2E00` | Warning chips and banners |
| error (danger) | `#FF7A70` | `#B22C25` | Overdue, failure |
| errorContainer / on | `#281316` / `#FFD3CE` | `#FBE3E0` / `#6E140E` | Error chips and banners |
| `skeleton` / `skeletonHighlight` | `#17181C` / `#24252B` | `#E3E3E7` / `#ECECEF` | Loading placeholders and the shimmer band |
| `track` | `#1F2025` | `#ECECEF` | Progress track |
| `pressOverlay` | white 6% | ink 6% | Drawn over a pressed surface |
| scrim | black 70% | black 36% | Behind sheets |
| `series[0..5]` | `#8E98FF #45CDBE #F0A25A #C89AF5 #74B4F7 #F28AB3` | `#4B53D9 #0C8A7D #B8610C #8840C2 #2F72CF #B83570` | Breakdown bars, monograms, swatches |
| `cardFaces[0..5]` (light → deep) | `#6A71F0→#262A92`, `#22B3A4→#0A524C`, `#E08A38→#73390C`, `#A567E6→#462284`, `#4991EC→#15397F`, `#E05C93→#6F1B3F` | same | `CardGlyph` faces, index-aligned with the series |

Contrast (WCAG 2.x, computed from the values above on 2026-12-24). Dark: ink ≥ 13:1 on every surface; muted ≥ 5.8:1;
faint 6.4 / 6.0 / 5.6 / 5.2 / 4.5:1 on canvas / S1 / S2 / S3 / S4; accent ≥ 6.0:1; positive and warning ≥ 8.3:1; danger
≥ 5.6:1; every on-container pair ≥ 12:1; button ink on canvas 18:1. Light: ink ≥ 13.8:1; muted ≥ 5.0:1; faint 5.4 /
6.0 / 5.1 / 4.7:1 on canvas / S1 / S2 / S3; accent ≥ 4.9:1; positive, warning and danger ≥ 4.5:1 on every surface;
on-container pairs ≥ 9.7:1. The listed text pairs therefore pass AA (4.5:1) except light faint on surface 4 (4.24:1),
a pairing the code forbids. Outline is for non-text UI (3.2:1 on the light canvas, 3.2:1 on the dark one).

### 2.3 Tone

Components take a `Tone` instead of a colour: `Neutral`, `Accent`, `Positive`, `Warning`, `Negative`. Rules:

- Spending is not an error: spend amounts are ink, never red.
- Money in is `Positive` with a leading `+`.
- `Warning` is for "act soon" (due in 0 to 3 days, needs setup, cap reached). `Negative` is for "already wrong"
  (overdue, failed, missed).
- Colour is never the only signal: pair it with a word ("Was due 2 days ago", "Met") or a glyph.
- The accent is rare: at most one accent element per card besides tone chips. Primary buttons are ink, not accent.
- Entitlement statuses map through `EntitlementStatus.tone()`; benefit types to glyphs through `BenefitType.icon()`.

## 3. Type

Two bundled SIL OFL 1.1 families, subset to Latin, general punctuation and `₹ − ≈ ×` (static instances, ~0.4 MB in
all; `res/font/`, licences in `app/src/main/assets/licenses/fonts/`, no Reserved Font Names, so subsetting is allowed):

- **Manrope** (`DisplayFace`: Medium, SemiBold, Bold, ExtraBold): every headline, title and number. A geometric
  grotesk with wide, confident figures; large sizes get tight negative tracking.
- **Inter** (`TextFace`: Regular, Medium, SemiBold): body, labels, captions, where small-size legibility matters.

Every number style sets `fontFeatureSettings = "tnum, lnum"`: tabular figures, so money lines up and does not jitter
while counting.

| Token | Face | Size / line | Weight | Tracking | Use |
|---|---|---|---|---|---|
| `CcTheme.numbers.hero` | Manrope | 52/56 | ExtraBold | −0.055em | The one hero figure of a screen |
| `CcTheme.numbers.large` | Manrope | 28/32 | ExtraBold | −0.04em | Stat tile value, benefit counts |
| `CcTheme.numbers.row` | Manrope | 16/22 | Bold | −0.02em | Trailing amount in a row, date badge day |
| `CcTheme.numbers.small` | Manrope | 13/18 | SemiBold | 0 | Amounts in secondary positions |
| `headlineLarge` | Manrope | 32/36 | ExtraBold | −0.04em | Large screen title (`LargeTitle`) |
| `headlineSmall` | Manrope | 22/26 | ExtraBold | −0.03em | Sheet title, detail-screen name |
| `titleLarge` | Manrope | 18/24 | ExtraBold | −0.02em | Empty/error state title, standalone card headline |
| `titleMedium` | Manrope | 16/22 | Bold | −0.015em | Card title, collapsed top-bar title |
| `titleSmall` | Inter | 14/20 | SemiBold | −0.006em | Banner title, sub-heading inside a card |
| `bodyLarge` | Inter | 16/24 | Regular | −0.011em | Row headline, primary text |
| `bodyMedium` | Inter | 14/20 | Regular | −0.006em | Supporting text, explanations |
| `bodySmall` | Inter | 12/16 | Regular | 0 | Captions (provenance, period, window) |
| `labelLarge` | Inter | 14/20 | Medium (buttons, chips: SemiBold) | −0.006em | Buttons, chips, stat-tile labels |
| `labelMedium` | Inter | 12/16 | Medium | 0 | Status chips, nav labels |
| `labelSmall` | Inter | 11/14 | SemiBold | 0.06em | Tiny labels (date-badge month) |
| `Overline` (theme-internal) | Inter | 11/14 | SemiBold | 0.14em, capitals | Section headers only |

Amount anatomy (`MoneyText`): the `₹` and the paise are drawn at 85% of the figure (60% at 22sp and up) so the
whole rupees read first (a currency code is drawn the same way); `≈` is muted; minus is a true minus sign `−`. Amount strings always come from
`Format.money` (rupee sign, Indian grouping, paise only when non-zero). `Format.moneyCompact` (`₹12.5K`, `₹1.02L`,
`₹3.4Cr`) is for axis labels and chips only, never for a headline. Font scale 1.3 is rendered for every screen in both
themes (section 10).

## 4. Spacing and size

`Spacing`: `xxs 2`, `xs 4`, `sm 8`, `md 12`, `lg 16`, `gutter 20`, `xl 24`, `xxl 32`, `xxxl 48` (dp).

- Screen gutter: 20dp left and right of every card, header and hero (`Modifier.gutter()`).
- Inside a card: 16dp padding, 12dp between elements.
- Between cards in one section: 12dp. Section header: 20dp above its 40dp row (28dp+ visual gap), so sections breathe.
- List rows: 16dp sides, 12dp top and bottom, min height 56dp (one line) or 64dp (two lines).
- `Sizes`: touch target 48, primary button 52, top bar 56, navigation bar 68 (+ gesture inset), leading tile 40, card
  glyph 44 wide, chip 36, icon 22, progress 6; the slant motif: tick 12 (header and hero-label tick), meter 28 (a
  level meter beside a count in a card; section headers draw their tick at 10), meterHero 44 (beside a hero count), meterGlyph 56 (empty, error, done),
  segmentTrack 12 (segmented progress).
- Divider insets in a `CardGroup`: `TileRowInset` (rows led by a 40dp tile) and `GlyphRowInset` (rows led by a
  `CardGlyph`), so dividers start under the text on every screen.

## 5. Shape

Tight and precise (D80). `Radii` (`theme/Tokens.kt`):

| Token | Value | Use |
|---|---|---|
| `xs` | 2dp | Hairline marks: a message bubble's tail corner, the sheet handle, the segmented block inside its track |
| `sm` | 4dp | Controls (`ControlShape`): buttons, chips, segmented control, search field, status chips, icon-action press area is `md`; card glyph faces, skeleton lines |
| `md` | 8dp | Tiles (`TileShape`): icon tiles, monograms, date badges, icon actions; inputs, banners, choice rows, card plates, message bubbles, snackbar |
| `lg` | 12dp | Cards and grouped lists (`CardShape`) |
| `xl` | 16dp | Bottom sheet top corners |

Nothing is a pill or a circle, except the radio mark of a `ChoiceRow` and the 8dp dot on Home's Settings icon
(conventions people read). Card faces round
their corners at 6% of their width (ID-1 cards are nearly square-cornered). Never hard-code a shape in a screen: use
`ControlShape`, `TileShape`, `CardShape` or a `Radii` token.

## 6. Surfaces, depth, iconography

- **Tone ladder.** Canvas → surface 1 (cards, sheets) → surface 2 (things inside a card) → surface 3 (pressed,
  selected) → surface 4 (floating: snackbar). Never put a surface on one of the same level.
- **Edge, not border.** A raised surface (`Modifier.raisedSurface`, used by `CcCard`, `CardGroup`, `groupedItems`,
  sheets, snackbar) has a 1dp edge stroke that fades from `edgeTop` to `edgeBottom`: in dark a faint light catch on the
  top edge that dies out down the sides; in light a plain hairline. Hairlines (`Hairline`) appear only between rows
  inside a group.
- **No shadows, no tonal elevation.**
- **Gradients: only these, nowhere else.** (1) the raised-surface edge stroke above; (2) `CardGlyph` faces, lit from
  the top-left (light → deep of the series hue), with their own edge catch and slant bands; (3) the skeleton shimmer band; (4) scroll
  fades: 16dp canvas-to-transparent fades under the top bar and above the navigation bar, and the `ChipRow` edge fade.
  Never a gradient fill on a screen, card, button, chip or behind text.
- The top bar and navigation bar use the canvas colour. Content scrolls under both and dissolves through their fades;
  there is no hard line.
- Sheets use surface 1 with the edge and the scrim (70% dark, 36% light).
- Icons: `CcIcons` only, 24dp grid, 1.8dp round strokes, no fills (selected navigation items use the 2.3dp variant).
  All are vectors built in code. Size 22dp in bars, 20dp in banners, 18dp in buttons, half the tile in icon tiles.
  Decorative icons have `contentDescription = null`; icon-only buttons always have one (`IconAction`).
- No logos, photos or illustrations. Merchants and cards are identified by `Monogram` and `CardGlyph`.
- `CardPlate(last4, instrumentId, icon = null)`: the large face (132x84dp, card proportions) for a detail screen's
  identity, the same face, slant bands and edge catch as `CardGlyph` (gradient rule 2), a quiet contact pad top-left
  (or `icon`, the bank glyph for an account, the wallet glyph for a wallet, which has no digits), the mark printed top-right and the pressed-in digits bottom-right. Fixed size at any font scale; TalkBack "ending 4 4 0 1".
  Enters with `Modifier.dealIn()`.
- **Slant** (`ui/design/Slant.kt`, D80, D84). The app's mark is four italic bars stepping up like a level meter at
  max, the last one lit in iris. Its lean (13°, `SLANT`) and its colour steps (grey → ink → iris on the top lit bar)
  are the app's signature. It appears in exactly these forms, always drawn with `drawSlantBar` in the draw phase from
  theme tokens:
  1. `SlantTick`: a small iris bar (36% as wide as tall, the brand lean) that leads every section header and every
     hero label (`HeroLabel`), and the suggested bank in "Which card is this?". It grows with the text up to font scale 1.3, so it never reads as a stray "I".
  2. `LevelMeter`: "x of y" counts as stepped bars, exactly one per step; none for an unknown count or one over 8
     (section 8, "Level meter").
  3. Segmented progress (`ProgressBar(segmented = true)`): a row of slanted segments, 12dp tall, 3dp apart, ending
     flush with the bar; accent progress lights them like the mark (grey stepping up to ink, the leading segment
     iris), another tone fills them in that tone (green when met, amber when capped). Used for spend to unlock
     (`ThresholdProgress`, Home's "Spend to unlock"), earn caps, the billing cycle on Card detail and the
     cycle confidence in debug diagnostics. Thin data bars (breakdown, split, a running step) stay continuous parallelograms with slanted
     ends (`FLAT_SLANT`, steeper so it reads on a 4 to 6dp bar) and 3dp gaps (`BAR_GAP`), never round caps.
  4. `MeterGlyph(mood)`: empty (four dim bars), error (dim bars, the top one red), done (the full mark, lit bar by
     bar) states (section 8, "Empty state").
  5. Card faces: two bands of light at the brand lean across the right half (`Modifier.faceBands()`), the mark printed
     in the face's white on large faces (`FaceMark`), and pressed-in digits (`EmbossShadow`).
  6. The navigation bar's selection indicator as a slanted block.
  Nothing else gets a slant: no slanted buttons, cards or corner cuts (tried and rejected, D84).
- **Brand mark** (`BrandMark`, D79): the Slant Meter bars, four slanted bars stepping up, drawn in Compose from theme
  tokens (outline, `inkFaint`, ink, iris), so the two short bars stay visible on the light canvas too
  (`res/drawable/ic_brand_mark.xml` keeps the fixed-colour bars as an asset). The launcher icon is the same mark on
  the dark gradient tile. In the app it appears twice: above the title of the first onboarding page (with the name
  CardMaxxing, through `ScreenScaffold`'s `eyebrow`) and as the leading mark of Settings → About. Decorative
  (`contentDescription = null`).
- `CardGlyph(last4, instrumentId)`: a 44x30dp card face (`cardFace(id)`) with the last four digits in white. The colour
  comes from the instrument id only (seed `Format.cardSeries`); the same index colours that card's Spend breakdown bar
  and Benefits swatch (`cardColor(id)`), so a card has one hue everywhere. `blank = true` (uncoloured outline) is only
  for hidden cards. The digits keep their size at large font scales; TalkBack hears "ending 4 4 0 1".

## 7. Motion

Motion is a first-class part of the system. Rules: everything that appears, changes or responds to a touch moves; one
choreography everywhere; springs for anything the finger drives; tweens on the emphasized curves for choreographed,
time-boxed changes; **draw-phase only** (layer alpha/translation/scale, `drawBehind`, `drawWithContent`, colour
producers), never relayout or recomposition per frame (the one exception is `AnimatedReveal`'s height change). All
motion respects `LocalReduceMotion` (true when the system animator duration scale is 0, and in previews and
screenshots): it snaps to the end state; Compose also scales its own animations by the system setting. The setting is
followed live (`rememberSystemReduceMotion()`), so turning "Remove animations" on or off needs no restart.

### 7.1 Tokens (`Motion`, `theme/Tokens.kt`)

| Token | Value | Use |
|---|---|---|
| `SHORT` | 150ms | Colour and tint changes |
| `MEDIUM` | 250ms | Content swaps, fades, banners |
| `LONG` | 400ms | Destination transitions |
| `EMPHASIS` | 600ms | Counts and progress fills |
| `ENTER` / `STAGGER` / `STAGGER_MAX` / `ENTER_RISE_DP` | 360ms / 35ms / 8 / 14dp | Staggered entrance |
| `FOLLOW` | 60ms | Content that follows a surface, such as the text of an opening section |
| `AXIS_DELAY` / `AXIS_FADE_OUT` | 50ms / 120ms | Shared X axis: the delay before the new page fades in, and the old page's fade (`sharedAxisIn/Out(forward)` in `MotionPrimitives.kt`, used by the shell and onboarding) |
| `POP_DELAY` | 120ms | Delay before a pop-in |
| `SHIMMER` | 1600ms | One sweep of the loading shimmer |
| `Standard` | cubic (0.2, 0, 0, 1) | Things that move and stay |
| `EmphasizedDecelerate` | cubic (0.05, 0.7, 0.1, 1) | Entering |
| `EmphasizedAccelerate` | cubic (0.3, 0, 0.8, 0.15) | Leaving (always faster than entering) |
| `pressIn()` | spring damping 1.0, stiffness 2400 | Press down |
| `pressOut()` | spring damping 0.62, stiffness 1100 | Release (slight overshoot) |
| `snappy()` | spring damping 0.86, stiffness 900 | Indicators, chips, segmented control |
| `gentle()` | spring damping 0.96, stiffness 420 | Sheets, bars, expanding sections |
| `bouncy()` | spring damping 0.7, stiffness 650 | Pop-ins (empty-state glyph, success) |

Motion is quick and crisp (D80): little bounce, short settle. Choreography: what matters most moves first. A screen's
title enters first, then each list item 35ms after the one above (attach order, capped at 8), each rising 14dp and
fading in over 360ms; counts start ~90ms after their card and
progress fills ~135ms after, so the eye lands on the figure as it settles. Leaving content fades in ~100ms.

### 7.2 Primitives and where they live

| What | Primitive | How a screen gets it |
|---|---|---|
| Press feedback | `CcPressIndication` (`theme/Press.kt`), installed as `LocalIndication` | Automatic on every `clickable`/`selectable`/`toggleable`; the rule is under "Press feedback" below |
| Haptics | `rememberHaptics()` → `CcHaptics.tap() / toggle(on) / tick() / confirm() / reject()` | A light haptic when a tap commits or changes something, none when it only goes somewhere or opens something; the rule is under "Haptics" below |
| Staggered entrance | `EntranceState`, `LocalEntrance`, `Modifier.entrance()` | Automatic in `ScreenScaffold`: every item whose root modifier calls `Modifier.animateItem()` rises in, once on first draw and once when the `"loading"` item is replaced; items scrolled into view later just appear. Outside a list: `Modifier.entrance()` on a section (sheets do this for title, body, actions) |
| Skeleton → content | `loadingItem()` / key `"loading"` + `animateItem()` | The skeleton item fades out (animateItem) while content enters (entrance burst reopens): a cross-fade, never a pop |
| Number count | `AnimatedMoneyText(text, countUp)`, `AnimatedCount(text)` | Counts from the old value to the new one on change; `countUp = true` (MoneyHeadline, StatTile, AnimatedCount) also counts up from zero during an entrance burst. A value that changes again within 1s snaps, so a busy figure never keeps rolling. Drawn over one layout of the final text |
| Rolling count | `RollingCount(text)` (`ui/design/RollingCount.kt`) | For small quotas that change one step at a time (visits left), where counting 2 → 1 would just switch: the old figure slides out and fades, the new one drops in from above going down (rises from below going up) on `snappy`, clipped to its line like an odometer. One text node, both figures drawn from cached layouts in the draw phase. Counts up on entrance exactly like `AnimatedCount`. Used by the Benefits hero and `BenefitItem` |
| Progress | `ProgressBar` (and `ThresholdProgress`, `EarnCapProgress`) | Fills from empty during an entrance burst, then animates changes over `EMPHASIS` |
| Shimmer | `Modifier.skeleton()` | One soft band, its edges at the brand's 13° lean, sweeps the whole screen every 1.6s (position-aware), static when reduced |
| Expand / collapse | `AnimatedReveal(visible, joinEntrance = false)` | Height springs open (`gentle`), content fades in after; collapse fades first. Holds the list's `ListFold` (below). Content inside does not join the entrance burst (counts do not count up from zero when opened early) unless `joinEntrance` (Settings' Diagnostics, debug builds only, reopens the burst on purpose) |
| In-place swap | `ContentSwap(targetState)` | Strictly in turn, never overlapping: the old fades out (90ms), the box then changes size (150ms standard curve, from 60ms), and the new fades in with a 2% scale-up from 170ms. Holds the list's `ListFold`. Filmstrip `content_swap` |
| Height change inside a list | `ListFold`, `LocalListFold`, `FollowHeight(key)` | `ScreenScaffold` owns a `ListFold`. While it is held, every scaffold item's `animateItem()` drops its placement spring, so the items below an item that grows or shrinks follow its edge exactly instead of sliding over it; it ends 900ms (`FOLD_SETTLE_MS`) after the last change. `AnimatedReveal`, `ContentSwap` and Cards' form swap hold it themselves; `FollowHeight(key)` holds it for any other height change. Filmstrip `reveal_in_list` |
| Fresh moment | `rememberReopenedEntrance(key)` | Reopens the entrance burst once per key while composing, so content that replaces other content (an emptied queue, a sheet's result) rises and pops in |
| List reflow | `reflowItem()` (`ui/design/ListMotion.kt`) | Instead of a bare `animateItem()` on items a filter, a search or a switch rearranges in place (Spend, every picker sheet, the Cards mapping search): strictly in turn, leavers fade out in 90ms, then survivors slide (320ms standard curve, from 90ms) through empty space, then arrivals fade in from 160ms. Keeps the staggered entrance. Keep the `"loading"` item on plain `animateItem()` (its slower fade is the cross-fade) |
| Grouped rows | `groupedItems`, `GroupSlice`, `Modifier.groupSlice` | A slice's corners round or square off over `MEDIUM` when its place in the group changes (a row above or below arrived or left), and its divider fades; a row clicked through the design system's row click (`LocalSlicePress`) tints its whole slice in the slice's own shape, on the press springs, and never shrinks, which would open a gap to its neighbours. Filmstrip `press_grouped_row` |
| Level meter | `LevelMeter(level, of)`, segmented `ProgressBar`, `MeterGlyph` | The lit edge travels bar by bar (60ms a bar, linear) with the iris head riding it (the bar lighting or going out is the iris one); counts up from empty during an entrance burst, ~105ms after its card. No haptic of its own: the action that changed it already gives `confirm()`. Filmstrips `meter_fill`, `meter_step` |
| Deal-in | `Modifier.dealIn()` (`CardPlate.kt`) | Once on attach during a burst: a card plate rises from 28dp below and 16dp left, turned −7° at 90% scale, and settles flat on `gentle` after 60ms. Against the shell's slide from the right it reads as the card being placed, and never crosses the text beside it. Card detail's header |
| Disclosure | `DisclosureRow` (`Disclosure.kt`) + `AnimatedReveal` | Chevron turns over on `snappy`, toggle haptic; detail springs open below while the items below follow through the `ListFold`. A press only tints |
| Pop-in | `Modifier.popIn()` | Once on attach during a burst: scale 0.6 → 1 on `bouncy`. Used by the empty and error state meters |
| Chip selection | `SelectChip`, `PickerChip` | Colours cross-fade in the draw phase; the chip sinks; `SelectChip` gives a tick haptic, `PickerChip` (it opens a sheet) none |
| Segmented control | `SegmentedControl` | Raised block slides to the choice on `snappy` |
| Sheets | `CcBottomSheet` / `SheetSurface` | Material's modal sheet motion, then title, body and actions enter in turn; no haptic on open |
| Snackbars | `CcSnackbar` in `ScreenScaffold` | The host's fade and scale |
| Theme change | `ThemeCrossfade` + `rememberThemeCrossfadeState()` (`ui/design/ThemeCrossfade.kt`) | `MainActivity` draws the app through one `GraphicsLayer`. A change that flips dark/light grabs the current frame as a bitmap, applies the theme, and fades the old frame out over `LONG` on `Standard`: a dissolve, never a flash. Changes that keep the resolved theme (Dark → System on a dark phone) apply at once; skipped when animations are off |

**Press feedback.** One press effect per element, in the shape the user sees.

- An element that is its own surface (button, chip, icon action, card, a sheet's choice row) **sinks** by 5dp on its
  longer side (at most 4%), and its `pressOverlay` tint sinks with it in the same shape.
- An element resting on a surface that stays put (a row in a card or group, a segment, a bottom-bar tab) is **only
  tinted**, in its own shape: `ccPressIndication(shape, sink = false)`. A row in a `GroupSlice` (`groupedItems`) tints
  its whole slice with the slice's own corner radii, full width including padding, with no gap at the dividers
  (`rowClick` reports the press to the slice). A segment tints exactly the sliding block's shape; a tab tints only the
  slanted selection block.
- Firm spring in, overshooting spring out; a very short tap still dips. A press that turns into a scroll just lets go.
- With animations off nothing sinks and the tint switches on and off.
- Keyboard, D-pad and switch focus draws a 2dp accent outline; a hovering mouse shows half the tint.
- A rounded surface passes its shape (`ccPressIndication(shape)`; the default is a rectangle). Order: `clip(shape)`,
  `clickable`, `background(color, shape)`, so the fill sinks with the content (`Modifier.raisedSurface(onClick = …)`
  does this). Where the visible shape is smaller than the touch target (a chip, a segment, a tab), the target passes
  `indication = null` and the shape alone draws the press with `indication(source, …)`, sharing one interaction source.

**Haptics.** A light haptic when a tap commits or changes something; none for navigation or opening things.

- Built in: `tap` in `PrimaryButton`, `SecondaryButton` and `ActionRow`; `toggle` in `SwitchRow` and the disclosure rows;
  `tick` in `SelectChip`, `SegmentedControl` and `ChoiceRow`, only when the choice changes. Spend's clear-filters
  button calls `tap` itself.
- None: rows (`ListRow` and the rows built on it), clickable cards, `TextAction`, `IconAction`, `PickerChip`,
  bottom-bar tabs, opening a sheet.
- `confirm()` / `reject()` report how something the user did ended. They accompany the snackbar on Spend, Benefits,
  Cards, Card detail, "Messages not counted yet" and Settings (the end of an update check, a date that could not be
  saved, being offline). They also fire without a snackbar when a card is added or identified, a bill date is
  saved, a copy is sent or fails (none when the message was already sorted elsewhere), and on onboarding's outcomes. Home has none.

### 7.3 Navigation (shell)

| Where | Transition |
|---|---|
| Between navigation-bar destinations | Fade-through: out 100ms accelerate; in 250ms fade + scale 0.97 → 1 (400ms) after 80ms; the new screen's items rise in through its entrance |
| Into a screen that is not a tab (card detail, its "All activity", Settings, "Messages not counted yet") | Shared X axis: slide 1/8 width + fade in (400ms emphasized); the old screen slides the other way and fades in 120ms |
| Back from one of those, and predictive back | The detail recedes to 94% scale, slides right and fades (250ms); Navigation Compose drives it from the back gesture, so it follows the finger |
| Navigation bar on those screens | Slides down out of view (250ms), back in on a `gentle` spring |
| Navigation bar selection | A slanted surface-3 block (the brand lean) slides to the selected tab on `snappy` and stretches with its speed (draw phase); icon and label tint cross-fade; no haptic (it is navigation). A press has exactly one effect, a tint in that slanted outline: the icon does not sink and the rest of the tab's cell stays still |
| Tapping the current tab | The list scrolls to the top (`LocalTabReselects`; it jumps with animations off) |
| Onboarding steps | Shared X axis; Back from a step shows a predictive-back preview (the page shifts and shrinks 6% with the finger) |
| Onboarding → app | A 250ms cross-fade when setup is finished; instant with reduced motion. A launch with setup already done does not fade |
| Tapped new-card notification | Always the Cards list itself, never a card left open on that tab (`ShellNavigator.openTabRoot`). `MainActivity` is `singleTop`, so an open app keeps its state; during onboarding the request waits |
| Top bar | The collapsed title rises and fades in when the large title scrolls away; the scroll fade appears once content is under it |

### 7.4 Interaction details

Rules, not a record of what has been checked. The owner asked for these details to be consistent (2026-12-24, D91);
they describe the code as polished that day. None of it has been verified on a device with data, with TalkBack or
haptics, or at extreme sizes.

1. **One press effect per element**, bounded to the shape the user sees. Surfaces of their own sink, rows and
   tabs only tint (7.2). Tint and sink move together: no square tint over a rounded corner, no ghost of the old size,
   never a second splash from a parent.
2. **The same kind of control behaves the same everywhere**: one press look, at most one haptic per tap, one way to expand and
   collapse, one chevron size for it.
3. **Sheets reach the bottom edge** of the screen, behind the navigation bar, with their content padded above it and
   above the keyboard. Every way of closing one slides it out, and a sheet that is sending (`busy`) cannot be closed
   (section 8, "Bottom sheet").
4. **Amounts shrink to fit and never clip**, wrap or ellipsize (`shrinkToFitWidth()` scales the whole figure down, with
   no minimum size), up to crore amounts at font scale 1.3. The size stays the same while a figure counts.
5. **No double submit.** While an action runs, a second tap does nothing. `rememberSingleTap` (500ms) is built into
   `PrimaryButton`, `SecondaryButton`, `TextAction` and `ActionRow`; buttons take `loading` and `enabled`, `ListRow`
   too, `ActionRow` takes `busy`. Logging a lounge visit is also guarded in the view models while the save runs, so a
   fast double tap records one visit.
6. **48dp touch targets**, even where the visible shape is smaller.
7. **Reduced motion is respected** by every animation, including sizes and colours: it snaps to the end state.
8. **Text may grow.** Containers of text use a minimum height, not a fixed one, so labels, badges and chips do not clip.
9. **The keyboard hides nothing the user needs**, and its Search and Done keys do what they say.

## 8. Patterns

Every screen is built from these. Names are the composables in `ui.design`.

**Screen scaffold** (`ScreenScaffold`). Every screen. Edge to edge: the `LazyColumn` scrolls under a pinned top bar
that covers the status bar. First item is the `LargeTitle` (32sp display, optional subtitle; an optional `eyebrow`
line above it holds the brand mark on the first onboarding page). While a title is not known yet, `""` gives no title
row and `" "` keeps its space. Root (tab) screens have no back row: the title sits 16dp under the status bar (plus its
own 8dp), and the 56dp bar stays transparent until the title has scrolled away, then fills with the canvas and shows the
collapsed title; while the title scrolls up it dissolves through a fade under the status bar. Screens that are not tabs
pass `onBack` and keep the 56dp back row above the title. Home puts one icon in the bar, Settings. When the title
scrolls away it rises into the bar and a 16dp scroll fade appears under it. Content goes in as list items with stable
keys, and each item's root modifier starts with `Modifier.animateItem()` (that is what gives it the staggered
entrance); loading, empty and error states are items too, the loading one keyed `"loading"` (use `loadingItem()` or the
same key). The entrance and the count-ups play on the first visit only, not after a rotation, Back or a return to the
tab. After process death the scroll position is restored once loading ends. Content stays clear of the system bars, a
display cutout, a side navigation bar and the keyboard, and an inset a parent already consumed is not added again. A
`bottomBar` slot holds a sticky primary action (onboarding). Never nest a vertically scrolling container inside the
list.

**Snackbar** (`CcSnackbar`). Pass the scaffold a `SnackbarHostState`. It is the app's own row (surface 4, the raised
edge, 8dp corners), with an optional `TextAction`. It sits above the bottom bar (16dp extra on tab screens) and above
the keyboard.

**Navigation bar** (shell, `AppNavigationBar`). Four tabs: Home, Spend, Benefits, Cards (P11). Canvas colour, 68dp, a 16dp
fade above it instead of a line. Selected: a slanted surface-3 block (60x34dp, the brand lean) behind the bold glyph that slides between tabs,
ink icon and label; others faint. Each tab is one target (role Tab) with one press effect, a tint inside the block's outline. Tapping the current tab scrolls its screen to the top.
Settings, "Messages not counted yet", card detail and its "All activity" are not tabs: they slide in, hide the bar and have a back button.
Settings opens from the icon in Home's top bar; the messages screen opens from Settings. An 8dp accent dot on the
Settings icon means there are messages not counted yet (ones the user chose not to send are not counted);
TalkBack hears "Settings, 2 bank messages not counted yet". The dot sits in `IconAction`'s `badge` slot, so it sinks
with the icon. A tapped new-card notification opens the Cards list (7.3).

**Section header** (`SectionTitle`, or `sectionHeader(key, title)` in a list). An iris `SlantTick` (10dp), then the
`Overline` style: 11sp tracked capitals in ink at the gutter, a heading for TalkBack, optional trailing text action
("See all"). Pass the title in sentence case; it is uppercased only when drawn (semantics keep the sentence-case
text). The tick is decorative.

**Card** (`CcCard`). Surface 1, 12dp corners, the raised-surface edge, 16dp padding. With `onClick` the whole card
is one target that sinks when pressed (no haptic: cards open things). One idea per card. Any custom raised surface uses
`Modifier.raisedSurface(shape, color, onClick)`, never its own border.

**List row** (`ListRow`, grouped with `CardGroup`). Leading tile (`IconTile`, `Monogram`, `CardGlyph`, `DateBadge`),
headline (bodyLarge, two lines at most), up to two supporting texts (bodyMedium muted, three lines at most, then
bodySmall faint, two; a payment's line, which ends in its day, up to six, so large text never cuts the day), trailing amount or chip, or
a chevron when it navigates. 2 to 8 rows go in a `CardGroup` with inset hairlines; longer lists are rows straight in
the `LazyColumn`, or `groupedItems` (one `GroupSlice` per row: looks like a `CardGroup`, each row keyed and animated;
see "Grouped rows" in 7.2). Specialised rows: `TransactionRow`, `BalanceLine`, `DueLine`, `KeyValueRow`, `SwitchRow`,
`BreakdownRow`, `StepRow`.

**Stat tile** (`StatTile` in a `StatTileRow`, modifier `tile()`). Label, large tabular value, one supporting line.
Two per row on a phone, never three. Equal heights. No screen uses it now.

**Amount display.** One hero per screen at most, and every hero opens the same way: a `HeroLabel` (the iris
`SlantTick`, then the label in muted `labelLarge`) over the figure in `numbers.hero`. `MoneyHeadline` is that for an
amount: label, hero figure that counts up on entrance, caption. Count heroes (Benefits' visits left) use `HeroLabel` over `RollingCount`. The first run's hero is an amount: `HeroLabel`
over `AnimatedMoneyText`. Card detail's bill (below) has its label without the tick, inside a card. Rows use
`MoneyText` with `CcTheme.numbers.row`, right-aligned. An amount too long for its place is drawn smaller (`shrinkToFitWidth()`); it is never cut, wrapped or ellipsized. Credits: `AmountTone.Credit` (green, `+`). Estimates:
`estimated = true` (muted `≈`) plus "Estimated"/"Expected" in words nearby.

A web name too long for its row ("Streambox.com" at font scale 1.3) goes on at its dot, not inside a word (`RowTitle`).

**Other currencies** (P62, D113, phone-data-model.md 8.8). `Format.money(ForeignAmount)`: the ISO code, a no-break space, the
figure with western grouping and always two decimals ("USD 1,250.00"; "JPY 5,000" when the currency has no smaller
unit). Never a `$`, which says no country.

- *An estimated payment* is an amount like any other, marked the way an estimated balance is: "≈ ₹2,418", whole rupees because it
  is no exact figure (paise only below one rupee), the `≈` muted and read by TalkBack as "about"; a refund "≈ +₹1,721". In the
  quiet text beside it (under the amount on Spend, after the date on Card detail): "USD 25.00". A day total with one in it has the `≈` too.
- *A total* counts it and says so on one quiet line under the figure, `ForeignNote` (bodySmall, muted, never amber): "Includes about
  ₹2,198 we estimated", net of refunds ("Includes refunds we estimated" when more came back). It is on Spend's hero, on Home's spending
  figure, and on Card detail under what was spent since the last bill or this month. On Cards the line "₹4,809 spent since last bill"
  gets the `≈`. While the bank may still post a payment in it, an expected bill says "Your actual bill may be higher."
- *Its sheet* (with large text or a short window all of it scrolls, so "Save" is always reachable) explains it above the field: "USD 25.00 at the European Central Bank's rate for 22 Dec (USD 1 was ₹92.89), plus your
  card's 3.5% foreign currency fee and GST." The rate is per 1, 100 or 10,000 units, whichever is worth a rupee. The end is one of
  four; the others: ", plus 3.5% and GST because we don't know your card's foreign currency fee.", ". Your card adds no foreign currency fee."
  and ". Your bank charged its foreign currency fee separately."
  The European Central Bank is always named: its terms ask for it.
- *With no rate* the payment shows its own currency with "Not in rupees yet" in that quiet text and is in no total. What a total leaves
  out stands on the note's own line: "+ KWD 12.00 not in rupees yet", per currency, net of refunds ("−" when more came back); from the third currency on "and 2
  more currencies". Home then does not compare with last month. A day with nothing in rupees has no day total.
- *A benefit* whose spending has estimates in it says so at the end of its explanation: "We estimated about ₹2,418 of your spending from
  other currencies, so this may change." So one that is unlocked, or a step from it, on an estimate is never a surprise when the bank's figure moves it.
- *Once the bank has said the rupees* the payment shows them plainly, with "USD 25.00" beside it.
- There is no badge, notice or notification, also not when the bank's figure replaces the estimate.

**Balance** (`BalanceLine`, D46/D47), the balance row on Card detail (Cards uses its object form, `CardBalanceRow`, below; Home shows no balances). Label, amount, and a
provenance caption ("Updated 2 hours ago" or "Last bank update yesterday"). Estimated adds `≈` and an
"Estimated" status chip under the amount; the caption does not repeat the word. In lists, pass `name` and `leading`
(`CardGlyph` or bank tile): the name spans the full width above the label and amount, and the glyph top-aligns with
it. Never alert colours, never a "corrected" or "changed" marker.

**Card face and card balance row** (`ui.design/CardFaces.kt`). `CardFace(last4, id, width)` is `CardGlyph` at any
size: same seed, jewel gradient and edge catch, the slant bands (section 6), ID-1 proportions, a faint contact-chip
mark from 56dp, the printed mark top-right from 88dp, `••••` before the digits only from 120dp, pressed-in digits; `sheen = true` sweeps one band of light across it once as it appears during an entrance burst (new
cards only). `CardBalanceRow` is the Cards list row that makes a card read as an object: a 56dp face (`CardFaceRow`;
divider inset `CardFaceRowInset`) or bank tile, the name as the headline (titleMedium), then the balance as secondary
lines: kind left, amount right (`AnimatedMoneyText`, counts on change; drops under the kind when both do not fit), the
provenance across the full width with the "Estimated" chip at its end (or under it when they do not fit; a wallet has no provenance line, so the chip stands at the end, under the amount). Same honesty
rules as `BalanceLine`. Without a balance the second line is issuer and network. A tappable row with nothing else
trailing ends in a chevron. A `footer` slot under those lines holds what matters about the card now (`CardGlance`), at
most three lines, each only when true. They are drawn in this order: its bill ("₹8,450 due today", amber within 3 days,
red once the date has passed; "Expected bill ≈ ₹4,500, due 1 Feb" when the bank has not billed yet and there is something to bill; "Amount not known,
due today"), what was spent ("₹4,809 spent since last bill", net of refunds, else "₹899 spent this month"; left out when
the bill line already says the same figure), the limit left ("₹1,85,500 limit left", `≈` when estimated), and the best
thing it gives ("2 domestic lounge visits left" in accent, else "Spend ₹14,000 more for railway lounge visits"). When
more than three are true they are kept in this order: bill, limit, a benefit ready to use, spending, a benefit to
unlock. A trailing slot holds "Show again" for hidden cards; it moves under the text rather than break a word of it. At the largest text sizes an amount of more than six characters ("₹10,000", "AED 118.50") in a payment or balance row goes under the text too (`amountBelow`).

**Card names** (`Names` in `ui.common`, one rule for every screen). Full name, the first that exists: the nickname; the
catalog product name ("Northwind Aurora Credit"); the bank with the card name the user typed ("Tidewater Summit"; the bank
is not repeated when the typed card name already starts with it); the bank and the kind ("Northwind credit card"); the
kind alone ("Credit card"). The bank is the catalog issuer's short name when the catalog has the card's issuer, else the
name the app ships for that bank or for the bank whose registered sender wrote about the card (D104),
else nothing: a bank is never guessed from a sender (one in another country is called by it, "Other countries"). What the user says about the bank comes before all but the first
(P76): a card they move to another bank has that bank from then on. A product id the installed catalog does
not hold counts as no product here (the stored id is kept). A card whose bank is not known yet carries one caption where
its issuer line would be, "Found in your messages", until the user says which bank it is; where "First seen in an SMS on
21 Dec" already stands (a new card, the "Which card is this?" sheet) that line is enough and the caption is left out. No screen ever prints "Unknown". Used on Card detail, Cards, sheets,
Settings and Benefits. A card still being described in a sheet is named by the same last three steps
(`Format.describedCardName`), so the sheet and the list never differ. One place each, used by every screen: a network's
name (`Format.network`: Visa, Mastercard, RuPay, Amex, Diners), a typed name's length (`Format.typedName`), and the
shared fields `CardNameField`, `NetworkChoice`, `CreditLimitField` (`ui/cards/CardSteps.kt`) and `BillDayField`. Short name: the full name without the issuer prefix ("Aurora Credit"), for rows that share their
width with an amount (Home, Spend). Next to a `CardGlyph` a name never repeats the digits. Text with no glyph beside it
says "Northwind Aurora Credit ending 4401" (`Names.withEnding`); `keepEnding` keeps "ending 4401" on one line. Where space is
tight (bill rows, the payments list, Spend's card chip) the tight form is used, "Aurora ··4401" (`Names.tight`,
`Format.tightLast4`), and TalkBack still hears "ending 4401". The digits are the last four, also for an account known by a longer ending; only accounts of one bank that share them show the whole ending (`Names.ending`, phone-data-model.md 8.7). No other spelling (`x4401`, `•• 4401`, `XX4401`) outside a
bank's own message text; the engine's explanation strings are the exception ("Voice and wording"). Where a name shares one line
with other text and may run short of room (Spend's transaction line, a breakdown row), the presenter supplies the name and the digits separately and the row draws them with `NameWithDigits` (`ui/design/NameDigits.kt`): the name
ellipsizes, the digits never do. Spend's transaction line ("Travel · Harbor ··7720") uses `LeadNameDigits`: one
line while it fits, else the category keeps the first line and the card moves whole to a second, so the name gets
the full width at font scale 1.3. If the name would still lose more than a fifth of itself beside the digits, the
digits take a third line (the name ellipsizes only if a whole line is too short, the digits never). Merchant names go through `Format.merchant` (SMS capitals to title case, acronyms kept) in the
presenter, on every screen. Times are `Format.time` ("3:10 PM" with a no-break space, so AM/PM never wraps alone).

**Due** (`DueLine`). Date badge, card name, "Due in 3 days" (amber at 0 to 3 days, red once the date has passed), amount, "Min ₹1,210" or "Minimum paid". A bill the
app only expects reads "Around 1 Feb", with `≈` and "Expected" under the amount, and is never urgent. A date that has gone by
reads "was due 2 days ago": the app may not have seen the payment, so it never says "overdue". The name sits beside the amount column while it fits there on one line; when it would wrap
(font scale 1.3) it takes the full width and the "when" line and the amount share the line below
(`NameBesideOrAbove`), so a name never breaks unevenly beside a figure.

**Progress toward a threshold** (`ThresholdProgress`, the only one). "₹42,300 of ₹50,000" on the left, "₹7,700 to go"
(accent) or a "Met" chip on the right, 6dp slanted bar (accent, green when met), an optional "Counted 1 Jan – 31 Mar" caption (benefit cards leave it out). When
the top line does not fit (360dp at font scale 1.3 with lakh amounts) the right part drops to its own line. One
TalkBack stop. Earn caps use `EarnCapProgress` ("About ₹320 of ₹500 this month" over a bar, amber once capped); plain
`ProgressBar` for other fractions, with an optional slanted marker tick. Every bar is slanted (section 6, "Slant"): a
parallelogram fill, a 3dp gap, then the rest of the track; no round caps. `SplitBar` is the same: one parallelogram per part, 3dp apart (no screen uses it now).

**Level meter** (`LevelMeter(level, of, height)`, `ui/design/Slant.kt`). The brand mark as a component, for "x of y"
counts: slanted bars stepping up in height (in the mark's steps, each bar 23% of the height taller than the one before;
from five bars on they start at 30%), lit for `level` of `of`; lit bars step from grey to ink and the top lit bar is iris,
unlit bars are the track. **A count of N draws N bars** (`meterShape`), `level` of them lit, so 1 of 2 is two bars with
one lit; 0 left lights none. **An unknown count, or one over 8 (`MAX_BARS`), draws none:** bars standing for something
else would misstate it, and the number beside the meter says it (P16). A single step needs no meter either: every
screen follows one rule, `Format.showsMeter(total)`, a total from 2 to 8. `minBars` no longer pads anything; it
only sizes loading placeholders (`levelMeterWidth(0, …)`). TalkBack keeps the exact range ("1 of 2"). Bar width (20% of
the height) and gap (11%) follow the mark at any height. The meter stands on the baseline of the figure it belongs to
(`Modifier.alignBy { it.measuredHeight }`), right beside it, as the figure's picture; in a "Ready to use" row on Benefits
it leads the line instead. One TalkBack stop with the range. Used by: each benefit card's count (visits left of the
quota, `BenefitRow.countTotal`, 28dp; the second limit when that one holds uses back), the "Ready to use" rows on Benefits (16dp), Home's "Ready to use" headline
(`visitCount()`: cards with visits used up count, locked cards do not) and the Benefits hero (visits left of the visits
these cards give now, `LoungeSummary.quota`, 44dp, or 28dp in the rows of three or four kinds; visits still locked are not part of the scale).
Loading states draw the meter's outline in the skeleton shimmer (`Modifier.skeleton(meterSkeletonShape())`, sized by
`levelMeterWidth`).

**Breakdown** (`BreakdownRow` in a `CardGroup`). Series mark (an 8dp square), label, optional share, amount, 4dp
slanted bar in the series colour. Share and amount sit beside the label while its whole text fits there; otherwise
they move to the line under it, at the end. Colours are series slots: hue `slot % 6`, group `slot / 6`, 30 slots in all, so no two rows in one breakdown ever share
a colour (`seriesColor`). Group 0 is the six series colours; group 1 six in-between hues of the same weight (green,
coral, yellow, cyan, magenta, slate); groups 2 to 4 are hand-set variants of the series hues. Beyond 30 rows the slots wrap and a colour can repeat (accepted; the catalog has 25 categories). No slot is near pure ink
or the canvas and every pair is at least 30 apart in RGB (a unit test holds both, and checks the seed's category list fits). A category's slot comes from a fixed
order: the common ones (telecom, transport, groceries, dining, online shopping, travel, fuel, utilities, pharmacy,
rent, entertainment, insurance) take the first twelve, the clearest, then the rest in catalog order and no category ("Other") last, so it keeps its colour across filters and while rows reorder. A card keeps its card face's hue; a second card of that hue takes the next group (2, 3, then 1), settled over all cards by id so it does not
move with the filters. A card's row passes the name as
`label` and its last four as `digits`, so the name ellipsizes and the digits never do.

**Benefit card family** (`BenefitCard`, `BenefitItem`, `ui/design/BenefitItem.kt`). One benefit on one card, one
anatomy in two arrangements, drawn from the one `BenefitRow` that `CardDetailPresenter.benefitRow` builds, so nothing
is formatted or parsed while drawing. Top to bottom:

1. Header: glyph tile (`BenefitType.icon()`, tinted by `EntitlementStatus.tone()`), `headline` (titleMedium, two lines
   at most) over the `supporting` line (bodySmall muted, four lines at most); on the item, a chevron that turns on
   `gentle`. No chip in the header, so the headline gets the full width.
2. The figure: a `RollingCount`, then (quota 2 to 8) its `LevelMeter` on the same baseline, then the caption ("of 2
   visits left this quarter"; a used-up 0 is drawn muted); else the progress slot (`ThresholdProgress` for spending that
   still counts, else `EarnCapProgress`); else the status chip. A status is never written beside a figure that already
   says it. An unlimited benefit is the word "Unlimited" in the figure's place.
3. `BenefitMore`: why it stands where it does ("Unlocked because you spent ₹61,000 last quarter."), how to use it ("Show
   this card at the lounge."), then faint: where the terms come from and when they were checked ("From Northwind's
   terms, checked 13 Dec. Confirm before you travel.") and "Read the full terms",
   which opens the bank's page.
4. At most one action ("Mark a visit used", see "Marking a use"; secondary button, TalkBack names the card) with the caption ("Use by 31 Dec") at the
   end of its line, or under the button, whole, when both do not fit.

`BenefitCard` shows everything (no screen uses it now). `BenefitItem` keeps `BenefitMore` behind a tap (`AnimatedReveal`;
TalkBack "Show details" / "Hide details" plus the expanded state) and collapses its action row away once the action no
longer applies. Card detail and Benefits both draw `BenefitItem` through `BenefitRowItem`; Benefits' "Ready to use" lists
the same facts as grouped rows, one per card under the benefit's name, with the same `BenefitMore` on a tap. The benefit
is the headline; on Benefits the card is named under it. The engine's own explanation is not shown on these two screens:
`CardDetailPresenter.benefitRow` writes plain sentences from the same figures. Spending that had to happen in a period
already over is never drawn as progress.

**What is listed as a benefit.** Only a rule that gives something: it earns, has a count, or unlocks something at a spend; or
a welcome benefit that says what it gives. The same benefit stated twice is one. The rule is catalog-schema.md 4.2, applied
in one place (`CardBenefits` in `core-benefits`, used by the engine, the card reveal and every "has this card benefits"
question), never per screen; whether a rule is a benefit is never decided by its words. A rule that only says what earns nothing is not listed; its
categories go to "Doesn't earn on" (Card detail). Concierge, insurance, memberships, movie and dining offers describe themselves and are listed without a count; any other rule that only describes something is shown nowhere.

**Benefit order.** `BenefitRow.stage` puts what matters first: NOW (usable), CLOSE (more spending unlocks it), EARNED
(cashback, points, goals reached), ALSO (only described: nothing to count), REST (used up, out of reach for now, only worth knowing). REST is quieter: no figure,
its state in words.

**Bill card** (Card detail). "Left to pay" with a chip on the label's line ("Not paid", "Part paid", "Minimum paid",
"Payment received"; none once the date has passed, because the due line says it), the amount in `numbers.hero`, then date
badge and "Due today" over "Bill of 5 Dec". "Bill details" opens total bill, minimum due and paid so far; it starts open
once the date has passed. Before the bank has billed, the label is "Expected bill", the amount carries `≈`, and there is
no chip. An unknown amount reads "Amount not known". Real and expected amounts are never added together. An expected
bill of nothing is never shown, on any screen: with nothing spent there is no expected bill, no date and no "≈ ₹0".

**Due date of a bill** (`ui/common/Bills.kt`), the same on Home, Cards and Card detail. The date the bank stated for that
bill. Else, by phone-data-model 8.3 rule 8, the days this card's own bills have given; else the user's "Pay by" day,
worked out for that bill alone: the first date after the bill's date whose day of the month is that day, or the month's
last day when it is shorter (a bill of 12 Feb with "Pay by" 2 is due on 2 Mar, one of 12 Mar on 2 Apr); else the bank's
usual days; else no date.

**Benefits layout** (`ui/benefits/BenefitsScreen.kt`). Top to bottom, each part only when it has something:

1. *Hero "Lounge visits left".* One figure per kind the cards have, in this order: "Domestic", "International", "Any airport
   lounge" (one count for both airport kinds), "Railway". One or two stand side by side, each a rolling count, its meter, the
   kind and a few words ("On 3 cards", "₹14,000 more to unlock"); they stack when they do not fit. Side by side, figures stand on one baseline and labels on one line, "Unlimited" included. Three or four are rows of
   one card: the kind and the few words at the start, meter and count at the end, or under them when they do not fit; a word is never broken. Unlimited on any card reads "Unlimited", with no meter, and
   "On 1 card" counts the cards that have it; the counted visits of other cards are in the list below. A guest's visits are
   not in the hero, nor is a benefit that waits for the card's start or bill date: "0" would not be true.
2. "Find a lounge" ("12 take your cards"); "1 new card found" with "Choose your card to see its benefits" (only for cards that
   still need an answer, see "Cards layout"; a card the user said is not listed is never counted here).
3. *"Ready to use"*, grouped by kind, lounges first in the hero's order, then a guest's visits, golf, airport assistance and
   the rest under their own names; one row per card, with its button ("Marking a use").
4. *"Spend to unlock"*, closest first. Spending counted over months that are over is never drawn as progress: such a benefit is in "N other
   benefits" and reads "₹42,000 of ₹50,000 in the last 3 months" ("last month" for one).
5. *"Earned from your spending"*.
6. *"Also with your cards"*, folded: what is not counted (concierge, insurance, memberships, offers), grouped by
   kind, one row per card with what it gives, in full, and the benefit's own title when a card has two of one kind; the bank's condition and the source line on a tap. No count, no status, no button.
7. *"N other benefits"*, folded: used up, out of reach for now.

When the user has cards and none of them has benefits on the list (not listed, or listed by name only): an `EmptyState`,
"No benefits to show yet", "We don't have benefits for your cards yet. Their spending and bills are still tracked." With some
cards listed and some not, the unlisted ones simply add nothing; they are not an error and get no row.

**What a counted benefit says.** An unlimited one reads "Unlimited", with no meter, no "Use by" and no button: there is nothing to
count down. Where a second limit holds uses back the figure is the limit's ("1 of 2 visits left this quarter", "Use by 31 Dec" for that
quarter), and the details say both: "5 of 8 used this year, at most 2 a quarter." The bank's own condition (`note`) stands under the reason, as it is.
Spending that counts only in one region says so ("₹61,000 abroad last quarter", "in India"). An estimate that helped to
unlock a benefit is named (P78), and what could not be counted is too: "1 payment in another currency isn't in rupees yet, so it isn't counted."

**Marking a use.** The button names the thing: "Mark a visit used", "Mark a round used", "Mark a lesson used", else "Mark one used"
(spinner and no second tap while it saves). The message after it, "Marked one visit used on Aurora Credit ending 4401", has "Undo". The benefit's details list this
period's marks, newest first: "Used 12 Dec" with "Remove". A visit counted from a voucher message is not a mark and is not listed.

**Lounge finder** (`ui/benefits/LoungeFinder.kt`, P19). A sheet with a search ("City or airport"; it finds stations and lounge names too) and chips under it: "All",
"Domestic", "International", "Railway", only those that have lounges, and none when there is only one kind. The chips wrap, so every kind is in view; with large text or a short window they scroll with
the list instead of standing above it. When nothing is found the line says what was looked for: "Your cards open no domestic lounge for “Howrah”.", "This card opens" with a card's chip. Rows are grouped by city, A to Z. Each has the glyph of
its kind, the name, one line that starts with the kind of departure ("Domestic · Terminal 1 · BLR"; for a station its name, "Howrah Junction ·
Platform 16"), and a chip per card: its colour, its last four digits and what is left on it ("2 left", "Unlimited", "Not unlocked
yet", "None left"; nothing while it is not known). The count is that of the benefit whose visits the room takes, not of the room's kind. A lounge for both departures says "Domestic
and international" and shows under both chips. Opened from a card, the sheet starts with that card's chip first in the row; a tap on
its cross takes it away. Closing the sheet clears the search and the chips. Which cards open which rooms is decided in one place, `CardLounges` in `core-benefits`.

**A card's benefits** (Card detail). The same rows in this order: lounge visits first, then ready to use, to unlock,
earned, the rest, and last "Also with this card". Under the lounge visits one row, "Lounges this card opens", "23 in 14 cities",
opens the finder for that card. With no lounge known for it: "We don't have this card's lounge list yet. Check with your bank."; when only
one kind is missing the line names it ("this card's railway lounge list"). Visits that only work abroad: "Use your international lounge visits at Priority
Pass lounges outside India." (the kind of visit, the list's name). Both have "Find one" when the list has a page of its own; it opens in the browser. A benefit that runs by card year without the card's
start date keeps its wording for that. After "Doesn't earn on", one quiet line of the same kind when known: "Paying in another currency: 3.5% extra, plus tax"
(0: "No extra charge for paying in another currency").

| In the code | What users see |
|---|---|
| lounge programme, card link, zone, terminal `T1`, `T1C`, `PF16` | "lounge list" only where one is missing; "Domestic", "International", for both "Domestic and international"; "Terminal 1", "Terminal 1C", "Platform 16"; any other terminal as it is |
| `airport_lounge` | "Airport lounge visits" |
| `golf_round`, `golf_lesson` | "Golf rounds", "Golf lessons" |
| `meet_and_greet`, `airport_transfer`, `spa_visit` | "Airport assistance", "Airport pick-up or drop", "Spa visits" |
| `lounge_guest_visit` | "Lounge visits for a guest" |
| `membership_card` delivery | "Use your Priority Pass card. Ask your bank for one if you don't have it." with the name of the rule's list; with no list "Use the membership card from your bank." |
| `concierge`, `insurance_cover`, `membership`, `movie_offer`, `dining_offer` | "Concierge", "Insurance", "Memberships", "Movie offers", "Dining offers" |
| forex markup | "extra for paying in another currency", never "forex markup" |

**Cards layout** (`ui/cards/CardsScreen.kt`). Sections in this order, each only when it has rows: "New card found",
"Credit cards", "Debit cards", "Bank accounts", "Wallets", "Other countries", then "Add a card" and "Hidden · 2" (folded). A wallet's row (P95) is an account's: a tile with the
wallet glyph, the provider's name with no digits, "Balance as of 12 Dec" and the amount. No total adds balances up, and a wallet's is never part of a bank's. An account with a kind has it as a caption under its name ("Kind of account"). One rule decides "new" on every screen (P36): a
card *needs an answer* while it has no card from the list, the user has not said it is a different card of its bank, and it is not
hidden (`Instrument.needsAnswer`; a product the installed list no longer holds counts as none). Only those cards sit
under "New card found" and draw the "Which card is this?" hero; Home's "Finish setting up", Home's and Benefits' "Choose
your card" and Card detail's prompt all read the same rule, so answering once, either way, ends all four. Every other
card, listed or not, sits under its kind with the same `CardGlance` lines: bill, spending, limit, benefit. A card that
is not listed shows the first three and no benefit line. "Add a card" is always there, also
offline; with no cards at all the empty state is "No cards yet", "Add one yourself, or turn on SMS access and
we'll find them.", "Add a card".

**Other countries** (P104; `MoneyAbroad`, phone-data-model.md 8.7). Cards and accounts of banks in other countries stand in one section of their own after
"Wallets", never under "New card found" and never asked "Which card is this?". All draw the balance row: face or bank tile, name, "Available
balance" or "Available limit" with the amount in its own currency ("AED 1,240.50"), and "Updated 3 days ago". After 6 months with nothing heard that line is "No activity since
March 2021". With no balance known the second line is "AED 45.00 spent this month", or that one; the bare code ("AED") is a caption only
where no amount shows it, as on a hidden row. The name is made from the sender, as its messages write it ("Coralis AE credit card"), else the sender's code as it is ("DUNEBK credit card"), in place of the bank. Its own page and "All
activity" are in the currency each message printed: balance, "Spent this month" (another currency beside it: "+ USD 10.00") and every row, a transfer too, with no rupees worked out,
no `≈`, no "Not in rupees yet", no question what a payment was in rupees, no bill, no bill date and no benefits section. No figure, list, choice or bill on Home and Spend knows of it, and nothing adds it there.

**Hiding** (P104). The last action on every card's, account's and wallet's own page is "Hide this card" ("account", "wallet"), a neutral text action. It applies at once, with the message
"Hidden. You can bring it back from Cards." and "Undo"; the action is then "Show again", over "Not counted in your spending or benefits." The one place that lists what is hidden is "Hidden · 2" at the end of
Cards, where "Show again" does the same. There is one meaning of hidden, whichever way it was done. Money paid to something hidden is spending, unless the messages show that it went to a card or account the app knows, hidden or not (phone-data-model.md 8.2): then it stays "To your Northwind card". "This was a spend" on that row changes it, as always.

**Kind of account** (P101; `accountKindLabel`, phone-data-model.md 8.7). An account whose bank calls it one is captioned "PPF", "Sukanya Samriddhi",
"Recurring deposit" or "Fixed deposit": muted text, no colour, no chip, never part of the name, so a nickname does not hide it. It stands under the name on Cards (hidden accounts too) and in
Spend's "Which card or account?", under the bank on Card detail, after the name on "All activity" ("Meridian bank account ending 4082 · PPF"), and first in the line under "To your Meridian account" and in the sheet that row opens ("PPF · Bank transfer · 20 Dec").
An account with no known kind has no caption. The words are string resources.

**Now listed** (P36). When the list of cards gains something that could be one of the user's unlisted cards, one quiet
row appears at the top of Cards and as Home's "Finish setting up" row: "We now list Northwind cards. Is yours one of
them?" (`ListRow`, the card's glyph, a chevron; no banner, no notification, no badge; `Format.nowListed`). It opens "Which card is this?"
for that card: from Home the sheet opens over the Cards tab (`LocalCardQuestion` in `UiScreens.kt` carries the card's
id to `CardsRoute(askAbout)`), because Cards is where every answer to it is saved. At large text the sentence wraps and is never cut. It is offered for a card when the list has a card of its bank and
kind that the user has not already said no to. Picking one keeps the card's name, digits, history, bill date and
everything typed. "It's a different Northwind credit card" says no to every card of that bank and kind the list has now,
whenever it is said, so the row comes back only when the list gains another. Never more than one such row on
screen; the card found most recently first. Nothing is ever matched without the user.

**All banks** (`BankPickStep`, D114). The one way to a card or bank that is not in front of the user: browse them all.
There is no "isn't listed" entry and no field to type a bank in.

- *Banks:* every bank the app knows (`KnownBanks`): those on the list of cards and those of the pack's bank-sender list
  (D104), each once, A to Z, as rows with a chevron. One `SearchField`, "Search banks and cards", past 6 of either.
  A search shows the banks whose short or full name matches, then the cards that do, under "Banks" and "Cards" when there
  are both. Every word typed must be found, in any order, as any part of a word, whatever its capitals and accents, and a
  card is found by its bank too ("northwind aurora"); a card row says its bank ("Northwind · Visa"). Nothing found: "We couldn't find “X”. Try fewer letters."
- *A bank's cards:* "Pick the name printed on your card.", the cards with search past 6 ("Search Northwind cards"), and as
  the last row, in the list and like the others, the choice for a card that is not among them: "It's a different Northwind
  credit card". It stays while a search finds nothing.
- A bank the app does not know cannot be added by hand. Its cards show up from its messages, as "Found in your messages".

**Add a card** (`AddCardSheet`, P14 as revised by P36 and D114). From Cards. It also works offline: the app
brings its list of cards. Steps, each a picker with rows and a chevron, and a tap moves on:

1. *"Which bank is it from?"* All banks, as above; a card found by the search goes straight to step 3. One line stays under
   the list: "Cards and bank accounts also show up on their own from your bank's messages."
2. *"Which card is it?"* That bank's cards, credit first, then "It's a different Northwind card", which asks: "Name on the
   card" (optional, "As printed, for example Summit"), "Credit card" or "Debit card" (`SegmentedControl`, required, no
   default), and "Network" (optional chips: Visa, Mastercard, RuPay, Amex, Diners). A bank with no cards on the list goes
   straight to these questions.
3. *"Last 4 digits"*, as before: required, because they are what a bank message names the card by, so a later message
   lands on the same card. The field is numeric and takes at most 4; "Add card" is always enabled and checks on tap (or
   the keyboard's Done): short of 4, "Enter all 4 digits".
4. *Credit cards only, optional:* "A couple of details, if you know them": "Bill date" (opens the bill date question,
   in this sheet, with the bill date sheet's own title and field, `BillDayField`) and "Credit limit" (a rupee amount). "Skip" and "Done" both
   finish; the card is saved then, so Back still goes one step. Neither is asked for a card from the list, whose bill
   date is asked for where it matters.

Then the reveal. Back goes one step (the system Back too). While the card is being saved the sheet cannot be closed
(`busy`). Closed by a swipe, the scrim or the handle at any other time, it adds nothing and keeps nothing typed: no
"are you sure" (D80). The same holds for "Card details", the bill date and "Which card is this?": only their button saves. If the phone already knows a card with those digits that
could be this one (found in messages, or added before), the sheet says "You already have this card", shows it, and
"Open card" opens it instead of adding a second.

**Pinned row** (`PickerSheetContent(footer = …)`). "Show all banks" is a row of its own between the list and the buttons,
under a hairline. It does not scroll, so it is in view however long the list is and while searching. The card being asked about
sits above the search; with font scale 1.5 or more, or a window under 560dp high, it scrolls with the list and steps aside
during a search, so the list always has room for its rows.

**Which card is this?** (`MappingSheet`, D114). Asks about a card found in messages; opens from Cards, Card detail ("Wrong
card? Change it") and the "Now listed" row. While the bank is not known it opens on all banks ("Which bank is it from?"), and
its search finds cards of the card's kind only. Otherwise it opens on the cards of the card's bank, those a "Now listed"
row offers first, with "Show all banks" pinned below. A bank or a card tapped there opens that bank's cards, the tapped
card picked; "Back" goes one step. A choice is a radio row and is saved by "This is my card"; where the last row is the only
choice it is picked already, and reads "Northwind credit card" after "We don't list its credit cards yet."

Credit or debit is what the messages say. Where that is only the phone's own reading (no template read any of them,
`CardEvidence.kindGuessed`), a folded row "Debit cards" (or "Credit cards") after the last choice shows that bank's cards of
the other kind, with a last choice of its own; a search then looks through both.

"Hide this card" is on the first step, whichever that is; hiding is for a card the user does not want here, never
the way out for one that is not here. Hiding also stops the phone reading the sender the card came from; "Show
again" on the hidden card takes that back (phone-data-model.md 8.5, "Refused senders"). A user who does not find the bank
closes the sheet: the card stays tracked under "New card found".

*Make these one card?* (D114). A card is its bank, kind and last 4 digits, so an answer can make this card one with another
the phone has, for good. Then, and only then, "This is my card" shows one more step before anything is saved: "They'll
become one card with the payments of both. You can't undo this.", first so that it is read without scrolling at any text
size, then both cards (face, name with digits, and "First seen in an SMS on 21 Dec", "Already in your cards" or "Hidden"). "Cancel" is the primary button, "Make them one
card" the secondary one under it. "Cancel" and Back return to the choice as it was; closing the sheet saves nothing. The save looks
once more: when a card with those digits turned up after the sheet had looked (a message read meanwhile), nothing is saved
and the sheet opens again on this question. The end of the sheet shows the card as it now is. This is the
one "are you sure" in the app (an exception to D80), because it is the one thing that cannot be taken back.

*The suggested bank* (P76, `CardBankSuggester`, `SuggestedBank`). A card found in messages from a sender whose bank the
phone knows opens with that bank as the first thing in the list: a tinted block led by the slant tick, "From Northwind's
messages", one TalkBack heading with the line under it. It is a suggestion, never an answer: nothing is saved before
"This is my card". Under it come that bank's cards of the card's kind; when a message names the card's network, those on
that network first. The second line:

| When | Line |
|---|---|
| The bank has several cards that fit | None: its cards follow |
| Exactly one card fits (kind, and network when stated) | "Is it this one? Check the name on your card." The card is already picked; the user still taps "This is my card" |
| The list has none of that bank's cards of this kind | "We don't list its credit cards yet." The one choice under it, "Northwind credit card", is already picked |

With large text or a short window the sheet leaves out "Pick the name printed on your card." here, so that the bank's first card
is in view under the block.

A card the user has already said no to is not picked for them, and nothing is picked on a "Now listed" row. During a
search the block steps aside. "Show all banks" is always in view, with this bank first ("Sends this card's
messages"). The bank the user picks then stands for good, on
every screen, and the same messages keep landing on the card (phone-data-model.md 8.7, "The user names another bank").

**All activity** (`CardActivityScreen`, P100). Everything that happened on one card, account or wallet, opened by "See all" on Card
detail and closed by Back, which returns to where Card detail was. Title "All activity", under it the card's name with its ending. Newest first
(`EVENT_ORDER`), one section a month: the header is "December", with the year when it is another one ("December 2025"), and the rows are
lazy grouped rows. Row, sheet, message and "Undo" are Card detail's own (`ActivityRow`, `OwnMoveSheetHost`), so a
payment reads and behaves the same in both. The line about money to the user's own cards, accounts and wallets stands above the first month here,
because nobody reaches the end of a list this long. No totals, filters or search. Empty: "No activity yet". A card that
became one with another is followed, as on Card detail, and the list stays in view meanwhile.

**Card reveal** (`CardReveal`, P18). Adding a card and identifying one both end on it: the card face large, a check, its
name, up to 5 of its benefits rising in one by one (then "And N more in Benefits"; with none, "We don't have benefits
for this card yet."), and "Done". A card that is not listed, and one the list knows by name only, end the same
way, with one more line under that sentence: "Its spending and bills are tracked." The reveal never says why benefits are
missing and never asks for anything.

**Card detail** (`ui/carddetail`). Besides the bill card: what was spent since the last bill, the billing cycle, limit or
balances, benefits, and recent activity (dates without times). Money moved to a card or account of the user's own (phone-data-model.md 8.2)
is a row there that says where it went, "To your Northwind card", with the `Send` icon in a neutral tile instead of initials and the amount in ink; it is in no spend figure. A card payment into the user's own wallet reads the same way ("To your Harbour Pay wallet"), but stays in that card's own figures, as it is on its bill.
A tap on such a row opens a sheet (`OwnMoveSheet`, P98): the row's title, why it counts as it does ("Not in your spending, because your Northwind card received the
same amount."), the payment on a tile (`SheetSubject`: its icon on surface 3, the amount, "Paid to Sample Painters" when the message names somebody, and how and when) and one `SecondaryButton`, "This was a spend". It applies at once: the sheet closes, the row becomes a
payment like any other, and the message "Now counted in your spending" has "Undo" (the other way: "No longer in your total spending"). On an account that is in no total (hidden, or of another country) the words leave "your spending" out: "Not counted as a spend, because …", "Now counted as a spend", "No longer counted as a spend". The same tap then offers "This went to my Northwind card". Spend's sheet for that payment has it too, as a text
action under the tile. The rows have no chevron, like Spend's payments, because it takes room from the title at large text; one quiet line under the list says it: "Money to your own cards,
accounts and wallets isn't in your total spending. Tap one if it was a spend." TalkBack hears "Change how it counts". Words: `OwnMove`.
"Recent activity" has the 20 newest rows. When there are more, its header has "See all", which opens "All activity" (below).
A wallet (P95) opens on its balance like an account: "Balance as of 12 Dec" as the hero, what was spent from it this month, and its payments, refunds,
"Added" and "Cashback" ("15 Dec · expires 3 Jan"). It has no bill, benefits, "Which card is this?" or list of senders. While a credit card's bill date is unknown, "Set bill date"
opens the same sheet as Settings (`StatementDaySheet`). A benefit that follows the card year has no action, because
nothing can set a card year yet (decisions.md Q9). The benefits section is always there for a card: for one with no
benefits on the list it is one line, "We don't have benefits for this card yet.", and, when the card is not
listed, a text action "Is it listed now? Choose your card" (the "Which card is this?" sheet). The "Which Northwind card
is this?" prompt shows only while the card needs an answer ("Cards layout"), and always opens the sheet, never the
Cards tab. For a card that is not on the list (added that way,
or answered "It's a different Northwind credit card"), "Card details" opens a sheet to change what the user typed: name on
the card, network, credit limit. A card from the list has no "Card details":
the list supplies all of it, and "Wrong card? Change it" is its way to change. Every field is optional, and one left
empty takes away what was typed before. When an answer here makes the
card one with another the phone already has, the screen follows the card that was kept, and so does every saved
back stack (`ShellNavigator.cardMoved`, kept by the shell for all tabs): whether the answer was given here or on Cards,
also after the app was closed in the background, a card page never ends on "This card is no longer here" because of the user's own answer. A typed credit limit shows as "Credit limit ₹2,00,000, set by you" beside
the limit left that the bank's messages give; the app never works one out from the other. For a card whose bank is not
on the list, the bill date sheet has a second, optional field, "Pay by" (a day of the month, "Set by you"), so an
expected bill can have a date; without it an expected bill shows no pay-by date, and none is ever assumed.

Under the last benefit, one quiet line when it applies: "Doesn't earn on: Fuel · Rent · Taxes" (bodySmall, muted, on the
canvas, like the senders note), the categories the card earns nothing on (catalog-schema.md 4.2, "Not earned on"), A to Z.
What the bank says for the whole card (`product.not_earned`, D107) is on the same line, so a card with no benefits listed
can have it too, under "We don't have benefits for this card yet.". There is none on Home or Benefits. The merchant
codes the bank names follow their category in brackets, and codes of no category on the line come last by name:
"Doesn't earn on: Rent (6513) · Parking (7523)" (data-pack.md section 9). In a benefit's own details they are in words,
"Counts: Fuel (codes 5541, 5542)." and "Doesn't count: Rent (code 6513)."; "Counts" is there only when the bank names codes,
because the benefit's title already says what counts. Codes are plain text, never a chip or a link. At most five a
category and five after the categories, then "and 3 more".

"Who tells us about this card" (`SendersSection`, phone-data-model.md 8.7, "Own reports") follows recent activity, and only
when some sender's messages are left out or more than one counts because the user said so. One row per sender, the counted
ones first: its id as the messages show it, "Counted" or "Not counted", "3 messages", and a text action: "Count", or "Stop
counting" while another one still counts. Below, one line: "Count a sender only if it is this card's bank. A shop or app may
repeat the same payments." Where the bank's own sender is on the list there is no action, and the line is "Only messages
from your bank's known senders count. The others may repeat the same payments." A tap applies at once, can be taken back the
same way, and changes every total with it.

**Card glyph row** (`CardGlyphRow`, `ui/design/GlyphRow.kt`). A compact "these cards" summary: up to three
`CardGlyph`s (`GlyphFace(last4, id)`) 4dp apart, never overlapping (so every card's digits stay readable), then a faint
`+2` for the rest. One TalkBack stop ("3 cards"); the rows it summarises carry the detail. Used by Home's benefit
headline on its folded "Which cards" row.

**Home layout** (`ui/home/HomeScreen.kt`, P12). Three answers, in order: what you spent, what is due, what your cards
give you.

1. Hero: "Spent this month", the same total Spend opens with, on the canvas. One caption: more or less than by this time
   last month (only when the phone has messages from before last month began), else the dates covered, or that messages are
   still being read (with the reading progress, below). "See where it went" opens Spend. Beside it, "2 messages not counted" when this
   month has unread messages, declined ones included; it opens "Messages not counted yet".
2. SMS access off: a `Banner` with "Turn on SMS access". It asks Android; if Android no longer asks, it opens the app's
   page in system settings.
3. "Bills to pay" (only with a credit card): bills the bank has texted, soonest first, three then "See all". A bill the
   app only expects follows in the same card as a quiet row, only when due within 21 days, at most two. The two are never
   added together.
4. "Ready to use" (only with a card; "See all" opens Benefits): one headline card with the count in `numbers.large`, its
   level meter, label and summary ("Unlimited" with "On 1 card · 2 more on other cards" when a card has no limit), then up to two other benefits as rows. With several cards the per-card rows fold under a
   "Which cards" row (`CardGlyphRow`, `AnimatedReveal`, toggle haptic; items below follow through `ListFold`). With no
   known card it asks "See your cards' benefits", with "Choose your card", but only while a card still needs an answer
   ("Cards layout"). When every card is answered and none has benefits on the list, the section is left out: Home does
   not ask again and does not explain.
5. "Finish setting up": at most one row, the first that applies: which card is this (a card that needs an answer), a
   card the list has since gained ("Now listed"), or add your bill date. "Spend to unlock": at most one card
   (what to spend and by when, what it gives, the card, a bar), shown only from 80% of the spend needed.

With SMS access off and no spending ever seen, there is no spend hero: the screen leads with the benefits, then the SMS
banner. Balances live on Cards. Empty states: SMS off ("Turn on SMS access" and "Add a card"), still reading messages, no
cards found. Filmstrips: `motion_home_breakdown_expand`, `motion_home_loading_to_content`.

**Spend layout** (`ui/spend/SpendScreen.kt`). The total for the period and its dates; filter chips in the order clear,
period, category, payment, card (category and payment only once picked); "Where it went", one breakdown with a Category /
Card / Payment switch, five rows then "See all"; "All payments" by day; a footnote on what is left out (card bill
payments, transfers to the user's own accounts and wallets, also when a card put the money in the wallet, bank fees). A payment in another currency is an estimate until the bank says its rupees, or "Not in rupees yet" ("Other currencies").
Tapping either opens the same sheet as any payment, which then starts with
"Amount in rupees": one number field with `₹`, "Save", and "Type it from your card bill. It then counts instead of our estimate." ("It then counts in your totals." when
there is none). Above it stands how the estimate was made. Removing a typed value says "Removed. Streambox.com counts as our estimate again". A value typed
earlier is there to change, marked "Set by you for USD 25.00", with "Remove". A payment whose rupees the bank stated has no such field.
Every breakdown row is tappable, ends in a chevron and narrows the screen to that one; a picked
category adds a chip that opens the category sheet ("What you spent on"). A transaction's tile takes its category's
colour. Hidden cards, and those of other countries, are left out of every total, list and choice; a UPI payment reported by both a hidden card and a visible account still counts once, on the visible one.

**Disclosure** (`DisclosureRow`). Detail that most visits do not need (a bill's statement total, minimum and payments;
the Cards list's "Hidden · 2" header)
waits behind a 48dp row inside its card: muted `labelLarge` label, faint chevron, a hairline above it; the detail
opens below in an `AnimatedReveal`. With `supporting` the row reads as a list row (ink title over a muted line, two-line
height); `trailing` sits before the chevron; `contentPadding` and `shape` fit a row that fills its card edge to edge.
A press only tints. Home's "Which cards", the licence rows and Diagnostics are the same component. Caller owns the
state with `rememberSaveable`; TalkBack hears a button with "Expanded"/"Collapsed", and `expandLabel` /
`collapseLabel` name the action.

**Chip.** `StatusChip`: 24dp, 4dp corners, tinted by tone, not interactive. Interactive chips share one shape
(`ControlShape`, `Sizes.chip` 36dp, inside a 48dp target; solid ink when on, a quiet surface-2 chip when off, hairline-outlined in light): `SelectChip` picks one of a
few values in place (role tab); `PickerChip` is a filter that opens a picker sheet, showing the current value and a
down chevron (role dropdown; "on" means a non-default value, such as one card instead of all; long labels ellipsize).
Put either in a `ChipRow`: horizontally scrolling, aligned to the gutter, edges fading where more chips hide. Spend's
filters are `PickerChip`s: period and card always, category and "How you paid" only while one is picked. Do not use Material `AssistChip` or `FilterChip`.

**Segmented control** (`SegmentedControl`). Two to four named values of one setting in a surface-2 track (4dp
corners); the selected value sits on a raised surface-4 block (2dp corners) that slides on a spring. Each segment is a 48dp tab;
a press only tints the block's shape, and a change gives a tick. Used by Settings →
Theme.

**Settings** (the layout of the Settings screen). Opened from Home, with a back button. Only what a cardholder would
change, one card per group, in this order: Your messages (SMS access as it stands, opening Android's settings;
"Messages not counted yet" with a quiet count; when past messages were given up, a plain row that is not a button, "2 past messages
are missing", "We couldn't read them, so some spending may be missing."; "Your messages stay on this phone"), Bill dates (each credit
card's date in words with "Estimated" or "Set by you"; tap opens the bill date sheet, "What day does this bill arrive?"; with no credit card, "Your
credit cards show here once you add them or we find them in your bank SMS."), Notifications (on or off,
opening Android's settings), Appearance (Theme segmented control),
About (brand mark, app name and version; an "Update card info" row with when it was last checked, which shows busy
("Checking…") when tapped and ends with a snackbar and `confirm()` / `reject()`; offline it says "You're
offline. We'll check when you're connected.", and after a failure the row says "Couldn't check. Tap to try again."; "Privacy
policy", "Opens in your browser", which opens https://cardmaxxing.thecodepapaya.dev/privacy-policy.html (`PRIVACY_POLICY_URL`,
the same page in every build; the app holds none of its text) and, when nothing can open it, says "Couldn't open the privacy
policy. Check that your phone has a browser."; Open-source licences, a sheet with one
disclosure row per bundled font whose OFL text, read from `assets/licenses/fonts/`, springs open). Say "Checked",
never "Up to date": later checks may have failed unseen. A failure says what to do, never the cause.
When the app's data can't be read, the whole screen is an `ErrorState`: "Couldn't open your settings", "Give it another try."
In debug builds only, seven taps on the version row (snackbar "Diagnostics on"; kept until the app's process ends) add a
"Diagnostics" disclosure at the bottom (`SettingsUiState.showDiagnostics`, P15):
billing-cycle confidence (nowhere else, D23), "Data version" (the data pack's version and date, and how many SMS formats it has) and the on-device model. `AnimatedReveal` springs it open and
the entrance burst reopens. Items below the reveal follow its height through the scaffold's `ListFold`.

**Review** (screen title "Messages not counted yet"; opened from Settings or from Home's "not counted" note, with a back
button). It is optional and says so: "It's fine to leave them." No hero count, no stage or number of tries, and no reason,
with two exceptions: "We couldn't tell which card or account this is for." and, for a message the phone itself has not
tried yet, "Your phone is still getting ready to read this one." (P30). The latter sits under "We'll keep trying", with
"Skip" only: a copy is not offered before the phone has tried. Order: the privacy line, "Is this your account?", "You can help with these" (messages
where a copy could help), "We'll keep trying" (the rest), "You chose not to send" ("Send after all"). A card shows the
sender, what the message looks like ("Looks like a refund"), the time, the message, and "Skip" beside "Help us read it". A
long message scrolls inside its card (at most 220dp tall). "Help us read it" only opens the copy; it sends nothing. The
send sheet cannot be dismissed while it is sending.

**"Is this your account?"** (P105; phone-data-model.md 8.7). The first section of Review. One card per account, with the
newest message about it: the bank's monogram, "Northwind bank account ending 7314" ("Bank account ending 7314" when the
bank is not known; the whole ending when another account there ends in the same four digits), the message, "2 more messages
are about this account.", and "Skip" beside "Answer". Skip skips all of them. Answer opens a sheet with the message and two
`ChoiceRow`s, saved with "Save" and never on first tap, as in "Which card is this?":

- "Yes, it's my Northwind bank account", or "… ending 4082" when the ending can only be that known account, printed with
  more digits. A hidden one says that it stays hidden. A yes that cannot be undone says "You can't undo this." under it.
- "No, it's not mine": "We won't ask about it again."

No digits are ever typed. The sheet closes at once and "Answer" shows its spinner until the card leaves. The message that
follows has "Undo", except when the yes joined an account that was there already. Accounts answered with no are listed last
under "Not your accounts", also below "All caught up", each with "Ask again". Home and Settings do not count their messages.

**Banner** (`Banner`). Tinted container (8dp corners), glyph (top-aligned with the first line of text, not centred on
the block), optional title, body, one text action: beside the text, centred, while that costs the text no extra line;
otherwise (font scale 1.3, long copy) under the text, its label lined up with the text (`ActionBesideOrBelow`,
`ui/design/AdaptiveRow.kt`, which Benefits' new-card row and
"Mark a visit used" also use). For things the user can act on, such as a new card, SMS access or no connection, and data still on
its way. Unread messages are not a banner. Not dismissible by swipe; never for balance re-anchoring.

**SMS bubble** (`SmsBubble`, `MarkedSmsBubble`). A bank SMS drawn as a received message: surface 2, sender caption,
body text; only synthetic examples or the user's own messages on the phone. `MarkedSmsBubble` adds accent-container
highlights on the character ranges the app reads (amount, card digits, merchant, date); they sweep in left to right,
one after another, as its `progress` lambda goes 0 → 1 (draw phase only; omit it for the settled state). Onboarding
uses it for the SMS → transaction moment: marks sweep, a 2dp accent line draws down to the transaction row, the row
rises in, then the "No sign-up. No bank login." caption fades in (`ui/onboarding/SmsTransform.kt`, filmstrip
`motion_onboarding_sms_transform`).

**First run** (`ui/onboarding`, P13). Each page has one idea and one thing to do. It never shows how the app works
(downloads, message formats, the phone's AI model) and has no step counter. The one count is how many messages have been read (owner, D99).

1. *Welcome*: "Your cards, in one place", the SMS → transaction moment, "Get started".
2. *SMS access*: "Your bank's texts do the work", two privacy points (`PointRow`: nothing is shared unless you say so;
   your messages stay on this phone), a "Privacy policy" `TextAction` under them (the same page and the same words when it
   can't be opened as in Settings; it stays after a refusal), "Allow SMS access" or "Continue without SMS". Only SMS is
   requested here. A refusal shows a warning `Banner` on this page.
3. *Without SMS*, only if chosen: what still works (cards added in the Cards tab), what stays empty, and that SMS access
   can be turned on from Home later. "Open the app", with the SMS request as the secondary action.
4. *Finding your spending*: the hero is the user's own money. While messages are being read only this month's figure is
   shown ("Spent this month"), with words until there is one; once everything is read it may be the latest month found
   ("Spent in August 2026"). The reading progress (below) shows while more may turn up. Below it, the cards found so far
   (up to four, `CardGlyph` rows). Never a zero for a figure not found yet. A low battery is not
   mentioned, because reading no longer waits for it (D99). "Start now" is available throughout; when everything is in, the title becomes "You're all set" and the
   button "See my spending" (or "Open the app" when no spending was found). If some messages could not be read because of
   an error, it never says it is done: "Almost there" with "Couldn't get all your past spending" and "Try again". Messages
   given up after several tries are named under "You're all set": "We couldn't read 2 past messages, so some spending may
   be missing." If the app's own data can't be opened, the title is "Almost there" and the hero says "Couldn't open your
   spending", "Your messages are safe. Give it another try." with "Try again"; the intro pages, which need no data, are not
   affected and "Start now" still works. None of this waits for a connection: the app brings its
   list of cards, so there is no word about downloads here. Cards
   of banks the list does not have show in the rows like any other. Notifications are an optional card here, with
   their reason.

Onboarding runs outside `AppShell`, so `OnboardingScreen` provides `LocalContentColor` (`onBackground`) itself.

**Bottom sheet** (`CcBottomSheet`). Replaces dialogs for choices and confirmations; opens fully, no half state. Its
whole look comes from `SheetSurface`: surface 1 with the raised-surface edge, `Radii.xl` (16dp) top corners, one drag
handle (40x4dp, 2dp corners, outline at 50%, 12dp above and 8dp below), over the sheet scrim (36% light, 70% dark), at
most 640dp wide. The surface reaches the bottom edge of the screen; `SheetSurface` pads the content above the navigation
bar and the keyboard. The handle is a "Close sheet" button. TalkBack announces the sheet's title as the pane's name. Its
title, body and actions enter in turn as it opens.

Three forms:

| Form | Open while | Used by |
|---|---|---|
| `CcBottomSheet(onDismiss, busy, content)` | composed | Spend's period, card, way of paying, category and category filter sheets |
| `CcBottomSheet(visible, onDismiss, busy, content)` | `visible` | "Add a card", "Find a lounge", Settings' licences |
| `CcBottomSheet(item, onDismiss, busy, content)` | `item` is not null | "Which card is this?" (Cards and Card detail), Review's send sheet and "Is this your account?", the bill date (Settings and Card detail) |

- With `visible` or `item`, the sheet must stay composed (never inside an `if` or `?.let`): when it closes it keeps its
  last content and slides away.
- With the `onDismiss`-only form, content that finishes on its own closes through `LocalSheetClose`; removing the sheet
  from composition makes it vanish in one frame.
- While `busy`, a swipe, the scrim, the handle and Back do nothing.

Inside, one of two layouts, both with a semantic-heading title (headlineSmall) and optional supporting text:

- `SheetContent`: scrolling body, actions stacked full width at the bottom (primary first). A hairline marks the
  actions only while body content is scrolled under them. Used for confirmations and forms (Review's copy, the bill date). In Review, "Send this copy?" shows the copy
  in readable words, with a tinted word where each detail was hidden, then what else is sent (the sender's name and the
  type of message), "See the exact text" (the exact text that would be sent, stand-ins highlighted, `CheckedScrubbedText`)
  and the original message. The user is asked to check for their name, because the rules can miss one. The safety check is
  the shared scrub rules (`ScrubRules`, D68). Tapping "Send copy" is the consent: one tap, no switch (D80; no screen
  adds a confirmation toggle or an "are you sure" step beyond the one action, except "Make these one card?"), and it covers one attempt only. "Not now"
  closes it. A copy that fails the check is titled "We can't send this one" and offers only "Close". While sending, the primary button
  shows its spinner; the result then swaps in for the whole sheet with a popping glyph and `confirm()` or `reject()`. Outcomes include the phone
  having read the message itself ("we didn't send the copy"), the message having changed ("Have another look before
  sending.") and the app already reading that message in the background ("Still reading this one", "Try again in a
  moment."; neutral, nothing was sent). If the message was read or skipped while the copy was on its way, it says "This one
  is already sorted" and that the copy may already have been sent, with no haptic. Only the exact text on screen can be sent, and only for that message. The
  result never claims that nothing was sent and never promises an automatic retry: the app cannot tell the first and does
  not do the second.
- `PickerSheetContent`: pick one from a list that may be long. A fixed `header` (a `SearchField`), a lazy list (its last
  row fades out at the bottom while there is more below; no hairline; no `animateContentSize`, which with a search field
  in the header left the sheet's first frame blank) of
  `ChoiceRow`s (radio mark, tinted when selected) under optional `pickerGroupLabel`s, optional actions under a
  hairline. `holdHeight` keeps the sheet at full height while a search is active. Used by every picker (Spend period,
  card, way of paying, category and category filter; "Find a lounge"; "Which card is this?"; the first two steps of "Add a card"). Spend's category sheet lists the catalog's categories (25 today)
  in two groups: "Your categories" (categories the user's spends and refunds already carry, most used first, ties A to
  Z) then "More categories" (A to Z by name), then "Other". The labels show only when both groups have rows.
  Category names on screen come from `Format.spendCategory`, which words some catalog names more plainly ("Phone and internet").
  The order comes from all spends, not the filtered ones, so it does not move with the filters. Categories have no
  glyphs; a category's colour in the breakdown is its place in the catalog list (a series slot: hue and tone, never repeated).

Content that finishes on its own (a success view's "Done", a choice) closes the sheet through `LocalSheetClose`, so it
slides down before its `onDismiss` runs. It is null in `SheetPreview`; fall back to the caller's dismiss.

Previews, screenshots and the gallery draw an open sheet in place with `SheetPreview(behind = { screen }) { ... }`,
which uses the same `SheetSurface` and scrim; never hand-draw a sheet frame.

**Buttons.** `PrimaryButton` (inverted ink, 4dp corners, 52dp, one per screen or sheet), `SecondaryButton` (surface 3
in dark, white with a hairline in light, 4dp corners, 48dp), `TextAction` (accent SemiBold text), `IconAction` (48dp
target, 8dp-cornered press area, with description). All are built on `clickable` (no Material buttons), so they get the
press sink; primary and secondary add a tap haptic, text and icon actions none. All take `enabled` and `loading`; all
but `IconAction` count a double tap once (7.4). `IconAction` has a `badge` slot drawn over the icon, which sinks with
it. Disabled: the primary button is a 12% ink fill with a muted label; the secondary button's fill and edge fade to 0.38
with a muted label; text actions are 70%; rows, icons and switches are 0.38.

**Inputs.** `SearchField` (48dp, 4dp corners, container colour, clear button; an accent edge when focused, and the
keyboard's Search key puts the keyboard away). Other text fields: Material
`OutlinedTextField` with `shape = MaterialTheme.shapes.medium`.

**Empty state** (`EmptyState` for a whole screen or section, `InlineEmpty` for one sentence in a section). A 56dp
`MeterGlyph` that pops in (`MeterMood.Empty`: four dim bars, the outline at 40%; `MeterMood.Done` for "All caught up": the full mark,
lit bar by bar), `titleLarge` title, one short sentence that says what will appear, at most one secondary action.

**Copy.** See "Voice and wording" at the top.

**Error state** (`ErrorState`). A 56dp `MeterGlyph(MeterMood.Error)` that pops in (dim bars, the top one red: the
meter that stopped short), plain title, one short sentence on what to do (or that nothing was lost), "Try again". Every screen that reads the
app's data has one (onboarding shows it in its hero): a failed read never closes the app, and "Try again" reads afresh.

**Reading past messages** (`ReadingProgress`, D99). Shown wherever the first import is visible: onboarding's setup page, and
Home while it still runs (under the hero, or in the "Finding your cards" empty state). `WorkingBar(fraction)` over one
line of `bodySmall`: "Read 1,240 of 3,800 messages" and a bar filled that far once the total is known; before that the moving
bar and "This can take a few minutes." (left out where the text above already says it; its line stays). Both states have the same height, so nothing
jumps when the total arrives. The count is how far reading has got in the phone's inbox, not how many were from banks, and carries on where it was
after the app is reopened. The line shrinks to fit (`shrinkToFitWidth`) and is never cut. TalkBack reads the bar's
value and the line when focused; neither is a live region, so updates are not announced. The bar moves in whole percents.

While reading runs, Android shows the same thing as a notification: "Finding your spending", "Read 1,240 of 3,800
messages" with a bar, or "Reading your bank messages" with a moving bar before the total is known. Its own channel, "Reading past
messages" (low importance: no sound, no badge). It cannot be swiped away on phones that honour that, holds counts only (no
sender, amount or card), opens the app where it was, and goes away when reading ends or stops. There is no "done" notification: new
cards are announced as before. No new permission is asked for it: without notification permission reading runs just the
same, unseen. The optional card on the setup page stays the only place that asks.

**Skeleton** (`ScreenSkeleton`, `SkeletonRow`, `SkeletonLine`, `Modifier.skeleton()`). Every loading state. Shapes
match the content they replace. No centred spinners; a spinner appears only inside a button or row that is working or a
running `StepRow`. Work of unknown length shows `WorkingBar()`, a thin slanted bar whose lit stretch moves back and forth
(still when motion is reduced); `WorkingBar(fraction)` is the same bar filled from the start, once the length is known.

## 9. Accessibility and performance rules

- Touch targets 48dp minimum; rows are one target (`clickable` on the row, `mergeDescendants`).
- Headings: `LargeTitle`, `SectionTitle` and sheet titles are semantic headings.
- Amounts read naturally ("about ₹42,300", "plus ₹50"); progress exposes `progressBarRangeInfo`.
- Check layouts at 360dp width and font scale 1.3 (the screenshot helper renders both). Text may wrap to two lines;
  amounts never wrap (`softWrap = false`) and scale down when short of room, so give them room.
- The new sheets and states of "any bank, any card" are also rendered at 320dp and font scale 2 (`captureTight`): a
  question or a sentence the user must read to the end wraps and is never cut (`ListRow(headlineMaxLines,
  supportingMaxLines)`; the "New card found" face shrinks to 64dp above font scale 1.5), and a sheet scrolls.
- UI state classes are immutable `data class`es of display strings and primitives; formatting happens in presenters,
  not in composition. Lists are `List` built once per state.
- Every lazy item has a stable `key` and a `contentType`. Use `derivedStateOf` for scroll-derived flags.
- Animated values use `animate*AsState` or `Animatable` and are read only in draw-phase lambdas (`graphicsLayer {}`,
  `placeWithLayer {}`, `drawBehind {}`, `drawWithContent {}`, `BasicText(color = { … })`), so animation never
  recomposes or relays out. Keep composables skippable: parameters are immutable data, strings, primitives or stable
  lambdas.

## 10. Screenshots and filmstrips

JVM rendering with Roborazzi 1.82 on Robolectric 4.18 native graphics (SDK 37), no device needed.

- Harness: extend `ScreenshotTest` (`app/src/test/.../ui/design/Screenshots.kt`; it carries the Robolectric
  annotations and a Compose test rule) and call `captureVariants(name, heightDp = null) { ... }`. It renders 360dp
  wide at 2x in four variants: dark (the default theme), light, and both at font scale 1.3, each in a fresh
  composition, after Compose is idle, with motion reduced (entrances, counts and shimmer are at their end state). The
  window is 360x800dp (`PHONE_QUALIFIERS`); a taller capture needs a taller window on the test method,
  `@Config(qualifiers = "w360dp-h<height>dp-xhdpi")`, and fails with that hint otherwise.
- Blank guard: every image is checked (the written PNG when recording, an in-memory capture otherwise). A fully
  transparent or single-colour image fails the test at once, with no second try, so nobody reviews a blank render.
- `captureTight(name, heightDp) { ... }` adds one image, `<name>_w320_font200.png`: 320dp wide at font scale 2, dark.
- A modal sheet opens in its own window, which a JVM capture misses: render sheets with `SheetPreview` (see
  "Bottom sheet").
- Render: `cd app && ./gradlew :app:recordRoborazziDebug` (narrow with `--tests '*YourScreenshotTest*'`).
- PNGs: `app/app/build/outputs/roborazzi/<name>_dark.png`, `_light.png`, `_dark_font130.png`, `_light_font130.png`.
- `./gradlew :app:testDebugUnitTest` runs the same tests without writing images.

**Filmstrips (motion without a device).** `captureFilmstrip(name, frames, heightDp, dark, action, events) { content }`
renders with motion on, stops Compose's clock (`mainClock.autoAdvance = false`), steps it to each time in `frames`
(default 0, 50, 100, 150, 250, 400, 700 ms) and writes the frames side by side, labelled, to
`app/app/build/outputs/roborazzi/motion_<name>.png` (when recording). Without `action` the strip shows the content's
first appearance (entrance, count-up). With `action`, the content first settles, then `action` runs at 0 ms (change a
state, or press: `composeRule.onNodeWithTag("x").performTouchInput { down(center) }`) and `events` run later actions
at their times (`120L to { …performTouchInput { up() } }`). The design system's strips are in `MotionFilmstripTest`
(`home_entrance`, `money_count_up`, `skeleton_to_content`, `press_button`, `press_row`, `content_swap`,
`reveal_in_list`, `press_grouped_row`, `sheet_open`, `nav_indicator`, `nav_detail`, `nav_tabs`, `meter_fill`,
`meter_step`). A screen agent adding motion of its own adds a test to its screen's screenshot class that
calls `captureFilmstrip`, opens the strip and checks: nothing appears or vanishes between two frames (no pop), most of
the travel happens early (decelerating), leaving is faster than entering, and the last frame equals the static render.
Settings adds `settings_advanced_reveal` (from a state with `showDiagnostics = true`), `settings_sync_result` and `settings_theme_crossfade` in
`SettingsScreenshotTest`. Modal sheet windows cannot be captured; `sheet_open` animates `SheetSurface` with the same springs instead.
