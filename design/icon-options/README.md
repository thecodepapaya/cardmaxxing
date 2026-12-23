# CardMaxxing icon options

Six launcher icon concepts for CardMaxxing (`dev.thecodepapaya.cardmaxxing`). They use the app's dark palette
(`docs/specs/ui-design.md` section 2): near-black `#060708`, ink `#F3F4F6`, greys, and the one accent, iris `#A39DFF`.

- `options.png`: contact sheet with all six side by side.
- `concept-N.png`: one board per concept. Each shows a 512 px icon, the three masks, the layers with the safe zone
  marked, true-size 48/24 px renders, the lockup, and the icon in a home-screen row (dark wallpaper and Android 13+
  themed icons).
- `concept-N/`: `foreground.svg`, `background.svg`, `monochrome.svg`, `full.svg` (108x108, no mask), `lockup.svg`,
  `rationale.txt`.
- `build.py`: makes all of the files above (`python3 design/icon-options/build.py`; needs Google Chrome for the PNGs).
  Edit a concept's geometry there and run it again.

**In use: concept 4, Slant Meter** (owner's choice, 2026-12-23, decision D79). Its layers are converted to VectorDrawables in
`app/app/src/main/res/drawable/` (`ic_launcher_foreground`, `ic_launcher_background`, `ic_launcher_monochrome`, and `ic_brand_mark`,
the bars alone), wired by `res/mipmap-anydpi/ic_launcher.xml` and `ic_launcher_round.xml`. The other five are kept as reference.

## Geometry and conversion notes

- Canvas is 108x108 dp and masks show the central 72. Every mark is drawn in a box of about 48 dp, then scaled by
  0.88 around the centre (54,54), so it stays well inside the 66 dp safe circle.
- The SVGs use only paths, rects, round-capped strokes, `fill-rule="evenodd"`, one `userSpaceOnUse` linear gradient
  (the background) and one group transform. Each of these maps directly to VectorDrawable: a `<group>` with
  `scaleX/Y` and `pivotX/Y` of 54, `android:fillType="evenOdd"`, stroke caps and joins, and `<gradient>` (API 24+).
- Monochrome layers are pure white silhouettes, so Android can tint them. A two-tone concept loses its accent in
  themed mode, which is expected.
- Lockup type is Manrope ExtraBold. The app already bundles it in `res/font`, and these renders use it.

## The six concepts

1. **Step Stack.** Three cards stacked like a staircase, rising up and to the right, with the top card lit.
   It says "cards" and "climbing" in one shape. The lit card is the only accent, following the app's
   monochrome-plus-iris rule.
2. **Maxed M.** A bold monogram M whose last stroke breaks out as an up-right iris arrow.
   The letter owns the name and the arrow turns it into "max". Round caps keep it friendly rather than corporate.
3. **Card M.** A solid iris card with a bold M cut through it.
   It is the most direct brand mark: a card, and the M of Maxxing. It is one shape in one colour, so it is calm on a
   home screen and the easiest to convert.
4. **Slant Meter.** A level meter at max: four slanted bars stepping up, with the last one lit.
   It shows "maxxing" as a meter pinned at full. The slant adds speed.
5. **Rank.** Three stacked chevrons, like rank stripes, for levelling up your benefits tier.
   It is the plainest and most legible shape of the six. It is the only concept on an iris tile, so it stands out on
   a busy home screen while the app inside stays dark.
6. **Lift.** A solid card whose top-right corner has lifted off and become an iris arrow tip.
   One move, nothing added: the card itself points up and to the right. A chip cut-out makes it read as a card and
   not a folder.

## My ranking

1. **3, Card M** (recommended). It is the strongest at 24 px: it reads as "purple card with an M" at a glance. Its
   themed icon is flawless, its lockup is tidy, and it is a single path, so conversion is trivial. It is the most
   ownable of the six and fits the app's restraint best.
2. **2, Maxed M.** It has the most personality and tells the "maxxing" story best. Behind 3 because an arrow on a
   letter is a common "growth" device, and because the arrow head gets busy at 24 px.
3. **6, Lift.** The most original idea. Behind 2 because the lifted tip is small at 24 px, and the shape needs a
   second look before the idea lands.
4. **1, Step Stack.** A pleasant, clear "wallet" read at large sizes. At 24 px the two back cards fade into the dark
   tile, leaving a small purple rectangle.
5. **5, Rank.** Very legible, but generic: stacked chevrons are a stock "upgrade" or rank symbol. The iris tile also
   breaks the dark family.
6. **4, Slant Meter.** At 48 and 24 px it reads as a phone signal-strength icon, which works against it in a status
   bar or launcher. Kept as the "meter at max" direction you asked for, but I would not pick it.

## Known weaknesses

1. **Step Stack.** The back cards lose contrast at small sizes, and the silhouette is close to generic
   "copy/layers" icons. Themed mode works, but the stack becomes a blob at 24 px.
2. **Maxed M.** The iris stroke overlaps the white M, so there is a visible seam at 512 px. The arrow head nearly
   touches the M at 24 px. In themed mode the two colours merge into one silhouette, which still reads but loses the
   arrow emphasis.
3. **Card M.** A letter in a box is a familiar app-badge pattern and less distinctive than 6. The M is heavy;
   reduce the stroke if it feels loud. Under a circle mask the wide card leaves more empty space at top and bottom.
4. **Slant Meter.** Reads as signal bars. The lowest bar is faint on the dark tile.
5. **Rank.** Generic symbol. On the iris tile the dark chevrons are dense, and the lockup needs a separate light
   colourway (`lock_cols` in `build.py`).
6. **Lift.** The tip is only about 3 px at 24 px. Some may read it as a ticket or tag. The chip detail is the most
   literal element in the set.
