# UI design system

Last updated: 2026-12-23. Binding for every screen in `app/` (D58). Code: `app.cccompare.android.theme` (tokens) and
`app.cccompare.android.ui.design` (components). If a screen needs something this document does not cover, add it to
the design package first, then use it; do not hand-roll a one-off.

## 1. Principles

1. **Money is the content.** The figure the user came for is the largest thing on the screen, in tabular figures with
   Indian grouping (`₹1,02,000`). Everything else supports it.
2. **Calm.** Neutral surfaces, one accent, colour only where it means something. No gradients on surfaces, no shadows,
   no decorative illustration.
3. **Honest.** An estimate always looks like an estimate (`≈` plus "Estimated" or "Predicted"). Provenance is always
   one glance away. Re-anchoring a balance is never shown as an alert (D47). Billing-cycle confidence appears only in
   advanced settings (D23). Scrubbed text is shown before anything is sent (D42).
4. **Generous.** 20dp screen gutter, 24dp between sections, 16dp inside cards, rows at least 56dp.
5. **Accessible by default.** 48dp touch targets, WCAG AA contrast, survives font scale 1.3 at 360dp width, sensible
   TalkBack order.

## 2. Colour

Fixed palette; dynamic colour is off (`CcCompareTheme(dynamicColor = false)` is the default). Wallpaper colours would
break the meaning of green and amber, and the fixed palette is tuned for contrast. Light and dark are both designed,
not derived. Read Material roles from `MaterialTheme.colorScheme` and app roles from `CcTheme.colors`.

### 2.1 Roles

| Role | Light | Dark | Use |
|---|---|---|---|
| background / surface | `#F5F6F8` | `#0C0E11` | Screen, top bar, navigation bar |
| `CcTheme.colors.card` | `#FFFFFF` | `#16191D` | Cards, grouped lists, sheets |
| surfaceContainer | `#EEF0F3` | `#1D2025` | Inputs, code blocks, neutral chips, icon tiles |
| surfaceContainerHigh | `#E6E9ED` | `#25292F` | Pressed states, switch track off |
| `CcTheme.colors.hairline` (outlineVariant) | `#E4E7EB` | `#262A30` | Card borders, row dividers, top-bar divider |
| outline | `#8A919C` | `#6E7580` | Input and outlined-button borders (3:1) |
| onSurface (ink) | `#13161B` | `#EDEFF2` | Headlines, amounts, body |
| onSurfaceVariant (muted) | `#575E69` | `#A4AAB4` | Labels, supporting text |
| `CcTheme.colors.inkFaint` | `#676E79` | `#858C97` | Captions: provenance, periods, timestamps |
| primary (accent) | `#2E47C7` | `#AAB8FF` | Interactive text, selected state, progress, "available" |
| onPrimary | `#FFFFFF` | `#0E1C69` | Text on primary buttons |
| primaryContainer / on | `#E4E8FC` / `#15246B` | `#243378` / `#DFE4FF` | Selected nav pill, accent chips, placeholders in scrubbed text |
| `positive` | `#0B7A4F` | `#5CD39C` | Money in (`+₹`), goal met, done |
| `positiveContainer` / on | `#DDF2E7` / `#053D27` | `#0F3826` / `#C0F1D8` | Positive chips and banners |
| `warning` | `#8C5600` | `#F2BA5E` | Due within 3 days, needs setup, cap reached |
| `warningContainer` / on | `#FBEFD7` / `#4A2E00` | `#3B2908` / `#FCE4BA` | Warning chips and banners |
| error | `#BE3127` | `#FF8E82` | Overdue, failure |
| errorContainer / on | `#FCE5E2` / `#6B140E` | `#4A1612` / `#FFDAD5` | Error chips and banners |
| `skeleton` / `skeletonHighlight` | `#E8EBEF` / `#F4F6F8` | `#1F2328` / `#2A2E34` | Loading placeholders |
| `track` | `#EEF0F3` | `#25292F` | Progress track |
| `series[0..5]` | `#2E47C7 #0E8A7E #C2620A #8A3FB5 #3C7BD9 #B8336A` | `#AAB8FF #5BCFC2 #F2A65E #D3A0F0 #8DB9F7 #F59AC0` | Breakdown bars, monograms, card glyphs |

All text pairs above measure at least 4.5:1 on their background (checked 2026-12-23); outline is 3:1 for UI borders.

### 2.2 Tone

Components take a `Tone` instead of a colour: `Neutral`, `Accent`, `Positive`, `Warning`, `Negative`. Rules:

- Spending is not an error: spend amounts are ink, never red.
- Money in is `Positive` with a leading `+`.
- `Warning` is for "act soon" (due in 0 to 3 days, needs setup, cap reached). `Negative` is for "already wrong"
  (overdue, failed, missed).
- Colour is never the only signal: pair it with a word ("Overdue", "Met") or a glyph.
- Entitlement statuses map through `EntitlementStatus.tone()`; benefit types to glyphs through `BenefitType.icon()`.

## 3. Type

Platform sans (Roboto, or Google Sans Text on Pixel). We do not bundle a face: the system face renders money well,
costs nothing to load and matches system UI; hierarchy comes from size and weight. Every amount style sets
`fontFeatureSettings = "tnum, lnum"` so figures are tabular.

| Token | Size / line | Weight | Use |
|---|---|---|---|
| `headlineLarge` | 28/34 | SemiBold | Large screen title (`LargeTitle`) |
| `headlineSmall` | 20/26 | SemiBold | Sheet title, detail-screen name |
| `titleLarge` | 18/24 | SemiBold | Rare: standalone card headline |
| `titleMedium` | 16/22 | SemiBold | Section header, card title, collapsed top-bar title, empty-state title |
| `titleSmall` | 14/20 | SemiBold | Banner title, sub-heading inside a card |
| `bodyLarge` | 16/24 | Regular | Row headline, primary text |
| `bodyMedium` | 14/20 | Regular | Supporting text, explanations |
| `bodySmall` | 12/16 | Regular | Captions (provenance, period, window) |
| `labelLarge` | 14/20 | Medium | Buttons, chips, stat-tile labels |
| `labelMedium` | 12/16 | Medium | Status chips, nav labels |
| `CcTheme.numbers.hero` | 40/46 | SemiBold, tnum | The one hero amount of a screen |
| `CcTheme.numbers.large` | 24/30 | SemiBold, tnum | Stat tile value, benefit headline count |
| `CcTheme.numbers.row` | 16/22 | Medium, tnum | Trailing amount in a row |
| `CcTheme.numbers.small` | 13/18 | Medium, tnum | Amounts in secondary positions |

Amount anatomy (`MoneyText`): the `₹` and the paise are drawn at 85% of the figure (60% at 22sp and up) so the
whole rupees read first; `≈` is muted; minus is a true minus sign `−`. Amount strings always come from
`Format.money` (rupee sign, Indian grouping, paise only when non-zero). `Format.moneyCompact` (`₹12.5K`, `₹1.02L`,
`₹3.4Cr`) is for axis labels and chips only, never for a headline.

## 4. Spacing and size

`Spacing`: `xxs 2`, `xs 4`, `sm 8`, `md 12`, `lg 16`, `gutter 20`, `xl 24`, `xxl 32`, `xxxl 48` (dp).

- Screen gutter: 20dp left and right of every card, header and hero (`Modifier.gutter()`).
- Inside a card: 16dp padding, 12dp between elements.
- Between cards in one section: 12dp. Section header: 12dp above its 40dp row (24dp+ visual gap), 8dp below.
- List rows: 16dp sides, 12dp top and bottom, min height 56dp (one line) or 64dp (two lines).
- `Sizes`: touch target 48, top bar 56, navigation bar 64 (+ gesture inset), leading tile 40, card glyph 44 wide,
  chip 36, icon 22, progress 6.
- Divider insets in a `CardGroup`: `TileRowInset` (rows led by a 40dp tile) and `GlyphRowInset` (rows led by a
  `CardGlyph`), so dividers start under the text on every screen.

## 5. Shape

`Radii`: `sm 8` (code blocks, tags), `md 12` (tiles, inputs), `lg 20` (cards, grouped lists), `xl 28` (sheet top
corners). Chips, buttons and progress bars are full pills. Icon tiles use 30% of their size.

## 6. Surfaces, elevation, iconography

- Flat. No shadows and no tonal elevation anywhere. Hierarchy is background (screen) → card (raised by colour and a
  1dp hairline border) → container (inputs, tiles inside cards).
- The top bar and navigation bar use the background colour; the top bar shows a hairline only once content has
  scrolled under it.
- Sheets use the card colour with a scrim (32% light, 60% dark).
- Icons: `CcIcons` only, 24dp grid, 1.8dp round strokes, no fills (selected navigation items use the 2.3dp variant).
  All are vectors built in code. Size 22dp in bars, 20dp in banners, 18dp in buttons, half the tile in icon tiles.
  Decorative icons have `contentDescription = null`; icon-only buttons always have one (`IconAction`).
- No logos, photos or illustrations. Merchants and cards are identified by `Monogram` and `CardGlyph`.
- `CardGlyph(last4, instrumentId)`: a 44x30dp card face in one flat series colour (no gradient) with the last four
  digits. The colour comes from the instrument id only (`cardColor(id)`, seed `Format.cardSeries`), and the same seed
  colours that card's Spend breakdown bar and Benefits lounge swatch, so a card has one colour everywhere. `blank =
  true` (uncoloured outline) is only for hidden cards, which are out of the totals. The digits keep their size at
  large font scales; TalkBack hears "ending 4 4 0 1".

## 7. Motion

Tokens in `Motion`: `SHORT 120ms` (press, chip, tint), `MEDIUM 220ms` (content swap, fade, banner), `LONG 320ms`
(destinations, sheets), `EMPHASIS 500ms` (number roll, progress fill). Curves: `Standard (0.2, 0, 0, 1)` for things
that stay, `Decelerate (0.05, 0.7, 0.1, 1)` for entering, `Accelerate (0.3, 0, 0.8, 0.15)` for leaving.

| Where | Transition |
|---|---|
| Between navigation-bar destinations | Fade-through: out 90ms accelerate; in 210ms decelerate after 90ms, scale 0.97 → 1 |
| Into a detail screen (card detail, review) and back | Shared X axis: slide 10% of width + fade, 320ms; reversed on back |
| Predictive back | Navigation Compose drives the pop transition from the gesture; no extra work |
| Navigation bar on detail screens | Slides down out of view (220ms), back in on return (320ms) |
| Amount that changes on screen | `AnimatedMoneyText`: digits roll vertically, 500ms |
| Count that changes on screen | `AnimatedCount` (the only one; takes presenter-formatted text): each digit rolls up when it grows, down when it shrinks, keyed from the right, 500ms |
| Progress change | `ProgressBar` animates the fill, 500ms standard. First composition draws the final value |
| List items appearing or moving | `Modifier.animateItem()` on items with stable keys |
| Loading | Skeleton shimmer, 1.2s linear sweep, low contrast |

No bounce, no parallax, no staggered entrances. `LocalReduceMotion` is true when the system animator scale is 0 (and
in previews and screenshots): shimmer stops and numbers snap.

## 8. Patterns

Every screen is built from these. Names are the composables in `ui.design`.

**Screen scaffold** (`ScreenScaffold`). Every screen. Edge to edge: the `LazyColumn` scrolls under a pinned top bar
that covers the status bar. First item is the `LargeTitle` (28sp, optional subtitle). When it scrolls away the title
fades into the 56dp top bar and the hairline appears. Top-level screens: no back button, up to two `IconAction`s.
Detail screens: pass `onBack`. Content goes in as list items with stable keys; loading, empty and error states are
items too. A `bottomBar` slot holds a sticky primary action (onboarding). Pass a `SnackbarHostState` for snackbars;
they sit above the navigation bar. Never nest a vertically scrolling container inside the list.

**Navigation bar** (shell, `AppNavigationBar`). Home, Benefits, Spend, Cards, Settings. Background colour, top
hairline, 64dp. Selected: tinted pill behind the bold glyph, ink label. Review and card detail hide the bar.

**Section header** (`SectionTitle`, or `sectionHeader(key, title)` in a list). 16sp semibold ink at the gutter, a
heading for TalkBack, optional trailing text action ("See all"). Sentence case, no colour, no all-caps.

**Card** (`CcCard`). Card colour, 20dp corners, hairline border, 16dp padding. With `onClick` the whole card is one
target. One idea per card.

**List row** (`ListRow`, grouped with `CardGroup`). Leading tile (`IconTile`, `Monogram`, `CardGlyph`, `DateBadge`),
headline (bodyLarge), up to two supporting lines (bodyMedium muted, then bodySmall faint), trailing amount or chip, or
a chevron when it navigates. 2 to 8 rows go in a `CardGroup` with inset hairlines; longer lists are rows straight in
the `LazyColumn`. Specialised rows: `TransactionRow`, `BalanceLine`, `DueLine`, `KeyValueRow`, `SwitchRow`,
`BreakdownRow`, `StepRow`.

**Stat tile** (`StatTile` in a `StatTileRow`, modifier `tile()`). Label, large tabular value, one supporting line.
Two per row on a phone, never three. Equal heights.

**Amount display.** One `MoneyHeadline` (hero) per screen at most: label, rolling hero figure, caption. Rows use
`MoneyText` with `CcTheme.numbers.row`, right-aligned. Credits: `AmountTone.Credit` (green, `+`). Estimates:
`estimated = true` (muted `≈`) plus "Estimated"/"Predicted" in words nearby.

**Balance** (`BalanceLine`, D46/D47), the one balance row on Home, Cards and Card detail. Label, amount, and a
provenance caption ("Observed 2 h ago" or "Last observed yesterday, 3 transactions since"). Estimated adds `≈` and an
"Estimated" status chip under the amount; the caption does not repeat the word. In lists, pass `name` and `leading`
(`CardGlyph` or bank tile): the name spans the full width above the label and amount, and the glyph top-aligns with
it. Never alert colours, never a "corrected" or "changed" marker.

**Card names** (`Names` in `ui.common`, one rule for every screen). Full name: nickname, else the catalog product
name ("Northwind Aurora Credit"), else issuer and kind ("Northwind credit card"); used on Card detail, Cards, sheets,
Settings and Benefits. Short name: the full name without the issuer prefix ("Aurora Credit"), for rows that share their
width with an amount (Home, Spend). Next to a `CardGlyph` a name never repeats the digits; text with no glyph beside
it appends them as `x4401` (`Format.last4`), the form the engine's explanation strings use. No other spelling (`··4401`,
`•• 4401`, `XX4401`). Merchant names go through `Format.merchant` (SMS capitals to title case, acronyms kept) in the
presenter, on every screen. Times are `Format.time` ("3:10 PM" with a no-break space, so AM/PM never wraps alone).

**Due** (`DueLine`). Date badge, card name, "Due in 3 days" (amber at 0 to 3 days, red when overdue), amount, "Min
₹1,210" or "Predicted".

**Progress toward a threshold** (`ThresholdProgress`, the only one). "₹42,300 of ₹50,000" on the left, "₹7,700 to go"
(accent) or a "Met" chip on the right, 6dp pill bar (accent, green when met), "Counted 1 Jan – 31 Mar" caption. When
the top line does not fit (360dp at font scale 1.3 with lakh amounts) the right part drops to its own line. One
TalkBack stop. Earn caps use `EarnCapProgress` ("₹320 of ₹500 cap" over a bar, amber once capped); plain
`ProgressBar` for other fractions, with an optional marker tick.

**Breakdown** (`BreakdownRow` in a `CardGroup`). Series dot, label, optional share, amount, 4dp bar in the series
colour. Same category keeps the same colour across filters.

**Benefit card** (`BenefitCard`, the only one). One benefit on one card, identical on Home ("Spend to unlock"),
Benefits and Card detail; screens draw it through `BenefitRowCard` from the one `BenefitRow` that
`CardDetailPresenter.benefitRow` builds, so nothing is formatted or parsed while drawing. Top to bottom: header with
glyph tile (`BenefitType.icon()`, tinted by `EntitlementStatus.tone()`), title (up to 3 lines), card name under it
(up to 2 lines, no-break space before "x4401"; left out on Card detail), status chip on the right of the header;
count line (rolling `AnimatedCount` + "of 4 visits left this quarter"), the engine's explanation, progress slot
(`ThresholdProgress` for a gate not yet met, else `EarnCapProgress`; a met gate is not drawn, the chip says it),
caption ("Valid till 31 Dec" beside a count, else "1 of 2 used · Period 1 Oct – 31 Dec"), at most one action ("Log a
visit", secondary button, TalkBack names the card). "Needs setup" is always the Warning chip from `tone()`.

**Chip.** `StatusChip`: 24dp pill tinted by tone, not interactive. Interactive chips share one pill (`Sizes.chip`
36dp, inside a 48dp target; solid ink with a check when on, outlined card colour when off): `SelectChip` picks one of a
few values in place (role tab); `PickerChip` is a filter that opens a picker sheet, showing the current value and a
down chevron (role dropdown; "on" means a non-default value, such as one card instead of all; long labels ellipsize).
Put either in a `ChipRow`: horizontally scrolling, aligned to the gutter, edges fading where more chips hide. Spend's
three filters are `PickerChip`s. Do not use Material `AssistChip` or `FilterChip`.

**Banner** (`Banner`). Tinted container, glyph (top-aligned with the first line of text, not centred on the block),
optional title, body, one text action (centred). For queue counts, new cards,
sync failures. Not dismissible by swipe; never for balance re-anchoring.

**Bottom sheet** (`CcBottomSheet`). Replaces dialogs for choices and confirmations; opens fully, no half state. Its
whole look comes from `SheetSurface`: card colour, `Radii.xl` (28dp) top corners, one drag handle (36x4dp pill, outline
at 40%, 12dp above and 8dp below; TalkBack "close sheet" action), over the sheet scrim (32% light, 60% dark). Inside, one
of two layouts, both with a semantic-heading title (headlineSmall) and optional supporting text:

- `SheetContent`: scrolling body, actions stacked full width at the bottom (primary first). A hairline marks the
  actions only while body content is scrolled under them. Used for confirmations and forms (scrub preview, statement
  day). The scrub preview shows `ScrubbedText` exactly as it would be sent, placeholders highlighted, before Send.
- `PickerSheetContent`: pick one from a list that may be long. A fixed `header` (a `SearchField`), a lazy list of
  `ChoiceRow`s (radio mark, tinted when selected) under optional `pickerGroupLabel`s, optional actions under a
  hairline. `holdHeight` keeps the sheet at full height while a search is active. Used by every picker (Spend period,
  card, rail and category; the Cards mapping sheet).

Previews, screenshots and the gallery draw an open sheet in place with `SheetPreview(behind = { screen }) { ... }`,
which uses the same `SheetSurface` and scrim; never hand-draw a sheet frame.

**Buttons.** `PrimaryButton` (filled accent pill, one per screen or sheet), `SecondaryButton` (outlined pill),
`TextAction` (accent text), `IconAction` (48dp icon with description). All 48dp tall.

**Inputs.** `SearchField` (48dp pill on container colour, clear button). Other text fields: Material
`OutlinedTextField` with `shape = MaterialTheme.shapes.medium`.

**Empty state** (`EmptyState` for a whole screen or section, `InlineEmpty` for one sentence in a section). Glyph tile,
title, one or two sentences that say what will appear and how, at most one secondary action.

**Error state** (`ErrorState`). Red glyph tile, plain title, what happened and that nothing was lost, "Try again".

**Skeleton** (`ScreenSkeleton`, `SkeletonRow`, `SkeletonLine`, `Modifier.skeleton()`). Every loading state. Shapes
match the content they replace. No centred spinners; a spinner appears only inside a button that is working or a
running `StepRow`.

## 9. Accessibility and performance rules

- Touch targets 48dp minimum; rows are one target (`clickable` on the row, `mergeDescendants`).
- Headings: `LargeTitle`, `SectionTitle` and sheet titles are semantic headings.
- Amounts read naturally ("about ₹42,300", "plus ₹50"); progress exposes `progressBarRangeInfo`.
- Check layouts at 360dp width and font scale 1.3 (the screenshot helper renders both). Text may wrap to two lines;
  amounts never wrap (`softWrap = false`), so give them room.
- UI state classes are immutable `data class`es of display strings and primitives; formatting happens in presenters,
  not in composition. Lists are `List` built once per state.
- Every lazy item has a stable `key` and a `contentType`. Use `derivedStateOf` for scroll-derived flags.
- Animated values use `animate*AsState` or `Animatable`; read them in `graphicsLayer` or draw lambdas where possible.

## 10. Screenshots

JVM rendering with Roborazzi 1.82 on Robolectric 4.18 native graphics (SDK 37), no device needed.

- Harness: extend `ScreenshotTest` (`app/src/test/.../ui/design/Screenshots.kt`; it carries the Robolectric
  annotations and a Compose test rule) and call `captureVariants(name, heightDp = null) { ... }`. It renders 360dp
  wide at 2x in light, dark, and light at font scale 1.3, each in a fresh composition, after Compose is idle and
  enter animations have settled. The window is 360x800dp (`PHONE_QUALIFIERS`); a taller capture needs a taller window
  on the test method, `@Config(qualifiers = "w360dp-h<height>dp-xhdpi")`, and fails with that hint otherwise.
- Blank guard: every image is checked (the written PNG when recording, an in-memory capture otherwise). A fully
  transparent or single-colour image is rendered again from scratch, up to 3 times, then fails the test, so nobody
  reviews a blank render. (Roborazzi's composable overload, used before, came out transparent for about a sixth of the
  images when many tests shared a JVM.)
- A modal sheet opens in its own window, which a JVM capture misses: render sheets with `SheetPreview` (see
  "Bottom sheet").
- Render: `cd app && ./gradlew :app:recordRoborazziDebug` (narrow with `--tests '*YourScreenshotTest*'`).
- PNGs: `app/app/build/outputs/roborazzi/<name>_light.png`, `_dark.png`, `_light_font130.png`.
- `./gradlew :app:testDebugUnitTest` runs the same tests without writing images.
