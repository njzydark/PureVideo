#!/usr/bin/env python3
"""Extract the B3110 system-player Mono2Stereo resources into an audited archive."""

from __future__ import annotations

import argparse
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path

ABI = "arm64-v8a"
SYSTEM_PLAYER_PACKAGE = "com.picoxr.videoplayer"
SYSTEM_PLAYER_APK = "/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk"
MODEL_ASSET_ROOT = "assets/mono2stereo/"
MODEL_VERSION_FILE = "version.txt"
REQUIRED_MODEL_CONFIG = "mono2stereo_sv_module.cpt"

RAW_SO = [
    "libmono2stereo_jni.so",
    "libmono2stereo_module.so",
    "libQnnHtp.so",
    "libQnnHtpV81Stub.so",
    "libQnnHtpV79Stub.so",
    "libQnnSystem.so",
    "libc++.so",
    "libc++_shared.so",
    "libdmabufheap.so",
]
RUNTIME_SO_COPY = [
    "libQnnHtp.so",
    "libQnnHtpV81Stub.so",
    "libQnnSystem.so",
    "libc++.so",
    "libdmabufheap.so",
]
RUNTIME_SO_ALIGN = [
    "libmono2stereo_jni.so",
    "libmono2stereo_module.so",
]
NDK_LIBCXX = "libc++_shared.so"
NDK_LIBCXX_SIZE = 1794776
NDK_LIBCXX_SHA256 = "46b51d661454b9cfaf42c1dc90893b5ad601b7a7ffc2e09d44bb3cc9d20e7ae2"
RAW_REFERENCE_ASSETS = ["Mono2StereoEffect.bundle"]

PT_LOAD = 1
REQUIRED_LOAD_ALIGNMENTS = {0x4000, 0x10000}


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def sha256_bytes(payload: bytes) -> str:
    return hashlib.sha256(payload).hexdigest()


def sanitize(text: str) -> str:
    serial = os.environ.get("ANDROID_SERIAL")
    if serial:
        text = text.replace(serial, "<redacted>")
    text = re.sub(r"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b", "<redacted>", text)
    return re.sub(r"\b[a-fA-F0-9]{2}(?::[a-fA-F0-9]{2}){5}\b", "<redacted>", text)


def adb_base() -> list[str]:
    command = ["adb"]
    if os.environ.get("ANDROID_SERIAL"):
        command.extend(["-s", os.environ["ANDROID_SERIAL"]])
    return command


def run_adb(args: list[str], timeout: int = 60) -> bytes:
    result = subprocess.run(
        adb_base() + args,
        capture_output=True,
        timeout=timeout,
        check=False,
    )
    if result.returncode != 0:
        message = sanitize(result.stderr.decode("utf-8", "replace").strip())
        raise RuntimeError(f"ADB command failed (exit {result.returncode}): {message or 'no details'}")
    return result.stdout


def device_metadata(allow_missing: bool) -> dict:
    try:
        state = run_adb(["get-state"]).decode().strip()
        if state != "device":
            raise RuntimeError(f"unexpected adb state: {state}")
        properties = {}
        for prop in (
            "ro.product.model",
            "ro.product.name",
            "ro.build.version.release",
            "ro.build.version.sdk",
        ):
            properties[prop] = run_adb(["shell", "getprop", prop]).decode().strip()
    except Exception as error:
        if allow_missing:
            return {"available": False, "reason": sanitize(str(error))}
        raise RuntimeError(
            "No usable B3110 ADB target. Connect the device or pass --apk for an existing pull."
        ) from error

    package_dump = run_adb(["shell", "dumpsys", "package", SYSTEM_PLAYER_PACKAGE]).decode(
        "utf-8", "replace"
    )
    version_name = re.search(r"\bversionName=([^\s]+)", package_dump)
    version_code = re.search(r"\bversionCode=(\d+)", package_dump)
    return {
        "available": True,
        "model": properties["ro.product.model"],
        "product": properties["ro.product.name"],
        "androidRelease": properties["ro.build.version.release"],
        "androidApi": int(properties["ro.build.version.sdk"] or 0),
        "systemPlayerVersionName": version_name.group(1) if version_name else None,
        "systemPlayerVersionCode": version_code.group(1) if version_code else None,
    }


def pull_system_player_apk(destination: Path) -> tuple[Path, str]:
    paths = run_adb(["shell", "pm", "path", SYSTEM_PLAYER_PACKAGE]).decode("utf-8", "replace")
    apk_paths = [line.removeprefix("package:").strip() for line in paths.splitlines() if line.startswith("package:")]
    if not apk_paths:
        raise RuntimeError(f"Package {SYSTEM_PLAYER_PACKAGE} is not installed")
    remote = apk_paths[0]
    if not remote.endswith(".apk") or not remote.startswith("/system/"):
        raise RuntimeError(f"Unexpected system-player APK path: {remote}")
    result = subprocess.run(
        adb_base() + ["pull", remote, str(destination)],
        capture_output=True,
        timeout=600,
        check=False,
    )
    if result.returncode != 0:
        message = sanitize(result.stderr.decode("utf-8", "replace").strip())
        raise RuntimeError(f"ADB pull failed: {message or 'no details'}")
    return destination, remote


def read_elf_load_alignments(path: Path) -> list[int]:
    with path.open("rb") as stream:
        header = stream.read(64)
        if len(header) != 64 or header[:4] != b"\x7fELF" or header[4] != 2 or header[5] != 1:
            raise RuntimeError(f"{path.name}: not an ELF64 little-endian shared object")
        e_type = struct.unpack_from("<H", header, 16)[0]
        e_machine = struct.unpack_from("<H", header, 18)[0]
        if e_type != 3 or e_machine != 183:
            raise RuntimeError(f"{path.name}: expected AArch64 shared object (type={e_type}, machine={e_machine})")
        e_phoff = struct.unpack_from("<Q", header, 32)[0]
        e_phentsize = struct.unpack_from("<H", header, 54)[0]
        e_phnum = struct.unpack_from("<H", header, 56)[0]
        if e_phentsize != 56:
            raise RuntimeError(f"{path.name}: unexpected program-header size {e_phentsize}")
        stream.seek(e_phoff)
        alignments = []
        for _ in range(e_phnum):
            entry = stream.read(56)
            if len(entry) != 56:
                raise RuntimeError(f"{path.name}: truncated program header")
            p_type = struct.unpack_from("<I", entry, 0)[0]
            if p_type == PT_LOAD:
                p_align = struct.unpack_from("<Q", entry, 48)[0]
                alignments.append(p_align)
    if not alignments:
        raise RuntimeError(f"{path.name}: no PT_LOAD segments")
    return alignments


def validate_runtime_elf(path: Path) -> list[int]:
    alignments = read_elf_load_alignments(path)
    if any(value not in REQUIRED_LOAD_ALIGNMENTS for value in alignments):
        rendered = ", ".join(hex(value) for value in alignments)
        raise RuntimeError(f"{path.name}: non-16 KiB PT_LOAD alignment ({rendered})")
    return alignments


def extract_from_apk(apk: Path, raw_dir: Path) -> dict:
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        model_entries = sorted(
            (
                entry
                for entry in archive.infolist()
                if not entry.is_dir() and entry.filename.startswith(MODEL_ASSET_ROOT)
            ),
            key=lambda entry: entry.filename,
        )
        if not model_entries:
            raise RuntimeError("System player APK has no assets/mono2stereo resources")

        model_root = (raw_dir / "model").resolve()
        model_files = []
        model_version = "unknown"
        has_config = False
        for entry in model_entries:
            relative = entry.filename[len(MODEL_ASSET_ROOT) :]
            parts = relative.split("/")
            if (
                not relative
                or relative.startswith("/")
                or "\\" in relative
                or "\x00" in relative
                or any(part in ("", ".", "..") for part in parts)
            ):
                raise RuntimeError(f"Unsafe model entry path: {entry.filename}")
            payload = archive.read(entry)
            destination = (model_root / relative).resolve()
            if os.path.commonpath([str(model_root), str(destination)]) != str(model_root):
                raise RuntimeError(f"Unsafe model entry path: {entry.filename}")
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(payload)
            if relative == MODEL_VERSION_FILE:
                decoded = payload.decode("utf-8", "replace").strip()
                if decoded:
                    model_version = decoded
            if relative == REQUIRED_MODEL_CONFIG and len(payload) > 0:
                has_config = True
            model_files.append(
                {
                    "path": relative,
                    "size": len(payload),
                    "sha256": sha256_bytes(payload),
                }
            )

        if not has_config:
            raise RuntimeError(
                f"System player model is missing non-empty {REQUIRED_MODEL_CONFIG}"
            )

        for name in RAW_REFERENCE_ASSETS:
            entry = f"assets/{name}"
            if entry not in names:
                print(f"NOTE: optional reference asset not present: {entry}", file=sys.stderr)
                continue
            destination = raw_dir / "assets" / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(archive.read(entry))

        for library in RAW_SO:
            entry = f"lib/{ABI}/{library}"
            if entry not in names:
                raise RuntimeError(f"Expected native library missing from APK: {entry}")
            destination = raw_dir / "lib" / ABI / library
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_bytes(archive.read(entry))
            read_elf_load_alignments(destination)
    return {"version": model_version, "files": model_files}


def locate_ndk_libcxx(explicit: Path | None, repo_root: Path) -> tuple[Path, str]:
    candidates: list[tuple[Path, str]] = []
    if explicit:
        candidates.append((explicit, "explicit --ndk-libcxx"))

    existing = repo_root / "app/src/main/jniLibs" / ABI / NDK_LIBCXX
    if existing.is_file():
        candidates.append((existing, "existing PureVideo runtime"))

    sdk_roots = [
        Path(value).expanduser()
        for value in (
            os.environ.get("ANDROID_HOME"),
            os.environ.get("ANDROID_SDK_ROOT"),
            str(Path.home() / "Library/Android/sdk"),
        )
        if value
    ]
    seen_sdk: set[Path] = set()
    for sdk in sdk_roots:
        if sdk in seen_sdk or not (sdk / "ndk").is_dir():
            continue
        seen_sdk.add(sdk)
        for ndk in sorted((sdk / "ndk").iterdir(), reverse=True):
            candidate = ndk / "toolchains/llvm/prebuilt"
            if not candidate.is_dir():
                continue
            for host in candidate.iterdir():
                library = host / "sysroot/usr/lib/aarch64-linux-android" / NDK_LIBCXX
                if library.is_file():
                    candidates.append((library, "installed Android NDK"))

    for candidate, source in candidates:
        if not candidate.is_file():
            continue
        if candidate.stat().st_size == NDK_LIBCXX_SIZE and sha256_file(candidate) == NDK_LIBCXX_SHA256:
            return candidate, source
    raise RuntimeError(
        "Required NDK r27 libc++_shared.so was not found. "
        "Pass --ndk-libcxx /path/to/ndk/.../aarch64-linux-android/libc++_shared.so"
    )


def build_runtime(
    raw_dir: Path,
    runtime_dir: Path,
    repo_root: Path,
    ndk_libcxx_arg: Path | None,
) -> dict[str, str]:
    shutil.copytree(raw_dir / "model", runtime_dir / "model")
    runtime_lib_dir = runtime_dir / "lib" / ABI
    runtime_lib_dir.mkdir(parents=True, exist_ok=True)
    raw_lib_dir = raw_dir / "lib" / ABI

    for name in RUNTIME_SO_COPY:
        shutil.copy2(raw_lib_dir / name, runtime_lib_dir / name)
        validate_runtime_elf(runtime_lib_dir / name)

    align_script = repo_root / "scripts/align_elf_16k.py"
    if not align_script.is_file():
        raise RuntimeError(f"Missing repository ELF alignment script: {align_script}")
    for name in RUNTIME_SO_ALIGN:
        destination = runtime_lib_dir / name
        shutil.copy2(raw_lib_dir / name, destination)
    subprocess.run(
        [sys.executable, str(align_script), *[str(runtime_lib_dir / name) for name in RUNTIME_SO_ALIGN]],
        check=True,
    )
    for name in RUNTIME_SO_ALIGN:
        validate_runtime_elf(runtime_lib_dir / name)

    ndk_libcxx, ndk_source = locate_ndk_libcxx(ndk_libcxx_arg, repo_root)
    shutil.copy2(ndk_libcxx, runtime_lib_dir / NDK_LIBCXX)
    validate_runtime_elf(runtime_lib_dir / NDK_LIBCXX)

    expected_runtime = set(RUNTIME_SO_COPY + RUNTIME_SO_ALIGN + [NDK_LIBCXX])
    actual_runtime = {path.name for path in runtime_lib_dir.glob("*.so")}
    if actual_runtime != expected_runtime:
        raise RuntimeError(f"Runtime library set drift: {sorted(actual_runtime ^ expected_runtime)}")
    return {NDK_LIBCXX: ndk_source}


def build_manifest(
    root: Path,
    apk_sha256: str,
    apk_size: int,
    device: dict,
    system_player_path: str,
    ndk_sources: dict[str, str],
    archive_name: str,
    model_info: dict,
) -> dict:
    file_entries = []
    for path in sorted(root.rglob("*")):
        if not path.is_file() or path.name in {"manifest.json", "README.md"}:
            continue
        relative = path.relative_to(root).as_posix()
        entry = {
            "path": relative,
            "size": path.stat().st_size,
            "sha256": sha256_file(path),
        }
        if relative.startswith("raw/model/"):
            entry["role"] = "system_player_model_raw"
            entry["source"] = "system_player_apk"
        elif relative.startswith("raw/assets/"):
            entry["role"] = "system_player_reference_asset"
            entry["source"] = "system_player_apk"
        elif relative.startswith("raw/lib/"):
            entry["role"] = "system_player_native_raw"
            entry["source"] = "system_player_apk"
            entry["pt_load_alignments"] = [hex(value) for value in read_elf_load_alignments(path)]
        elif relative.startswith("runtime/model/"):
            entry["role"] = "purevideo_model"
            entry["source"] = "system_player_apk_verbatim"
        elif relative.startswith("runtime/lib/"):
            entry["role"] = "purevideo_runtime_so"
            if path.name == NDK_LIBCXX:
                entry["source"] = "android_ndk_r27"
                entry["sourceDetail"] = ndk_sources.get(NDK_LIBCXX, "installed_ndk")
            elif path.name in RUNTIME_SO_ALIGN:
                entry["source"] = "system_player_apk_relayout_16k"
            else:
                entry["source"] = "system_player_apk"
            entry["pt_load_alignments"] = [hex(value) for value in validate_runtime_elf(path)]
        file_entries.append(entry)

    return {
        "schemaVersion": 1,
        "archive": archive_name,
        "device": device,
        "systemPlayer": {
            "package": SYSTEM_PLAYER_PACKAGE,
            "devicePath": system_player_path,
            "sourceApkSha256": apk_sha256,
            "sourceApkSize": apk_size,
        },
        "model": {
            "version": model_info["version"],
            "files": model_info["files"],
        },
        "runtime": {
            "abi": ABI,
            "libraries": sorted(RUNTIME_SO_COPY + RUNTIME_SO_ALIGN + [NDK_LIBCXX]),
            "modelFiles": [entry["path"] for entry in model_info["files"]],
        },
        "excludedFromRuntime": {
            "libraries": ["libQnnHtpV79Stub.so"],
            "assets": RAW_REFERENCE_ASSETS,
            "reason": "B3110 uses QNN HTP V81; the material bundle is not loaded by PureVideo",
        },
        "files": file_entries,
    }


def build_readme(manifest: dict) -> str:
    device = manifest["device"]
    player = manifest["systemPlayer"]
    archive_name = manifest["archive"]
    model_version = manifest["model"]["version"]
    model_count = len(manifest["model"]["files"])
    runtime_lib_count = len(manifest["runtime"]["libraries"])
    raw_lib_count = sum(
        1
        for entry in manifest["files"]
        if entry["path"].startswith(f"raw/lib/{ABI}/") and entry["path"].endswith(".so")
    )
    reference_assets = [
        entry["path"]
        for entry in manifest["files"]
        if entry["path"].startswith("raw/assets/")
    ]
    reference_line = (
        "、".join(f"`{name}`" for name in reference_assets)
        + "：系统播放器附带资产，仅作完整归档，不进入 PureVideo 运行库。"
        if reference_assets
        else "本次 APK 未包含可选参考资产。"
    )
    device_line = (
        f"{device.get('model', 'B3110')} / Android {device.get('androidRelease', '?')} "
        f"(API {device.get('androidApi', '?')})"
        if device.get("available")
        else "B3110（元数据来自提供的系统播放器 APK）"
    )
    player_version = device.get("systemPlayerVersionName") or "unknown"
    player_code = device.get("systemPlayerVersionCode") or "unknown"
    return f"""# B3110 Mono2Stereo 完整资源归档

## 来源

- 设备：{device_line}
- 系统播放器：`{SYSTEM_PLAYER_PACKAGE}` `{player_version}`（versionCode `{player_code}`）
- 设备 APK 路径：`{player['devicePath']}`
- 原始系统 APK SHA-256：`{player['sourceApkSha256']}`
- 模型版本：`{model_version}`（读取系统 APK 的 `assets/mono2stereo/version.txt`；缺失时记为 `unknown`）

## 目录

- `raw/model/`：从系统播放器 APK 的 `assets/mono2stereo/` 子树原样提取的 {model_count} 个模型/配置文件，保持原始字节和哈希。
- `raw/lib/{ABI}/`：系统播放器 APK 中原样提取的 {raw_lib_count} 个 AArch64 原生库。
- {reference_line}
- `runtime/model/`：PureVideo 运行时所需模型，与 `raw/model/` 字节一致。
- `runtime/lib/{ABI}/`：PureVideo 集成就绪的 {runtime_lib_count} 个 `.so`，全部满足 16 KiB `PT_LOAD` 对齐。
- `manifest.json`：每个文件的大小、SHA-256、来源、用途与 ELF 对齐值。

## 关键差异

- `libmono2stereo_jni.so` 与 `libmono2stereo_module.so`：原始 APK 为 4 KiB 对齐；`runtime/` 中是经仓库 `scripts/align_elf_16k.py` 重排后的 16 KiB 版本，`raw/` 保留原始版本。
- `libc++_shared.so`：系统 APK 原始文件为 1,014,704 B、4 KiB 对齐；PureVideo 使用 Android NDK r27 版本（1,794,776 B，SHA-256 `{NDK_LIBCXX_SHA256}`），`raw/` 与 `runtime/` 均有保留以便审计。
- `libQnnHtpV79Stub.so` 与 `Mono2StereoEffect.bundle` 只保留在 `raw/`，不进入 `runtime/`。

## 校验与使用

```bash
python3 .agents/skills/purevideo-native-monostereo-extract/scripts/verify_archive.py \\
  /path/to/{archive_name}
```

将归档解包后，`runtime/lib/{ABI}/*.so` 对应 PureVideo 的 `app/src/main/jniLibs/{ABI}/`；模型不进入 APK，而由 `Mono2StereoModelStore.kt` 在 B3110 开启 3D 时从系统播放器动态提取整个 `assets/mono2stereo/` 子树，不做固定版本或 SHA-256 兼容门槛（模型版本与哈希仅作为归档审计信息）。原生初始化失败时，PureVideo 关闭 2D 转 3D 并恢复普通 2D 播放。归档包含系统第三方资源，应保留在忽略的 `artifacts/` 目录，不提交到版本库或对外分发。
"""


def write_archive(stage_root: Path, archive_path: Path) -> None:
    archive_path.parent.mkdir(parents=True, exist_ok=True)
    with archive_path.open("wb") as raw_stream:
        with gzip.GzipFile(filename="", mode="wb", fileobj=raw_stream, mtime=0) as gzip_stream:
            with tarfile.open(fileobj=gzip_stream, mode="w") as archive:
                for path in sorted(stage_root.rglob("*")):
                    relative = f"{stage_root.name}/{path.relative_to(stage_root).as_posix()}"
                    info = tarfile.TarInfo(name=relative)
                    info.uid = 0
                    info.gid = 0
                    info.uname = ""
                    info.gname = ""
                    info.mtime = 0
                    if path.is_dir():
                        info.type = tarfile.DIRTYPE
                        info.mode = 0o755
                        archive.addfile(info)
                    else:
                        info.mode = 0o755 if path.suffix == ".so" else 0o644
                        info.size = path.stat().st_size
                        with path.open("rb") as stream:
                            archive.addfile(info, stream)


def parse_args() -> argparse.Namespace:
    repo_root = Path(__file__).resolve().parents[4]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        type=Path,
        default=repo_root / "artifacts/native-2d-to-3d-b3110",
        help="Output directory for the archive, manifest, README, and checksums.",
    )
    parser.add_argument(
        "--apk",
        type=Path,
        help="Use an already-pulled copy of the exact B3110 system-player APK instead of adb pull.",
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=repo_root,
        help="PureVideo repository root (defaults to four parents above this script).",
    )
    parser.add_argument(
        "--ndk-libcxx",
        type=Path,
        help="Explicit path to Android NDK r27 arm64 libc++_shared.so.",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    out_dir = args.out.resolve()
    repo_root = args.repo_root.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    device = device_metadata(allow_missing=args.apk is not None)
    if device.get("available"):
        if device.get("model") != "B3110":
            if args.apk:
                print(
                    "WARNING: connected device is not B3110; continuing with the supplied APK "
                    "without device metadata.",
                    file=sys.stderr,
                )
                device = {"available": False, "reason": "connected device is not B3110"}
            else:
                raise RuntimeError(f"Expected B3110, found model {device.get('model')!r}")

    with tempfile.TemporaryDirectory(prefix="purevideo-mono2stereo-") as temp_name:
        temp = Path(temp_name)
        if args.apk:
            apk = args.apk.resolve()
            if not apk.is_file():
                raise RuntimeError(f"APK not found: {apk}")
            remote_path = SYSTEM_PLAYER_APK
        else:
            apk = temp / "PicoVideoPlayer.apk"
            apk, remote_path = pull_system_player_apk(apk)

        apk_sha256 = sha256_file(apk)
        apk_size = apk.stat().st_size
        raw_dir = temp / "raw"

        print(f"Source APK: {apk.name} ({apk_size} bytes, sha256 {apk_sha256[:12]}…)")
        model_info = extract_from_apk(apk, raw_dir)
        model_version = model_info["version"]
        safe_version = re.sub(r"[^A-Za-z0-9._-]+", "_", model_version).strip("._-") or "unknown"
        archive_stem = f"b3110-mono2stereo-{safe_version}"
        archive_name = f"{archive_stem}-complete.tar.gz"
        stage_root = temp / archive_stem
        stage_root.mkdir(parents=True, exist_ok=True)
        shutil.move(str(raw_dir), str(stage_root / "raw"))
        runtime_dir = stage_root / "runtime"

        ndk_sources = build_runtime(
            stage_root / "raw", runtime_dir, repo_root, args.ndk_libcxx
        )
        manifest = build_manifest(
            stage_root,
            apk_sha256,
            apk_size,
            device,
            remote_path,
            ndk_sources,
            archive_name,
            model_info,
        )
        readme = build_readme(manifest)
        (stage_root / "manifest.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )
        (stage_root / "README.md").write_text(readme, encoding="utf-8")

        archive_path = out_dir / archive_name
        write_archive(stage_root, archive_path)
        (out_dir / "manifest.json").write_text(
            (stage_root / "manifest.json").read_text(encoding="utf-8"),
            encoding="utf-8",
        )
        (out_dir / "README.md").write_text(readme, encoding="utf-8")
        archive_sha256 = sha256_file(archive_path)
        checksums = [
            f"{archive_sha256}  {archive_name}",
            f"{sha256_file(out_dir / 'manifest.json')}  manifest.json",
            f"{sha256_file(out_dir / 'README.md')}  README.md",
        ]
        (out_dir / "SHA256SUMS").write_text("\n".join(checksums) + "\n", encoding="utf-8")

    raw_count = sum(1 for entry in manifest["files"] if entry["path"].startswith("raw/"))
    runtime_count = sum(1 for entry in manifest["files"] if entry["path"].startswith("runtime/"))
    print(
        f"EXTRACTED rawFiles={raw_count} runtimeFiles={runtime_count} "
        f"modelVersion={model_version} archive={archive_path}"
    )
    print(f"ARCHIVE sha256={archive_sha256} size={archive_path.stat().st_size}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"ERROR: {sanitize(str(error))}", file=sys.stderr)
        raise SystemExit(1)
