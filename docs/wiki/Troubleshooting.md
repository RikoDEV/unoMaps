# Troubleshooting

## Building

| Problem | Fix |
|---|---|
| "Install the Android NDK" | Install it with the SDK manager |
| Rust cannot find `core` for an Android target | `rustup target add aarch64-linux-android x86_64-linux-android` |
| SDK not found | Set `sdk.dir` in `app/local.properties` |
| Windows: `cargo test` cannot overwrite a program | Stop the node or issuer you left running |

## Running

| Problem | Fix |
|---|---|
| A server will not start | Give it `--contact` or `UNOMAPS_CONTACT` |
| No reports or cameras | Start a node and issuer; check the addresses under Settings → Servers |
| Reports refused | Settings → Servers → Check compatibility |
| No routes or speed limits | The node needs `--valhalla`, or download an offline area with route tiles |
| "Waiting for GPS" on an emulator | Set a location in the emulator's Extended controls |
| No police or camera warnings | They are off outside Poland: set the emulator's location in Poland |
| A release build refuses the server | It needs HTTPS, and a relayed address needs the key pinned (`#<fingerprint>`) |
| The app feels slow | Judge speed with `./gradlew assembleOptimized`, not a debug build |

## Plugins

| Problem | Fix |
|---|---|
| Not listed under Plugins | The service must be exported, with the `pl.unomaps.PLUGIN` intent filter |
| Listed, on, but no warnings | Answer within 5 s; check the kinds and coordinates; police and cameras are off outside Poland |
| It switched itself off | It was signed with another key: turn it on again if you trust it |
| See what went wrong | `adb logcat -s unoPlugin unoMaps` |

The app is checked on emulators only, so a real phone may show problems that are not here.
