"""Render the tagged Fastlane changelogs as the Android updater's release header."""
import re
import sys
from pathlib import Path


def bullets(path: Path) -> str:
    notes = path.read_text(encoding="utf-8-sig").strip()
    if not notes:
        raise ValueError(f"Empty release notes in {path}")
    paragraphs = re.split(r"\n\s*\n", notes)
    return "\n".join("- " + " ".join(line.strip() for line in p.splitlines()) for p in paragraphs)


def highlights(metadata: Path, version_code: int) -> str:
    english = bullets(metadata / "en-US" / "changelogs" / f"{version_code}.txt")
    chinese = bullets(metadata / "zh-CN" / "changelogs" / f"{version_code}.txt")
    header = f"## What's new\n\n{english}\n\n## 更新要点\n\n{chinese}\n\n---\n\n"
    # GitHubReleaseCodec truncates by Kotlin String.length (UTF-16 code units).
    if len(header.encode("utf-16-le")) // 2 > 8_000:
        raise ValueError("Release highlights exceed the updater's 8,000 UTF-16 code unit limit")
    return header


if __name__ == "__main__":
    version_code = int(Path("version-code.txt").read_text(encoding="utf-8").strip())
    sys.stdout.buffer.write(highlights(Path("fastlane/metadata/android"), version_code).encode("utf-8"))
