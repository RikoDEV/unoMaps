<h1 align="center">
  <img src="docs/images/logo.svg" alt="unoMaps" width="420">
</h1>

<p align="center"><b>English</b> · <a href="README.pl.md">Polski</a></p>

**Maps and navigation for drivers in Poland, with anonymous road reports.** Speed cameras, police, hazards, average-speed
sections and truck limits. No accounts, no advertising, and servers anyone can run.

> **Early version.** The app has been checked on emulators only, not on a real phone or in a real car. Do not rely on it
> on the road.

## Install

<p align="center">
  <a href="https://github.com/RikoDEV/unoMaps/releases/latest"><img src="https://raw.githubusercontent.com/machiav3lli/oandbackupx/034b226cea5c1b30eb4f6a6f313e4dadcbb0ece4/badge_github.png" alt="Get it on GitHub" height="80"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/RikoDEV/unoMaps"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="80"></a>
</p>

<p align="center">Android 10 or newer. On GitHub, take the <b>arm64-v8a</b> file for a phone; <b>universal</b> fits every supported device
but is larger. Obtainium also keeps the app up to date.</p>

| ![Turn-by-turn navigation with lane guidance](docs/images/navigation.jpg) | ![A police warning while driving at night](docs/images/police.jpg) | ![Average speed in a section-control zone](docs/images/section-control.jpg) |
|:---:|:---:|:---:|
| **Navigate** | **Be warned** | **Keep your average** |

## Find your way

| ![The map](docs/images/map.jpg) | ![Searching for a place](docs/images/search.jpg) | ![A route before setting off](docs/images/route.jpg) |
|:---:|:---:|:---:|
| A map made for driving, light or dark | Places and addresses, with how far they are | Time and distance; add stops or compare routes |

Turn-by-turn has lane guidance, the road's limit beside your speed, traffic lights along the route, spoken instructions
in Polish or English, and a new route when you leave the old one.

## On the road

| ![A speed camera ahead while over the limit](docs/images/camera.jpg) | ![The question whether police are still there](docs/images/still-there.jpg) | ![The report sheet](docs/images/report.jpg) |
|:---:|:---:|:---:|
| **Cameras:** distance, and red when you are over | **Still there?** One tap keeps reports current | **Report** in two taps, your side or the other |

- Warnings work on a route and without one, in **driving mode**, also in the background and in picture-in-picture.
- **Section control** shows your average speed and the distance left.
- Only what concerns you: your direction and your road. Police across the road are marked "other side".
- A report nobody has confirmed says **unconfirmed**.
- No account and no name: a report is signed with a one-time key from a daily budget, which the server cannot trace back
  to your phone.
- Police and camera warnings are off outside Poland.

## Trucks and plugins

| ![Truck settings](docs/images/truck.jpg) | ![The Plugins page](docs/images/plugins.jpg) | ![A warning that came from a plugin](docs/images/plugin-warning.jpg) |
|:---:|:---:|:---:|
| Routes by your vehicle's real size and weight | Plugins stay off until you turn one on | A plugin's warning carries its name |

- **Trucks:** warnings for low bridges, weight limits and lorry bans. Mapped limits are incomplete: **obey the signs.**
- **Plugins:** other apps can bring in warnings from other services. Your exact position and your reports go to one only
  if you allow each. See [Writing a plugin](docs/wiki/Writing-a-Plugin.md).

## And more

| ![Settings](docs/images/settings.jpg) | <ul><li><b>Offline areas:</b> map, routes, search, cameras and truck limits without a connection</li><li><b>Android Auto</b>, tried on the Android Automotive emulator only</li><li><b>Traffic</b> from drivers who choose to share their speed</li><li><b>Trips</b> with a driving score, kept on your phone</li><li><b>Drones:</b> declared flights and manual reports</li><li><b>Your own servers:</b> choose them, share them by link, or pick from a signed list</li></ul> |
|:---:|:---|

<sub>Screenshots are from an emulator with demo reports, the sample plugin and local servers. Map data © OpenStreetMap
contributors.</sub>

## Privacy

Requests are sealed (Oblivious HTTP). Through a relay run by someone else, the relay sees who asks but not what, and the
server sees what but not who. The app still has to send servers data to work, including where you are: the
[privacy policy](docs/privacy-policy.md) says what goes where.

## Quick start

You need the Android SDK and NDK, a JDK and [Rust](https://rustup.rs).

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cd app
./gradlew assembleDebug
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

A debug build looks for servers on the computer an emulator runs on. Without them you get the map, but no reports,
cameras or routes. [Getting started](docs/wiki/Getting-Started.md) sets them up.

## Documentation

| I want to | Read |
|---|---|
| Build and run it | [Getting started](docs/wiki/Getting-Started.md) |
| Know what the app does, as a driver | [Using unoMaps](docs/wiki/Using-unoMaps.md) |
| Run a server | [Running a server](docs/wiki/Running-a-Server.md) |
| Write a plugin | [Writing a plugin](docs/wiki/Writing-a-Plugin.md) |
| Understand how it fits together | [Architecture](docs/wiki/Architecture.md) |
| Fix something that does not work | [Troubleshooting](docs/wiki/Troubleshooting.md) |
| Contribute | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Report a security problem | [SECURITY.md](SECURITY.md) |

The pages under [docs/wiki](docs/wiki/Home.md) are also published as the repository's GitHub wiki. Edit them here, not
in the wiki: the next publish replaces what was changed there.

## Repository

| Folder | What it is |
|---|---|
| [app](app/README.md) | The Android app (Kotlin, Compose), the plugin library and a sample plugin |
| [core](core) | The Rust core shared by the app and the servers |
| [server](server/README.md) | Node, token issuer, relay and map importer |
| [docs](docs) | Wiki pages, screenshots and the privacy policy |

## Licence

Copyright (C) 2026 RikoDEV

This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
version. It is distributed without any warranty. See [LICENSE](LICENSE).

If you run a changed server for other people, the licence asks you to offer them your changes.

One exception: [app/plugin-api](app/plugin-api), the library plugins are built on, is under the
[Apache License 2.0](app/plugin-api/LICENSE), so that a plugin need not be AGPL.

Map data is from OpenStreetMap under the ODbL, and keeps that licence.
