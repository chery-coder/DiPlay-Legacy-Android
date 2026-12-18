"""Tiny synthetic APKs for the offline mobile packaging check."""

from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import check_apk_layout as layout


MACHINES = {"arm64-v8a": 183, "armeabi-v7a": 40, "x86": 3, "x86_64": 62}


def elf(abi, alignments=(16384, 65536), address=0, *, segments=()):
    wide = abi in ("arm64-v8a", "x86_64")
    header = struct.Struct("<16sHHIQQQIHHHHHH" if wide else "<16sHHIIIIIHHHHHH")
    program = struct.Struct("<IIQQQQQQ" if wide else "<IIIIIIII")
    ident = b"\x7fELF" + bytes((2 if wide else 1, 1, 1))
    padding = b"\x00" * 16
    # PT_NOTE can have smaller alignment and must not affect the load checks.
    entries = [(4, 0, 0, 0, 0, 0, 4)]
    entries.extend((1, 0, address, 0, 0, 5, alignment) for alignment in alignments)
    entries.extend(segments)
    result = header.pack(ident, 3, MACHINES[abi], 1, 0, header.size + len(padding), 0, 0,
                         header.size, program.size, len(entries), 0, 0, 0) + padding
    for kind, offset, vaddr, filesz, memsz, flags, alignment in entries:
        if wide:
            result += program.pack(kind, flags, offset, vaddr, 0, filesz, memsz, alignment)
        else:
            result += program.pack(kind, offset, vaddr, 0, filesz, memsz, flags, alignment)
    return result


def load(start, size):
    return (1, start % 16384, start, min(size, 0x100), size, 6, 16384)


def relro(start, size):
    return (0x6474E552, start % 16384, start, min(size, 0x100), size, 4, 1)


class ApkLayoutTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.apk = Path(temp.name) / "mobile-debug.apk"

    def build(self, *, extra=None, omit=None):
        with zipfile.ZipFile(self.apk, "w") as archive:
            for abi in MACHINES:
                if abi != omit:
                    archive.writestr(f"lib/{abi}/libtest.so", elf(abi), zipfile.ZIP_DEFLATED)
            for name, content in (extra or {}).items():
                archive.writestr(name, content)

    def command(self, *options):
        return subprocess.run([sys.executable, str(SCRIPTS / "check_apk_layout.py"), *options, str(self.apk)],
                              capture_output=True, text=True)

    def test_accepts_mixed_elf_classes_and_alignment(self):
        self.build(extra={"lib/x86/libextra.so": elf("x86"), "classes.dex": b"fixture"})
        self.assertEqual((5, 10), layout.check_apk(self.apk))

    def test_x86_relro_padding_exceeds_the_last_load_only_on_4k_pages(self):
        # The affected usb_host_compat build maps through 0x4e90. Its RELRO
        # p_filesz is only 0x100, but the linker protects p_memsz through 0x8000.
        library = elf("x86", (), segments=(
            load(0, 0xD90), load(0x4D90, 0x100), relro(0x4D90, 0x3270),
        ))
        self.build(extra={"lib/x86/libusb_host_compat.so": library})
        with self.assertRaises(ValueError) as error:
            layout.check_apk(self.apk, release=True)
        message = str(error.exception)
        self.assertIn("lib/x86/libusb_host_compat.so: PT_GNU_RELRO[3]", message)
        self.assertIn("[0x4000, 0x8000) on 4 KiB pages", message)
        self.assertIn("PT_LOAD mappings at 0x5000", message)
        self.assertNotIn("16 KiB", message)

    def test_relro_accepts_page_padding_and_adjacent_loads_in_either_elf_class(self):
        for abi, base in (("armeabi-v7a", 0), ("arm64-v8a", 1 << 32)):
            with self.subTest(abi=abi):
                # RELRO may precede the LOAD headers. The second LOAD includes
                # zero-filled memory, and its last partial page is fully mapped.
                library = elf(abi, (), segments=(
                    relro(base + 0x4D90, 0x3270),
                    load(base + 0x5000, 0x2800),
                    load(base + 0x4D90, 0x100),
                ))
                self.build(extra={f"lib/{abi}/libcovered.so": library})
                self.assertEqual((5, 10), layout.check_apk(self.apk))

    def test_second_relro_cannot_span_a_hole_in_64_bit_load_mappings(self):
        base = 1 << 32
        library = elf("x86_64", (), segments=(
            load(base, 0x4000), load(base + 0x8000, 0x4000),
            relro(base, 0x100), relro(base + 0x3000, 0x6000),
        ))
        self.build(extra={"lib/x86_64/libgap.so": library})
        with self.assertRaises(ValueError) as error:
            layout.check_apk(self.apk)
        message = str(error.exception)
        self.assertNotIn("PT_GNU_RELRO[3]", message)
        self.assertEqual(2, message.count("PT_GNU_RELRO[4]"))
        self.assertIn("[0x100003000, 0x100009000) on 4 KiB pages", message)
        self.assertIn("[0x100000000, 0x10000c000) on 16 KiB pages", message)
        self.assertEqual(2, message.count("PT_LOAD mappings at 0x100004000"))

    def test_debug_blocks_each_private_file_and_release_still_checks_libraries(self):
        private = ["assets/offline-mfi/identity.pk8", "assets/openhc-identity.json", "assets/icar-sdk.dex"]
        self.build(extra={name: b"fixture" for name in private})
        result = self.command()
        self.assertEqual(1, result.returncode)
        for name in private:
            self.assertIn(name, result.stderr)
        result = self.command("--release")
        self.assertEqual(0, result.returncode, result.stderr)
        self.build(extra={"lib/arm64-v8a/libbad.so": elf("arm64-v8a", (16384, 4096))})
        with self.assertRaisesRegex(ValueError, r"libbad\.so: PT_LOAD\[2\] p_align=4096"):
            layout.check_apk(self.apk, release=True)

    def test_each_abi_is_required_in_lib_directory(self):
        for abi in MACHINES:
            with self.subTest(abi=abi):
                self.build(omit=abi, extra={f"assets/{abi}/libtest.so": elf(abi)})
                with self.assertRaisesRegex(ValueError, f"missing native libraries for {abi}"):
                    layout.check_apk(self.apk)

    def test_invalid_elfs_are_not_silently_skipped(self):
        for reason, content in (
            ("bad magic", b"fake"),
            ("truncated header", elf("x86")[:24]),
            ("truncated table", elf("arm64-v8a")[:-1]),
            ("no PT_LOAD", elf("x86", ())),
            ("small alignment", elf("armeabi-v7a", (4096,))),
            ("not power of two", elf("arm64-v8a", (24576,))),
            ("offset mismatch", elf("x86_64", address=4096)),
        ):
            with self.subTest(reason=reason):
                self.build(extra={"lib/x86/libbroken.so": content})
                with self.assertRaisesRegex(ValueError, "libbroken.so"):
                    layout.check_apk(self.apk)

    def test_unreadable_apk_fails_cleanly(self):
        self.apk.write_bytes(b"not a zip")
        result = self.command()
        self.assertEqual(1, result.returncode)
        self.assertIn("APK layout check failed", result.stderr)
        self.assertNotIn("Traceback", result.stderr)


if __name__ == "__main__":
    unittest.main()
