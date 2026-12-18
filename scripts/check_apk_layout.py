#!/usr/bin/env python3
"""Check DiPlay APK contents, ELF load alignment and RELRO coverage without the Android SDK."""

import argparse
from pathlib import Path
import struct
import sys
import zipfile


REQUIRED_ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
MIN_ALIGNMENT = 16 * 1024
PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552
PAGE_SIZES = (4096, 16384)


def check_relro(loads, relros):
    """Every page the linker makes read-only must be mapped by a PT_LOAD."""
    problems = []
    for page_size in PAGE_SIZES:
        # Use virtual memory sizes, including zero-filled tails. A 16 KiB-aligned
        # library still gets only 4 KiB pages on older Android head units.
        def page_range(start, end):
            return start & -page_size, (end + page_size - 1) & -page_size

        mapped = sorted(page_range(start, end) for start, end in loads if start < end)
        for index, start, end in relros:
            first, limit = page_range(start, end)
            # Adjacent LOADs can cover one RELRO, but a gap between them cannot.
            covered = first
            for lo, hi in mapped:
                if lo > covered or covered >= limit:
                    break
                covered = max(covered, hi)
            if covered < limit:
                problems.append(
                    f"PT_GNU_RELRO[{index}] [{first:#x}, {limit:#x}) on {page_size // 1024} KiB pages "
                    f"exceeds PT_LOAD mappings at {covered:#x}"
                )
    if problems:
        raise ValueError("; ".join(problems))


def check_elf(source, size):
    """Read just the ELF and program headers, including those of compressed APK entries."""
    header = source.read(64)
    if len(header) < 16 or header[:4] != b"\x7fELF" or header[4] not in (1, 2) or header[5] not in (1, 2):
        raise ValueError("invalid ELF header")
    wide = header[4] == 2
    endian = "<" if header[5] == 1 else ">"
    header_size = 64 if wide else 52
    if len(header) < header_size:
        raise ValueError("truncated ELF header")
    table_offset, = struct.unpack_from(endian + ("Q" if wide else "I"), header, 32 if wide else 28)
    stride, count = struct.unpack_from(endian + "HH", header, 54 if wide else 42)
    program = struct.Struct(endian + ("IIQQQQQQ" if wide else "IIIIIIII"))
    if table_offset < header_size or stride < program.size or table_offset + count * stride > size:
        raise ValueError("invalid ELF program header table")

    loads = []
    relros = []
    for index in range(count):
        source.seek(table_offset + index * stride)
        entry = source.read(program.size)
        if len(entry) != program.size:
            raise ValueError("truncated ELF program header")
        # ELF64 puts p_flags before p_offset. ELF32 puts it just before p_align.
        if wide:
            kind, _, offset, address, _, _, memsz, alignment = program.unpack(entry)
        else:
            kind, offset, address, _, _, memsz, _, alignment = program.unpack(entry)
        if kind == PT_GNU_RELRO and memsz:
            relros.append((index, address, address + memsz))
        if kind != PT_LOAD:
            continue
        if alignment < MIN_ALIGNMENT or alignment & (alignment - 1):
            raise ValueError(f"PT_LOAD[{index}] p_align={alignment} must be a power of two >= {MIN_ALIGNMENT}")
        if (address - offset) % alignment:
            raise ValueError(f"PT_LOAD[{index}] offset and virtual address disagree modulo {alignment}")
        loads.append((address, address + memsz))
    if not loads:
        raise ValueError("ELF has no PT_LOAD segments")
    if relros:
        check_relro(loads, relros)
    return len(loads)


def check_apk(path, *, release=False):
    problems = []
    found = set()
    libraries = segments = 0
    with zipfile.ZipFile(path) as apk:
        for entry in apk.infolist():
            name = entry.filename
            parts = name.replace("\\", "/").rstrip("/").split("/")
            if not release and (
                (parts[0] == "assets" and "offline-mfi" in parts)
                or parts[-1] in {"openhc-identity.json", "icar-sdk.dex"}
            ):
                problems.append(f"private file in Debug APK: {name}")
            if entry.is_dir() or not name.endswith(".so"):
                continue
            if len(parts) == 3 and parts[0] == "lib":
                found.add(parts[1])
            try:
                with apk.open(entry) as source:
                    segments += check_elf(source, entry.file_size)
                libraries += 1
            except ValueError as error:
                problems.append(f"{name}: {error}")
    missing = REQUIRED_ABIS - found
    if missing:
        problems.append("missing native libraries for " + ", ".join(sorted(missing)))
    if problems:
        raise ValueError("\n".join(problems))
    return libraries, segments


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--release", action="store_true", help="allow private runtime assets in release builds")
    args = parser.parse_args(argv)
    try:
        libraries, segments = check_apk(args.apk, release=args.release)
    except (OSError, EOFError, RuntimeError, ValueError, zipfile.BadZipFile) as error:
        print(f"APK layout check failed for {args.apk}\n{error}", file=sys.stderr)
        return 1
    print(f"OK {args.apk} ({libraries} libraries, all required ABIs, {segments} PT_LOAD segments aligned >= {MIN_ALIGNMENT})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
