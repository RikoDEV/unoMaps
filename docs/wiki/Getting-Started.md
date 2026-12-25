# Getting started

From a fresh clone to the app reporting on an emulator.

## What you need

- Android SDK with platform 37.2, and the NDK (CI uses `30.0.16248370`)
- A JDK (CI uses 25)
- [Rust](https://rustup.rs), stable
- An emulator or a phone with Android 10 or newer

```sh
rustup target add aarch64-linux-android x86_64-linux-android
```

`app/local.properties` must point at the SDK (`sdk.dir=…`). Android Studio writes it for you.

## Build the app

```sh
cd app
./gradlew testDebugUnitTest assembleDebug
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

The first build takes a while: it compiles the Rust core for both processors and generates its Kotlin bindings.

## Run the servers

From the repository root, in two terminals. Every server needs an address to be written to.

```sh
cargo run --release -p unomaps-issuer -- --contact you@your.domain
cargo run --release -p unomaps-node -- --contact you@your.domain
```

The emulator finds them at `10.0.2.2:8788` and `10.0.2.2:8787`, the defaults of a debug build. This issuer accepts any
device, which is for development only.

Add a police report from a pretend second phone, using the node and issuer above:

```sh
cargo run --release -p unomaps-node --example phone -- report http://127.0.0.1:8787 http://127.0.0.1:8788 police 52.2320 21.0122
```

## Routes

Routes and speed limits need a [Valhalla](https://github.com/valhalla/valhalla) server with map tiles. Download an
OpenStreetMap extract (Geofabrik has one for Poland), then build the tiles and run the server:

```sh
pip install pyvalhalla osmium
server/tools/build_truck_tiles.sh poland-latest.osm.pbf valhalla
valhalla_service valhalla/valhalla.json 1
```

On Windows run the script in Git Bash. The server listens on port 8002: add `--valhalla http://127.0.0.1:8002` to the
node.

## A real phone

`10.0.2.2` exists only inside an emulator. Build with your computer's address, and start the servers with
`--listen 0.0.0.0:<port>`:

```sh
./gradlew assembleDebug -PnodeUrl=http://<address>:8787/ohttp -PissuerUrl=http://<address>:8788/ohttp -PvalhallaUrl=http://<address>:8002
```

This is plain HTTP, open to your network. Only debug builds accept it.

## Tests

```sh
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
cd app && ./gradlew testDebugUnitTest
```

More on the app, including release builds, signing, screenshot tests and Android Automotive, is in
[app/README.md](../../app/README.md).
