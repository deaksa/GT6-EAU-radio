# GT6-EAU Radio

Replacement for the stock FM radio app: editable stations, logos, a clean landscape interface. Volume functions
live in a separate app, Volume Doctor; keep them out of here.

## Working on it
- `./build.sh` builds with a throwaway key; `python3 test/ui_test.py out` writes screenshots to `out/`. Look at them after interface changes.
- `python3 test/screenshots.py docs/screenshots` retakes the README's screenshots, when those screens change. Only invented stations and logos there.
- `test/mock.js` stands in for `window.Native`. A new bridge method needs a stub there.
- Never commit a key or password. The release key is not on this machine unless the user put it there; ask, don't generate a new one.
- Every release: raise `versionCode` and `versionName` in `AndroidManifest.xml`, and the version text in `assets/app.js` and `Store.java`.
- The app was called H6 Radio, up to 0.13 (`versionCode` 13), and restarted at 0.1 with `versionCode` 14. The code must keep going up, or Android refuses the update.
  The package `app.h6radio` and the key alias `h6radio` keep the old name on purpose: changing the package makes it a different app, without the saved stations.
- Plain Java 8 without lambdas or libraries, compiled against API 23 with Debian's tools. Newer APIs are called by reflection.
  Moving to Gradle and the current SDK would lift both limits: keep the package name, the key, `minSdk 26` and `targetSdk 29`.
  Raising `targetSdk` is a separate job: 30 blocks custom toasts from the background, 31 needs PendingIntent flags,
  34 needs foreground service types.
- The interface is HTML in a WebView, so it can be tested in a browser. Main screen size: 1920x720 at density 1.5 is assumed, not confirmed.

## The unit
AiNavi H6 / Choiceway GT6-EAU, QCM6125, Android 13. The radio tuner and the amplifier sit behind a microcontroller (MCU).
Apps reach them through the exported service `com.szchoiceway.eventcenter/.EventService`.
- Calls are marshalled by hand in `Gateway.java`; the transaction number is the method's ordinal in the vendor's AIDL.
  Source: https://github.com/armeehn/device-reveng (`AIDL_ORDINALS.md`, `CAR_API.md`, `OEM_SYSTEM.md`). Check numbers there, never guess.
- Raw MCU frames go out as broadcast `com.szchoiceway.eventcenter.EventUtils.ACTION_MCU_CMD_EVENT`, byte array extra
  `EventUtils.MCU_CMD_DATA`. The same line carries climate and CAN commands: only send documented frames.
- Settings: `content://com.szchoiceway.eventcenter.SysVarProvider/SysVar` (`keyname`, `keyvalue`) to read, `changeSetup(key, value)` to write.
- Vendor apps are signed with a private platform key and can't be replaced in place.
- No emulator has the vendor service. Behaviour on the unit can only be checked by the user, or over ADB if the unit allows it.

## Radio facts
- FM frequencies are in 10 kHz (9480 = 94.8 MHz), AM in kHz. Bands 0-2 are FM, 3 and up AM.
- To play: `setCurModeCallback(1, cb)`, `setRadioCallback(cb)`, `sendMode(1, true)`, in that order. `sendMode` blocks on the MCU: worker thread only.
- `getRadioPTYName` is misnamed: it is the RDS station name. It keeps the old station's name until a new one arrives (`forgetName`).
- There is no signal strength, no RDS PI code and no RadioText. So stations are matched by RDS name (`Stations.java`, mirrored in
  `assets/app.js`: change both), and "FM not available" means no matching name and no stereo about 4.5 s after tuning.
- AF and TA are toggle keys (21, 23); read the state back. With TA on, seek skips stations without traffic news, so Scan switches it off.
- Internet streams use Android audio, so the tuner is released first (`exitCurMode`).
- `presets.json`: `{id, name, freq, band, logo, auto, noLogo, alts: [freq], rds, stream}`. Stay compatible with it: the user's stations are in there.

## State at 0.2
Confirmed on the unit: sound, scan, saving stations, steering wheel buttons, logo search; frequency on the car's display.
Built since, no result from the unit yet:
- AF, TA, genre; grouping by RDS name, merging, learning frequencies
- country-first and automatic logos
- internet streams and the switch from FM
- station name to the car's display: `setValidModeInfor` was sent on the unit, but the display kept showing the frequency. This version sends a Hiworld box's own messages instead (`CarText`): title line, or the name in the frequency field. Which one the display shows is untested.
- station card over other apps: its looks have never been seen, only the settings page
Untested on the unit: `StockRadio` points the gateway setting `Set_CustomizedRadioPackage` at this app (read via SysVar, written via `changeSetup`), then tests it with `postRunModeActivity(1)` and undoes it on failure. `BootReceiver`/`afterBoot`/`settle` carry on after the car was off if `wasPlaying` was noted. Confirmed by the user on the unit: without this, starting the car opens the stock radio.

First result from the unit (before 0.2): with both start settings on and the permission given, nothing happened after the car was off and on.
Since then, untested on the unit: `TunerService` stays running while the car is off, because the car's signals (`ACTION_ACC_OPEN_CLOSE_EVT`, `ACTION_ACC_SLEEP_STATUS_EVT`)
only reach a running app and waking from sleep sends no boot signal. `CarPower` holds the rules for their order. While the car is off `exitCurMode` isn't called, since it overwrites `Sys_Last_Mode`.
The radio may only come back if it was playing when the car went off. A force-stop by the unit would still defeat all this; the start log in Settings shows it as a gap without "app ended".

Known limits: no return from stream to FM by itself.
