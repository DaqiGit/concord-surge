# Concord Surge

A lightweight, pure-native Android proxy client (Kotlin + Jetpack Compose + dual-process `:core` isolation) powered by the [Concord](https://github.com/concord-net/concord) Rust proxy core, targeting Surge / Egern-grade network observability and HTTPS MITM debugging with minimal background memory overhead (target `:core` PSS 25–50 MB).

## License

This project is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)**, matching the upstream [`concord-net/concord`](https://github.com/concord-net/concord) core linked into the Android `:core` process. See [`third_party/concord/LICENSE`](third_party/concord/LICENSE) for the full upstream license text.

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

## Build & Verify (Stage 0 + Stage 1)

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
   export ANDROID_HOME=/Users/zky/Library/Android/sdk
   cd android
   ./gradlew testDebugUnitTest :app:assembleDebug
   ```

   Output APK: `android/app/build/outputs/apk/debug/app-debug.apk`
