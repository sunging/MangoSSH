#!/usr/bin/env python3
"""Audit vendored third_party trees against pinned upstream commits."""

from __future__ import annotations

import argparse
import difflib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from state import export_source, sha256, source_identity

ROOT = Path(__file__).resolve().parents[2]


def normalize_bytes(data: bytes) -> bytes:
    """Normalize CRLF to LF for text files so Windows and Linux checkouts match."""
    if b"\0" in data:
        return data
    return data.replace(b"\r\n", b"\n")


def read_tree_normalized(root: Path) -> dict[str, bytes]:
    if not root.is_dir():
        raise ValueError(f"Missing tree directory: {root}")
    result: dict[str, bytes] = {}
    for path in sorted(root.rglob("*")):
        if path.is_file():
            result[path.relative_to(root).as_posix()] = normalize_bytes(path.read_bytes())
    return result


def discover_manifests(names: list[str]) -> list[tuple[Path, dict]]:
    manifests: list[tuple[Path, dict]] = []
    for path in sorted((ROOT / "third_party").glob("*/upstream.json")):
        data = json.loads(path.read_text(encoding="utf-8"))
        if not names or data["name"] in names or path.parent.name in names:
            manifests.append((path, data))
    if names:
        found = {m["name"] for _, m in manifests} | {p.parent.name for p, _ in manifests}
        missing = [n for n in names if n not in found]
        if missing:
            raise ValueError(f"Unknown vendored component(s): {', '.join(missing)}")
    return manifests


def fetch_component(manifest: dict) -> Path:
    checkout = ROOT / manifest["checkout"]
    commit = manifest["commit"]
    repo = manifest["repository"]
    if checkout.is_dir():
        try:
            source_identity(checkout.resolve(), commit, "locked")
            return checkout
        except ValueError:
            pass
    checkout.parent.mkdir(parents=True, exist_ok=True)
    if not (checkout / ".git").exists():
        shutil.rmtree(checkout, ignore_errors=True)
        checkout.mkdir(parents=True)
        subprocess.run(["git", "init", "-q", str(checkout)], check=True)
        subprocess.run(["git", "-C", str(checkout), "remote", "add", "origin", repo], check=True)
    else:
        subprocess.run(["git", "-C", str(checkout), "remote", "set-url", "origin", repo], check=True)
    subprocess.run(["git", "-C", str(checkout), "fetch", "--quiet", "--depth=1", "origin", commit], check=True)
    subprocess.run(["git", "-C", str(checkout), "checkout", "-q", "--detach", "FETCH_HEAD"], check=True)
    source_identity(checkout.resolve(), commit, "locked")
    return checkout


def verify_license_pair(src_path: Path, dst_path: Path, label: str) -> None:
    if not src_path.is_file():
        raise ValueError(f"{label}: missing license source {src_path}")
    if not dst_path.is_file():
        raise ValueError(f"{label}: missing license destination {dst_path}")
    if normalize_bytes(src_path.read_bytes()) != normalize_bytes(dst_path.read_bytes()):
        raise ValueError(f"{label}: license mismatch between {src_path} and {dst_path}")


def verify_component(manifest: dict) -> None:
    name = manifest["name"]
    checkout = ROOT / manifest["checkout"]
    commit = manifest["commit"]
    source_identity(checkout.resolve(), commit, "locked")
    with tempfile.TemporaryDirectory(prefix=f"mangossh-audit-{name}-") as temp_dir:
        upstream = Path(temp_dir) / "upstream"
        export_source(checkout.resolve(), upstream, "locked")
        lic = manifest.get("license")
        if lic:
            verify_license_pair(upstream / lic["source"], ROOT / lic["destination"], name)
        for extra in manifest.get("extraLicenseChecks", []):
            verify_license_pair(ROOT / extra["source"], ROOT / extra["destination"], name)
            if "fromUpstream" in extra:
                verify_license_pair(upstream / extra["fromUpstream"], ROOT / extra["destination"], name)

        for tree in manifest["trees"]:
            tree_name = f"{name}/{tree['name']}"
            up_tree = upstream / tree["source"]
            local_tree = ROOT / tree["destination"]
            mode = tree["mode"]
            if mode == "patch-queue":
                staged = Path(temp_dir) / f"staged-{tree['name']}"
                shutil.copytree(up_tree, staged)
                for patch_rel in tree["patches"]:
                    subprocess.run(
                        ["patch", "--batch", "--forward", "--fuzz=0", "-p1", "-d", str(staged), "-i", str(ROOT / patch_rel)],
                        check=True,
                        stdout=subprocess.DEVNULL,
                    )
                up_files = read_tree_normalized(staged)
                lo_files = read_tree_normalized(local_tree)
                if up_files != lo_files:
                    raise ValueError(f"{tree_name}: patched tree differs from {tree['destination']}")
            elif mode == "tracked-overlay":
                up_files = read_tree_normalized(up_tree)
                lo_files = read_tree_normalized(local_tree)
                up_keys = set(up_files)
                lo_keys = set(lo_files)
                expected_added = set(tree.get("localAdded", []))
                expected_removed = set(tree.get("localRemoved", []))
                expected_modified = set(tree.get("localModified", []))

                actual_added = lo_keys - up_keys
                actual_removed = up_keys - lo_keys
                actual_modified = {k for k in (up_keys & lo_keys) if up_files[k] != lo_files[k]}

                errors: list[str] = []
                if actual_added != expected_added:
                    errors.append(
                        f"added mismatch (unexpected={sorted(actual_added - expected_added)}, "
                        f"missing={sorted(expected_added - actual_added)})"
                    )
                if actual_removed != expected_removed:
                    errors.append(
                        f"removed mismatch (unexpected={sorted(actual_removed - expected_removed)}, "
                        f"missing={sorted(expected_removed - actual_removed)})"
                    )
                if actual_modified != expected_modified:
                    errors.append(
                        f"modified mismatch (unlisted={sorted(actual_modified - expected_modified)}, "
                        f"unchanged_or_missing={sorted(expected_modified - actual_modified)})"
                    )
                if errors:
                    raise ValueError(f"{tree_name}: {'; '.join(errors)}")
            else:
                raise ValueError(f"Unsupported audit tree mode: {mode!r}")
    print(f"Verified upstream baseline and tracked modifications: {name} ({manifest['version']} @ {commit[:12]})")


def diff_component(manifest: dict) -> None:
    name = manifest["name"]
    checkout = ROOT / manifest["checkout"]
    commit = manifest["commit"]
    source_identity(checkout.resolve(), commit, "locked")
    with tempfile.TemporaryDirectory(prefix=f"mangossh-diff-{name}-") as temp_dir:
        upstream = Path(temp_dir) / "upstream"
        export_source(checkout.resolve(), upstream, "locked")
        for tree in manifest["trees"]:
            print(f"=== {name}/{tree['name']} ({tree['mode']}) ===")
            if tree["mode"] == "patch-queue":
                for patch_rel in tree["patches"]:
                    print(f"patch: {patch_rel}")
                continue
            up_files = read_tree_normalized(upstream / tree["source"])
            lo_files = read_tree_normalized(ROOT / tree["destination"])
            for rel in sorted(set(up_files) | set(lo_files)):
                up_data = up_files.get(rel)
                lo_data = lo_files.get(rel)
                if up_data == lo_data:
                    continue
                if up_data is None:
                    print(f"+ ADDED: {tree['destination']}/{rel}")
                    continue
                if lo_data is None:
                    print(f"- REMOVED: {tree['destination']}/{rel}")
                    continue
                if b"\0" in up_data or b"\0" in lo_data:
                    print(f"~ BINARY DIFF: {tree['destination']}/{rel}")
                    continue
                diff_lines = difflib.unified_diff(
                    up_data.decode("utf-8", errors="replace").splitlines(keepends=True),
                    lo_data.decode("utf-8", errors="replace").splitlines(keepends=True),
                    fromfile=f"a/{tree['source']}/{rel}",
                    tofile=f"b/{tree['destination']}/{rel}",
                )
                sys.stdout.writelines(diff_lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    for cmd in ("fetch", "verify", "diff"):
        sub = subparsers.add_parser(cmd)
        sub.add_argument("components", nargs="*", help="Optional component names (default: all)")
    args = parser.parse_args()
    manifests = discover_manifests(args.components)
    for _, manifest in manifests:
        if args.command == "fetch":
            checkout = fetch_component(manifest)
            print(f"Ready   {manifest['name']:<10} {manifest['commit']} ({checkout.relative_to(ROOT)})")
        elif args.command == "verify":
            verify_component(manifest)
        elif args.command == "diff":
            diff_component(manifest)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, subprocess.CalledProcessError, OSError) as error:
        sys.exit(f"vendor_audit: {error}")
