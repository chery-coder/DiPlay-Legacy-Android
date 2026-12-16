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


def elf(abi, alignments=(16384, 65536), address=0):
    wide = abi in ("arm64-v8a", "x86_64")
    header = struct.Struct("<16sHHIQQQIHHHHHH" if wide else "<16sHHIIIIIHHHHHH")
    program = struct.Struct("<IIQQQQQQ" if wide else "<IIIIIIII")
    ident = b"\x7fELF" + bytes((2 if wide else 1, 1, 1))
    padding = b"\x00" * 16
    result = header.pack(ident, 3, MACHINES[abi], 1, 0, header.size + len(padding), 0, 0,
                         header.size, program.size, len(alignments) + 1, 0, 0, 0) + padding
    # PT_NOTE can have smaller alignment and must not affect the load checks.
    result += program.pack(4, 0, 0, 0, 0, 0, 0, 4)
    for alignment in alignments:
        if wide:
            result += program.pack(1, 5, 0, address, 0, 0, 0, alignment)
        else:
            result += program.pack(1, 0, address, 0, 0, 0, 5, alignment)
    return result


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
