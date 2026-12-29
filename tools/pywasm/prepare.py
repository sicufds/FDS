#!/usr/bin/env python3
"""取固定版本的 Pyodide（CPython 的 WebAssembly 版）和几个常用库，改成能在 androidx.javascriptengine 里跑的样子。

那里只有 JavaScript 和 WebAssembly：没有网页、没有文件、没有网络，也没有 import。
用法：prepare.py <输出文件夹> <下载缓存文件夹>。版本和校验值都写死在这里，换版本时一起改。
"""
import hashlib, io, json, pathlib, re, shutil, sys, tarfile, time, urllib.request, zipfile

VERSION = "314.0.8"
PYODIDE = (f"https://registry.npmjs.org/pyodide/-/pyodide-{VERSION}.tgz", "9a52704e0ae5b07aaacb8e4fed9f1658e8024694a078695ea45ac79dee4cefcb")
PYPI = "https://files.pythonhosted.org/packages/"
LIBS = [
    (f"https://cdn.jsdelivr.net/pyodide/v{VERSION}/full/pillow-12.2.0-cp314-cp314-pyemscripten_2026_0_wasm32.whl", "e29838b7a756e4ee0f27a9cfa9a387ee0dfa2e9dd44be2dd595130b9f9d93ac3"),
    (PYPI + "py2.py3/o/openpyxl/openpyxl-3.1.5-py2.py3-none-any.whl", "5282c12b107bffeef825f4617dc029afaf41d0ea60823bbb665ef3079dc79de2"),
    (PYPI + "py3/e/et_xmlfile/et_xmlfile-2.0.0-py3-none-any.whl", "7a91720bc756843502c3b7504c77b8fe44217c85c537d85037f0f536151b2caa"),
    (PYPI + "py3/p/pypdf/pypdf-7.4.2-py3-none-any.whl", "50c057d2928b337757944aff50d9da4f72666381f9f94f3684f490f1380bd3f7"),
]

# 代码用到了才带进隔离环境的库，不拖慢别的任务。键是 import 时写的名字。
FULL = f"https://cdn.jsdelivr.net/pyodide/v{VERSION}/full/"; WASM = "-cp314-cp314-pyemscripten_2026_0_wasm32.whl"
ON_DEMAND = {
    "numpy": (FULL + "numpy-2.4.6" + WASM, "a292c1f5d7d8a2208cd5e94fc467604c131cabcd2fc14fed6eefde121e7fabdf"),
    "lz4": (FULL + "lz4-4.4.5" + WASM, "6790b0dd11370881e6ef5335b3e27ed5e128bb0ed151599d71bc1949acc8064d"),
    "msgpack": (FULL + "msgpack-1.1.2" + WASM, "6f33ca4ae9f5f2bff8759a8b21a7544f7a5a595ad3e848e179eb9f86458dbc22"),
    "google": (FULL + "protobuf-7.34.1" + WASM, "3611ac20c08a353638c642da2a0cac78a595829ca2c6c5438b57fae9e91ed61c"),
    "construct": (PYPI + "py3/c/construct/construct-2.10.70-py3-none-any.whl", "c80be81ef595a1a821ec69dc16099550ed22197615f4320b57cc9ce2a672cb30"),
}


def once(text, old, new):
    if text.count(old) != 1:
        raise SystemExit(f"Pyodide 换了写法，要重新核对：{old[:60]}（出现 {text.count(old)} 次）")
    return text.replace(old, new)


def fetch(cache, url, sha):
    kept = cache / url.rsplit("/", 1)[1]
    if not kept.is_file() or hashlib.sha256(kept.read_bytes()).hexdigest() != sha:
        for wait in (0, 3, 10):
            time.sleep(wait)
            try:
                raw = urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "fds-build"}), timeout=120).read()
                break
            except OSError as e:
                raw, why = None, e
        if raw is None:
            raise SystemExit(f"下载不了 {url}：{why}")
        if hashlib.sha256(raw).hexdigest() != sha:
            raise SystemExit(f"{kept.name} 和记录的校验值不同")
        kept.write_bytes(raw)
    return kept.read_bytes()


def fixed_zip(items):
    """内容一样，做出来的压缩包就一样。"""
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in sorted(items):
            z.writestr(zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0)), data, zipfile.ZIP_DEFLATED)
    return buf.getvalue()


def main():
    here = pathlib.Path(__file__).resolve().parent; repo = here.parents[1]
    out = pathlib.Path(sys.argv[1]); cache = pathlib.Path(sys.argv[2])
    shutil.rmtree(out, ignore_errors=True); out.mkdir(parents=True); cache.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(fetch(cache, *PYODIDE))) as tar:
        get = lambda n: tar.extractfile("package/" + n).read()
        asm, api, wasm, lib, lock = (get(n) for n in ("pyodide.asm.mjs", "pyodide.mjs", "pyodide.asm.wasm", "python_stdlib.zip", "pyodide-lock.json"))
    asm = asm.decode(); api = api.decode()
    asm = asm.replace("import.meta.url", '"file:///x/pyodide.asm.mjs"')
    asm = once(asm, 'await import("node:module")', "{}")
    # 命令行环境里取随机数要靠系统命令，这里换成宿主给的
    asm = once(asm, "if(ENVIRONMENT_IS_SHELL){return view=>{if(!os.system)", "if(ENVIRONMENT_IS_SHELL){return view=>{crypto.getRandomValues(view);return 0;if(!os.system)")
    asm = once(asm, "export default _createPyodideModule;", "globalThis._createPyodideModule=_createPyodideModule;")
    api = re.sub(r"\bimport\(", "__imp(", api.replace("import.meta.url", '"file:///x/pyodide.mjs"'))
    names = re.findall(r"export\s*\{([^}]*)\};?", api)
    if len(names) != 1:
        raise SystemExit("Pyodide 换了导出的写法")
    pairs = dict(reversed(p.split(" as ")) if " as " in p else (p, p) for p in names[0].split(","))
    api = re.sub(r"export\s*\{[^}]*\};?", "", api)
    api = re.sub(r"//# sourceMappingURL=.*", "", api)
    (out / "asm.js").write_text(asm, encoding="utf-8")
    (out / "api.js").write_text(f"(()=>{{{api}\n;globalThis.loadPyodide={pairs['loadPyodide'].strip()};}})();", encoding="utf-8")
    (out / "python.wasm").write_bytes(wasm); (out / "stdlib.zip").write_bytes(lib)
    for name in ("box.js", "warm.py", "quick.py"):
        shutil.copyfile(here / name, out / name)
    # 库的测试和说明用不上，不带
    def lib(url, sha):
        with zipfile.ZipFile(io.BytesIO(fetch(cache, url, sha))) as z:
            items = [(n, z.read(n)) for n in z.namelist() if not n.endswith("/") and not re.search(r"(^|/)tests?/|\.(pyi|pxd|h|c)$", n)]
        name = url.rsplit("/", 1)[1].split("-")[0].lower() + ".zip"; (out / name).write_bytes(fixed_zip(items)); return name
    libs = [lib(*x) for x in LIBS]; demand = {top: lib(*x) for top, x in ON_DEMAND.items()}
    ours = [repo / "shared/python/fds_sandbox.py", *sorted((repo / "app/src/main/python").glob("fds_*.py"))]
    libs.append("fds.zip"); (out / "fds.zip").write_bytes(fixed_zip([(p.name, p.read_bytes()) for p in ours]))
    # 内存快照跟着这个编号走：任何一个文件变了就重新做
    mark = hashlib.sha256(b"".join(p.name.encode() + p.read_bytes() for p in sorted(out.iterdir()))).hexdigest()[:16]
    (out / "box.json").write_text(json.dumps({"id": mark, "libs": libs, "demand": demand, "info": json.loads(lock)["info"]}, ensure_ascii=False))
    print("已准备 Python", json.loads(lock)["info"]["python"], mark, {p.name: p.stat().st_size for p in sorted(out.iterdir())})


main()
