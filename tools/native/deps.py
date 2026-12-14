#!/usr/bin/env python3
"""Unified CLI for preparing, verifying, and inspecting external dependencies."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[2]


def run_step(cmd: list[str], cwd: Path = ROOT) -> None:
    print(f"+ {' '.join(cmd)}", flush=True)
    subprocess.run(cmd, cwd=cwd, check=True)


def prepare_command() -> int:
    run_step(["git", "submodule", "update", "--init", "--recursive", "third_party/mosh4android"])
    run_step(["bash", "tools/fetch-fdroid-sources.sh"])
    run_step(["bash", "tools/fetch-android-ndk.sh"])
    run_step(["bash", "tools/fetch-go.sh"])
    run_step(["bash", "tools/fetch-tsnet-deps.sh"])
    run_step([sys.executable, "tools/native/vendor_audit.py", "fetch"])
    print("All external dependencies prepared.")
    return 0


def verify_command() -> int:
    run_step([sys.executable, "tools/native/build.py", "verify-sources"])
    run_step([
        "bash",
        "-c",
        "source tools/lib/go-toolchain.sh && "
        "mangossh_require_go \"${MANGOSSH_GO_ROOT:-$PWD/.tools/go/$MANGOSSH_GO_VERSION}\"",
    ])
    run_step(["env", "MANGOSSH_OFFLINE_BUILD=1", "bash", "tools/fetch-tsnet-deps.sh"])
    run_step([sys.executable, "tools/native/vendor_audit.py", "verify"])
    run_step([sys.executable, "tools/native/check-notices.py"])
    print("All external dependency contracts verified offline.")
    return 0


def status_command() -> int:
    toolchains = json.loads((ROOT / "native/toolchains.json").read_text(encoding="utf-8"))
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    go_version = toolchains["go"]["version"]
    ndk_version = toolchains["ndk"]
    go_mod_cache = Path(os.environ.get("MANGOSSH_GO_MOD_CACHE", ROOT / ".tools/go-mod-cache"))
    go_root = Path(os.environ.get("MANGOSSH_GO_ROOT", ROOT / f".tools/go/{go_version}"))
    ndk_root = Path(os.environ.get("ANDROID_NDK_HOME", ROOT / f".tools/android-ndk-linux/{ndk_version}"))
    mosh_deps = Path(os.environ.get("MANGOSSH_MOSH_DEPS_DIR", ROOT / ".fdroid/sources"))

    print("Toolchains:")
    print(f"  NDK        : {ndk_version} (ready={ndk_root.is_dir()})")
    print(f"  Go         : {go_version} (ready={(go_root / 'bin/go').is_file()})")
    print(f"  CMake      : {toolchains['cmake']} (Android API {toolchains['androidApi']}, JDK {toolchains['javaMajor']})")
    print("Go bridge:")
    print(f"  Tailscale  : {toolchains['tsnet']['tailscaleVersion']} ({toolchains['tsnet']['tailscaleCommit'][:12]})")
    print(f"  gomobile   : {toolchains['tsnet']['gomobileVersion']}")
    print(f"  GOMODCACHE : {go_mod_cache} (ready={go_mod_cache.is_dir()})")
    print("Mosh sources:")
    for line in (ROOT / "tools/fdroid-sources.lock").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        name, _, ref, commit = line.split("|")
        checkout = ROOT / "third_party/mosh4android" if name == "mosh4android" else mosh_deps / name
        print(f"  {name:<11}: {ref} @ {commit[:12]} (ready={(checkout / '.git').exists()})")
    print("Vendored third_party:")
    for manifest_path in sorted((ROOT / "third_party").glob("*/upstream.json")):
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
        checkout = ROOT / data["checkout"]
        print(f"  {data['name']:<11}: {data['version']} @ {data['commit'][:12]} (checkout_ready={(checkout / '.git').exists()})")
    print("Maven highlights:")
    for key in ("agp", "kotlin", "composeBom", "okhttp"):
        print(f"  {key:<11}: {versions[key]}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "verify", "status"])
    args = parser.parse_args()
    if args.action == "prepare":
        return prepare_command()
    if args.action == "verify":
        return verify_command()
    return status_command()


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, subprocess.CalledProcessError, OSError) as error:
        sys.exit(f"deps: {error}")
