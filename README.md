# Concord Surge

A lightweight, pure-native Android proxy client (Kotlin + Jetpack Compose + dual-process `:core` isolation) powered by the [Concord](https://github.com/concord-net/concord) Rust proxy core, targeting Surge / Egern-grade network observability and HTTPS MITM debugging with minimal background memory overhead (target `:core` PSS 25–50 MB).

## License

This project is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)**, matching the upstream [`concord-net/concord`](https://github.com/concord-net/concord) core linked into the Android `:core` process. See [`third_party/concord/LICENSE`](third_party/concord/LICENSE) for the full upstream license text.

## Repository Layout (Stage 0)

- `third_party/concord/` — Git submodule pinned to the verified upstream `concord-net/concord` commit.
- `scripts/build-concord-android.sh` — Reproducible cross-compilation script for `arm64-v8a` `libconcord.so` and contract export.
- `native/include/concord.h` — Canonical C ABI header derived from `bins/android/src/abi.rs` and `crates/ffi/src/abi.rs`.
- `native/schema/api.json` — Exported Concord JSON-RPC 2.0 control plane schema.
- `native/jniLibs/arm64-v8a/libconcord.so` — Local build output (gitignored).
- `docs/concord-interface.md` — Source-verified Stage 0 audit: toolchain paths, C ABI & JSON-RPC 2.0 contract, 6 core capability verifications, Surge/Egern gap list, and Stage 1 dual-process architecture plan.

## Prerequisites

- **Rust**: `rustup` with toolchain `1.100.0` (auto-selected by `third_party/concord/rust-toolchain.toml`) and target `aarch64-linux-android`
- **Android NDK**: `28.2.13676358` (r28c, matching Concord CI) under `$ANDROID_SDK_ROOT/ndk/`
- **Android SDK**: API 36 + Build-Tools `36.1.0` + `cmdline-tools/latest`
- **JDK**: OpenJDK 17 (e.g., `/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home`)
- **CMake**: CMake 3.22+ (required by `boring-sys` and `aws-lc-sys`)

## Stage 0 Build (`arm64-v8a` `libconcord.so`)

1. Initialize the `concord` submodule:

   ```sh
   git submodule update --init --recursive
   ```

2. Build `arm64-v8a` `libconcord.so` and export `concord.h` + `schema/api.json`:

   ```sh
   ./scripts/build-concord-android.sh
   ```

   Optional flags:
   - `--profile dev` — faster debug build (default: `release` with fat LTO & strip)
   - `--api 24` — Android NDK API level (default: `24`)
   - `--skip-ca-bundle` — skip downloading the pinned Mozilla CA bundle (for offline smoke builds only; release builds should embed the CA bundle)

The script auto-detects JDK 17, Android SDK/NDK, Rust, and CMake, embeds the SHA-256-verified Mozilla CA bundle (restoring the submodule tree cleanly on exit), compiles `concord-android`, and verifies the resulting ELF architecture and exported `concord_*` symbols.
