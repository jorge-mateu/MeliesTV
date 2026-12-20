<p align="center"><img src=".github/icon.svg" width="96" height="96" alt=""></p>

<h1 align="center">Méliès TV</h1>

<p align="center">
  Live TV for Android TV, from the channels your TV's tuner already has.<br>
  Typing a channel number switches in 1.3 s; TCL's own app takes 4.4 s.
</p>

<p align="center"><b>English</b> · <a href="README.es.md">Castellano</a></p>

Live TV app for Android TV. It plays the free-to-air (DVB-T) channels the TV's own tuner already has
stored, and switches channels faster than the manufacturer's app. There is one build for the
**TCL C06** and one for the **Sony BRAVIA**.

## What it does

- Reads the channel list from the TV's tuner (`READ_TV_LISTINGS` permission): no channel scan needed.
- Starts on the last channel watched and switches channels with its own `TvView.tune()`.
- Shows each channel's logo on its banner if you add the logos before building (see
  [Channel logos](#channel-logos)), opens with the remote's TV button and from any Android TV channel link.
- **TCL:** INFO shows what's on now, from Spain's free-to-air guide published by
  [TDTChannels](https://www.tdtchannels.com), which has no Atresmedia channels (Antena 3, laSexta,
  neox, nova...). The menu, zoom and sound buttons open TCL's panels, and the guide button opens TCL's guide.
- **Sony:** INFO, teletext and the other tuner keys go to the tuner, which draws its own screens. This
  build has no internet permission.

## Remote control

| Button | What it does |
|---|---|
| CH+ / CH−, ↑ / ↓ | Next / previous channel |
| Digits | Go to a channel (switches at once when no longer number can match) |
| OK | Channel list (or confirms the number being typed) |
| ← | Previous channel on Sony; on TCL, volume down (→ volume up) |
| Last channel | Previous channel |
| Back | Closes whatever is open; on TCL it goes to the previous channel and never leaves the app (like TCL's own app) |
| INFO | What's on now (TCL) or the tuner's banner (Sony) |
| Subtitles / language | Cycles the subtitle or audio track (TCL) |

## Builds: one per TV

The project builds two APKs with product flavors (`app/build.gradle.kts`). `src/tcl/Brand.kt` and
`src/sony/Brand.kt` set `TCL` and `SONY` as constants, so R8 drops the other brand's code.

| Flavor | TV | Own code |
|---|---|---|
| `tcl` | TCL C06 (Android 11) | `src/tcl/`: internet guide, TCL panels, `INTERNET` permission |
| `sony` | Sony BRAVIA | `src/sony/`: keys forwarded to the tuner |

## Build

You need:

- **JDK 21 or newer** (tested with 21 and 25).
- Android SDK with platform 35, in `local.properties` (`sdk.dir=...`) or `ANDROID_HOME`.
- `adb` to install on the TV.

```bash
./gradlew test             # unit tests for both builds
./gradlew assembleRelease  # app/build/outputs/apk/{tcl,sony}/release/app-{tcl,sony}-release.apk
```

## Channel logos

The logos of Spain's free-to-air channels are not in this repository: each one belongs to its
broadcaster. Without them Méliès builds and works the same, with its own badge on every channel. To
have them in your own build:

1. Install `curl` and, to keep the APK small, ImageMagick (`magick`). Without ImageMagick the
   original PNGs are used as they are.
2. From the project folder, run:

   ```sh
   scripts/fetch-logos.sh
   ```

   It downloads the 57 logos that `scripts/channel_logos.xml` names from
   [tv-logo/tv-logos](https://github.com/tv-logo/tv-logos) (`countries/spain`) into
   `app/src/main/res/drawable-nodpi/` and copies the mapping to `app/src/main/res/values/`.
   `.gitignore` keeps both out of git.
3. Build and install as usual (below). The logo appears on the banner when you change channel.

To add a channel, or one from another country: put its image in `app/src/main/res/drawable-nodpi/`
as `ch_<name>.webp` or `.png` (lower case, digits and `_` only) and add a line to
`scripts/channel_logos.xml`: `<item name="logo_KEY" type="drawable">@drawable/ch_<name></item>`. `KEY` is
the channel's name as the TV lists it, in lower case, without accents, spaces, punctuation or a
trailing HD/UHD: "La 1 HD" is `la1`, "À Punt" is `apunt`. Then run the script again, or copy the
file to `app/src/main/res/values/` yourself.

The logos are trademarks of their owners.

## Install on the TV

Turn on network debugging on the TV, then:

```bash
adb connect <tv-ip>:5555
scripts/install.sh <tv-ip>:5555
```

`install.sh` picks the APK for the TV's brand, compiles it ahead of time (`speed`) so it doesn't start
slowly, grants `READ_TV_LISTINGS` (otherwise the app asks for it on first start) and switches on its
accessibility service, "Méliès: botón TV del mando": the remote's TV button opens Méliès, and on TCL
closing TCL's guide brings Méliès back. Without adb, switch it on in Settings > Accessibility.

### On the TV

- Channels already scanned with the manufacturer's TV app.
- Nothing else: the TV button lives in Méliès.

## Performance

`scripts/` times the app from the tuner's own log lines, so Méliès and the manufacturer's app are
measured against the same clock:

| Script | Measures |
|---|---|
| `bench.sh` | Start and channel switches on TCL, against TCL's app |
| `bench-sony.sh` | The same on Sony |
| `bench-from-live.sh` | TCL: time to picture when Méliès opens over TCL's app |
| `bench-fluid.sh` | Smoothness of the channel list and banner |

Results, method and tested versions are in [BENCHMARKS.md](BENCHMARKS.md).

## Layout

```
app/src/main/java/com/melies/tv/
  MainActivity.kt   playback, remote keys, channel list, banner and INFO
  MeliesApp.kt      preloads the saved channel list while the app starts
  Channels.kt       channel model, lookup by number, logo names
  Programs.kt       current programme and resolution labels
  Guide.kt          TDTChannels XMLTV guide (TCL only)
app/src/{tcl,sony}/ each brand's code and manifest
scripts/            install and benchmarks
```

## Limits

- Tested on two TVs only: a TCL C06 (Android 11) and a Sony BRAVIA (Android 9). Each build has
  code written for that TV; other models, even from the same brands, may not work.
- It plays only the channels the TV's tuner has stored: it is not an IPTV player.
- Installing the APK alone, without `scripts/install.sh` over adb, leaves out two things: the
  ahead-of-time compilation (the app starts slower until Android has profiled it) and the
  `WRITE_SECURE_SETTINGS` permission. Without that permission the TV-button service stays off after
  a force-stop of Méliès until you switch it on again in Settings > Accessibility.
- Independent project: not affiliated with or endorsed by Sony, TCL, Google or any broadcaster.
  Their names and logos are trademarks of their owners.
- To report a vulnerability, see [SECURITY.md](SECURITY.md).

## Before distributing

Release builds are signed with your own key when `keystore.properties` exists next to this file, and
with the debug key otherwise. Create the key once:

```sh
keytool -genkeypair -keystore melies-release.jks -storetype PKCS12 -alias melies \
    -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=Melies TV"
```

and write `keystore.properties` with `storeFile=melies-release.jks`, `storePassword=`, `keyAlias=melies`
and `keyPassword=` (the same password). `.gitignore` keeps both files out of the repo. Keep a copy of
both somewhere safe: without them no update can be installed over a copy signed with that key. A TV
that has a debug-signed copy needs `adb uninstall com.melies.tv` once before the first install.

## License

[GPL-3.0](LICENSE) © 2026 Jorge Mateu. The channel logos are not part of this project and are not covered by it.
