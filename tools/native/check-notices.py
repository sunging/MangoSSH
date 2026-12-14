#!/usr/bin/env python3
"""Check native license copies, notice attributions, and dependency versions."""
import json
from pathlib import Path
import re
import tomllib

ROOT = Path(__file__).resolve().parents[2]
GENERATED_TSNET_ASSETS = {
    "licenses/tailscale-BSD-3-Clause.txt",
    "licenses/tsnet-third-party-notices.txt",
}


def normalize_text_bytes(data: bytes) -> bytes:
    return data if b"\0" in data else data.replace(b"\r\n", b"\n")


def read_lock_commits() -> dict[str, str]:
    commits: dict[str, str] = {}
    for line in (ROOT / "tools/fdroid-sources.lock").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        name, _, _, commit = line.split("|")
        commits[name] = commit
    return commits


def main() -> None:
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    toolchains = json.loads((ROOT / "native/toolchains.json").read_text(encoding="utf-8"))
    termlib = json.loads((ROOT / "third_party/termlib/upstream.json").read_text(encoding="utf-8"))
    cbssh = json.loads((ROOT / "third_party/cbssh/upstream.json").read_text(encoding="utf-8"))
    lock_commits = read_lock_commits()

    notices = (ROOT / "THIRD_PARTY_NOTICES.md").read_text(encoding="utf-8")
    expected_versions = {
        "OkHttp": (r"OkHttp\s+([\d.]+)", versions["okhttp"]),
        "termlib": (r"termlib\s+([\d.]+)", termlib["version"]),
        "cbssh": (r"cbssh\s+([\d.]+)", cbssh["version"]),
        "Tailscale": (r"tailscale\.com`\s+(v[\d.]+)", toolchains["tsnet"]["tailscaleVersion"]),
    }
    for component, (pattern, expected) in expected_versions.items():
        match = re.search(pattern, notices)
        if not match or match[1] != expected:
            raise SystemExit(f"THIRD_PARTY_NOTICES.md must describe {component} {expected}")

    for name, commit in (
        ("termlib", termlib["commit"]),
        ("cbssh", cbssh["commit"]),
        ("mosh4android", lock_commits["mosh4android"]),
    ):
        if commit not in notices:
            raise SystemExit(f"THIRD_PARTY_NOTICES.md must record {name} commit {commit}")

    for source, packaged in (
        ("third_party/mosh4android/COPYING", "GPL-3.0-or-later.txt"),
        ("third_party/termlib/src/main/cpp/libvterm/LICENSE", "MIT-libvterm.txt"),
        ("third_party/cbssh/LICENSE", "Apache-2.0-cbssh.txt"),
        ("third_party/cbssh/src/main/resources/META-INF/LICENSE-bouncycastle.md", "MIT-BouncyCastle.txt"),
    ):
        if normalize_text_bytes((ROOT / source).read_bytes()) != normalize_text_bytes(
            (ROOT / "app/src/main/assets/licenses" / packaged).read_bytes()
        ):
            raise SystemExit(f"Packaged license differs from {source}")

    kotlin_notices = (
        ROOT / "app/src/main/java/website/sung/mangossh/presentation/settings/ThirdPartyNotices.kt"
    ).read_text(encoding="utf-8")
    referenced_assets = set(re.findall(r'licenseAsset\s*=\s*"([^"]+)"', kotlin_notices))
    static_assets = {
        f"licenses/{path.name}"
        for path in (ROOT / "app/src/main/assets/licenses").glob("*.txt")
        if path.is_file()
    }
    unreferenced = sorted(static_assets - referenced_assets)
    if unreferenced:
        raise SystemExit(f"ThirdPartyNotices.kt is missing static license assets: {unreferenced}")
    missing_files = sorted(
        asset
        for asset in (referenced_assets - GENERATED_TSNET_ASSETS)
        if not (ROOT / "app/src/main/assets" / asset).is_file()
    )
    if missing_files:
        raise SystemExit(f"ThirdPartyNotices.kt references missing license assets: {missing_files}")

    print("Notice versions, commits, and license copies verified")


if __name__ == "__main__":
    main()
