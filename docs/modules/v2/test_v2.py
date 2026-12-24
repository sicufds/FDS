import json
import unittest
from check_v2 import check, example


class FormatTest(unittest.TestCase):
    def bad(self, manifest):
        with self.assertRaises(ValueError):
            check(json.dumps(manifest).encode())

    def test_examples(self):
        for kind in ("script", "content"):
            self.assertEqual(example(kind)["kind"], kind)

    def test_parser(self):
        raw = json.dumps(example("content")).encode()
        for bad in (b'{"hostApi":2,' + raw[1:], raw + b' ' * 65536,
                    raw.replace(b'"hostApi": 2', b'"hostApi": 2.0'), raw + b'{}'):
            with self.assertRaises(ValueError):
                check(bad)

    def test_content(self):
        m = example("content")
        for patch in ({"entry": "src/main.py"}, {"capabilities": ["input.read"]},
                      {"toolRequests": example("script")["toolRequests"]},
                      {"runtime": "python-worker-v1"}, {"hostApi": 1}, {"url": "x"},
                      {"display": dict(m["display"], title="a\u202eb")}):
            self.bad(dict(m, **patch))
        del m["keyId"]
        self.bad(m)

    def test_files(self):
        m = example("content")
        f = m["files"][0]
        for path in ("../a.txt", "src/a.py", "/reference/a.txt", "reference/a.txt\n"):
            self.bad(dict(m, files=[dict(f, path=path)]))
        self.bad(dict(m, files=[f, f]))
        self.bad(dict(m, files=[dict(f, path=f"reference/a{i}.txt", role="reference",
                                     bytes=1048576) for i in range(9)]))

    def test_script(self):
        m = example("script")
        self.bad(dict(m, entry="src/absent.py"))
        for tool, scope in (("*", "single-expression"), ("calc.eval", "*"),
                            ("file.write", "single-expression")):
            self.bad(dict(m, toolRequests=[dict(toolId=tool, scope=scope)]))


if __name__ == "__main__":
    unittest.main()
