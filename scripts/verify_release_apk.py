#!/usr/bin/env python3
"""Single release gate for the CLI, the Node launcher and GitHub Actions."""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SIGNER = "bca015c0cb43469fee55539b4054ff862671e7b41e6612eee0cb8566d327b7ae"
VCS_FILE = "META-INF/version-control-info.textproto"


def run(*cmd):
    result = subprocess.run(cmd, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            encoding="utf-8", errors="replace")
    if result.returncode:
        raise ValueError(f"{Path(cmd[0]).name} failed ({result.returncode}): {result.stderr.strip()[:600]}")
    return result.stdout.strip()


def commit(ref):
    return run("git", "rev-parse", "--verify", "--end-of-options", ref + "^{commit}")


def release_identity(revision):
    build = run("git", "show", f"{revision}:mobile/build.gradle.kts")

    def read(key, pattern):
        values = re.findall(r"(?m)^\s*" + key + r"\s*=\s*" + pattern + r"\s*$", build)
        if len(values) != 1:
            raise ValueError("Missing or ambiguous " + key)
        return values[0]

    return (read("applicationId", r'"([^"]+)"'), read("versionName", r'"(\d+\.\d+\.\d+)"'),
            read("versionCode", r"(\d+)"))


def check_source(apk, target):
    with zipfile.ZipFile(apk) as archive:
        if archive.namelist().count(VCS_FILE) != 1 or archive.namelist().count("AndroidManifest.xml") != 1:
            raise ValueError("Missing or ambiguous manifest / source revision")
        revisions = re.findall(r'revision:\s*"([a-f0-9]{40})"', archive.read(VCS_FILE).decode())
    if len(revisions) != 1 or commit(revisions[0]) != revisions[0]:
        raise ValueError("Invalid embedded commit")
    # Include every current and future module. Only non-build inputs may differ.
    changed = run("git", "diff", "--no-ext-diff", "--name-only", revisions[0], target, "--", ".",
                  ":(exclude)docs/**", ":(exclude)checksums/**", ":(exclude)site/**",
                  ":(exclude)CHANGELOG.md", ":(exclude)README*.md")
    if changed:
        raise ValueError("APK and target differ:\n" + changed[:1200])
    print(f"APK {revisions[0]} -> target {target}: 0 source diffs")


def check_readme_version(target, version):
    tracked = set(run("git", "ls-tree", "--name-only", target, "--", "README.md", "README.zh-CN.md").splitlines())
    expectations = [
        ("README.md", f"## Current release — v{version}"),
        ("README.zh-CN.md", f"## 当前版本 — v{version}"),
    ]
    checked = []
    for name, heading in expectations:
        if name not in tracked:
            continue
        content = run("git", "show", f"{target}:{name}")
        # Enforce on every commit carrying the managed release-version block while keeping historical tags verifiable.
        if "<!-- release-version-start -->" not in content:
            continue
        if heading not in content or f"docs/RELEASE-NOTES-{version}.md" not in content:
            raise ValueError(
                f"{name} Current release block does not match v{version} (run python scripts/sync_release_docs.py)"
            )
        checked.append(name)
    if checked:
        print(f"README Current release verified (v{version}):", ", ".join(checked))


def check_checksum(apk):
    name = apk.name + ".sha256"
    files = [p for p in (apk.with_name(name), ROOT / "checksums" / name) if p.is_file()]
    if not files:
        raise ValueError("Missing required SHA-256 file for " + apk.name)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    for file in files:
        fields = file.read_text(encoding="utf-8-sig").strip().split(maxsplit=1)
        if not fields or fields[0].lower() != digest or (len(fields) == 2 and fields[1].lstrip("*") != apk.name):
            raise ValueError("SHA-256 or APK filename mismatch in " + str(file))
    print("SHA-256", digest)


def tools_directory():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk and (ROOT / "local.properties").is_file():
        match = re.search(r"(?m)^sdk.dir=(.+)$", (ROOT / "local.properties").read_text(encoding="utf-8"))
        if match:
            sdk = match[1].replace(r"\:", ":").replace("\\\\", "\\")
    if not sdk:
        raise ValueError("Set ANDROID_HOME to check the real APK")
    choices = [d for d in (Path(sdk) / "build-tools").iterdir()
               if re.fullmatch(r"\d+(\.\d+)*", d.name) and (d / "lib/apksigner.jar").is_file()
               and (d / ("aapt.exe" if os.name == "nt" else "aapt")).is_file()]
    if not choices:
        raise ValueError("Android Build Tools with aapt and apksigner required")
    # Both release workflows provision 35.0.0. Do not silently switch to the newest
    # apksigner installed on a hosted runner: its certificate output can differ.
    pinned = next((d for d in choices if d.name == "35.0.0"), None)
    return pinned or max(choices, key=lambda d: tuple(map(int, d.name.split("."))))


def check_package(apk, expected):
    tools = tools_directory()
    print("Android Build Tools:", tools.name)
    aapt = tools / ("aapt.exe" if os.name == "nt" else "aapt")
    info = run(aapt, "dump", "badging", apk)
    package = next((line for line in info.splitlines() if line.startswith("package:")), "")
    attrs = dict(re.findall(r"(\w+)='([^']*)'", package))
    actual = tuple(attrs.get(k) for k in ("name", "versionName", "versionCode"))
    if actual != expected:
        raise ValueError(f"APK package/version mismatch: {actual} vs {expected}")
    java = Path(os.getenv("JAVA_HOME", "")) / "bin" / ("java.exe" if os.name == "nt" else "java")
    certs = run(java if java.is_file() else shutil.which("java") or "java", "-jar",
                tools / "lib/apksigner.jar", "verify", "--min-sdk-version", "17", "--print-certs", apk)
    fingerprints = re.findall(r"(?mi)^Signer #\d+ certificate SHA-256 digest:\s*([0-9a-f]+)", certs)
    if len(fingerprints) != 1:
        raise ValueError(f"Expected one APK signer fingerprint, parsed {len(fingerprints)} using {tools.name}")
    if fingerprints[0].lower() != SIGNER:
        raise ValueError("Unexpected APK signer")
    print("Package/version and release signing certificate verified:", *actual)


def main(args):
    refs = [x for x in args if not x.lower().endswith(".apk")]
    apks = [x for x in args if x.lower().endswith(".apk")]
    if len(refs) > 1 or len(apks) > 1:
        raise ValueError("Usage: verify_release_apk.py [revision] [apk]")
    ref = refs[0] if refs else "HEAD"
    target = commit(ref)
    expected = release_identity(target)
    if re.fullmatch(r"v\d+.*", ref) and ref != "v" + expected[1]:
        raise ValueError("Tag version does not match target source")
    filename = f"DiPlay-v{expected[1]}-legacy-release.apk"
    apk = ROOT / (apks[0] if apks else filename)
    if not apks and not apk.is_file():
        apk = ROOT / "mobile/build/outputs/apk/release/mobile-release.apk"
    if apk.name.startswith("DiPlay-v") and apk.name != filename:
        raise ValueError("Release APK filename differs from version")
    check_source(apk, target)
    check_readme_version(target, expected[1])
    check_checksum(apk)
    check_package(apk, expected)
    print("Release verification passed.")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except (ValueError, OSError, zipfile.BadZipFile) as exc:
        sys.exit(f"Release verification failed: {exc}")
