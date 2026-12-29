#!/usr/bin/env python3
"""Synthetic verifier fixtures; real APK/signature verification is a separate CI step."""
import importlib.util
import pathlib
import tempfile
import unittest
from unittest.mock import patch
import zipfile

spec = importlib.util.spec_from_file_location("verify_worker_pair",
    pathlib.Path(__file__).with_name("verify-worker-pair.py"))
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)

PIN = "a" * 64
KEY = "b" * 64
FORBIDDEN = "c" * 64
NS = 'xmlns:android="http://schemas.android.com/apk/res/android"'
WORKER_XML = f"""<manifest {NS} package="{v.WORKER}">
    <uses-sdk android:minSdkVersion="29"/>
    <permission android:name="{v.PERMISSION}" android:protectionLevel="signature"/>
    <queries><package android:name="{v.HOST}"/></queries>
    <application android:allowBackup="false" android:usesCleartextTraffic="false">
        <service android:name="{v.SERVICE}" android:process=":file_preview"
            android:exported="true" android:permission="{v.PERMISSION}">
            <meta-data android:name="app.fds.workerprotocol.VERSION" android:value="2"/>
        </service>
    </application>
</manifest>"""
HOST_XML = f"""<manifest {NS} package="{v.HOST}">
    <uses-sdk android:minSdkVersion="29"/>
    <uses-permission android:name="{v.PERMISSION}"/>
    <queries><package android:name="{v.WORKER}"/></queries>
    <application/>
</manifest>"""
SIGNATURE = f"""Verifies
Verified using v2 scheme (APK Signature Scheme v2): true
Signer #1 certificate SHA-256 digest: {PIN}
Signer #1 public key SHA-256 digest: {KEY}
"""

class VerifierTest(unittest.TestCase):
    def manifest(self, xml, expected):
        with patch.object(v, "tool", return_value=xml):
            v.manifest("fixture.apk", "mock-analyzer", expected)

    def signer(self, output):
        with patch.object(v, "tool", return_value=output):
            v.signer("mock-signer", "fixture.apk", PIN, FORBIDDEN)

    def test_signed_host_must_not_declare_legacy_python_service(self):
        for name, process in (
            ("app.fds.tools.device.PySandboxService", ":py"),
            (".tools.device.PySandboxService", ":legacy"),
            (".OtherService", ":py"),
            (".OtherService", v.HOST + ":py"),
        ):
            xml = HOST_XML.replace("<application/>",
                f'<application><service android:name="{name}" android:process="{process}" '
                'android:exported="false"/></application>')
            with self.assertRaises(SystemExit):
                self.manifest(xml, v.HOST)

    def test_exact_pair_manifests(self):
        self.manifest(WORKER_XML, v.WORKER)
        self.manifest(HOST_XML, v.HOST)

    def test_wrong_package_or_debuggable_rejected(self):
        for xml in (WORKER_XML.replace(v.WORKER, "untrusted.worker", 1),
                    WORKER_XML.replace("<application ", '<application android:debuggable="true" ')):
            with self.assertRaises(SystemExit):
                self.manifest(xml, v.WORKER)

    def test_worker_requested_permission_or_shared_uid_rejected(self):
        for xml in (WORKER_XML.replace("<application ", '<uses-permission android:name="android.permission.INTERNET"/><application '),
                    WORKER_XML.replace("<manifest ", '<manifest android:sharedUserId="shared" ')):
            with self.assertRaises(SystemExit):
                self.manifest(xml, v.WORKER)

    def test_wrong_protocol_extra_service_and_permission_rejected(self):
        for xml in (WORKER_XML.replace('android:value="2"', 'android:value="1"'),
                    WORKER_XML.replace("</application>", '<service android:name=".Other"/></application>'),
                    WORKER_XML.replace('android:protectionLevel="signature"', 'android:protectionLevel="normal"')):
            with self.assertRaises(SystemExit):
                self.manifest(xml, v.WORKER)

    def test_host_missing_worker_permission_rejected(self):
        with self.assertRaises(SystemExit):
            self.manifest(HOST_XML.replace(v.PERMISSION, "wrong.permission"), v.HOST)

    def test_exact_signer_and_modern_signature(self):
        self.signer(SIGNATURE)

    def test_public_test_key_wrong_cert_extra_signer_rejected(self):
        for sig in (SIGNATURE.replace(KEY, FORBIDDEN),
                    SIGNATURE.replace(PIN, "d" * 64),
                    SIGNATURE + f"Signer #2 certificate SHA-256 digest: {PIN}\n",
                    SIGNATURE.replace("): true", "): false")):
            with self.assertRaises(SystemExit):
                self.signer(sig)

    def test_abi_and_public_pin(self):
        with tempfile.TemporaryDirectory(dir=pathlib.Path(__file__).parent) as d:
            apk = pathlib.Path(d) / "fixture.apk"
            def fixture(abi, pin, mixed=False):
                with zipfile.ZipFile(apk, "w") as z:
                    z.writestr(f"lib/{abi}/libpython3.12.so", b"fixture")
                    z.writestr("classes.dex", pin.encode())
                    if mixed:
                        z.writestr("lib/x86_64/libpython3.12.so", b"fixture")
            fixture("arm64-v8a", PIN)
            v.abi_and_pin(apk, PIN, True)
            for abi, pin, mixed in (("x86_64", PIN, False),
                                    ("arm64-v8a", KEY, False),
                                    ("arm64-v8a", PIN, True)):
                fixture(abi, pin, mixed)
                with self.assertRaises(SystemExit):
                    v.abi_and_pin(apk, PIN, True)

if __name__ == "__main__":
    unittest.main()
