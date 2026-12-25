---
name: purevideo-native-monostereo-extract
description: Extract, verify, or archive the B3110 system-player Mono2Stereo model assets and native JNI/QNN libraries for PureVideo. Use when refreshing the native 2D-to-3D resources, auditing provenance, or rebuilding a 16 KiB-ready runtime overlay from a connected B3110.
---

# PureVideo B3110 Mono2Stereo Resource Extraction

Extract the model and native runtime used by PureVideo's system-native 2D→3D pipeline without modifying the device. The script reads the installed system player APK, copies the current `assets/mono2stereo/` model subtree verbatim, records version and SHA-256 values as audit metadata, keeps an untouched raw copy, and builds a PureVideo-ready 16 KiB-aligned runtime overlay.

## Preconditions & Boundaries

- Target hardware: connected PICO `B3110` (`swan`) with package `com.picoxr.videoplayer`; expected APK path is `/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk`.
- Use only read-only ADB operations (`pm path`, `dumpsys package`, `getprop`, `adb pull`). Never root, uninstall, clear app data, or change device settings for extraction.
- Never write device IP addresses or serials into scripts, manifests, archives, docs, or logs. Let ADB choose the connected target, or set `ANDROID_SERIAL` locally when multiple devices are attached.
- Model version, file names, sizes, and hashes are **not** compatibility pins. System-player updates may ship a different model; archive it as-is. The native Mono2Stereo pipeline is the compatibility authority and PureVideo falls back to 2D playback if it cannot initialize.
- The archive contains third-party/proprietary system resources. Keep it under ignored `artifacts/`; do not commit the binaries, model, or full system-player APK.

## Resource Contract

### Model (dynamic, version-agnostic)

- Copy every non-directory entry under `assets/mono2stereo/` from the system player APK into `raw/model/`, preserving relative paths and bytes.
- The canonical entry `mono2stereo_sv_module.cpt` must exist and be non-empty; this is a structural requirement for the native `tryStartMono2StereoPipeline(configPath, ...)` call, not a version or signature check.
- `version.txt` is read if present to name the archive and populate `manifest.json`. If absent, the archive records `version=unknown` and still proceeds.
- Sizes and SHA-256 values are written to `manifest.json` only as audit/integrity data. They are not checked against a fixed model version or SHA-256 pin.
- Path traversal (`..`, absolute paths, backslashes, NUL bytes) is rejected before extracting any entry.

### Native Libraries

Raw APK contents (for provenance) include nine AArch64 `.so` files:

- `libmono2stereo_jni.so`, `libmono2stereo_module.so`
- `libQnnHtp.so`, `libQnnHtpV81Stub.so`, `libQnnHtpV79Stub.so`, `libQnnSystem.so`
- `libc++.so`, `libc++_shared.so`, `libdmabufheap.so`

Also archive `assets/Mono2StereoEffect.bundle` as raw reference material; it is not in PureVideo's runtime overlay.

The PureVideo runtime overlay contains exactly eight libraries under `lib/arm64-v8a/`:

1. Copy `libQnnHtp.so`, `libQnnHtpV81Stub.so`, `libQnnSystem.so`, `libc++.so`, `libdmabufheap.so` unchanged (already 16 KiB aligned in the system APK).
2. Copy `libmono2stereo_jni.so` and `libmono2stereo_module.so`, then run repository `scripts/align_elf_16k.py` on those copies. Do not overwrite the raw copies.
3. Use the Android NDK r27 `libc++_shared.so` (SHA-256 `46b51d661454b9cfaf42c1dc90893b5ad601b7a7ffc2e09d44bb3cc9d20e7ae2`, `1,794,776 B`) instead of the raw system copy (`4 KiB` aligned). The script locates it from `--ndk-libcxx`, an installed NDK, or the existing aligned PureVideo `jniLibs` copy.
4. Exclude `libQnnHtpV79Stub.so` and `Mono2StereoEffect.bundle` from the runtime overlay; B3110 uses QNN HTP V81 and PureVideo does not load the Share Space material bundle.

## Runtime Auto-Extraction Contract

The archive script mirrors, but does not replace, PureVideo's runtime flow on B3110:

1. `NativeMono2StereoRuntime.ensureInitialized()` calls `prepareModel()` before lazily touching `Mono2StereoJNI`.
2. `prepareModel()` resolves `com.picoxr.videoplayer` through `PackageManager.getApplicationInfo()` (`sourceDir` + `splitSourceDirs`), with `/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk` as the fallback.
3. `Mono2StereoModelStore.prepareFromApk()` reads the entire `assets/mono2stereo/` subtree from the system APK. It compares a lightweight source snapshot (relative path, uncompressed size, CRC32 per entry, stored in the `mono2stereo.source` sidecar) with the cached copy; if the system model changed, it re-extracts into `mono2stereo.tmp` and atomically replaces `filesDir/mono2stereo/`.
4. The cache is reused only when the source snapshot matches. A usable cache is considered ready when `mono2stereo_sv_module.cpt` exists and is non-empty; there is no fixed version, file list, or SHA-256 rejection.
5. If system model extraction fails but an earlier cache is usable, the runtime still tries that cache. Only when no usable model/cache exists does initialization return `-1001`.
6. Only after the model is ready does `Mono2StereoJNI` load `libmono2stereo_jni.so` and `libmono2stereo_module.so`, which pull in the bundled QNN HTP V81 runtime. A nonzero native startup result returns `-1002`/`-1003` and is not treated as a full playback failure.
7. `AiStereoProcessor` reports the init failure to the UI; `Cinema.kt` turns off `aiStereoEnabled`, restores the normal 2D render path, and briefly shows `2D 转 3D 开启失败，已恢复 2D 播放`. Playback continues.

Do not add a model version/hash compatibility gate when refreshing a system player build. Let extraction succeed and let native initialization determine compatibility; failures must degrade to 2D playback with an explicit message.

## Extraction Workflow

1. Confirm a `B3110` is connected and the system player package is installed:

   ```bash
   adb get-state
   adb shell 'getprop ro.product.model; pm path com.picoxr.videoplayer'
   ```

2. Run the extractor from the PureVideo repository root:

   ```bash
   python3 .agents/skills/purevideo-native-monostereo-extract/scripts/extract_b3110_monostereo.py
   ```

   Default output is `artifacts/native-2d-to-3d-b3110/`: a deterministic complete tarball named `b3110-mono2stereo-<model-version>-complete.tar.gz` plus `manifest.json`, `README.md`, and `SHA256SUMS`. `<model-version>` comes from the extracted `version.txt` (or `unknown` if absent).

   To avoid pulling the roughly 600 MiB system APK again, pass a local copy of the exact APK, or place a cache at a path of your choice:

   ```bash
   python3 .agents/skills/purevideo-native-monostereo-extract/scripts/extract_b3110_monostereo.py \
     --apk /path/to/PicoVideoPlayer.apk \
     --out artifacts/native-2d-to-3d-b3110
   ```

   When an APK is supplied, device metadata is collected only if a device is connected. Never put a device address in the command or output.

3. Verify the archive independently:

   ```bash
   python3 .agents/skills/purevideo-native-monostereo-extract/scripts/verify_archive.py \
     artifacts/native-2d-to-3d-b3110/b3110-mono2stereo-<model-version>-complete.tar.gz
   ```

   Require `ARCHIVE_VERIFY: PASS`. The verifier rechecks manifest size/SHA-256 for every archived file, raw/runtime model consistency, the required non-empty `mono2stereo_sv_module.cpt`, runtime/raw library sets, and every runtime ELF `PT_LOAD` page constraint. It does not require a specific model version or fixed model hash.

## Integrating Into PureVideo

Perform these mutations only when the user asks to refresh/integrate the runtime:

1. Unpack the archive to a temporary directory.
2. Replace `app/src/main/jniLibs/arm64-v8a/*.so` with the eight files in `runtime/lib/arm64-v8a/`.
3. Keep the model out of `app/src/main/assets/` and out of the APK. `Mono2StereoModelStore.kt` extracts the current system player's entire `assets/mono2stereo/` subtree at runtime; do not reintroduce model version or SHA-256 pins when the archived model version changes.
4. If the raw `.so` or NDK `libc++_shared.so` runtime changes, update the runtime library contract in both skill scripts and `docs/NATIVE_2D_TO_3D.md` together. Model version/hash changes only need a fresh archive and updated audit metadata, not a runtime code gate.
5. Validate the resulting tree:

   ```bash
   bash scripts/verify_release.sh
   ```

   `verify_release.sh` must report `VERIFY_RELEASE: ALL GATES PASS`, including all 15 `.so` libraries at `PT_LOAD 0x4000`/`0x10000` and the 16 KiB ZIP check.

6. Only after the offline release gate passes, test on B3110 with `adb install -r` using the formal package. Never uninstall the app or clear user data; preserve existing Emby login state.

For architecture, HDR behavior, packaging impact, and runtime verification boundaries, read [docs/NATIVE_2D_TO_3D.md](../../../docs/NATIVE_2D_TO_3D.md).
