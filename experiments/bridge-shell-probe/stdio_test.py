"""Disposable CI emulator only: verify fixed protocol, no general device commands."""
import subprocess
import sys
import re

serial, remote = sys.argv[1:]
assert serial == "emulator-5554"
assert re.fullmatch(r"/data/local/tmp/fds-b21-[0-9a-f]{32}", remote)

def run(data):
    return subprocess.run(
        ["adb", "-s", serial, "shell", "-T", remote],
        input=data, capture_output=True, timeout=35, check=False
    )

valid = run(b"FDSHELLOFDSSTOP!")
assert valid.returncode == 0 and valid.stdout == b"FDSREADYFDSBYE!!", "fixed exchange failed"
invalid = run(b"INVALID!")
assert invalid.returncode == 2 and not invalid.stdout, "unknown opcode not rejected"
early_close = run(b"FDSHELLO")
assert early_close.returncode == 3 and early_close.stdout == b"FDSREADY", "disconnect not terminal"
print("PASS authorized ADB fixed protocol, invalid message rejection and early close")
