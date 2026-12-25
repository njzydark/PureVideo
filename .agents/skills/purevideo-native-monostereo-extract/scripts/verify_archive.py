#!/usr/bin/env python3
"""Verify a B3110 Mono2Stereo extraction archive against its manifest and runtime constraints."""

from __future__ import annotations

import argparse
import hashlib
import json
import struct
import sys
import tarfile
import tempfile
from pathlib import Path, PurePosixPath

ABI = "arm64-v8a"
REQUIRED_MODEL_CONFIG = "mono2stereo_sv_module.cpt"
EXPECTED_RUNTIME_SO = {
    "libc++.so",
    "libc++_shared.so",
    "libdmabufheap.so",
    "libmono2stereo_jni.so",
    "libmono2stereo_module.so",
    "libQnnHtp.so",
    "libQnnHtpV81Stub.so",
    "libQnnSystem.so",
}
EXPECTED_RAW_SO = EXPECTED_RUNTIME_SO | {"libQnnHtpV79Stub.so"}
PT_LOAD = 1


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def read_load_segments(path: Path) -> list[tuple[int, int, int, int]]:
    with path.open("rb") as stream:
        header = stream.read(64)
        if len(header) != 64 or header[:4] != b"\x7fELF" or header[4] != 2 or header[5] != 1:
            raise RuntimeError(f"{path.name}: not ELF64 little-endian")
        e_type = struct.unpack_from("<H", header, 16)[0]
        e_machine = struct.unpack_from("<H", header, 18)[0]
        if e_type != 3 or e_machine != 183:
            raise RuntimeError(f"{path.name}: not an AArch64 shared object")
        phoff = struct.unpack_from("<Q", header, 32)[0]
        phentsize = struct.unpack_from("<H", header, 54)[0]
        phnum = struct.unpack_from("<H", header, 56)[0]
        if phentsize != 56:
            raise RuntimeError(f"{path.name}: unexpected program-header size")
        stream.seek(phoff)
        segments = []
        for _ in range(phnum):
            entry = stream.read(56)
            if len(entry) != 56:
                raise RuntimeError(f"{path.name}: truncated program header")
            p_type, _flags, p_offset, p_vaddr, _paddr, p_filesz, p_memsz, p_align = struct.unpack(
                "<IIQQQQQQ", entry
            )
            if p_type == PT_LOAD:
                segments.append((p_offset, p_vaddr, p_filesz, p_align))
        return segments


def verify_elf_16k(path: Path) -> None:
    segments = read_load_segments(path)
    if not segments:
        raise RuntimeError(f"{path.name}: no PT_LOAD segments")
    pages = []
    for offset, vaddr, filesz, alignment in segments:
        if alignment not in (0x4000, 0x10000):
            raise RuntimeError(f"{path.name}: PT_LOAD alignment {alignment:#x} is not 16 KiB")
        if (offset - vaddr) % 0x4000 != 0:
            raise RuntimeError(
                f"{path.name}: offset/vaddr mismatch for 16 KiB pages "
                f"({offset:#x} vs {vaddr:#x})"
            )
        start = vaddr & ~(0x4000 - 1)
        end = (vaddr + filesz + 0x3FFF) & ~(0x3FFF)
        pages.append((start, end))
    pages.sort()
    for (_, previous_end), (next_start, _) in zip(pages, pages[1:]):
        if next_start < previous_end:
            raise RuntimeError(f"{path.name}: PT_LOAD segments overlap in 16 KiB pages")


def safe_validate_members(archive: tarfile.TarFile) -> None:
    names = set()
    for member in archive.getmembers():
        path = PurePosixPath(member.name)
        if path.is_absolute() or ".." in path.parts:
            raise RuntimeError(f"Unsafe archive member path: {member.name}")
        if member.issym() or member.islnk() or member.isdev() or member.isfifo():
            raise RuntimeError(f"Unsupported archive member type: {member.name}")
        if member.name in names:
            raise RuntimeError(f"Duplicate archive member: {member.name}")
        names.add(member.name)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    archive_path = args.archive.resolve()
    if not archive_path.is_file():
        raise RuntimeError(f"Archive not found: {archive_path}")

    archive_sha = sha256_file(archive_path)
    checksum_file = archive_path.parent / "SHA256SUMS"
    if checksum_file.is_file():
        matches = [
            line.split()[0]
            for line in checksum_file.read_text(encoding="utf-8").splitlines()
            if line.endswith(f"  {archive_path.name}")
        ]
        if not matches or matches[0] != archive_sha:
            raise RuntimeError("SHA256SUMS does not match archive")

    with tempfile.TemporaryDirectory(prefix="purevideo-verify-") as temp_name:
        temp = Path(temp_name)
        with tarfile.open(archive_path, "r:gz") as archive:
            safe_validate_members(archive)
            archive.extractall(temp, filter="data")

        roots = [path for path in temp.iterdir() if path.is_dir()]
        if len(roots) != 1:
            raise RuntimeError("Archive must contain exactly one top-level directory")
        root = roots[0]
        manifest_path = root / "manifest.json"
        if not manifest_path.is_file():
            raise RuntimeError("Archive is missing manifest.json")
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        if manifest.get("archive") not in (None, archive_path.name):
            raise RuntimeError("Manifest archive name mismatch")
        model = manifest.get("model")
        if not isinstance(model, dict):
            raise RuntimeError("Manifest is missing model metadata")
        model_version = str(model.get("version") or "unknown")
        model_entries = model.get("files")
        if not isinstance(model_entries, list) or not model_entries:
            raise RuntimeError("Manifest model file list is empty")

        manifest_paths = set()
        for entry in manifest.get("files", []):
            relative = entry["path"]
            manifest_paths.add(relative)
            target = root / relative
            if not target.is_file():
                raise RuntimeError(f"Manifest file missing from archive: {relative}")
            if target.stat().st_size != entry["size"]:
                raise RuntimeError(f"Size mismatch: {relative}")
            if sha256_file(target) != entry["sha256"]:
                raise RuntimeError(f"SHA-256 mismatch: {relative}")

        actual_payload = {
            path.relative_to(root).as_posix()
            for path in root.rglob("*")
            if path.is_file() and path.name not in {"manifest.json", "README.md"}
        }
        if actual_payload != manifest_paths:
            raise RuntimeError("Archive payload differs from manifest file list")

        model_paths = set()
        has_nonempty_config = False
        for entry in model_entries:
            relative = entry.get("path")
            if not isinstance(relative, str) or not relative:
                raise RuntimeError("Manifest model entry has an invalid path")
            model_path = PurePosixPath(relative)
            if model_path.is_absolute() or ".." in model_path.parts:
                raise RuntimeError(f"Unsafe manifest model path: {relative}")
            if relative in model_paths:
                raise RuntimeError(f"Duplicate manifest model path: {relative}")
            model_paths.add(relative)
            for prefix in ("raw/model", "runtime/model"):
                path = root / prefix / relative
                if not path.is_file():
                    raise RuntimeError(f"Manifest model file missing: {prefix}/{relative}")
                if path.stat().st_size != entry["size"] or sha256_file(path) != entry["sha256"]:
                    raise RuntimeError(f"Manifest model hash/size mismatch: {prefix}/{relative}")
            if relative == REQUIRED_MODEL_CONFIG and entry["size"] > 0:
                has_nonempty_config = True
        if not has_nonempty_config:
            raise RuntimeError(f"Model is missing non-empty {REQUIRED_MODEL_CONFIG}")

        for prefix in ("raw", "runtime"):
            model_root = root / prefix / "model"
            actual_model_paths = (
                {
                    path.relative_to(model_root).as_posix()
                    for path in model_root.rglob("*")
                    if path.is_file()
                }
                if model_root.is_dir()
                else set()
            )
            if actual_model_paths != model_paths:
                raise RuntimeError(f"Unexpected {prefix}/model file set")

        runtime_lib_dir = root / "runtime/lib" / ABI
        runtime_so = {path.name for path in runtime_lib_dir.glob("*.so")}
        if runtime_so != EXPECTED_RUNTIME_SO:
            raise RuntimeError(f"Runtime library set mismatch: {sorted(runtime_so ^ EXPECTED_RUNTIME_SO)}")
        raw_lib_dir = root / "raw/lib" / ABI
        raw_so = {path.name for path in raw_lib_dir.glob("*.so")}
        if raw_so != EXPECTED_RAW_SO:
            raise RuntimeError(f"Raw library set mismatch: {sorted(raw_so ^ EXPECTED_RAW_SO)}")

        for library in sorted(runtime_so):
            verify_elf_16k(runtime_lib_dir / library)
        for library in sorted(raw_so):
            segments = read_load_segments(raw_lib_dir / library)
            if not segments:
                raise RuntimeError(f"Raw library has no PT_LOAD: {library}")

    print(
        f"ARCHIVE_VERIFY: PASS rawSo={len(EXPECTED_RAW_SO)} runtimeSo={len(EXPECTED_RUNTIME_SO)} "
        f"modelVersion={model_version} modelFiles={len(model_paths)} sha256={archive_sha}"
    )
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(1)
