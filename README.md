# Video Compressor

A free Android video compressor. No ads, no paywall, no login, no tracking, and no network permission at all.
Core logic is Rust (`rust/`), the UI is a thin Kotlin + Jetpack Compose (Material 3) shell (`android/`).

> **Build status, read this first.** The source in this repo was written in a sandbox that had **no Android SDK/NDK**
> and no access to Google's download servers. What has been verified there: the Rust crate type-checks, passes clippy
> and its 13 unit tests on the host. What has **not** been built or run yet: the Kotlin app, the Gradle build, the
> native `.so` cross-compilation, the APK, the signature, and the MediaCodec pipeline on a real device.
> The first `./build.sh` / CI run is therefore the real test. Expect to fix small compile errors on first run.

## Features

| | |
|---|---|
| Presets | Tiny, Small, **Balanced (recommended)**, High Quality, Social / WhatsApp, Upscale to 4K; each shows an estimated size before you start |
| Input | Android photo picker, file picker (SAF), or "Share to Video Compressor"; no storage permission |
| Engine | MediaExtractor -> MediaCodec decoder -> encoder input surface -> MediaMuxer. HEVC if the phone has an encoder, else H.264. System-preferred (normally hardware) encoder first, then Google's software encoder, then HEVC -> H.264. Audio is copied, not re-encoded |
| Service | Foreground service, progress notification with Cancel, progress bar in the app |
| Output | `Movies/VideoCompressor/` via MediaStore, then Share / Play / Delete original |
| Errors | Unsupported file, low storage (checked before starting), encoder failure (automatic fallback), app killed mid-job (detected on next launch), output validation before saving |
| Theme | Light, dark and auto; bear mascot that reacts to progress, success and failure |

## Build

Requirements: Rust (rustup), JDK 17+, Android SDK (platform 36, build-tools 36.0.0), Android NDK r28, Gradle 8.14+.

```bash
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;28.2.13676358"
export ANDROID_HOME=$HOME/Android/Sdk
./build.sh
```

`build.sh` runs the Rust tests, builds the `.so` for arm64-v8a, armeabi-v7a and x86_64 with `cargo-ndk`, runs Gradle
`assembleRelease` (unsigned on purpose), then **zipalign, then apksigner**, then verifies. Result:

```
dist/VideoCompressor.apk   final aligned + signed APK (the only file you need)
dist/verify.txt            zipalign -c and apksigner verify -v --print-certs output
dist/badging.txt           aapt2 dump badging output
```

Set `VC_ABIS="arm64-v8a armeabi-v7a"` to leave out x86_64 (emulators only).

### What the signing step does

```bash
zipalign -f -P 16 4 app-release-unsigned.apk .aligned.apk
apksigner sign --ks keystore/release.jks --v1-signing-enabled true --v2-signing-enabled true \
               --v3-signing-enabled true --min-sdk-version 26 --out dist/VideoCompressor.apk .aligned.apk
apksigner verify -v --print-certs dist/VideoCompressor.apk
```

`-P 16 4` is a superset of the `-p 4` you asked for: everything is 4-byte aligned and stored `.so` files are aligned
to 16 KB pages, which Android 15+ devices with 16 KB pages require. Signing is always last, because zipalign after
signing would invalidate the signature.

### Signing key

First run creates `keystore/release.jks` and `keystore/keystore.properties` (random 24-character password).
**Back both up immediately** (password-manager attachment plus an offline copy). If you lose the key you can never
publish an update that installs over the existing app, users would have to uninstall first. Never commit them:
`.gitignore` already excludes `keystore/`, `*.jks` and `keystore.properties`. Keep the repo private or double-check
`git status` before every push.

## GitHub Actions

`.github/workflows/release.yml` builds on every push/PR, tests the APK on an Android 14 x86_64 emulator
(installs it, launches it, then runs the instrumented test that compresses a generated 1080p sample and checks the
output), and on a tag `v*` attaches **only `VideoCompressor.apk`** to a GitHub Release.

Secrets (Settings -> Secrets and variables -> Actions):

| Secret | Value |
|---|---|
| `VC_KEYSTORE_B64` | `base64 -w0 keystore/release.jks` |
| `VC_KS_PASS` | keystore password |
| `VC_KEY_ALIAS` | `videocompressor` |
| `VC_KEY_PASS` | key password (same as store password if you used `make-keystore.sh`) |

Release: `git tag v1.0.0 && git push origin v1.0.0`. Without the secrets, CI generates a fresh key for that build:
the APK installs, but each build has a different signature, so updating an installed copy needs an uninstall first.

## Install

1. Copy `VideoCompressor.apk` to the phone (or download the release asset on it).
2. Open it, allow "install unknown apps" for your browser/file manager when asked.
3. Or via USB: `adb install -r VideoCompressor.apk`.

## Choices that limit which phones can install it

* **minSdk 26 (Android 8.0).** The NDK call that gives the encoder an input surface
  (`AMediaCodec_createInputSurface`) exists from API 26. Going lower would need a Java/OpenGL path for the
  surface. Android 8.0+ covers the large majority of active phones; Android 7 and older cannot install it.
* **targetSdk 36 (Android 16).** Does not limit installs. Newer targets only change runtime behaviour.
* **ABIs: arm64-v8a, armeabi-v7a (+ x86_64).** Virtually all phones are one of the first two. Pure x86 (32-bit)
  devices are not supported.
* Result file names end in `_<preset>.mp4`. On Android 8-9 the result is saved to the app's own
  `Android/data/com.videocompressor.app/files/Movies/VideoCompressor` (no storage permission is requested) and
  scanned so galleries show it.

## Troubleshooting: "There was a problem parsing the package"

Work through these in order; this error is almost always one of the first four.

1. **Download corrupted or truncated.** Compare the file size with the release page and re-download; do not
   download through "lite" browsers that transcode files. Check with `unzip -t VideoCompressor.apk` on a computer.
2. **Not aligned / not signed.** Run `./build.sh` (it fails if the checks fail) or check by hand:
   `zipalign -c -P 16 -v 4 VideoCompressor.apk` (must end with "Verification successful") and
   `apksigner verify -v VideoCompressor.apk` (v2 must be `true`). An `*-unaligned.apk` or
   `*-unsigned.apk` file is **not** installable; install `VideoCompressor.apk` from `dist/`.
3. **Phone too old for the APK.** minSdk is 26. Check `Settings -> About phone -> Android version`.
4. **Wrong CPU.** Check `aapt2 dump badging VideoCompressor.apk | grep native-code`. Your phone's ABI must be listed.
5. **Installed from a ZIP / split archive.** If you got `.apks`, `.xapk` or a zip, extract the single `.apk`.
6. **A different signature is already installed** (shows "App not installed" rather than a parsing error): uninstall
   the old copy first, or sign with the original key.
7. **Phone-specific package installers**: copy the file to internal storage first and open it from the Files app;
   or install with `adb install -r` to get an exact error text (e.g. `INSTALL_PARSE_FAILED_NO_CERTIFICATES`
   means unsigned, `INSTALL_FAILED_OLDER_SDK` means minSdk, `INSTALL_FAILED_NO_MATCHING_ABIS` means ABI).

## How the size and quality strategy works

Output bitrate comes from a bits-per-pixel budget per preset, adjusted for HEVC vs H.264, capped at a fraction of the
source bitrate so already-small files are not inflated, and (Social) squeezed to aim below WhatsApp's 16 MB when the
clip is short enough. The estimate is a model (about +/-20 %). Example from `cargo run --example plan_demo` for
a 100 MB, 60 s, 1080p30 phone clip:

| Preset | Output | Est. size |
|---|---|---|
| Tiny | 854x480 HEVC | ~4 MB |
| Small | 1280x720 HEVC | ~11 MB |
| **Balanced** | 1920x1080 HEVC | ~35 MB |
| High Quality | 1920x1080 HEVC | ~51 MB |
| Social / WhatsApp | 1280x720 H.264 | ~15 MB |
| Upscale to 4K | 3840x2160 HEVC | ~93 MB |

## Known limitations (honest version)

* **"100 MB to 20 MB with no visible quality loss" is not generally achievable with a phone's hardware encoder.**
  Phone hardware encoders are fast but less efficient than software x265. Rough expectations for a typical phone
  clip: Balanced ~60-70 % smaller and usually looks the same at normal viewing; 80 % smaller (the 20 MB target)
  means the Small or Tiny presets, and fine detail, fast motion, grain and dark scenes will show softening. Source
  files that are already efficiently encoded (downloads, screen recordings, previously compressed videos) shrink much less.
* **4K upscaling does not add detail.** It resamples pixels for a 4K-labelled file that is bigger, not sharper.
  It is useful only for a display/platform that requires 4K. The preset says so.
* HDR / 10-bit / Dolby Vision sources are re-encoded as 8-bit SDR; colours may look flatter.
* Variable-frame-rate sources are re-timestamped by the encoder; very unusual files may be rejected with a clear message.
* Only the first video and first audio track are kept; subtitles and extra tracks are dropped. Audio that MP4
  cannot hold (e.g. some Opus/Vorbis) is removed with a notice.
* Frame-rate reduction in the Social preset drops frames; it does not blend them.
* Android may stop a foreground job after the OS time limit on Android 15+ (the job is cancelled cleanly and
  you are told). Very long videos on a phone in battery saver may be interrupted.
* Deleting the original works only where Android allows it: files from some photo-picker sources need a system
  confirmation or have to be deleted from the gallery.

## Layout

```
rust/        planner.rs (presets, sizes; unit-tested), pipeline.rs (MediaCodec), jni_bridge.rs
android/     Compose UI, foreground service, MediaStore saving, icons
tools/       gen_icons.py (bear icon: adaptive layers, monochrome layer, legacy PNGs)
scripts/     make-keystore.sh
build.sh     one-command build
.github/     CI + release workflow
```

License: MIT.
