# OpenRadioFM — personal fork for a US MT8163 car stereo

<img src="docs/img/app_icon.png" width="96" alt="OpenRadioFM icon">

This is a personal fork of [kapi21/OpenRadioFM](https://github.com/kapi21/OpenRadioFM), an FM radio
app for Android car stereos (head units) by Jimmy80. The original project and its documentation are
in Spanish; the original README is kept here as [README.es.md](README.es.md).

## What this fork is for

The fork tunes OpenRadioFM for **one stereo: a US-market MediaTek MT8163 unit ("HCN" radio
service) in daily use in a car**. It is not a general release. Changes are made for US FM/AM
radio and for that stereo's hardware, and features that do not apply to it have been removed.
Other stereos supported by the original app are untested here and may work worse than upstream.

The work lives on the **`feature/stereo-ui`** branch. `main` is upstream's code with only this README changed.

If you want the app for your own stereo, use the original project. If you have the same kind of
MT8163 stereo in the US, this fork may be useful as it is, or as a source of fixes.

## What the fork changes

**Radio for the US**
- US tuning steps, US program-type names (Rock instead of the European list), and a warning when
  the stereo's radio region is not set to USA.
- AM works as a real band: the band button reaches it, auto scan saves AM stations 10 kHz apart.
- AF and TA are switched off at start; on this stereo they sent the tuner hunting across the dial.

**Songs, covers and station logos**
- Song and artist are read from the station's radio text the way US stations really send it:
  station tags, ads and promos are dropped, and text that arrives in pieces, with holes or half
  overwritten is held and pieced together before it is shown.
- Album covers are looked up for the song and shown as the screen background; the station logo is
  shown when no song is known.
- When a station names no song over the air, the song can be taken from the station's internet
  now-playing feed.
- The station's internet stream can be played in place of a weak FM signal.
- A "Recently played" list keeps the last 30 songs with covers.

**Screen**
- A layout made for driving: large frequency, a slide-to-tune strip with a number pad, labels
  under every button, signal bars, an RDS light, a 12-hour clock and the car's outside temperature.
- Day and night themes follow the car's headlights.
- After a set time without touches the screen shows only the cover art (time and brightness are
  settings).
- A hardware button can be learned to open the radio.

**Working with CarLink**
- The app sends now-playing (song, cover, station, signal, presets) to the companion
  [CarLink fork](https://github.com/kthejoker20/CarLink), which shows and controls the radio in a
  bar while Android Auto or CarPlay is on screen.

**Stability on the MT8163**
- Many fixes to the MT8163 engine, scanning, presets, the radio service's lifetime, threads and
  leaks, found by code review and from logs recorded in the car.

**Debug log**
- A tap on the power button turns a debug log on (the button turns green); a long press still
  turns the radio off. The log records what each station sends, what the screen shows and why,
  and every cover lookup.
- With the log on, a second tap offers **Send log**, which uploads the log to a private GitHub
  repository. The repository and its token are read from `logupload.properties` at build time
  and are never in this repository (template: `logupload.properties.example`). A build without
  that file cannot upload.

## Hardware

| Stereo | Chip | Status in this fork |
|---|---|---|
| Alps / Junsun V1 Pro / Topway type, HCN radio service | MediaTek MT8163 | Used daily, the only one tested |
| Everything else the original supports (K706, MT8768, MTK8259/8667, NWD, SPD, FYT) | — | Untested; use upstream |

## Building

Requirements: JDK 17, Android SDK 35, the Gradle wrapper in this repository.

```bash
git clone https://github.com/kthejoker20/OpenRadioFM.git
cd OpenRadioFM
git checkout feature/stereo-ui
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

- The original app's station and logo database (Supabase) needs a URL and a public key in
  `local.properties` or `supabase.properties`; see `local.properties.example` and
  `supabase.properties.example`.
- Without a release keystore the APK is signed with your debug key. It will not install over the
  official APK, which has a different signature: back up your settings in the app, uninstall the
  official one, install this one and restore.

## Credits and license

OpenRadioFM is developed by Jimmy80 and contributors
([kapi21/OpenRadioFM](https://github.com/kapi21/OpenRadioFM)). This fork only adapts it.

```
Copyright 2025-2026 Jimmy80

Licensed under the Apache License, Version 2.0.
See the LICENSE file for details.
```
