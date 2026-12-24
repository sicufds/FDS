#!/usr/bin/env python3
"""Generate canonical update metadata from an already verified final APK pair.
Only called after verify-worker-pair.py succeeds; does not sign or publish.
"""
import hashlib
import pathlib
import re
import subprocess
import sys

def require(condition, message):
    if not condition:
        raise SystemExit(message)

def main():
    require(len(sys.argv) == 5, "usage: make-pair-manifest.py APKANALYZER DIR CHANNEL SEQUENCE")
    analyzer, root, channel, sequence = sys.argv[1:]
    require(channel in ("stable", "preview"), "invalid channel")
    require(bool(re.fullmatch(r"[1-9][0-9]{0,18}", sequence)) and int(sequence) <= 2**63-1,
            "invalid sequence")
    directory = pathlib.Path(root)
    lines = ["FDS-PAIR-1", f"channel={channel}", f"sequence={sequence}",
             "protocol=2", "abi=arm64-v8a", "minSdk=29"]
    for prefix, filename, max_mib in (("host", "FDS.apk", 512),
                                      ("worker", "FDS-PythonWorker.apk", 128)):
        apk = directory / filename
        version = subprocess.check_output(
            [analyzer, "manifest", "version-code", str(apk)], text=True).strip()
        require(bool(re.fullmatch(r"[1-9][0-9]{0,9}", version)) and
                int(version) <= 2_100_000_000, "invalid versionCode")
        size = apk.stat().st_size
        require(0 < size <= max_mib * 1024**2, "invalid APK size")
        with apk.open("rb") as f:
            digest = hashlib.file_digest(f, "sha256").hexdigest()
        lines += [f"{prefix}Version={version}", f"{prefix}Bytes={size}",
                  f"{prefix}Sha256={digest}"]
    with (directory / "pair.manifest").open("xb") as f:
        f.write(("\n".join(lines) + "\n").encode("ascii"))

if __name__ == "__main__":
    main()
