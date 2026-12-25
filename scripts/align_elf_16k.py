#!/usr/bin/env python3
"""Relayout three-PT_LOAD AArch64 B3110 Mono2Stereo libraries to 16 KiB ELF pages.

The script shifts data segment virtual addresses by whole 4 KiB pages so that
`p_offset % 0x4000 == p_vaddr % 0x4000` and adjacent segments never share a
16 KiB page, then patches ADRP instructions, dynamic pointers, symbols and
relocations. Already-aligned files are left byte-for-byte untouched.
"""

import struct
import sys
from pathlib import Path

PAGE = 0x4000
PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552
R_AARCH64_ABS64 = 257
R_AARCH64_RELATIVE = 1027
POINTER_TAGS = {
    3,
    4,
    5,
    6,
    7,
    12,
    13,
    23,
    25,
    26,
    32,
    36,
    0x6000000F,
    0x60000011,
    0x6FFFE000,
    0x6FFFFEF5,
    0x6FFFFFF0,
    0x6FFFFFFC,
    0x6FFFFFFE,
}


def align_up(value, alignment):
    return (value + alignment - 1) & ~(alignment - 1)


def align_down(value, alignment):
    return value & ~(alignment - 1)


def sign_extend(value, bits):
    if value & (1 << (bits - 1)):
        return value - (1 << bits)
    return value


def read_elf_header(data):
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        raise ValueError("expected ELF64 little-endian")
    fields = struct.unpack_from("<HHIQQQIHHHHHH", data, 16)
    keys = [
        "type",
        "machine",
        "version",
        "entry",
        "phoff",
        "shoff",
        "flags",
        "ehsize",
        "phentsize",
        "phnum",
        "shentsize",
        "shnum",
        "shstrndx",
    ]
    header = dict(zip(keys, fields))
    if header["type"] != 3 or header["machine"] != 183:
        raise ValueError("expected AArch64 shared object")
    if header["ehsize"] != 64 or header["phentsize"] != 56 or header["shentsize"] != 64:
        raise ValueError("unexpected ELF header sizes")
    return header


def read_program_headers(data, header):
    result = []
    for index in range(header["phnum"]):
        offset = header["phoff"] + index * header["phentsize"]
        fields = struct.unpack_from("<IIQQQQQQ", data, offset)
        keys = [
            "type",
            "flags",
            "offset",
            "vaddr",
            "paddr",
            "filesz",
            "memsz",
            "align",
        ]
        entry = dict(zip(keys, fields))
        entry["index"] = index
        entry["offset_in_file"] = offset
        result.append(entry)
    return result


def read_section_headers(data, header):
    result = []
    for index in range(header["shnum"]):
        offset = header["shoff"] + index * header["shentsize"]
        fields = struct.unpack_from("<IIQQQQIIQQ", data, offset)
        keys = [
            "name",
            "type",
            "flags",
            "addr",
            "offset",
            "size",
            "link",
            "info",
            "addralign",
            "entsize",
        ]
        entry = dict(zip(keys, fields))
        entry["index"] = index
        entry["offset_in_file"] = offset
        result.append(entry)
    return result


def section_name(data, sections, section):
    shstrtab = sections[0]
    string_offset = shstrtab["offset"] + section["name"]
    end = data.index(0, string_offset)
    return data[string_offset:end].decode("utf-8", errors="replace")


def is_page_aligned(load_phdrs):
    previous_end = 0
    for entry in load_phdrs:
        if entry["align"] < PAGE:
            return False
        if (entry["offset"] - entry["vaddr"]) % PAGE != 0:
            return False
        page_start = align_down(entry["vaddr"], PAGE)
        if page_start < previous_end:
            return False
        previous_end = align_up(entry["vaddr"] + entry["memsz"], PAGE)
    return True


def align_file(path):
    data = bytearray(Path(path).read_bytes())
    header = read_elf_header(data)
    phdrs = read_program_headers(data, header)
    sections = read_section_headers(data, header)

    load_phdrs = [entry for entry in phdrs if entry["type"] == PT_LOAD]
    if len(load_phdrs) != 3:
        raise ValueError(f"expected 3 PT_LOAD segments, found {len(load_phdrs)}")
    if is_page_aligned(load_phdrs):
        print(f"{Path(path).name}: already 16 KiB aligned, skipping")
        return
    first, second, third = load_phdrs
    if first["offset"] != 0 or first["vaddr"] != 0 or second["offset"] != first["filesz"]:
        raise ValueError("unexpected PT_LOAD layout")

    new_second_vaddr = second["vaddr"]
    delta_fix = (second["offset"] - new_second_vaddr) % PAGE
    new_second_vaddr += delta_fix
    min_second_page = align_up(first["vaddr"] + first["memsz"], PAGE)
    while align_down(new_second_vaddr, PAGE) < min_second_page:
        new_second_vaddr += PAGE

    new_third_vaddr = third["vaddr"]
    delta_fix = (third["offset"] - new_third_vaddr) % PAGE
    new_third_vaddr += delta_fix
    min_third_page = align_up(new_second_vaddr + second["memsz"], PAGE)
    while align_down(new_third_vaddr, PAGE) < min_third_page:
        new_third_vaddr += PAGE

    first_delta = 0
    second_delta = new_second_vaddr - second["vaddr"]
    third_delta = new_third_vaddr - third["vaddr"]

    second_start = second["vaddr"]
    second_end = second_start + second["memsz"]
    third_start = third["vaddr"]
    third_end = third_start + third["memsz"]

    def delta_for(address, end_inclusive=False):
        if second_start <= address < second_end or (end_inclusive and address == second_end):
            return second_delta
        if third_start <= address < third_end or (end_inclusive and address == third_end):
            return third_delta
        return 0

    second_page_start = align_down(second_start, 0x1000)
    second_page_end = align_down(second_end - 1, 0x1000)
    third_page_start = align_down(third_start, 0x1000)
    third_page_end = align_down(third_end - 1, 0x1000)
    first_page_end = align_down(first["vaddr"] + first["memsz"] - 1, 0x1000)
    if first_page_end >= second_page_start or second_page_end >= third_page_start:
        raise ValueError("segments share a 4 KiB page; ADRP relayout is ambiguous")
    if second_delta % 0x1000 or third_delta % 0x1000:
        raise ValueError("segment shifts must preserve 4 KiB page offsets")

    def shift_for_page(page):
        if second_page_start <= page <= second_page_end:
            return second_delta
        if third_page_start <= page <= third_page_end:
            return third_delta
        return 0

    adrp_patches = 0
    for section in sections:
        if not (section["flags"] & 4):
            continue
        if section["addr"] >= second_start:
            raise ValueError("executable section is outside the first PT_LOAD")
        section_base = section["addr"]
        for offset in range(0, section["size"] - 3, 4):
            instruction_offset = section["offset"] + offset
            instruction = struct.unpack_from("<I", data, instruction_offset)[0]
            pc = section_base + offset
            if (instruction & 0x9F000000) == 0x90000000:
                immediate_low = (instruction >> 29) & 3
                immediate_high = (instruction >> 5) & 0x7FFFF
                immediate = sign_extend((immediate_high << 2) | immediate_low, 21)
                target_page = (pc & ~0xFFF) + (immediate << 12)
                shifted = shift_for_page(target_page)
                if shifted:
                    new_immediate = immediate + (shifted >> 12)
                    if not -(1 << 20) <= new_immediate < (1 << 20):
                        raise ValueError("ADRP immediate overflow")
                    new_low = new_immediate & 3
                    new_high = (new_immediate >> 2) & 0x7FFFF
                    new_instruction = (
                        instruction & ~((3 << 29) | (0x7FFFF << 5))
                    ) | (new_low << 29) | (new_high << 5)
                    struct.pack_into("<I", data, instruction_offset, new_instruction)
                    adrp_patches += 1
            elif (instruction & 0x9F000000) == 0x10000000:
                immediate_low = (instruction >> 29) & 3
                immediate_high = (instruction >> 5) & 0x7FFFF
                immediate = sign_extend((immediate_high << 2) | immediate_low, 21)
                target = pc + immediate
                if delta_for(target, end_inclusive=True):
                    raise ValueError(f"unsupported ADR reference at {pc:#x}")
            elif (instruction & 0x3B000000) == 0x18000000:
                immediate = sign_extend((instruction >> 5) & 0x7FFFF, 19)
                target = pc + (immediate << 2)
                if delta_for(target, end_inclusive=True):
                    raise ValueError(f"unsupported literal load reference at {pc:#x}")
            elif (instruction & 0x7C000000) == 0x14000000:
                immediate = sign_extend(instruction & 0x3FFFFFF, 26)
                target = pc + (immediate << 2)
                if delta_for(target, end_inclusive=True):
                    raise ValueError(f"unsupported branch into data at {pc:#x}")

    for entry in load_phdrs:
        entry["align"] = PAGE
    second["vaddr"] = new_second_vaddr
    second["paddr"] = new_second_vaddr
    third["vaddr"] = new_third_vaddr
    third["paddr"] = new_third_vaddr

    for entry in phdrs:
        if entry["type"] == PT_LOAD:
            continue
        if entry["type"] == PT_GNU_RELRO:
            relro_start = entry["vaddr"] + delta_for(entry["vaddr"])
            relro_end = align_up(relro_start + entry["memsz"], PAGE)
            entry["vaddr"] = relro_start
            entry["paddr"] = relro_start
            entry["memsz"] = relro_end - relro_start
            continue
        shifted = delta_for(entry["vaddr"])
        if shifted:
            entry["vaddr"] += shifted
            entry["paddr"] += shifted

    for entry in phdrs:
        struct.pack_into(
            "<IIQQQQQQ", data, entry["offset_in_file"],
            entry["type"],
            entry["flags"],
            entry["offset"],
            entry["vaddr"],
            entry["paddr"],
            entry["filesz"],
            entry["memsz"],
            entry["align"],
        )

    for section in sections:
        if section["type"] == 6:
            dynamic_offset = section["offset"]
            dynamic_size = section["size"]
            for offset in range(dynamic_offset, dynamic_offset + dynamic_size, 16):
                tag, value = struct.unpack_from("<qQ", data, offset)
                if tag == 0:
                    break
                if tag in POINTER_TAGS and value:
                    shifted = delta_for(value)
                    if shifted:
                        struct.pack_into("<qQ", data, offset, tag, value + shifted)
        elif section["type"] == 11:
            for offset in range(section["offset"], section["offset"] + section["size"], 24):
                name, info, other, shndx, value, size = struct.unpack_from("<IBBHQQ", data, offset)
                symbol_type = info & 0xF
                if shndx != 0 and shndx < 0xFF00 and symbol_type != 6:
                    shifted = delta_for(value, end_inclusive=True)
                    if shifted:
                        struct.pack_into(
                            "<IBBHQQ", data, offset,
                            name,
                            info,
                            other,
                            shndx,
                            value + shifted,
                            size,
                        )
        elif section["type"] == 4:
            for offset in range(section["offset"], section["offset"] + section["size"], 24):
                target, info, addend = struct.unpack_from("<QQq", data, offset)
                relocation_type = info & 0xFFFFFFFF
                updated_target = target + delta_for(target)
                updated_addend = addend
                if relocation_type in (R_AARCH64_ABS64, R_AARCH64_RELATIVE):
                    updated_addend += delta_for(addend, end_inclusive=True)
                struct.pack_into("<QQq", data, offset, updated_target, info, updated_addend)

    for section in sections:
        if section["flags"] & 2:
            shifted = delta_for(section["addr"])
            if shifted:
                struct.pack_into(
                    "<IIQQQQIIQQ", data, section["offset_in_file"],
                    section["name"],
                    section["type"],
                    section["flags"],
                    section["addr"] + shifted,
                    section["offset"],
                    section["size"],
                    section["link"],
                    section["info"],
                    section["addralign"],
                    section["entsize"],
                )

    Path(path).write_bytes(data)
    print(
        f"{Path(path).name}: LOAD vaddr shifts "
        f"{first_delta:#x}/{second_delta:#x}/{third_delta:#x}, "
        f"ADRP patches={adrp_patches}, align={PAGE:#x}"
    )


def main():
    if len(sys.argv) < 2:
        raise SystemExit(f"usage: {sys.argv[0]} FILE.so [FILE.so ...]")
    for argument in sys.argv[1:]:
        align_file(argument)


if __name__ == "__main__":
    main()
