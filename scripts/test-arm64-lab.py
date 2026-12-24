import runpy
import unittest
from pathlib import Path

lab = runpy.run_path(str(Path(__file__).with_name("check-arm64-lab.py")))
host, worker = lab["HOST"], lab["WORKER"]
pair = {host: "a" * 64, worker: "b" * 64}


class Snapshot(unittest.TestCase):
    def run_check(self, expected, installed, uid=10101, sdk="35", extra="", sentinel=True):
        def shell(*cmd):
            if cmd[0] == "getprop":
                return sdk if cmd[1].endswith("sdk") else "arm64-v8a"
            if cmd[0] == "am":
                return "0"
            if cmd[1] == "list":
                rows = ["package:android uid:1000"] if sentinel else []
                for p in installed:
                    rows.append(f"package:{p} uid:{10100 if p == host else uid}")
                return "\n".join(rows)
            if cmd[0] == "pm":
                return "package:/data/app/" + cmd[-1] + "/base.apk" + extra
            return installed[cmd[1].split("/")[-2]] + "  base.apk"
        lab["inspect"](shell, expected)

    def test_clean(self):
        self.run_check({}, {})

    def test_host_only(self):
        self.run_check({host: pair[host]}, {host: pair[host]})

    def test_pair(self):
        self.run_check(pair, pair)

    def test_refusals(self):
        for expected, installed, opts in [
            ({}, pair, {}), (pair, {}, {}), (pair, {**pair, worker: "c"*64}, {}),
            (pair, pair, dict(uid=10100)), (pair, pair, dict(sdk="28")),
            (pair, pair, dict(extra="\npackage:/split.apk")), ({}, {}, dict(sentinel=False)),
        ]:
            with self.subTest(opts=opts, installed=installed), self.assertRaises(ValueError):
                self.run_check(expected, installed, **opts)


if __name__ == "__main__":
    unittest.main()
