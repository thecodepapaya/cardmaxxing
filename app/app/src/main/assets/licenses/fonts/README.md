# Bundled fonts

Both are licensed under the SIL Open Font License 1.1 (texts beside this file); neither declares a Reserved Font Name.

- Manrope (https://github.com/googlefonts/manrope): `res/font/manrope_*.ttf`, static instances at weights 500, 600, 700
  and 800 of the variable font from google/fonts.
- Inter 4.1 (https://github.com/rsms/inter): `res/font/inter_*.ttf`, the static Regular, Medium and SemiBold.

All seven files are subset (fontTools `pyftsubset`) to Basic Latin, Latin-1, general punctuation and the `₹ − ≈ ×`
signs the app draws, keeping kerning and the `tnum`, `lnum`, `case` and fraction features.
