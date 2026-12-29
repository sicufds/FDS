#!/usr/bin/env python3
"""Verify final ARM64 APKs, not Gradle declarations. No private key input."""
import argparse
import hashlib
import pathlib
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile

A = "{http://schemas.android.com/apk/res/android}"
HOST = "app.fds.android"
WORKER = "app.fds.android.pythonworker.prod"
PERMISSION = WORKER + ".permission.PREVIEW"
SERVICE = "app.fds.securityworker.PythonFilePreviewService"

def require(condition, reason):
    if not condition:
        raise SystemExit("Worker pair refused: " + reason)

def tool(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True)

def signer(apksigner, apk, pin, forbidden_key):
    out = tool(apksigner, "verify", "--min-sdk-version", "29", "--verbose",
               "--print-certs", str(apk))
    certs = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", out, re.M)
    keys = re.findall(r"^Signer #\d+ public key SHA-256 digest: ([0-9a-fA-F]{64})\s*$", out, re.M)
    require([x.lower() for x in certs] == [pin], "current signer mismatch")
    require(len(keys) == 1 and keys[0].lower() != forbidden_key,
            "public test signing key or ambiguous signer")
    require(re.search(r"^Verified using v[23](?:\.\d+)? scheme.*: true\s*$", out, re.M),
            "APK lacks verified modern signature")

def manifest(apk, analyzer, expected):
    root = ET.fromstring(tool(analyzer, "manifest", "print", str(apk)))
    require(root.tag == "manifest" and root.get("package") == expected, "package mismatch")
    require(root.get(A + "sharedUserId") is None, "shared UID")
    app = root.find("application")
    require(app is not None and app.get(A + "debuggable", "false") == "false",
            "debuggable APK")
    sdk = root.find("uses-sdk")
    require(sdk is not None and int(sdk.get(A + "minSdkVersion", "0")) >= 29,
            "minimum SDK below rotation baseline")
    perms = {e.get(A + "name") for e in root if e.tag.startswith("uses-permission")}
    queries = {e.get(A + "name") for e in root.findall("queries/package")}
    if expected == HOST:
        # Check the final merged manifest, not just the wrapper's runtime guard.
        require(not any(
            (e.get(A + "name") or "").rsplit(".", 1)[-1] == "PySandboxService" or
            e.get(A + "process") in (":py", HOST + ":py")
            for e in app.findall("service")
        ), "legacy shared-UID Python service present in signed host")
        require(PERMISSION in perms and WORKER in queries, "host lacks exact worker admission")
        require("app.fds.android.pythonworker.permission.PROBE" not in perms,
                "test worker permission in production host")
    else:
        require(not perms, "worker requests Android permissions")
        require(queries == {HOST} and not root.findall("queries/intent") and
                not root.findall("queries/provider"), "unexpected worker queries")
        require(app.get(A + "allowBackup") == "false" and
                app.get(A + "usesCleartextTraffic") == "false", "worker backup/cleartext policy")
        declared = root.findall("permission")
        require(len(declared) == 1 and declared[0].get(A + "name") == PERMISSION and
                declared[0].get(A + "protectionLevel") in ("signature", "2", "0x00000002", "0x2"),
                "worker signature permission declaration")
        components = [e for e in app if e.tag in
                      ("service", "activity", "activity-alias", "receiver", "provider")]
        require(len(components) == 1 and components[0].tag == "service",
                "unexpected worker component")
        svc = components[0]
        require(svc.get(A + "name") in (SERVICE, ".PythonFilePreviewService") and
                svc.get(A + "exported") == "true" and
                svc.get(A + "permission") == PERMISSION and
                svc.get(A + "process") in (":file_preview", WORKER + ":file_preview") and
                svc.get(A + "isolatedProcess", "false") == "false", "worker service identity")
        require(any(e.get(A + "name") == "app.fds.workerprotocol.VERSION" and
                    e.get(A + "value") in ("2", "0x00000002", "0x2")
                    for e in svc.findall("meta-data")), "worker protocol version")

def abi_and_pin(apk, pin, python):
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        abis = {n.split("/")[1] for n in names
                if n.startswith("lib/") and n.endswith(".so") and len(n.split("/")) >= 3}
        require(abis == {"arm64-v8a"}, "native ABI set is not exactly arm64-v8a")
        # 主应用只在系统隔离进程里跑 Python，不再带原生运行时；只有独立组件要有
        require(not python or any("libpython" in n for n in names if n.startswith("lib/arm64-v8a/")),
                "ARM64 Python native runtime missing")
        require(any(pin.encode("ascii") in z.read(n) for n in names
                    if re.fullmatch(r"classes\d*\.dex", n)), "public runtime pin absent in DEX")

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--apksigner", required=True)
    p.add_argument("--apkanalyzer", required=True)
    p.add_argument("--pin", required=True)
    p.add_argument("--forbidden-public-key-sha256", required=True)
    p.add_argument("host", type=pathlib.Path)
    p.add_argument("worker", type=pathlib.Path, nargs="?")
    p.add_argument("--bridge", action="store_true")
    a = p.parse_args()
    require(bool(re.fullmatch(r"[a-f0-9]{64}", a.pin)), "invalid pin")
    require(bool(re.fullmatch(r"[a-f0-9]{64}", a.forbidden_public_key_sha256)), "invalid test key digest")
    require(a.bridge == (a.worker is None), "explicit bridge or complete pair required")
    entries = [(a.host, HOST)] if a.bridge else [(a.host, HOST), (a.worker, WORKER)]
    for apk, name in entries:
        signer(a.apksigner, apk, a.pin, a.forbidden_public_key_sha256)
        manifest(apk, a.apkanalyzer, name)
        abi_and_pin(apk, a.pin, name == WORKER)
        print(name, "PASS; SHA-256", hashlib.sha256(apk.read_bytes()).hexdigest())

if __name__ == "__main__":
    main()
