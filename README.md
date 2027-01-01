# Concord Surge

A lightweight, pure-native Android proxy client (Kotlin + Jetpack Compose + dual-process `:core` isolation) powered by the [Concord](https://github.com/concord-net/concord) Rust proxy core, targeting Surge / Egern-grade network observability and HTTPS MITM debugging with minimal background memory overhead (target `:core` PSS 25–50 MB).

Current version: **1.1.0** (`versionCode` 11), `arm64-v8a`, Android 8.0+.

## License

This project is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)**, matching the upstream [`concord-net/concord`](https://github.com/concord-net/concord) core linked into the Android `:core` process. See [`third_party/concord/LICENSE`](third_party/concord/LICENSE) for the full upstream license text.

## Features

- **Dashboard** — start/stop, rule/global/direct mode, live traffic, per-process memory, active profile and its warnings.
- **Requests** — live and finished connections per app, with rule, policy chain, connection timing and one-tap rules.
- **DNS** — live query records, cache state, upstream, and an on-demand resolver probe.
- **Proxies** — policy groups, streaming delay tests, and a form + YAML node editor that keeps comments and unknown keys.
- **MITM** — CA generation, rotation, export and trust detection, hostname list, HTTP capture with headers and bodies. HTTPS is passed through untouched until the device trusts the CA.
- **Profiles and rules** — several profiles, subscriptions, file import, reorderable rules.
- **Quick Settings tile** — start/stop with live state and profile name; asks for VPN consent when it is missing.
- **Per-app proxy** — all apps, bypass selected, or only selected. The app itself always stays outside the VPN.
- **Local proxy without VPN** — serves the profile's `mixed-port` / `port` / `socks-port` / `listeners`, shows the addresses in service and ports that failed to open.
- **Providers** — list, update and health-check proxy and rule providers.
- **Core log** — last 2000 lines, recorded from the start of the core (debug lines only while the page is open); level filter, search, copy.
- **Recovery** — while the UI process lives, a VPN or local proxy that was running comes back after `:core` died; a second crash within 30 s is only reported.
- **YAML editor** — full screen, with undo, a syntax check that points at the line, and a prompt before unsaved edits are dropped.
- **Settings** — light, dark or system theme, IPv6, local proxy port, background limits, memory preset (32 / 64 / 128 MB), fake-ip / redir-host, history limits, clear history, reset traffic, always-on VPN.

## Architecture

```
:app process (Compose UI)  ── AIDL ──  :core process (VpnService, tile, stores)
                                          │ ConcordNative (JNI, libconcord_jni.so)
                                          └ JSON-RPC 2.0 frames ── libconcord.so
```

- `:core` has no UI dependency and survives the UI process. It starts on its own for the tile and for always-on VPN.
- Values that may exceed the Binder limit (profiles, bodies, lists) travel as `LargeText`: inline up to 64 KiB, through a pipe above.
- A profile is validated, applied, and only then written to disk. A rejected `config.apply` makes Concord drop to an empty
  default *and* overwrites what `replay` would use, so `:core` keeps `last_good.json` and re-applies it itself.
- Android drops a VPN service whose process died without restarting it, `START_STICKY` or not. The UI process restarts it; without one, only always-on VPN does.
- `config.patch` replaces `mitmCapture` and `mitmTrustedCa` even when they are left out, so both are always sent together (`MitmHostOptions`).
- The core's memory watchdog measures the RSS of the whole process, so the limit it gets is the RSS at start-up, plus code pages, plus the preset.
- `dex` files are stored uncompressed. Deflated, ART unpacked them into about 55 MB of private memory in `:core`.

## Repository Layout

- `third_party/concord/` — Git submodule pinned to the verified upstream `concord-net/concord` commit.
- `core-jni/` — Thin Rust JNI glue crate (`libconcord_jni.so`) bridging `io.concordsurge.core.jni.ConcordNative` to Concord's C ABI.
- `android/` — Multi-module Android Gradle project (`:shared`, `:core` in `android:process=":core"`, `:app` Compose UI).
- `scripts/build-concord-android.sh` — Reproducible cross-compilation script for `arm64-v8a` `libconcord.so` and contract export.
- `scripts/build-jni-android.sh` — Builds `arm64-v8a` `libconcord_jni.so` (reusing prebuilt `libconcord.so`) and syncs both `.so` libraries into `android/core/src/main/jniLibs/arm64-v8a/`.
- `native/include/concord.h` — Canonical C ABI header derived from `bins/android/src/abi.rs` and `crates/ffi/src/abi.rs`.
- `native/schema/api.json` — Exported Concord JSON-RPC 2.0 control plane schema.
- `docs/concord-interface.md` — Source-verified Stage 0 audit: toolchain paths, C ABI & JSON-RPC 2.0 contract, 6 core capability verifications, Surge/Egern gap list, and dual-process architecture plan.

## Prerequisites

- **Rust**: `rustup` with toolchain `1.100.0` (auto-selected by `third_party/concord/rust-toolchain.toml`) and target `aarch64-linux-android`
- **Android NDK**: `28.2.13676358` (r28c, matching Concord CI) under `$ANDROID_SDK_ROOT/ndk/`
- **Android SDK**: API 36 + Build-Tools `36.1.0` + `cmdline-tools/latest`
- **JDK**: OpenJDK 17 (e.g., `/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home`)
- **CMake**: CMake 3.22+ (required by `boring-sys` and `aws-lc-sys` when building `libconcord.so`)

## Build & Verify

1. Initialize the `concord` submodule:

   ```sh
   git submodule update --init --recursive
   ```

2. Build `arm64-v8a` `libconcord.so` (or skip if a prebuilt `native/jniLibs/arm64-v8a/libconcord.so` is already present):

   ```sh
   ./scripts/build-concord-android.sh
   ```

3. Build the thin Rust JNI bridge `libconcord_jni.so` and sync both `.so` files into `android/core/src/main/jniLibs/arm64-v8a/`:

   ```sh
   ./scripts/build-jni-android.sh
   ```

4. Run JVM unit tests and assemble the `arm64-v8a` Debug APK:

   ```sh
   export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
   export ANDROID_HOME="$HOME/Library/Android/sdk"
   cd android
   ./gradlew testDebugUnitTest :app:assembleDebug
   ```

   Output APK: `android/app/build/outputs/apk/debug/app-debug.apk`

5. Build the release APK (R8, about 47 MB, almost all of it `libconcord.so`). It is unsigned unless these are set:

   ```sh
   export CONCORD_SURGE_KEYSTORE=/path/to/release.jks
   export CONCORD_SURGE_KEYSTORE_PASSWORD=... CONCORD_SURGE_KEY_ALIAS=... CONCORD_SURGE_KEY_PASSWORD=...
   ./gradlew :app:assembleRelease
   ```

## Device Test

On MIUI / HyperOS, turn on *Developer options → Install via USB* and unlock the phone; otherwise the install fails with
`INSTALL_FAILED_USER_RESTRICTED`. Starting the VPN replaces any other active VPN; opening the app does not.

```sh
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb logcat -c && adb shell am start -W -n io.concordsurge/.MainActivity
adb shell 'ps -A | grep concordsurge'                       # io.concordsurge and io.concordsurge:core
adb logcat -d | grep -E "FATAL|UnsatisfiedLinkError|CoreRuntime|ConcordJni"   # core.hello / core.init / config.apply succeeded
adb shell dumpsys meminfo io.concordsurge:core
adb shell am send-trim-memory io.concordsurge:core RUNNING_LOW
```

Judge memory on a release build: a debug APK maps about 50 MB of unshrunk Compose and icon code.
Version 1.0.0 on an Android 16 emulator, VPN and MITM capture on: `:core` PSS about 65 MB right after start (Java garbage of the
start-up, gone with the first GC), 54 MB after 300 requests, 43 MB after a trim.

## End-to-End Test

Version 1.0.0 was run on an Android 16 `arm64-v8a` emulator against a local origin, HTTP / SOCKS5 proxies and a DNS server:
subscriptions, VPN consent denied and granted, local proxy, delay tests, providers, requests, DNS, HTTPS decryption, the YAML
editor, the fallback to the last good profile, 300 requests in a row, and `kill -9` of `:core`.

Known limits:

- After repeated crashes Android delays the restart of `:core` (1, 4, 16, 64 s); there is no VPN until then.
- Most apps trust only system CAs, so their HTTPS cannot be decrypted without moving the CA there (root).
