# GT6 EAU Radio 0.1

FM/AM radio for AiNavi H6 GT6-EAU (QCM6125) and similar Choiceway/ZXW head units.
The basics have run on a GT6-EAU unit. The RDS functions are tested against a simulated tuner only.

## Install
1. Copy `gt6-eau-radio.apk` to a USB stick and open it on the unit, or run `adb install -r gt6-eau-radio.apk`.
2. Close the stock radio, then open GT6 EAU Radio. No root is needed for the app itself.

To remove it, uninstall it like any other app. The stock radio is left in place.

## If something fails
Run `adb logcat -s GT6EAURadio` while reproducing it. Settings > About shows the last tuner error.

## Build
`./build.sh` (the packages it needs are listed at the top).
`python3 test/ui_test.py out/` runs the interface tests (needs Playwright and Pillow).
`test/StationsTest.java` tests the station rules (needs an org.json jar).

## Releases
Push a tag that matches `android:versionName`, such as `v0.1`. Raise `android:versionCode` for every release, even though the version name restarted at 0.1.
GitHub Actions runs the tests, signs the APK and attaches it to a GitHub release.

One-time setup, in a `release` environment limited to `v*` tags:

| Name | Kind | Value |
| --- | --- | --- |
| `KEYSTORE_B64` | secret | `base64 -w0 key.p12` |
| `KEYSTORE_PASSWORD` | secret | the key's password |
| `SIGNING_CERT_SHA256` | variable | `e35c63e6aca94d56115b263e0d078bcdfe20c70318a7d276bb855aef961bb1d7` |

The key must stay the same for the life of the app (alias `h6radio`). With another one, Android asks to
uninstall first, which deletes the stations.

`./build.sh` on its own signs with a throwaway test key. For a release build by hand, set `KEYSTORE` and
`KEYSTORE_PASSWORD` first.

## Layout
- `Gateway.java`: calls to the vendor's `com.szchoiceway.eventcenter` service
- `TunerService.java`: playback, audio focus, media session, steering wheel keys
- `StreamPlayer.java`: internet streams, used when FM fails
- `StationCard.java`: the station card shown over other apps
- `Stations.java`: recognises one station on several frequencies by its RDS name
- `CarText.java`: messages for the display between the dials (Toyota with Hiworld box)
- `StockRadio.java`: points the car's "radio app" setting at this app; `BootReceiver.java`: carries on after a start
- `Store.java`: presets, logos, logo search (radio-browser.info)
- `assets/`: the interface

The tuner interface was documented by https://github.com/armeehn/device-reveng.
Fonts: Big Shoulders and Instrument Sans, SIL Open Font License (in `assets/`).
