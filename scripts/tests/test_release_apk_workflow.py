"""Exercise the release workflow against local Git objects and APK fixtures."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/verify-release-apk-version.yml"
TAG = "v99.0.0"
sys.path.insert(0, str(ROOT / "scripts"))
import sync_release_docs
import verify_release_apk as verifier


class ReleaseApkWorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        git_bash = Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Git/bin/bash.exe"
        cls.bash = str(git_bash) if os.name == "nt" and git_bash.exists() else shutil.which("bash")
        if not cls.bash or not shutil.which("git"):
            raise unittest.SkipTest("Git and Bash are required")
        workflow = WORKFLOW.read_text(encoding="utf-8")
        verification = workflow.split("- name: Verify APK version and commit revision match release", 1)[1]
        cls.script = textwrap.dedent(verification.split("run: |\n", 1)[1])
        if os.name == "nt":
            cls.script = cls.script.replace("python3 scripts/", "python scripts/")

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="diplay-release-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source"
        self.source.mkdir()
        self.git(self.source, "init", "-q")
        self.git(self.source, "config", "user.name", "Release test")
        self.git(self.source, "config", "user.email", "release-test@example.invalid")
        self.git(self.source, "config", "core.hooksPath", str(self.root / "no-hooks"))
        (self.source / "mobile").mkdir()
        (self.source / "mobile/build.gradle.kts").write_text(
            'applicationId = "com.example.fixture"\nversionName = "99.0.0"\nversionCode = 999\n', encoding="utf-8")
        (self.source / "scripts").mkdir()
        shutil.copyfile(ROOT / "scripts/verify_release_apk.py", self.source / "scripts/gate.py")
        # Only the Android tool calls are stubbed. The real gate verifies revisions and digests.
        (self.source / "scripts/verify_release_apk.py").write_text(
            'import gate,sys\n'
            'gate.check_package = lambda apk, expected: None\n'
            'gate.main(sys.argv[1:])\n', encoding="utf-8")
        code = self.source / "shared/code.txt"
        code.parent.mkdir()
        code.write_text("old code\n", encoding="utf-8")
        self.old = self.commit("old code")
        code.write_text("release code\n", encoding="utf-8")
        self.current = self.commit("release code")
        (self.source / "docs").mkdir()
        (self.source / "docs/notes.md").write_text("release notes\n", encoding="utf-8")
        self.tagged = self.commit("release notes only")
        self.git(self.source, "tag", TAG)
        self.checkout = self.root / "checkout"
        self.git(self.root, "clone", "-q", str(self.source), str(self.checkout))
        self.env = dict(os.environ, TAG=TAG, PYTHONDONTWRITEBYTECODE="1")

    @staticmethod
    def git(cwd, *args):
        return subprocess.check_output(["git", *args], cwd=cwd, text=True, stderr=subprocess.STDOUT).strip()

    def commit(self, message):
        self.git(self.source, "add", ".")
        self.git(self.source, "commit", "-qm", message)
        return self.git(self.source, "rev-parse", "HEAD")

    def verify(self, revision=None, *, metadata=True, checksum=True, manifest=True):
        output = self.checkout / "release-apk"
        output.mkdir(exist_ok=True)
        apk = output / "DiPlay-v99.0.0-legacy-release.apk"
        with zipfile.ZipFile(apk, "w") as z:
            if manifest:
                z.writestr("AndroidManifest.xml", b"fixture")
            if metadata:
                z.writestr(verifier.VCS_FILE, f'repositories {{ revision: "{revision or ""}" }}\n')
        if checksum:
            sha = hashlib.sha256(apk.read_bytes()).hexdigest()
            apk.with_suffix(".apk.sha256").write_text(f"{sha}  {apk.name}\n", encoding="utf-8-sig")
        return subprocess.run([self.bash, "-c", self.script], cwd=self.checkout, env=self.env,
                              text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

    def test_checkout_provides_complete_history(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        checkout = text.index("uses: actions/checkout@")
        self.assertLess(checkout, text.index("- name: Verify APK version"))
        self.assertIn("fetch-depth: 0", text[checkout:text.index("- name: Ensure Android build tools")])

    def test_exact_source_commit_passes(self):
        result = self.verify(self.tagged)
        self.assertEqual(0, result.returncode, result.stdout)

    def test_notes_only_difference_passes(self):
        result = self.verify(self.current)
        self.assertEqual(0, result.returncode, result.stdout)

    def test_outdated_code_fails(self):
        self.assertNotEqual(0, self.verify(self.old).returncode)

    def test_receiver_and_future_module_differences_fail(self):
        for module in ("autoreceiver", "carlinkreceiver", "carlinkcontract", "hicarreceiver", "new-module"):
            with self.subTest(module=module):
                (self.source / module).mkdir()
                (self.source / module / "Receiver.kt").write_text("class Receiver\n", encoding="utf-8")
                before = self.tagged
                self.tagged = self.commit(module)
                self.git(self.source, "tag", "-f", TAG, self.tagged)
                result = self.verify(before)
                self.assertNotEqual(0, result.returncode)
                self.assertIn(module + "/Receiver.kt", result.stdout)

    def test_missing_manifest_or_checksum_fails(self):
        self.assertNotEqual(0, self.verify(self.current, checksum=False).returncode)
        self.assertNotEqual(0, self.verify(self.current, manifest=False).returncode)

    def test_missing_or_invalid_revision_fails(self):
        for revision, metadata in [(None, False), ("", True), ("invalid", True), ("f" * 40, True)]:
            with self.subTest(revision=revision, metadata=metadata):
                self.assertNotEqual(0, self.verify(revision, metadata=metadata).returncode)

    def test_stale_readme_release_version_fails_until_synced(self):
        for name, heading in [("README.md", "## Current release — v1.0.0"), ("README.zh-CN.md", "## 当前版本 — v1.0.0")]:
            (self.source / name).write_text(
                '<div align="center">\n'
                '  <p>\n'
                '    <!-- readme-languages-start -->\n'
                '    <a href="README.md">English</a>\n'
                '    <!-- readme-languages-end -->\n'
                '  </p>\n'
                '</div>\n\n'
                '<!-- release-version-start -->\n'
                f'{heading}\n\n'
                '- [Notes](docs/RELEASE-NOTES-1.0.0.md)\n'
                '<!-- release-version-end -->\n',
                encoding="utf-8",
            )
        self.tagged = self.commit("stale readme version")
        self.git(self.source, "tag", "-f", TAG, self.tagged)
        stale_result = self.verify(self.current)
        self.assertNotEqual(0, stale_result.returncode)
        self.assertIn("Current release block does not match v99.0.0", stale_result.stdout)

        drifted = sync_release_docs.sync_readmes(self.source)
        self.assertEqual(["README.md", "README.zh-CN.md"], drifted)
        self.assertEqual([], sync_release_docs.sync_readmes(self.source, check_only=True))
        self.tagged = self.commit("sync readme version")
        self.git(self.source, "tag", "-f", TAG, self.tagged)
        synced_result = self.verify(self.current)
        self.assertEqual(0, synced_result.returncode, synced_result.stdout)

    def test_sync_readmes_links_additional_language_editions_when_present(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "mobile").mkdir()
            (root / "mobile/build.gradle.kts").write_text('versionName = "0.4.25"\n', encoding="utf-8")
            for name in ("README.md", "README.zh-CN.md", "README.zh-TW.md"):
                (root / name).write_text(
                    "  <!-- readme-languages-start -->\n  old\n  <!-- readme-languages-end -->\n\n"
                    "<!-- release-version-start -->\nold\n<!-- release-version-end -->\n",
                    encoding="utf-8",
                )
            sync_release_docs.sync_readmes(root)
            en = (root / "README.md").read_text(encoding="utf-8")
            zh_cn = (root / "README.zh-CN.md").read_text(encoding="utf-8")
            zh_tw = (root / "README.zh-TW.md").read_text(encoding="utf-8")
            self.assertIn('<strong>English</strong> · <a href="README.zh-CN.md">简体中文</a> · <a href="README.zh-TW.md">繁體中文</a>', en)
            self.assertIn('<a href="README.md">English</a> · <strong>简体中文</strong> · <a href="README.zh-TW.md">繁體中文</a>', zh_cn)
            self.assertIn('<a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <strong>繁體中文</strong>', zh_tw)
            self.assertIn("## Current release — v0.4.25", en)
            self.assertIn("## 当前版本 — v0.4.25", zh_cn)
            self.assertIn("## 目前版本 — v0.4.25", zh_tw)


class ArtifactTests(unittest.TestCase):
    def test_prefer_provisioned_build_tools_over_newer_runner_installations(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(os, "environ", {"ANDROID_HOME": folder}):
            for version in ("34.0.0", "36.0.0", "35.0.0"):
                tools = Path(folder) / "build-tools" / version
                (tools / "lib").mkdir(parents=True)
                (tools / "lib/apksigner.jar").touch()
                (tools / ("aapt.exe" if os.name == "nt" else "aapt")).touch()
                self.assertEqual(version, verifier.tools_directory().name)
            (tools / "lib/apksigner.jar").unlink()
            self.assertEqual("36.0.0", verifier.tools_directory().name)

    def test_digest_and_filename_must_match(self):
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / "fixture.apk"
            apk.write_bytes(b"fixture")
            for line in ("0" * 64, hashlib.sha256(b"fixture").hexdigest() + "  other.apk"):
                apk.with_suffix(".apk.sha256").write_text(line, encoding="utf-8")
                with self.assertRaises(ValueError):
                    verifier.check_checksum(apk)

    @patch.object(verifier, "tools_directory", return_value=Path("build-tools"))
    @patch.object(verifier, "run")
    def test_manifest_and_signer(self, run, tools):
        expected = ("com.example.fixture", "99.0.0", "999")
        info = "package: name='{}' versionName='{}' versionCode='{}'".format(*expected)
        for old in expected:
            run.return_value = info.replace(old, "bad")
            with self.assertRaisesRegex(ValueError, "package/version"):
                verifier.check_package("example.apk", expected)
        line = f"Signer #1 certificate SHA-256 digest: {verifier.SIGNER}"
        for invalid in ("", f"{line}\n{line}"):
            run.side_effect = [info, invalid]
            with self.assertRaisesRegex(ValueError, "one APK signer"):
                verifier.check_package("example.apk", expected)
        for fingerprint in ("0" * 64, verifier.SIGNER):
            run.side_effect = [info, f"Signer #1 certificate SHA-256 digest: {fingerprint}"]
            if fingerprint == verifier.SIGNER:
                verifier.check_package("example.apk", expected)
            else:
                with self.assertRaisesRegex(ValueError, "signer"):
                    verifier.check_package("example.apk", expected)


if __name__ == "__main__":
    unittest.main()
