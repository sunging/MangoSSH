#!/usr/bin/env python3
"""Verify compile-only :native:tsnetbridge-api signatures match the built AAR."""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


CLASSES = (
    "tsnetbridge.NetworkStateSource",
    "tsnetbridge.StateStore",
    "tsnetbridge.StatusListener",
    "tsnetbridge.Runtime",
    "tsnetbridge.UDPRelay",
    "tsnetbridge.Tsnetbridge",
)

IGNORED_MEMBERS = {
    "public boolean equals(java.lang.Object);",
    "public int hashCode();",
    "public java.lang.String toString();",
}


def javap_public(javap_bin: str, classpath: Path, classes: tuple[str, ...]) -> dict[str, tuple[str, set[str]]]:
    output = subprocess.check_output(
        [javap_bin, "-cp", str(classpath), "-public", *classes],
        text=True,
    )
    parsed: dict[str, tuple[str, set[str]]] = {}
    current_class: str | None = None
    current_header = ""
    members: set[str] = set()
    for raw_line in output.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("Compiled from ") or line == "}":
            continue
        match = re.match(r"^(public\s+.*\b(tsnetbridge\.[A-Za-z0-9_]+))\b.*\{$", line)
        if match:
            current_class = match.group(2)
            # Strip gomobile's internal `implements go.Seq$Proxy` detail.
            current_header = re.sub(r"\s+implements\s+go\.Seq\$Proxy", "", line).rstrip("{").strip()
            members = set()
            parsed[current_class] = (current_header, members)
            continue
        if current_class is not None and line not in IGNORED_MEMBERS:
            # Strip `native` modifier so Java stubs match JNI-backed methods.
            normalized = re.sub(r"\bnative\s+", "", line)
            members.add(normalized)
    return parsed


def verify_api(api_classpath: Path, aar_path: Path, javap_bin: str = "javap") -> None:
    if not api_classpath.exists():
        raise ValueError(f"Missing tsnetbridge-api classes or JAR: {api_classpath}")
    if not aar_path.is_file():
        raise ValueError(f"Missing tsnet AAR: {aar_path}")
    with tempfile.TemporaryDirectory(prefix="mangossh-tsnet-api-") as temp_dir:
        classes_jar = Path(temp_dir) / "aar-classes.jar"
        with zipfile.ZipFile(aar_path) as archive:
            classes_jar.write_bytes(archive.read("classes.jar"))
        stub = javap_public(javap_bin, api_classpath, CLASSES)
        real = javap_public(javap_bin, classes_jar, CLASSES)
    for cls in CLASSES:
        if cls not in stub:
            raise ValueError(f"Stub API missing {cls}")
        if cls not in real:
            raise ValueError(f"Packaged tsnet AAR missing {cls}")
        stub_header, stub_members = stub[cls]
        real_header, real_members = real[cls]
        if stub_header != real_header:
            raise ValueError(f"Class header mismatch for {cls}: stub={stub_header!r} aar={real_header!r}")
        missing = sorted(stub_members - real_members)
        if missing:
            raise ValueError(f"Stub members missing from packaged AAR in {cls}: {missing}")


def default_api_classpath(root: Path) -> Path:
    jar = root / "native/tsnetbridge-api/build/libs/tsnetbridge-api.jar"
    if jar.is_file():
        return jar
    return root / "native/tsnetbridge-api/build/classes/java/main"


def main() -> int:
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--api-jar", type=Path, default=default_api_classpath(root))
    parser.add_argument("--aar", type=Path, default=root / "app/build/generated/tsnet/mangossh-tsnet.aar")
    parser.add_argument("--javap", default="javap")
    args = parser.parse_args()
    verify_api(args.api_jar, args.aar, args.javap)
    print(f"Verified tsnetbridge-api contract against {args.aar}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
