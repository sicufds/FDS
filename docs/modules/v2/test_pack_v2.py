"""pack_v2 自测（只用标准库）。python3 test_pack_v2.py"""
import base64, hashlib, json, sys, tempfile, unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import pack_v2 as P

# 一个合法的 P-256 公钥（来自 RelayV3Test 的交叉样例）
SPKI_B64U = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUKSzWfG_ffNQ4w79Z9JsUEsXalVem8aR_YG6189lZc7GUuiQ3Hw2aOuI6Xgs8uZ-cHfY91_1ZwM6oNf3J_cfnQ"
DER = base64.urlsafe_b64decode(SPKI_B64U + "==")
PEM = "-----BEGIN PUBLIC KEY-----\n" + base64.b64encode(DER).decode() + "\n-----END PUBLIC KEY-----\n"
BASE = {"schemaVersion": 2, "hostApi": 2, "id": "fds.alice.notes", "versionCode": 1, "kind": "content",
        "runtime": "none", "keyId": "draft", "display": {"title": "t", "summary": "s"}, "files": [],
        "capabilities": [], "toolRequests": []}


def make(files):
    d = Path(tempfile.mkdtemp())
    (d / "module.json").write_text(json.dumps(BASE), "utf-8")
    for k, v in files.items():
        p = d / k; p.parent.mkdir(parents=True, exist_ok=True); p.write_bytes(v)
    return d


class PackTest(unittest.TestCase):
    def test_key(self):
        kid, fp = P.key_info(P.read_pubkey(PEM))
        self.assertEqual(fp, hashlib.sha256(DER).hexdigest()); self.assertEqual(kid, fp[:48])
        self.assertEqual(P.read_pubkey(base64.b64encode(DER).decode()), DER)
        with self.assertRaises(P.PackError): P.read_pubkey("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----")
        with self.assertRaises(P.PackError): P.read_pubkey(base64.b64encode(DER[:-1]).decode())

    def test_pack_and_sign_input(self):
        d = make({"reference/units.txt": "1 小时 = 60 分钟\n".encode(), "example/a.txt": b"q\na\n"})
        with tempfile.TemporaryDirectory() as tmp:
            pub = Path(tmp) / "pub.pem"
            pub.write_text(PEM, "ascii")
            P.main([str(d), "--version", "3", "--pubkey", str(pub)])
        raw = (d / "module.json").read_bytes()
        m = json.loads(raw)
        self.assertEqual(m["versionCode"], 3)
        self.assertEqual([f["path"] for f in m["files"]], ["example/a.txt", "reference/units.txt"])
        self.assertEqual(m["files"][1]["sha256"], hashlib.sha256("1 小时 = 60 分钟\n".encode()).hexdigest())
        self.assertEqual((d / "sign-input.bin").read_bytes(), b"FDS-MODULE-V2\x00" + raw)

    def test_draft(self):
        d = make({"prompt/p.txt": b"x"})
        P.main([str(d)])
        self.assertEqual(json.loads((d / "module.json").read_bytes())["keyId"], "unsigned-draft")
        self.assertFalse((d / "sign-input.bin").exists())
        (d / "sign-input.bin").write_bytes(b"old")
        with self.assertRaises(P.PackError):
            P.main([str(d)])

    def test_key_point_and_encoding(self):
        body = base64.b64encode(DER).decode()
        for bad in (base64.b64encode(DER[:27] + bytes(64)).decode(), body[:-3] + "R==",
                    PEM.replace(body, body + " "), PEM * 2, " " * 1024 + body):
            with self.assertRaises(P.PackError):
                P.read_pubkey(bad)

    def test_no_dependency_checks(self):
        d = make({"prompt/p.txt": b"x"})
        for change in ({"id": "fds.official.a"}, {"other": True}, {"versionCode": True},
                       {"capabilities": ["input.read"]}, {"toolRequests": [{}]},
                       {"display": {"title": "a\u202eb", "summary": "b"}}):
            with self.assertRaises(P.PackError):
                P.build(d, dict(BASE, **change), None)
        mf = d / "module.json"
        mf.write_bytes(b'{"kind":"script",' + mf.read_bytes()[1:])
        with self.assertRaises(P.PackError):
            P.main([str(d)])

    def test_output_links(self):
        for name in ("module.json", "sign-input.bin", "module.sig"):
            d = make({"prompt/p.txt": b"x"})
            path = d / name
            if path.exists():
                path.unlink()
            path.symlink_to(d / "prompt/p.txt")
            with self.assertRaises(P.PackError):
                P.scan(d)
            self.assertEqual((d / "prompt/p.txt").read_bytes(), b"x")

    def test_phone_namespace(self):
        d = make({"prompt/p.txt": b"x"})
        kid, fp = P.key_info(DER)
        prefix = "fds.local.k" + fp[:32]
        P.build(d, dict(BASE, id=prefix + ".notes"), kid)
        for name in ("fds.local", "fds.local.foo", prefix, prefix + ".a.b",
                     "fds.local.k" + "0" * 32 + ".notes"):
            with self.assertRaises(P.PackError):
                P.build(d, dict(BASE, id=name), kid)

    def test_keyid_filled(self):
        d = make({"prompt/p.txt": b"x"})
        _, raw = P.build(d, BASE, P.key_info(DER)[0])
        self.assertEqual(json.loads(raw)["keyId"], hashlib.sha256(DER).hexdigest()[:48])

    def test_rejects(self):
        for bad in ({"other.txt": b"x"}, {"reference/Bad.txt": b"x"}, {"reference/a.txt": b"\xef\xbb\xbfx"},
                    {"reference/a.txt": b"\xff"}, {"reference/a.txt": b""}, {"src/main.py": b"print(1)"},
                    {"reference/sub/a.txt": b"x"}):
            with self.assertRaises(P.PackError, msg=str(bad)):
                P.build(make(bad), BASE, None)


if __name__ == "__main__":
    unittest.main()
