"""Read-only inventory of historical host APKs. Not a release or installation gate."""
import csv
import hashlib
from pathlib import Path
import re
import subprocess
import sys

FDS = "9746490b01777b3c995573d97ded99b323fc748dd633ea8d55229219aef7630c"
DEBUG = "bf19b3a69a6fabe211c450dd6c7280294c48236755bbd1cbcb12fdf008822d74"


def run(*cmd):
    return subprocess.run(cmd, check=True, capture_output=True, timeout=120).stdout.decode("utf8")


def inspect(path):
    path = str(Path(path).resolve(strict=True))
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    report = run("apksigner", "verify", "--verbose", "--print-certs", path)
    cert, = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([a-f0-9]{64})$", report, re.M)
    badging = run("aapt2", "dump", "badging", path)
    version, name = re.search(
        r"^package: name='app[.]fds[.]android' versionCode='([0-9]+)' versionName='([0-9][0-9.a-zA-Z_-]*)'",
        badging, re.M).groups()
    tree = run("aapt2", "dump", "xmltree", path, "--file", "AndroidManifest.xml")
    debug = "application-debuggable" in badging.splitlines() or "android:debuggable(" in tree and not re.search(
        r"android:debuggable[(]0x0101000f[)]=false$", tree, re.M)
    group = {FDS: "FDS", DEBUG: "OLD_TEST"}.get(cert, "OTHER")
    return [name, version, digest.hexdigest(), cert, group, "yes_or_review" if debug else "no_flag_detected"]


if __name__ == "__main__":
    if not sys.argv[1:]:
        sys.exit("Usage: python3 inventory-fds-apks.py APK [APK ...]")
    out = csv.writer(sys.stdout)
    out.writerow(["input", "version", "versionCode", "apk_sha256", "current_cert_sha256", "group", "debuggable"])
    failed = False
    for i, apk in enumerate(sys.argv[1:], 1):
        try:
            row = inspect(apk)
        except (OSError, ValueError, AttributeError, subprocess.SubprocessError):
            failed = True
            row = ["", "", "", "", "UNVERIFIED", "unknown"]
        out.writerow([i, *row])
    sys.exit(int(failed))
