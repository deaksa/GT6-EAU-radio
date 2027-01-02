# GT6-EAU Radio 0.2

FM/AM radio for AiNavi H6 GT6-EAU (QCM6125) and similar Choiceway/ZXW head units.
It is used instead of the stock radio app, which stays installed.

![Main screen: the station playing on the left, saved stations with logos on the right, the tuning dial below](docs/screenshots/main.png)

| Scan for stations | Edit a station |
| --- | --- |
| ![Scan result: stations found on the FM band, with tick boxes](docs/screenshots/scan.png) | ![Station editor: name, frequency, logo and internet stream](docs/screenshots/editor.png) |

The screenshots show the app's interface in a browser at 1920x720, with invented stations and logos.

## Features
✓ means confirmed on a GT6-EAU unit. Everything else is built, but has no recorded result from a unit yet.

**Listening**
- FM playback ✓
- AM, and tuning by seek, single steps or a dial you can drag
- Next and previous station with the steering wheel buttons ✓, or from the notification
- AF and TA switches, a notice during traffic announcements, and seek by genre
- Five tuner regions: Europe, North America, Latin America, OIRT and Japan

**Stations**
- Scan the band and save the stations you want ✓
- Copy the frequencies stored in the stock radio
- Edit the name, frequency, logo and order, and undo a delete
- One station on several frequencies: recognised by its RDS name, learned while you listen, and tried in turn when
  the signal is gone. Duplicates can be merged

**Logos**
- Search online by station name ✓, or choose a picture from the unit
- Missing logos are picked automatically from the stations of your country

**Internet streams**
- Find a station's stream or enter its address, and test it in the editor
- Plays the stream when the station can't be found on FM. You switch back to FM yourself

**In the car**
- Opens in place of the stock radio, from the Mode button and when the car starts. Turning this on runs a short test,
  and undoes the change if it fails
- Carries on after the car was off, if it was playing
- Shows the station's name and logo over other apps for 3 seconds when you change station with the steering wheel
- Sends the station name to the car's own display, if the car supports it. Toyotas with a Hiworld box have two ways to try

## Install
1. Copy `gt6-eau-radio.apk` to a USB stick and open it on the unit, or run `adb install -r gt6-eau-radio.apk`.
2. Close the stock radio, then open GT6-EAU Radio. No root is needed for the app itself.

To remove it, first turn off Settings > Use instead of the stock radio, then uninstall it like any other app. The stock radio is left in place.

## If something fails
Run `adb logcat -s GT6EAURadio` while reproducing it. Settings > About shows the last tuner error.
If it doesn't come back with the car, open Settings > Carry on after starting the car > Start log.

## Build
`./build.sh` (the packages it needs are listed at the top).
`python3 test/ui_test.py out/` runs the interface tests (needs Playwright and Pillow).
`python3 test/screenshots.py docs/screenshots` takes the screenshots above again.
`test/StationsTest.java` tests the station rules (needs an org.json jar), `test/CarPowerTest.java` what happens when the car goes off and on.

## Releases
Push a tag that matches `android:versionName`, such as `v0.1`. Raise `android:versionCode` for every release, even though the version name restarted at 0.1.
GitHub Actions runs the tests, signs the APK and attaches it to a GitHub release.
Without a computer: on the releases page, draft a new release with a new tag of that name on `main` and publish it. The signed APK is added to it a few minutes later.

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
- `StockRadio.java`: points the car's "radio app" setting at this app; `BootReceiver.java`: carries on after a start; `CarPower.java`: what the car's power signals mean; `StartLog.java`: notes them for Settings
- `Store.java`: presets, logos, logo search (radio-browser.info)
- `assets/`: the interface

The tuner interface was documented by https://github.com/armeehn/device-reveng.
Fonts: Big Shoulders and Instrument Sans, SIL Open Font License (in `assets/`).
