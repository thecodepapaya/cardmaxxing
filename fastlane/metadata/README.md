# Play Store release notes and listing

This directory holds the Google Play "What's new" texts and the store listing for English (`en-US`).

## Store listing

The files are in `android/en-US/`: `title.txt` (30 characters at most), `short_description.txt` (80), `full_description.txt` (4000), and `images/` (`icon.png` 512x512, `featureGraphic.png` 1024x500, 2 to 8 PNGs in `phoneScreenshots/`, shown in file name order). The images are rebuilt with [design/store/build.py](../../design/store/README.md).

`.github/workflows/app-play-listing.yml`, run by hand, uploads them and overwrites the `en-US` listing in Play Console. A release never uploads them. Check them with `bundle exec fastlane android validate_listing`.

## Release notes: one file per release

```text
fastlane/metadata/android/en-US/changelogs/<Play version code>.txt
```

The Play version code is `versionCode` in `app/app/build.gradle.kts` times 10 (the build multiplies it for every release output; the bundle adds nothing, a per-CPU APK adds 1 to 4).

| `versionName` | `versionCode` | File |
|---|---|---|
| 0.1.1 | 2 | `20.txt` |
| 0.1.2 | 3 | `30.txt` |
| 0.1.3 | 4 | `40.txt` |
| 0.1.4 | 5 | `50.txt` |
| 0.1.5 | 6 | `60.txt` |

Write the file by hand, in the same commit that raises `versionCode`. Without it the Play upload fails (the GitHub release is made all the same).

## Rules

- 1 to 4 lines, each starting with `- ` and longer than 12 characters. No empty lines.
- Printable ASCII only; no `<` or `>`, no Markdown.
- 500 characters at most.
- Plain words for the person using the app: what changed for them, not how.

```text
- Reads more bank alert wordings
- Hiding a card now also stops messages from its sender
```

## Check it

```sh
bundle config set --local path vendor/bundle   # once; keeps the gems out of the system Ruby
bundle install
bundle exec fastlane android validate_changelog
bundle exec fastlane android validate_listing
```

`bundle exec fastlane android release` uploads the release notes with the app bundle at `PLAY_AAB`; `.github/workflows/app-play.yml` runs it with the bundle of a GitHub release and the release notes as they are at its tag. Setup and secrets: [.github/AUTOMATION.md](../../.github/AUTOMATION.md#google-play).
