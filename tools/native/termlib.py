#!/usr/bin/env python3
"""Replay the pinned termlib JNI import, or verify the maintained native tree."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from state import export_source, source_identity
from vendor_audit import normalize_bytes, read_tree_normalized

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path, nargs="?", default=ROOT / ".tools/termlib-source",
                        help="Prepared checkout of the pinned upstream commit")
    parser.add_argument("--fetch", action="store_true", help="Explicit online preparation of a missing upstream checkout")
    parser.add_argument("--update", action="store_true", help="Replace the native import after review of local modifications")
    args = parser.parse_args()
    manifest = json.loads((ROOT / "third_party/termlib/upstream.json").read_text(encoding="utf-8"))
    native_tree = next(tree for tree in manifest["trees"] if tree["name"] == "native")
    if args.fetch and not args.checkout.exists():
        args.checkout.mkdir(parents=True)
        subprocess.run(["git", "init", "-q", str(args.checkout)], check=True)
        subprocess.run(["git", "-C", str(args.checkout), "fetch", "--depth=1", manifest["repository"], manifest["commit"]], check=True)
        subprocess.run(["git", "-C", str(args.checkout), "checkout", "-q", "--detach", "FETCH_HEAD"], check=True)
    source_identity(args.checkout.resolve(), manifest["commit"])
    with tempfile.TemporaryDirectory(prefix="mangossh-termlib-") as temp:
        upstream = Path(temp) / "upstream"
        export_source(args.checkout.resolve(), upstream, "locked")
        source = upstream / native_tree["source"]
        for patch in native_tree["patches"]:
            subprocess.run(["patch", "--batch", "--forward", "--fuzz=0", "-p1", "-d", str(source), "-i", str(ROOT / patch)], check=True)
        destination = ROOT / native_tree["destination"]
        license_path = ROOT / manifest["license"]["destination"]
        libvterm_license = ROOT / "app/src/main/assets/licenses/MIT-libvterm.txt"
        if args.update:
            if destination.exists():
                shutil.rmtree(destination)
            shutil.copytree(source, destination)
            shutil.copy2(upstream / manifest["license"]["source"], license_path)
            shutil.copy2(source / "libvterm/LICENSE", libvterm_license)
        if read_tree_normalized(source) != read_tree_normalized(destination) or normalize_bytes((upstream / manifest["license"]["source"]).read_bytes()) != normalize_bytes(license_path.read_bytes()):
            raise SystemExit("termlib native import differs; record intentional changes as ordered patches")
        if normalize_bytes((source / "libvterm/LICENSE").read_bytes()) != normalize_bytes(libvterm_license.read_bytes()):
            raise SystemExit("Packaged libvterm license differs from the imported source")
        print("termlib JNI and libvterm import verified")


if __name__ == "__main__":
    main()
