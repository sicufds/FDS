import json
import unittest

from check_manifest import BASE, check

RESOURCE = (BASE / "resource.example.json").read_bytes()
SCRIPT = (BASE / "script.example.json").read_bytes()


class ManifestTest(unittest.TestCase):
    def test_examples(self):
        for raw in (RESOURCE, SCRIPT):
            check(raw)

    def test_invalid_inputs(self):
        r, s = check(RESOURCE), check(SCRIPT)
        image, script = r["files"][0], s["files"][0]
        bad = [
            dict(r, entry="art/avatar.png"), dict(r, files=[script]),
            dict(r, capabilities=["input.read"]), dict(r, url="https://invalid.example"),
            dict(r, files=[image, image]), dict(r, versionCode=0), dict(r, hostApi=2),
            dict(r, files=[dict(image, format="wav")]),
            dict(r, files=[dict(image, path="../avatar.png")]),
            dict(r, files=[dict(image, path="art/avatar.png\n")]),
            dict(s, runtime="none"), dict(s, runtime="js-worker-v1"),
            dict(s, entry="src/absent.py"), dict(s, capabilities=["network"]),
            dict(s, files=[dict(script, bytes=8388609)]),
            dict(s, files=[dict(script, sha256="f"*63)]),
            dict(s, files=[dict(script, path="src/code.dex", format="dex")]),
        ]
        for raw in [json.dumps(obj).encode() for obj in bad] + [
            b'{"id":"other",' + SCRIPT[1:], SCRIPT.replace(b'"versionCode": 1', b'"versionCode": 1.0'),
            b' ' * 65537, b'\xff']:
            with self.subTest(raw=raw[:64]):
                with self.assertRaises(ValueError):
                    check(raw)


    def test_catalog_matches_exact_example_bytes(self):
        import hashlib
        from jsonschema import Draft202012Validator
        schema = json.loads((BASE / "catalog.schema.json").read_bytes())
        Draft202012Validator.check_schema(schema)
        catalog = json.loads((BASE / "catalog.example.json").read_bytes())
        Draft202012Validator(schema).validate(catalog)
        records = {record["id"]: record for record in catalog["modules"]}
        self.assertEqual(len(records), len(catalog["modules"]))
        self.assertEqual(len(records), 2)
        for raw in (RESOURCE, SCRIPT):
            obj = check(raw)
            row = records[obj["id"]]
            self.assertEqual(row["manifestSha256"], hashlib.sha256(raw).hexdigest())
            self.assertEqual(row["moduleKeyId"], obj["keyId"])
            self.assertEqual(row["kind"], obj["kind"])
            self.assertEqual(row["versionCode"], obj["versionCode"])
            self.assertNotIn(obj["keyId"], catalog["revokedKeyIds"])
            self.assertNotIn(row["manifestSha256"], catalog["blockedManifestSha256"])


if __name__ == "__main__":
    unittest.main()
