#!/usr/bin/env python3
"""取固定版本的 Pyodide（CPython 的 WebAssembly 版），改成能在 androidx.javascriptengine 里跑的样子。

那里只有 JavaScript 和 WebAssembly：没有网页、没有文件、没有网络，也没有 import。
用法：prepare.py <输出文件夹> [已经下载好的 tgz]
"""
import hashlib, io, pathlib, re, shutil, sys, tarfile, urllib.request

VERSION = "314.0.8"
SHA256 = "9a52704e0ae5b07aaacb8e4fed9f1658e8024694a078695ea45ac79dee4cefcb"
URL = f"https://registry.npmjs.org/pyodide/-/pyodide-{VERSION}.tgz"


def once(text, old, new):
    if text.count(old) != 1:
        raise SystemExit(f"Pyodide 换了写法，要重新核对：{old[:60]}（出现 {text.count(old)} 次）")
    return text.replace(old, new)


def main():
    out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
    raw = pathlib.Path(sys.argv[2]).read_bytes() if len(sys.argv) > 2 else urllib.request.urlopen(URL, timeout=120).read()
    if hashlib.sha256(raw).hexdigest() != SHA256:
        raise SystemExit("下载的 Pyodide 和记录的校验值不同")
    with tarfile.open(fileobj=io.BytesIO(raw)) as tar:
        get = lambda n: tar.extractfile("package/" + n).read()
        asm, api, wasm, lib = (get(n) for n in ("pyodide.asm.mjs", "pyodide.mjs", "pyodide.asm.wasm", "python_stdlib.zip"))
    asm = asm.decode(); api = api.decode()
    asm = asm.replace("import.meta.url", '"file:///x/pyodide.asm.mjs"')
    asm = once(asm, 'await import("node:module")', "{}")
    # 命令行环境里取随机数要靠系统命令，这里换成我们给的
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
    here = pathlib.Path(__file__).parent
    for name in ("extras.js", "boot.js"):
        shutil.copy(here / name, out / name)
    print("已准备 Pyodide", VERSION, {p.name: p.stat().st_size for p in sorted(out.iterdir())})


main()
