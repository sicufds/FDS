#!/usr/bin/env python3
"""设备测试跑完以后核对结果：选中的每一条都要真的跑过并且通过。没跑、跳过、失败都不放行。

用法：device-test-results.py <测试源码目录> <结果目录> <选中的类或 类#方法，逗号隔开>
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET


def expected(src, chosen):
    want = set()
    for item in filter(None, (x.strip() for x in chosen.split(","))):
        cls, _, method = item.partition("#")
        if method:
            want.add((cls, method))
            continue
        f = pathlib.Path(src, *cls.split(".")).with_suffix(".kt")
        if not f.is_file():
            sys.exit(f"FAILED 没有这个测试类：{cls}")
        names = re.findall(r"@Test\b(?:\([^)]*\))?(?:\s*@\w+(?:\([^)]*\))?)*\s*fun\s+(\w+)", f.read_text(encoding="utf-8"))
        if not names:
            sys.exit(f"FAILED 这个类里没有测试：{cls}")
        want |= {(cls, n) for n in names}
    if not want:
        sys.exit("FAILED 没有选中任何测试")
    return want


def main(src, results, chosen):
    want, passed, bad = expected(src, chosen), set(), []
    for p in sorted(pathlib.Path(results).rglob("TEST-*.xml")):
        for c in ET.parse(p).iter("testcase"):
            key = (c.attrib.get("classname", ""), c.attrib["name"])
            wrong = [e for e in c if e.tag in ("failure", "error", "skipped")]
            for e in wrong:
                bad.append(f"{key[1]} {e.tag} " + " ".join((e.text or e.attrib.get("message", "")).split())[:1500])
            if not wrong:
                passed.add(key)
    ran = {b.split(" ", 1)[0] for b in bad}
    bad += [f"{n} 没有跑" for c, n in sorted(want - passed) if n not in ran]
    for b in bad:
        print("FAILED", b)
    print(f"passed {len(want & passed)}/{len(want)}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:4]))
