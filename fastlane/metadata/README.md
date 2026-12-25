# Play Store release notes

This directory holds the Google Play "What's new" text for English (`en-US`). The store listing itself (description, screenshots, other languages) is managed in Play Console; nothing here uploads it.

The listing assets are in `android/en-US/`: `title.txt`, `short_description.txt`, `full_description.txt`, and `images/` (icon, feature graphic, phone screenshots).
Add them in Play Console by hand; the images are rebuilt with [design/store/build.py](../../design/store/README.md).

## One file per release

```text
fastlane/metadata/android/en-US/changelogs/<Play version code>.txt
```

The Play version code is `versionCode` in `app/app/build.gradle.kts` times 10 (the build multiplies it for every release output; the bundle adds nothing, a per-CPU APK adds 1 to 4).

| `versionName` | `versionCode` | File |
|---|---|---|
| 0.1.1 | 2 | `20.txt` |
| 0.1.2 | 3 | `30.txt` |

Write the file by hand, in the same commit that raises `versionCode`. A release without it fails before anything is built.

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
```

`bundle exec fastlane android release` uploads the file with the app bundle; `.github/workflows/app-play.yml` runs both. Setup and secrets: [.github/README.md](../../.github/README.md#google-play).
