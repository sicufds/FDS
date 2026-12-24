"""Read-only lab check. Compare installed APKs against trusted Actions summary hashes."""
import argparse
import re
import subprocess

HOST = "app.fds.android"
WORKER = HOST + ".pythonworker.prod"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def inspect(shell, expected):
    sdk = int(shell("getprop", "ro.build.version.sdk"))
    require(sdk >= 29 and "arm64-v8a" in shell("getprop", "ro.product.cpu.abilist").split(","),
            "requires Android 10+ ARM64")
    require(shell("am", "get-current-user") == "0", "use a dedicated owner profile")
    packages = shell("pm", "list", "packages", "-U", "-u", "--user", "0").splitlines()
    require(any(line.startswith("package:android uid:") for line in packages), "incomplete package list")
    uids = set()
    for package in (HOST, WORKER):
        rows = [line for line in packages if line.split(" ", 1)[0] == "package:" + package]
        if package not in expected:
            require(not rows, "unexpected package or retained data: " + package)
            continue
        require(len(rows) == 1, "missing or ambiguous package: " + package)
        match = re.fullmatch(r"package:\S+ uid:(\d+)", rows[0])
        require(match, "unexpected package report")
        uid = int(match[1])
        require(uid >= 10000 and uid not in uids, "unexpected or shared UID")
        uids.add(uid)
        path = shell("pm", "path", "--user", "0", package)
        require(re.fullmatch(r"package:/data/app/[A-Za-z0-9._~=/+-]+/base\.apk", path),
                "unexpected or split APK layout")
        digest = shell("sha256sum", path[8:]).partition(" ")[0]
        require(re.fullmatch("[0-9a-f]{64}", digest) and digest == expected[package],
                "installed APK differs from Actions summary: " + package)
        print(package, "uid", uid, "sha256", digest)
    print("PASS Android API", sdk, "package snapshot only")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("stage", choices=("clean", "host", "pair"))
    parser.add_argument("--host", help="expected bridge or host SHA-256 from Actions")
    parser.add_argument("--worker", help="expected worker SHA-256 from Actions")
    args = parser.parse_args()
    if (args.host is not None) != (args.stage != "clean") or (args.worker is not None) != (args.stage == "pair"):
        parser.error("clean takes no hashes, host takes --host, pair needs both")
    expected = {p: v for p, v in ((HOST, args.host), (WORKER, args.worker)) if v is not None}

    def shell(*cmd):
        return subprocess.check_output(["adb", "-s", args.serial, "shell", *cmd],
                                       text=True, timeout=30).strip()
    try:
        inspect(shell, expected)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise SystemExit("REFUSED: " + str(error)) from error


if __name__ == "__main__":
    main()
