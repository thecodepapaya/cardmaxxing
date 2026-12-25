# Google Play listing images

`build.py` makes the images in `fastlane/metadata/android/en-US/images/`:

- `icon.png` (512x512): the launcher icon, from `ic_launcher_background.xml` and `ic_launcher_foreground.xml`. Play rounds the corners itself.
- `featureGraphic.png` (1024x500): the bars, the name and one line.
- `phoneScreenshots/1.png` to `8.png` (1080x1920): app screens from the screenshot tests, each with a caption. They show made-up banks, cards and amounts. The list is `SCREENS` in the script.

It needs Google Chrome and Python with Pillow. From the repo root:

```sh
(. dev/android-env.sh && cd app && ./gradlew :app:recordRoborazziDebug)   # the app screens, if missing or out of date
python3 -m venv /tmp/store-venv && /tmp/store-venv/bin/pip install pillow
/tmp/store-venv/bin/python design/store/build.py
```

The listing texts are written by hand in `fastlane/metadata/android/en-US/` (`title.txt` 30 characters at most, `short_description.txt` 80, `full_description.txt` 4000). A release does not upload any of this; the workflow `app-play-listing.yml`, run by hand, does.
