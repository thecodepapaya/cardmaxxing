# UI design system

Last updated: 2026-12-23 (dark-first redesign, sharpened to match the Slant Meter icon, D80; the slant as the app's signature, D84). Binding for every screen in `app/` (D58). Code: `dev.thecodepapaya.cardmaxxing.theme` (tokens) and
`dev.thecodepapaya.cardmaxxing.ui.design` (components). If a screen needs something this document does not cover, add it to
the design package first, then use it; do not hand-roll a one-off.

The `Cc` prefix on design-system names (`CcCard`, `CcTheme`, `CcIcons`, ...) is an internal prefix kept from the working name; it is not renamed with the app (CardMaxxing, D73).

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
6. **Honest.** An estimate always looks like an estimate (`≈` plus "Estimated" or "Predicted"). Provenance is always
   one glance away. Re-anchoring a balance is never shown as an alert (D47). Billing-cycle confidence appears only in
   advanced settings (D23). Scrubbed text is shown before anything is sent (D42).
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
  any view exists.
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
| outline | `#5E616A` | `#8B8E96` | Input borders, radio rings, drag handle |
| onSurface (ink) | `#F3F4F6` | `#0A0B0D` | Headlines, amounts, body |
| onSurfaceVariant (muted) | `#A3A6AE` | `#55585F` | Labels, supporting text, section overlines |
| `inkFaint` | `#878A93` | `#666970` | Captions: provenance, periods, timestamps (12sp+, on canvas, S1, S2 only) |
| primary (accent, "iris") | `#A39DFF` | `#4B3FD6` | Interactive text, selection, progress, "available" |
| onPrimary | `#120D5C` | `#FFFFFF` | Text on accent fills |
| primaryContainer / on | `#1F1D4D` / `#E1DEFF` | `#E7E4FC` / `#1C1470` | Accent chips and tiles, selected choice row, scrub placeholders |
| `primaryAction` / `onPrimaryAction` | ink `#F3F4F6` / canvas | ink `#0A0B0D` / canvas | The primary button (inverted ink) |
| `positive` | `#4ADE9B` | `#0A7A4B` | Money in (`+₹`), goal met, done |
| `positiveContainer` / on | `#0C2119` / `#BDF5D9` | `#DDF3E8` / `#05402A` | Positive chips and banners |
| `warning` | `#FFB84D` | `#8A5300` | Due within 3 days, needs setup, cap reached |
| `warningContainer` / on | `#221A0E` / `#FFE2B3` | `#FAEED6` / `#4A2E00` | Warning chips and banners |
| error (danger) | `#FF7A70` | `#C2342B` | Overdue, failure |
| errorContainer / on | `#281316` / `#FFD3CE` | `#FBE3E0` / `#6E140E` | Error chips and banners |
| `skeleton` / `skeletonHighlight` | `#17181C` / `#24252B` | `#ECECEF` / `#F8F8FA` | Loading placeholders and the shimmer band |
| `track` | `#1F2025` | `#ECECEF` | Progress track |
| `pressOverlay` | white 6% | ink 6% | Drawn over a pressed surface |
| scrim | black 70% | black 36% | Behind sheets |
| `series[0..5]` | `#8E98FF #45CDBE #F0A25A #C89AF5 #74B4F7 #F28AB3` | `#4B53D9 #0C8A7D #B8610C #8840C2 #2F72CF #B83570` | Breakdown bars, monograms, swatches |
| `cardFaces[0..5]` (light → deep) | `#6A71F0→#262A92`, `#22B3A4→#0A524C`, `#E08A38→#73390C`, `#A567E6→#462284`, `#4991EC→#15397F`, `#E05C93→#6F1B3F` | same | `CardGlyph` faces, index-aligned with the series |

Contrast (WCAG 2.x, checked 2026-12-23). Dark: ink ≥ 13:1 on every surface; muted ≥ 5.9:1 on every surface; faint
5.8 / 5.5 / 5.1 / 4.7:1 on canvas / S1 / S2 / S3 (never on S4); accent ≥ 6.2:1; positive and warning ≥ 8.3:1; danger
≥ 5.6:1; every on-container pair ≥ 11.5:1; button ink on canvas 18:1. Light: ink ≥ 13.8:1; muted ≥ 5.0:1; faint 5.0 /
5.5 / 4.7:1 on canvas / S1 / S2; accent ≥ 5.4:1 on canvas to S3; positive, warning and danger ≥ 4.5:1 on canvas, S1 and
S2; on-container pairs ≥ 9.7:1. Body text therefore passes AA (4.5:1) wherever the roles are used as specified;
outline is for non-text UI (3:1 on canvas).

### 2.3 Tone

Components take a `Tone` instead of a colour: `Neutral`, `Accent`, `Positive`, `Warning`, `Negative`. Rules:

- Spending is not an error: spend amounts are ink, never red.
- Money in is `Positive` with a leading `+`.
- `Warning` is for "act soon" (due in 0 to 3 days, needs setup, cap reached). `Negative` is for "already wrong"
  (overdue, failed, missed).
- Colour is never the only signal: pair it with a word ("Overdue", "Met") or a glyph.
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
whole rupees read first; `≈` is muted; minus is a true minus sign `−`. Amount strings always come from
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
  level meter beside a count in a card), meterHero 44 (beside a hero count), meterGlyph 56 (empty, error, done),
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

Nothing is a pill or a circle, except the radio mark of a `ChoiceRow` (a convention people read). Card faces round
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
  (or `icon`, the bank glyph for an account), the mark printed top-right and the pressed-in digits bottom-right. Fixed size at any font scale; TalkBack "ending 4 4 0 1".
  Enters with `Modifier.dealIn()`.
- **Slant** (`ui/design/Slant.kt`, D80, D84). The app's mark is four italic bars stepping up like a level meter at
  max, the last one lit in iris. Its lean (13°, `SLANT`) and its colour steps (grey → ink → iris on the top lit bar)
  are the app's signature. It appears in exactly these forms, always drawn with `drawSlantBar` in the draw phase from
  theme tokens:
  1. `SlantTick`: a small iris bar (36% as wide as tall, the brand lean) that leads every section header and every
     hero label (`HeroLabel`). It grows with the text up to font scale 1.3, so it never reads as a stray "I".
  2. `LevelMeter`: "x of y" counts as stepped bars, never fewer than four (section 8, "Level meter").
  3. Segmented progress (`ProgressBar(segmented = true)`): a row of slanted segments, 12dp tall, 3dp apart, ending
     flush with the bar; accent progress lights them like the mark (grey stepping up to ink, the leading segment
     iris), another tone fills them in that tone (green when met, amber when capped). Used for spend to unlock
     (`ThresholdProgress`), earn caps, the billing cycle on Card detail, the onboarding import and Settings'
     cycle confidence. Thin data bars (breakdown, split, a running step) stay continuous parallelograms with slanted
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
screenshots): it snaps to the end state; Compose also scales its own animations by the system setting.

### 7.1 Tokens (`Motion`, `theme/Tokens.kt`)

| Token | Value | Use |
|---|---|---|
| `SHORT` | 150ms | Colour and tint changes |
| `MEDIUM` | 250ms | Content swaps, fades, banners |
| `LONG` | 400ms | Destination transitions |
| `EMPHASIS` | 600ms | Counts and progress fills |
| `ENTER` / `STAGGER` / `STAGGER_MAX` / `ENTER_RISE_DP` | 360ms / 35ms / 8 / 14dp | Staggered entrance |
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
| Press feedback | `CcPressIndication` (`theme/Press.kt`), installed as `LocalIndication` | Automatic on every `clickable`/`selectable`/`toggleable`: content sinks by 5dp on its longer side (max 4%), plus `pressOverlay`; firm spring in, overshooting spring out; a sub-frame tap still dips. Order: `clip(shape).clickable().background(color, shape)` so the fill sinks with the content (`Modifier.raisedSurface(onClick = …)` does this) |
| Haptics | `rememberHaptics()` → `CcHaptics.tap() / toggle(on) / tick() / confirm() / reject()` | Built into `PrimaryButton`, `SecondaryButton`, clickable `CcCard`, `SwitchRow`, `SelectChip`, `PickerChip`, `SegmentedControl`, `ChoiceRow`, the navigation bar and sheet open. Screens call `confirm()` when a user action succeeds and `reject()` when it is refused |
| Staggered entrance | `EntranceState`, `LocalEntrance`, `Modifier.entrance()` | Automatic in `ScreenScaffold`: every item whose root modifier calls `Modifier.animateItem()` rises in, once on first draw and once when the `"loading"` item is replaced; items scrolled into view later just appear. Outside a list: `Modifier.entrance()` on a section (sheets do this for title, body, actions) |
| Skeleton → content | `loadingItem()` / key `"loading"` + `animateItem()` | The skeleton item fades out (animateItem) while content enters (entrance burst reopens): a cross-fade, never a pop |
| Number count | `AnimatedMoneyText(text, countUp)`, `AnimatedCount(text)` | Counts from the old value to the new one on change; `countUp = true` (MoneyHeadline, StatTile, AnimatedCount) also counts up from zero during an entrance burst. Drawn over one layout of the final text |
| Rolling count | `RollingCount(text)` (`ui/design/RollingCount.kt`) | For small quotas that change one step at a time (visits left), where counting 2 → 1 would just switch: the old figure slides out and fades, the new one drops in from above going down (rises from below going up) on `snappy`, clipped to its line like an odometer. One text node, both figures drawn from cached layouts in the draw phase. Counts up on entrance exactly like `AnimatedCount`. Used by the Benefits hero and `BenefitItem` |
| Progress | `ProgressBar` (and `ThresholdProgress`, `EarnCapProgress`) | Fills from empty during an entrance burst, then animates changes over `EMPHASIS` |
| Shimmer | `Modifier.skeleton()` | One soft band, its edges at the brand's 13° lean, sweeps the whole screen every 1.6s (position-aware), static when reduced |
| Expand / collapse | `AnimatedReveal(visible, joinEntrance = false)` | Height springs open (`gentle`), content fades in after; collapse fades first. Holds the list's `ListFold` (below). Content inside does not join the entrance burst (counts do not count up from zero when opened early) unless `joinEntrance` (Settings → Advanced reopens the burst on purpose) |
| In-place swap | `ContentSwap(targetState)` | Strictly in turn, never overlapping: the old fades out (90ms), the box then changes size (150ms standard curve, from 60ms), and the new fades in with a 2% scale-up from 170ms. Holds the list's `ListFold`. Filmstrip `content_swap` |
| Height change inside a list | `ListFold`, `LocalListFold`, `FollowHeight(key)` | `ScreenScaffold` owns a `ListFold`. While it is held, every scaffold item's `animateItem()` drops its placement spring, so the items below an item that grows or shrinks follow its edge exactly instead of sliding over it; it ends 900ms (`FOLD_SETTLE_MS`) after the last change. `AnimatedReveal`, `ContentSwap` and Cards' form swap hold it themselves; `FollowHeight(key)` holds it for any other height change. Filmstrip `reveal_in_list` |
| Fresh moment | `rememberReopenedEntrance(key)` | Reopens the entrance burst once per key while composing, so content that replaces other content (an emptied queue, a sheet's result) rises and pops in |
| List reflow | `reflowItem()` (`ui/design/ListMotion.kt`) | Instead of a bare `animateItem()` on items a filter, a search or a switch rearranges in place (Spend, every picker sheet, the Cards mapping search): strictly in turn, leavers fade out in 90ms, then survivors slide (320ms standard curve, from 90ms) through empty space, then arrivals fade in from 160ms. Keeps the staggered entrance. Keep the `"loading"` item on plain `animateItem()` (its slower fade is the cross-fade) |
| Grouped rows | `groupedItems`, `GroupSlice`, `Modifier.groupSlice` | A slice's corners round or square off over `MEDIUM` when its place in the group changes (a row above or below arrived or left), and its divider fades; a row clicked through the design system's row click (`LocalSlicePress`) sinks the slice's fill with it, on the press springs. Filmstrip `press_grouped_row` |
| Level meter | `LevelMeter(level, of)`, segmented `ProgressBar`, `MeterGlyph` | The lit edge travels bar by bar (60ms a bar, linear) with the iris head riding it (the bar lighting or going out is the iris one); counts up from empty during an entrance burst, ~105ms after its card. No haptic of its own: the action that changed it already gives `confirm()`. Filmstrips `meter_fill`, `meter_step` |
| Deal-in | `Modifier.dealIn()` (`CardPlate.kt`) | Once on attach during a burst: a card plate rises from 28dp below and 16dp left, turned −7° at 90% scale, and settles flat on `gentle` after 60ms. Against the shell's slide from the right it reads as the card being placed, and never crosses the text beside it. Card detail's header |
| Disclosure | `DisclosureRow` (`Disclosure.kt`) + `AnimatedReveal` | Chevron turns over on `snappy`, toggle haptic; detail springs open below while the items below follow through the `ListFold` |
| Pop-in | `Modifier.popIn()` | Once on attach during a burst: scale 0.6 → 1 on `bouncy`. Used by the empty and error state meters |
| Chip selection | `SelectChip`, `PickerChip` | Colours cross-fade in the draw phase; the chip sinks; tick haptic |
| Segmented control | `SegmentedControl` | Raised block slides to the choice on `snappy` |
| Sheets | `CcBottomSheet` / `SheetSurface` | Material's modal sheet motion, then title, body and actions enter in turn; tap haptic on open |
| Snackbars | `CcSnackbar` in `ScreenScaffold` | The host's fade and scale |
| Theme change | `ThemeCrossfade` + `rememberThemeCrossfadeState()` (`ui/design/ThemeCrossfade.kt`) | `MainActivity` draws the app through one `GraphicsLayer`. A change that flips dark/light grabs the current frame as a bitmap, applies the theme, and fades the old frame out over `LONG` on `Standard`: a dissolve, never a flash. Changes that keep the resolved theme (Dark → System on a dark phone) apply at once; skipped when animations are off |

### 7.3 Navigation (shell)

| Where | Transition |
|---|---|
| Between navigation-bar destinations | Fade-through: out 100ms accelerate; in 250ms fade + scale 0.97 → 1 (400ms) after 80ms; the new screen's items rise in through its entrance |
| Into a detail screen (card detail, review) | Shared X axis: slide 1/8 width + fade in (400ms emphasized); the old screen slides the other way and fades in 120ms |
| Back from a detail screen, and predictive back | The detail recedes to 94% scale, slides right and fades (250ms); Navigation Compose drives it from the back gesture, so it follows the finger |
| Navigation bar on detail screens | Slides down out of view (250ms), back in on a `gentle` spring |
| Navigation bar selection | A slanted surface-3 block (the brand lean) slides to the selected tab on `snappy` and stretches with its speed (draw phase); icon and label tint cross-fade; tick haptic |
| Top bar | The collapsed title rises and fades in when the large title scrolls away; the scroll fade appears once content is under it |

## 8. Patterns

Every screen is built from these. Names are the composables in `ui.design`.

**Screen scaffold** (`ScreenScaffold`). Every screen. Edge to edge: the `LazyColumn` scrolls under a pinned top bar
that covers the status bar. First item is the `LargeTitle` (32sp display, optional subtitle; an optional `eyebrow`
line above it holds the brand mark on the first onboarding page). Root (tab) screens have no back row: the title sits
16dp under the status bar (plus its own 8dp), and the 56dp bar stays transparent until the title has scrolled away,
then fills with the canvas and shows the collapsed title; while the title scrolls up it dissolves through a fade under
the status bar. Detail screens pass `onBack` and keep the 56dp back row above the title. When the title scrolls away
the title rises into the bar and a 16dp scroll fade appears under it. Content goes in as list items with stable keys, and each
item's root modifier starts with `Modifier.animateItem()` (that is what gives it the staggered entrance); loading,
empty and error states are items too, the loading one keyed `"loading"` (use `loadingItem()` or the same key). A `bottomBar` slot holds a sticky primary action (onboarding). Pass a `SnackbarHostState` for snackbars;
they sit above the navigation bar. Never nest a vertically scrolling container inside the list.

**Navigation bar** (shell, `AppNavigationBar`). Home, Benefits, Spend, Cards, Settings. Canvas colour, 68dp, a 16dp
fade above it instead of a line. Selected: a slanted surface-3 block (60x34dp, the brand lean) behind the bold glyph that slides between tabs,
ink icon and label; others faint. Review and card detail hide the bar.

**Section header** (`SectionTitle`, or `sectionHeader(key, title)` in a list). An iris `SlantTick` (10dp), then the
`Overline` style: 11sp tracked capitals in ink at the gutter, a heading for TalkBack, optional trailing text action
("See all"). Pass the title in sentence case; it is uppercased only when drawn (semantics keep the sentence-case
text). The tick is decorative.

**Card** (`CcCard`). Surface 1, 12dp corners, the raised-surface edge, 16dp padding. With `onClick` the whole card
is one target that sinks when pressed (with a tap haptic). One idea per card. Any custom raised surface uses
`Modifier.raisedSurface(shape, color, onClick)`, never its own border.

**List row** (`ListRow`, grouped with `CardGroup`). Leading tile (`IconTile`, `Monogram`, `CardGlyph`, `DateBadge`),
headline (bodyLarge), up to two supporting lines (bodyMedium muted, then bodySmall faint), trailing amount or chip, or
a chevron when it navigates. 2 to 8 rows go in a `CardGroup` with inset hairlines; longer lists are rows straight in
the `LazyColumn`, or `groupedItems` (one `GroupSlice` per row: looks like a `CardGroup`, each row keyed and animated;
see "Grouped rows" in 7.2). Specialised rows: `TransactionRow`, `BalanceLine`, `DueLine`, `KeyValueRow`, `SwitchRow`,
`BreakdownRow`, `StepRow`.

**Stat tile** (`StatTile` in a `StatTileRow`, modifier `tile()`). Label, large tabular value, one supporting line.
Two per row on a phone, never three. Equal heights.

**Amount display.** One hero per screen at most, and every hero opens the same way: a `HeroLabel` (the iris
`SlantTick`, then the label in muted `labelLarge`) over the figure in `numbers.hero`. `MoneyHeadline` is that for an
amount: label, hero figure that counts up on entrance, caption. Count heroes (Benefits' visits left, Review's queue,
the onboarding import) use `HeroLabel` over `RollingCount` / `AnimatedCount`. Rows use
`MoneyText` with `CcTheme.numbers.row`, right-aligned. Credits: `AmountTone.Credit` (green, `+`). Estimates:
`estimated = true` (muted `≈`) plus "Estimated"/"Predicted" in words nearby.

**Balance** (`BalanceLine`, D46/D47), the balance row on Home and Card detail (Cards uses its object form, `CardBalanceRow`, below). Label, amount, and a
provenance caption ("Observed 2 h ago" or "Last observed yesterday, 3 transactions since"). Estimated adds `≈` and an
"Estimated" status chip under the amount; the caption does not repeat the word. In lists, pass `name` and `leading`
(`CardGlyph` or bank tile): the name spans the full width above the label and amount, and the glyph top-aligns with
it. Never alert colours, never a "corrected" or "changed" marker.

**Card face and card balance row** (`ui.design/CardFaces.kt`). `CardFace(last4, id, width)` is `CardGlyph` at any
size: same seed, jewel gradient and edge catch, the slant bands (section 6), ID-1 proportions, a faint contact-chip
mark from 56dp, `••••` before the digits and the printed mark top-right from 88dp, pressed-in digits; `sheen = true` sweeps one band of light across it once as it appears during an entrance burst (new
cards only). `CardBalanceRow` is the Cards list row that makes a card read as an object: a 56dp face (`CardFaceRow`;
divider inset `CardFaceRowInset`) or bank tile, the name as the headline (titleMedium), then the balance as secondary
lines: kind left, amount right (`AnimatedMoneyText`, counts on change; drops under the kind when both do not fit), the
provenance across the full width with the "Estimated" chip at its end (or under it when they do not fit). Same honesty
rules as `BalanceLine`. Without a balance the second line is issuer and network; an optional trailing slot holds
"Restore" for hidden cards.

**Card names** (`Names` in `ui.common`, one rule for every screen). Full name: nickname, else the catalog product
name ("Northwind Aurora Credit"), else issuer and kind ("Northwind credit card"); used on Card detail, Cards, sheets,
Settings and Benefits. Short name: the full name without the issuer prefix ("Aurora Credit"), for rows that share their
width with an amount (Home, Spend). Next to a `CardGlyph` a name never repeats the digits; text with no glyph beside
it appends them as `x4401` (`Format.last4`), the form the engine's explanation strings use. Where a name shares one line
with other text and may run short of room (Spend's transaction line, a breakdown row), the presenter supplies the name
and the digits separately and the row draws them with `NameWithDigits` (`ui/design/NameDigits.kt`): the name
ellipsizes, `x4401` never does. Spend's transaction line ("Travel · Harbor Credit x7720") uses `LeadNameDigits`: one
line while it fits, else the category keeps the first line and the card moves whole to a second, so the name gets
the full width at font scale 1.3 (it ellipsizes only if even that line is short, the digits never). No other spelling (`··4401`,
`•• 4401`, `XX4401`). Merchant names go through `Format.merchant` (SMS capitals to title case, acronyms kept) in the
presenter, on every screen. Times are `Format.time` ("3:10 PM" with a no-break space, so AM/PM never wraps alone).

**Due** (`DueLine`). Date badge, card name, "Due in 3 days" (amber at 0 to 3 days, red when overdue), amount, "Min
₹1,210" or "Predicted". The name sits beside the amount column while it fits there on one line; when it would wrap
(font scale 1.3) it takes the full width and the "when" line and the amount share the line below
(`NameBesideOrAbove`), so a name never breaks unevenly beside a figure.

**Progress toward a threshold** (`ThresholdProgress`, the only one). "₹42,300 of ₹50,000" on the left, "₹7,700 to go"
(accent) or a "Met" chip on the right, 6dp slanted bar (accent, green when met), "Counted 1 Jan – 31 Mar" caption. When
the top line does not fit (360dp at font scale 1.3 with lakh amounts) the right part drops to its own line. One
TalkBack stop. Earn caps use `EarnCapProgress` ("₹320 of ₹500 cap" over a bar, amber once capped); plain
`ProgressBar` for other fractions, with an optional slanted marker tick. Every bar is slanted (section 6, "Slant"): a
parallelogram fill, a 3dp gap, then the rest of the track; no round caps. `SplitBar` (Spend's card vs UPI) is the
same: one parallelogram per part, 3dp apart.

**Level meter** (`LevelMeter(level, of, height, minBars = 4)`, `ui/design/Slant.kt`). The brand mark as a component,
for "x of y" counts: slanted bars stepping up in height (in the mark's steps, each bar 23% of the height taller than
the one before; from five bars on they start at 30%), lit for `level` of `of`; lit bars step from grey to ink and the
top lit bar is iris, unlit bars are the track. It always draws at least four bars (the mark's own silhouette), so a
small quota never reads as a slash (`meterShape`): a quota of 4 to 8 gets one bar per step, lit exactly; a smaller or
larger quota is mapped onto the bars in proportion, rounded to whole bars (1 of 1 lights all four, 1 of 2 two, 1 of 3
one, 2 of 3 three; 6 of 12 four of eight), never all lit while some are left and never none lit while one is; 0 left
lights none; an unknown or zero quota is four dim bars. TalkBack keeps the exact range ("1 of 2"). The onboarding page
meter passes `minBars = 3`: there the three steps are the point. Bar width (20% of the height) and gap (11%) follow
the mark at any height. The meter stands on the baseline of the figure it belongs to (`Modifier.alignBy {
it.measuredHeight }`), right beside it, as the figure's picture. One TalkBack stop with the range. Used by: each
benefit card's count (visits left of the quota, `BenefitRow.countTotal`, 28dp), Home's "Available now" headline
(available of the contributing cards' quota, `BenefitTotalRow.quota`), the Benefits hero (visits left per kind of the
period's visits, `LoungeSummary.quota`, 44dp; shown in both columns, dim when the quota is zero) and the onboarding
page meter ("1 of 3" in each page's eyebrow). Loading states draw the meter's outline in the skeleton shimmer
(`Modifier.skeleton(meterSkeletonShape())`, sized by `levelMeterWidth`), as the Benefits skeleton does in the hero and
each card's count line.

**Breakdown** (`BreakdownRow` in a `CardGroup`). Series mark (an 8dp square), label, optional share, amount, 4dp
slanted bar in the series colour. Colours are series slots: hue `slot % 6`, group `slot / 6`, 30 slots in all, so no two rows in one breakdown ever share
a colour (`seriesColor`). Group 0 is the six series colours; group 1 six in-between hues of the same weight (green,
coral, yellow, cyan, magenta, slate); groups 2 to 4 are hand-set variants of the series hues. Beyond 30 rows the slots wrap and a colour can repeat (accepted; the catalog has 25 categories). No slot is near pure ink
or the canvas and every pair is at least 30 apart in RGB (a unit test holds both, and checks the seed's category list fits). A category's slot comes from a fixed
order: the common ones (telecom, transport, groceries, dining, online shopping, travel, fuel, utilities, pharmacy,
rent, entertainment, insurance) take the first twelve, the clearest, then the rest in catalog order and "No category"
last, so it keeps its colour across filters and while rows reorder. A card keeps its card face's hue; a second card of that hue takes the next group (2, 3, then 1), settled over all cards by id so it does not
move with the filters. A card's row passes the name as
`label` and its last four as `digits`, so the name ellipsizes and the digits never do.

**Benefit card family** (`BenefitCard`, `BenefitItem`, `ui/design/BenefitItem.kt`). One benefit on one card, one
anatomy in two arrangements, drawn from the one `BenefitRow` that `CardDetailPresenter.benefitRow` builds, so nothing
is formatted or parsed while drawing. Top to bottom:

1. Header: glyph tile (`BenefitType.icon()`, tinted by `EntitlementStatus.tone()`), `headline` (titleMedium, two lines
   at most) over the `supporting` line (bodySmall muted, two lines at most); on the item, a chevron that turns on
   `gentle`. No chip in the header, so the headline gets the full width.
2. The figure: a `RollingCount`, then (when the quota is known) its `LevelMeter` right beside it on the same
   baseline, then the caption ("of 4 visits left this quarter"; a used-up 0 is drawn muted); else the progress slot (`ThresholdProgress` for a
   gate not yet met, else `EarnCapProgress`); else the status chip.
3. Status line: the status chip (when a figure took its place) with the caption beside it, then the engine's
   explanation.
4. At most one action ("Log a visit", secondary button, TalkBack names the card) with the caption ("Valid till 31 Dec")
   at the end of its line, or under the button, whole, when both do not fit.

`BenefitCard` shows everything (Home "Spend to unlock", Card detail, through `BenefitRowCard`). `BenefitItem` keeps
the status line and explanation behind a tap (`AnimatedReveal`; TalkBack "Show details" / "Hide details" plus the
expanded state) and collapses its action row away once the action no longer applies; it is for screens that list many
benefits across cards (Benefits). What leads is the screen's choice: where the screen is about one card (Card detail)
or lists different benefits (Home), the benefit's title is the headline and the card the supporting line; in a
Benefits section, where every row is the same kind ("Domestic airport lounge access" four times), the card is the
headline (`CardBenefitRow.headline`) and the kind the supporting line (`kindLabel`). The explanation is shortened by
`BenefitsPresenter.reason` where the card is already named. "Needs setup" is always the Warning chip from `tone()`.

**Card glyph row** (`CardGlyphRow`, `ui/design/GlyphRow.kt`). A compact "these cards" summary: up to three
`CardGlyph`s (`GlyphFace(last4, id)`) 4dp apart, never overlapping (so every card's digits stay readable), then a faint
`+2` for the rest. One TalkBack stop ("3 cards"); the rows it summarises carry the detail. Used by Home's benefit
headline on its folded "By card" row.

**Home layout** (`ui/home/HomeScreen.kt`). The first screenful is the hero, the bills and the benefit headline. The
hero is the dues `MoneyHeadline` straight on the canvas (no card); with no bills the same spot says "Nothing due" in
`headlineSmall`. Bills follow as `groupedItems` (each bill its own item, so add and remove animate). "Available now"
(section header with "See all" to Benefits) holds one headline card: benefit tile, then in one column the count in
`numbers.large` with its level meter, the label (`titleMedium`) and the summary, so the label keeps the full width at
font scale 1.3; with more than one contributing card the per-card rows (glyph, name, reason,
count over its unit) fold under a "By card" row with a `CardGlyphRow`, opening through `AnimatedReveal`, the chevron
turning on `gentle` and the faces fading (draw phase), with a toggle haptic. While it folds, the items below follow its
height through the scaffold's `ListFold`, so they never slide over it. Then "Needs your attention",
"Spend to unlock" (`BenefitCard`s) and balances. Filmstrips: `motion_home_breakdown_expand`,
`motion_home_loading_to_content`.

**Disclosure** (`DisclosureRow`). Detail that most visits do not need (a bill's statement total, minimum and payments)
waits behind a 48dp row inside its card: muted `labelLarge` label, faint chevron, a hairline above it; the detail
opens below in an `AnimatedReveal`. Caller owns the state with `rememberSaveable`; TalkBack hears a button with
"Expanded"/"Collapsed".

**Chip.** `StatusChip`: 24dp, 4dp corners, tinted by tone, not interactive. Interactive chips share one shape
(`ControlShape`, `Sizes.chip` 36dp, inside a 48dp target; solid ink when on, a quiet surface-2 chip when off, hairline-outlined in light): `SelectChip` picks one of a
few values in place (role tab); `PickerChip` is a filter that opens a picker sheet, showing the current value and a
down chevron (role dropdown; "on" means a non-default value, such as one card instead of all; long labels ellipsize).
Put either in a `ChipRow`: horizontally scrolling, aligned to the gutter, edges fading where more chips hide. Spend's
three filters are `PickerChip`s. Do not use Material `AssistChip` or `FilterChip`.

**Segmented control** (`SegmentedControl`). Two to four named values of one setting in a surface-2 track (4dp
corners); the selected value sits on a raised surface-4 block (2dp corners) that slides on a spring. Each segment is a 48dp tab. Used by Settings →
Theme.

**Settings** (the layout of the Settings screen). Six groups in this order, one card each, consistent rows:
Appearance (Theme segmented control with a one-line caption that cross-fades per choice), SMS and privacy (Messages to
review, the on-device promise), Data and sync (status row that cross-fades on change, "Check for updates" action row
that swaps to its spinner; the result lands with `confirm()` / `reject()`), Cards (each credit card's statement day
in words with "Estimated" or "Set by you"; tap opens the statement-day sheet), Advanced (a "Diagnostics" disclosure
row; `AnimatedReveal` springs open billing-cycle confidence, sync versions and the on-device model, and the screen's
entrance burst reopens so they rise in and the confidence bars fill; confidence appears nowhere else, D23), About
(app name CardMaxxing and version, and Open-source licences: a sheet with one disclosure row per bundled font whose
OFL text, read from `assets/licenses/fonts/`, springs open). About leads with the brand mark. Items below the reveal
follow its height through the scaffold's `ListFold`.

**Banner** (`Banner`). Tinted container (8dp corners), glyph (top-aligned with the first line of text, not centred on
the block), optional title, body, one text action: beside the text, centred, while that costs the text no extra line;
otherwise (font scale 1.3, long copy) under the text, its label lined up with the text (`ActionBesideOrBelow`,
`ui/design/AdaptiveRow.kt`, which Benefits' unmatched-cards row and Cards' "Restore" also use). For queue counts, new cards,
sync failures. Not dismissible by swipe; never for balance re-anchoring.

**SMS bubble** (`SmsBubble`, `MarkedSmsBubble`). A bank SMS drawn as a received message: surface 2, sender caption,
body text; only synthetic examples or the user's own messages on the phone. `MarkedSmsBubble` adds accent-container
highlights on the character ranges the app reads (amount, card digits, merchant, date); they sweep in left to right,
one after another, as its `progress` lambda goes 0 → 1 (draw phase only; omit it for the settled state). Onboarding
uses it for the SMS → transaction moment: marks sweep, a 2dp accent line draws down to the transaction row, the row
rises in, then the "Worked out on this phone" caption fades in (`ui/onboarding/SmsTransform.kt`, filmstrip
`motion_onboarding_sms_transform`).

**Bottom sheet** (`CcBottomSheet`). Replaces dialogs for choices and confirmations; opens fully, no half state. Its
whole look comes from `SheetSurface`: surface 1 with the raised-surface edge, `Radii.xl` (16dp) top corners, one drag
handle (40x4dp, 2dp corners, outline at 50%, 12dp above and 8dp below; TalkBack "close sheet" action), over the sheet scrim
(36% light, 70% dark). Its title, body and actions enter in turn as it opens. Top corners 16dp, handle 2dp corners. Inside, one
of two layouts, both with a semantic-heading title (headlineSmall) and optional supporting text:

- `SheetContent`: scrolling body, actions stacked full width at the bottom (primary first). A hairline marks the
  actions only while body content is scrolled under them. Used for confirmations and forms (scrub preview, statement
  day). The scrub preview shows `ScrubbedText` exactly as it would be sent, placeholders highlighted, before Send.
  In Review's scrub sheet, tapping "Send scrubbed copy" is the consent: one tap, enabled as soon as the copy is
  safe, no switch (D80; no screen adds a confirmation toggle or an "are you sure" step beyond the one action). A copy
  the scrub check refuses shows why and offers only "Keep in review". While sending, a progress row opens under the
  preview (`AnimatedReveal`) and the primary button shows its spinner; the result (sent, still unread, unreachable,
  failed) then swaps in for the whole sheet with a popping glyph and `confirm()` or `reject()`.
- `PickerSheetContent`: pick one from a list that may be long. A fixed `header` (a `SearchField`), a lazy list of
  `ChoiceRow`s (radio mark, tinted when selected) under optional `pickerGroupLabel`s, optional actions under a
  hairline. `holdHeight` keeps the sheet at full height while a search is active. Used by every picker (Spend period,
  card, rail and category; the Cards mapping sheet). Spend's category sheet lists the catalog's categories (23 today)
  in two groups: "Used before" (categories the user's spends and refunds already carry, most used first, ties A to
  Z) then "Other categories" (A to Z by name), then "No category". The labels show only when both groups have rows.
  The order comes from all spends, not the filtered ones, so it does not move with the filters. Categories have no
  glyphs; a category's colour in the breakdown is its place in the catalog list (a series slot: hue and tone, never repeated).

Content that finishes on its own (a success view's "Done", an auto-close) closes the sheet through `LocalSheetClose`, so it slides down before its `onDismiss` runs; removing a sheet from composition makes it vanish in one frame. It is null in `SheetPreview`; fall back to the caller's dismiss.

Previews, screenshots and the gallery draw an open sheet in place with `SheetPreview(behind = { screen }) { ... }`,
which uses the same `SheetSurface` and scrim; never hand-draw a sheet frame.

**Buttons.** `PrimaryButton` (inverted ink, 4dp corners, 52dp, one per screen or sheet), `SecondaryButton` (surface 3
in dark, white with a hairline in light, 4dp corners, 48dp), `TextAction` (accent SemiBold text), `IconAction` (48dp
target, 8dp-cornered press area, with description). All are built on `clickable` (no Material buttons), so they get the press sink; primary and secondary
add a tap haptic.

**Inputs.** `SearchField` (48dp, 4dp corners, container colour, clear button). Other text fields: Material
`OutlinedTextField` with `shape = MaterialTheme.shapes.medium`.

**Empty state** (`EmptyState` for a whole screen or section, `InlineEmpty` for one sentence in a section). A 56dp
`MeterGlyph` that pops in (`MeterMood.Empty`: four dim bars, the outline at 40%; `MeterMood.Done` for "All caught up": the full mark,
lit bar by bar), `titleLarge` title, one short sentence that says what will appear, at most one secondary action.

**Copy.** Short, not verbose (owner, 2026-12-23): the fewest words that stay clear; no explanatory second sentence
unless it prevents a mistake. Error states say "Nothing was lost." rather than explaining storage.

**Error state** (`ErrorState`). A 56dp `MeterGlyph(MeterMood.Error)` that pops in (dim bars, the top one red: the
meter that stopped short), plain title, what happened and that nothing was lost, "Try again".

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
  transparent or single-colour image is rendered again from scratch, up to 3 times, then fails the test, so nobody
  reviews a blank render.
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
Settings adds `settings_advanced_reveal`, `settings_sync_result` and `settings_theme_crossfade` in
`SettingsScreenshotTest`. Modal sheet windows cannot be captured; `sheet_open` animates `SheetSurface` with the same springs instead.
