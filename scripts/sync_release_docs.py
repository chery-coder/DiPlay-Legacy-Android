#!/usr/bin/env python3
"""Synchronize release version blocks and multi-language switcher bars across README*.md files."""
from pathlib import Path
import argparse
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
GITHUB_REPO = "https://github.com/chery-coder/DiPlay-Legacy-Android"
GITEE_REPO = "https://gitee.com/JingRuirui/DiPlay-Legacy-Android"

# Canonical order of repository README language editions.
# Any file listed here is automatically linked in the top language bar once it exists on disk.
LANGUAGE_EDITIONS = [
    ("README.md", "English"),
    ("README.zh-CN.md", "简体中文"),
    ("README.zh-TW.md", "繁體中文"),
    ("README.ar.md", "العربية"),
    ("README.ru.md", "Русский"),
    ("README.uk.md", "Українська"),
    ("README.es.md", "Español"),
    ("README.ja.md", "日本語"),
    ("README.fr.md", "Français"),
]

LANG_BLOCK_RE = re.compile(
    r"(?P<indent>[ \t]*)<!-- readme-languages-start -->\r?\n.*?\r?\n[ \t]*<!-- readme-languages-end -->",
    re.DOTALL,
)
VERSION_BLOCK_RE = re.compile(
    r"<!-- release-version-start -->\r?\n.*?\r?\n<!-- release-version-end -->",
    re.DOTALL,
)


def read_gradle_version(root: Path = ROOT) -> str:
    gradle = (root / "mobile/build.gradle.kts").read_text(encoding="utf-8")
    matches = re.findall(r'(?m)^\s*versionName\s*=\s*"(\d+\.\d+\.\d+)"\s*$', gradle)
    if len(matches) != 1:
        raise ValueError("Could not uniquely parse versionName from mobile/build.gradle.kts")
    return matches[0]


def render_language_bar(existing: list[tuple[str, str]], current_filename: str | None, indent: str) -> str:
    parts = []
    for filename, label in existing:
        if filename == current_filename:
            parts.append(f"<strong>{label}</strong>")
        else:
            parts.append(f'<a href="{filename}">{label}</a>')
    joined = " · ".join(parts)
    return f"{indent}<!-- readme-languages-start -->\n{indent}{joined}\n{indent}<!-- readme-languages-end -->"


def render_version_block(filename: str, version: str) -> str:
    apk = f"DiPlay-v{version}-legacy-release.apk"
    gh_tag = f"{GITHUB_REPO}/releases/tag/v{version}"
    gt_tag = f"{GITEE_REPO}/releases/tag/v{version}"
    notes_rel = f"docs/RELEASE-NOTES-{version}.md"
    if filename == "README.zh-CN.md":
        return (
            "<!-- release-version-start -->\n"
            f"## 当前版本 — v{version}\n\n"
            f"- **安装包**：`{apk}`（四架构通用正式签名包 + `.sha256` 校验文件）\n"
            f"- **下载与说明**：[GitHub Release v{version}]({gh_tag}) · "
            f"[Gitee Release v{version}]({gt_tag}) · "
            f"[v{version} 发布说明]({notes_rel}) · "
            "[完整更新日志](CHANGELOG.md)\n"
            "<!-- release-version-end -->"
        )
    if filename == "README.zh-TW.md":
        return (
            "<!-- release-version-start -->\n"
            f"## 目前版本 — v{version}\n\n"
            f"- **安裝套件**：`{apk}`（四架構通用正式簽章套件 + `.sha256` 校驗檔）\n"
            f"- **下載與說明**：[GitHub Release v{version}]({gh_tag}) · "
            f"[Gitee Release v{version}]({gt_tag}) · "
            f"[v{version} 發佈說明]({notes_rel}) · "
            "[完整更新日誌](CHANGELOG.md)\n"
            "<!-- release-version-end -->"
        )
    return (
        "<!-- release-version-start -->\n"
        f"## Current release — v{version}\n\n"
        f"- **Package**: `{apk}` (universal 4-ABI signed APK + `.sha256` checksum)\n"
        f"- **Downloads & Notes**: [GitHub Release v{version}]({gh_tag}) · "
        f"[Gitee Release v{version}]({gt_tag}) · "
        f"[v{version} Release Notes]({notes_rel}) · "
        "[Full Changelog](CHANGELOG.md)\n"
        "<!-- release-version-end -->"
    )


def sync_readmes(root: Path = ROOT, version: str | None = None, check_only: bool = False) -> list[str]:
    target_version = version or read_gradle_version(root)
    existing = [(fname, label) for fname, label in LANGUAGE_EDITIONS if (root / fname).is_file()]
    if not existing:
        raise ValueError("No README*.md files found in repository root")

    targets = [fname for fname, _ in existing]
    if (root / "README_zh.md").is_file():
        targets.append("README_zh.md")

    drifted: list[str] = []
    for fname in targets:
        path = root / fname
        original = path.read_text(encoding="utf-8")
        normalized = original.replace("\r\n", "\n")
        updated = normalized

        current_for_bar = fname if fname != "README_zh.md" else None
        if LANG_BLOCK_RE.search(updated):
            updated = LANG_BLOCK_RE.sub(
                lambda m: render_language_bar(existing, current_for_bar, m.group("indent")),
                updated,
                count=1,
            )

        if fname != "README_zh.md" and VERSION_BLOCK_RE.search(updated):
            updated = VERSION_BLOCK_RE.sub(render_version_block(fname, target_version), updated, count=1)

        if updated != normalized:
            drifted.append(fname)
            if not check_only:
                path.write_text(updated, encoding="utf-8", newline="\n")

    return drifted


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", help="Explicit X.Y.Z version (defaults to mobile/build.gradle.kts)")
    parser.add_argument("--check", action="store_true", help="Verify README files are up to date without modifying them")
    args = parser.parse_args(argv)

    version = args.version.lstrip("v") if args.version else read_gradle_version(ROOT)
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise SystemExit(f"Invalid semantic version: {version}")

    drifted = sync_readmes(ROOT, version=version, check_only=args.check)
    if args.check:
        if drifted:
            sys.stderr.write(
                f"README release metadata out of sync with v{version}: {', '.join(drifted)}\n"
                "Run `python scripts/sync_release_docs.py` before tagging.\n"
            )
            return 1
        print(f"README files verified in sync with v{version}.")
        return 0

    if drifted:
        print(f"Updated {', '.join(drifted)} to v{version}.")
    else:
        print(f"All README files already in sync with v{version}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
