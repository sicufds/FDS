"""FDS 模块 v2 离线打包工具（只用 Python 标准库，不碰私钥，不联网）。

用法：
  python3 pack_v2.py 模块文件夹 [--pubkey 公钥.pem] [--version N]

做的事：
  1. 扫描 reference/ example/ prompt/ src/ 下的文件，自动填 files 的 bytes 和 sha256；
     有别的文件、链接、BOM、非 UTF-8、超限都会报错。
  2. 给了公钥就算 keyId（SPKI SHA-256 前 48 位）和完整指纹；没给只生成草稿。
  3. 写出 module.json（冻结的字节），给了公钥才生成 sign-input.bin（= "FDS-MODULE-V2" + 0x00 + module.json）。
     用你自己的私钥对 sign-input.bin 做一次 SHA256withECDSA，得到 module.sig（DER）。
     签完不要再改 module.json。
"""
import argparse
import base64
import hashlib
import json
import re
import sys
import os
import tempfile
import unicodedata
from pathlib import Path

ROLES = {"reference": "reference", "example": "example", "prompt": "prompt", "src": "python"}
NAME = {"reference": r"[a-z][a-z0-9_-]{0,62}\.txt", "example": r"[a-z][a-z0-9_-]{0,62}\.txt",
        "prompt": r"[a-z][a-z0-9_-]{0,62}\.txt", "src": r"[a-z][a-z0-9_]{0,62}\.py"}
P256_SPKI_PREFIX = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")
MAX_FILE, MAX_TOTAL, MAX_FILES = 1024 * 1024, 8 * 1024 * 1024, 64
SIGN_PREFIX = b"FDS-MODULE-V2\x00"


class PackError(ValueError):
    pass


def need(ok, msg):
    if not ok:
        raise PackError(msg)


def read_pubkey(text):
    """接受单个 PUBLIC KEY PEM 或单行标准 Base64。返回 SPKI DER。"""
    need(len(text) <= 1024, "公钥过长")
    lines = text.strip(" \t\r\n").replace("\r\n", "\n").split("\n")
    if len(lines) > 1:
        need(lines[0] == "-----BEGIN PUBLIC KEY-----" and lines[-1] == "-----END PUBLIC KEY-----"
             and all(lines[1:-1]), "只接受一个 PUBLIC KEY PEM")
        lines = lines[1:-1]
    t = "".join(lines)
    need(re.fullmatch(r"[A-Za-z0-9+/]{122}==", t), "需要 P-256 SPKI 公钥，请勿传入私钥")
    der = base64.b64decode(t, validate=True)
    need(base64.b64encode(der).decode() == t and der.startswith(P256_SPKI_PREFIX + b"\x04"),
         "只接受规范编码的 P-256 未压缩公钥")
    x, y = int.from_bytes(der[27:59], "big"), int.from_bytes(der[59:], "big")
    p = 2**256 - 2**224 + 2**192 + 2**96 - 1
    b = 0x5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b
    need(x < p and y < p and (y*y - x**3 + 3*x - b) % p == 0, "无效的 P-256 公钥点")
    return der


def key_info(der):
    fp = hashlib.sha256(der).hexdigest()
    return fp[:48], fp


def regular(path):
    need(not path.is_symlink() and path.is_file() and path.stat().st_nlink == 1,
         "只允许独立普通文件 " + str(path))


def read_bytes(path, maximum):
    regular(path)
    with path.open("rb") as stream:
        data = stream.read(maximum + 1)
    need(len(data) <= maximum, "文件过大 " + str(path))
    return data


def write_output(path, data):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        tmp = Path(out.name)
        try:
            out.write(data)
            out.close()
            os.replace(tmp, path)
        finally:
            if tmp.exists():
                tmp.unlink()


def entries(root):
    need(root.is_dir() and not root.is_symlink(), "请选择真实目录")
    for p in root.iterdir():
        if p.name in ("module.json", "sign-input.bin", "module.sig"):
            regular(p)
            continue
        need(p.name in ROLES and not p.is_symlink() and p.is_dir(), "多余或无效目录项 " + p.name)
        yield from p.iterdir()


def scan(root):
    files, total = [], 0
    for p in entries(root):
        need(len(files) < MAX_FILES, "文件超过 64 个")
        rel = p.relative_to(root).as_posix()
        parts = p.relative_to(root).parts
        need(len(parts) == 2 and parts[0] in ROLES, "不认识的文件（只能放在 reference/ example/ prompt/ src/ 里）：" + rel)
        need(re.fullmatch(NAME[parts[0]], parts[1]) is not None, "文件名不合规则：" + rel)
        data = read_bytes(p, min(MAX_FILE, MAX_TOTAL - total))
        need(0 < len(data) <= MAX_FILE, "文件为空或超过 1 MB：" + rel)
        need(not data.startswith(b"\xef\xbb\xbf"), "不要 BOM：" + rel)
        try:
            s = data.decode("utf-8")
        except UnicodeDecodeError:
            raise PackError("不是 UTF-8 文本：" + rel)
        need("\x00" not in s, "含空字符：" + rel)
        total += len(data)
        files.append({"path": rel, "role": ROLES[parts[0]], "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()})
    need(files, "没有任何文件")
    need(len(files) <= MAX_FILES, "文件超过 64 个")
    need(total <= MAX_TOTAL, "合计超过 8 MB")
    return sorted(files, key=lambda f: f["path"])


def unique(pairs):
    need(len(dict(pairs)) == len(pairs), "清单有重复字段")
    return dict(pairs)


def reject_number(_):
    raise PackError("清单只允许整数")


def validate(m):
    # files are rebuilt exclusively by scan(). Mirror the remaining v2 schema offline.
    fields = {"schemaVersion", "hostApi", "id", "versionCode", "kind", "runtime",
              "keyId", "display", "files", "capabilities", "toolRequests"}
    script = m.get("kind") == "script"
    if script:
        fields.add("entry")
    need(set(m) == fields and m["schemaVersion"] == m["hostApi"] == 2, "清单字段或版本错误")
    name = m["id"]
    need(isinstance(name, str) and len(name) <= 64
         and re.fullmatch(r"fds[.][a-z][a-z0-9-]*([.][a-z][a-z0-9-]*)*", name)
         and name != "fds.official" and not name.startswith("fds.official."), "第三方模块 ID 无效")
    if name == "fds.local" or name.startswith("fds.local."):
        match = re.fullmatch(r"fds[.]local[.]k([0-9a-f]{32})[.][a-z][a-z0-9-]{0,19}", name)
        need(match and (m["keyId"] == "unsigned-draft" or m["keyId"][:32] == match[1]),
             "本机模块 ID 必须绑定签名公钥")
    need(type(m["versionCode"]) is int and 1 <= m["versionCode"] <= 2147483647, "版本号错误")
    d = m["display"]
    need(isinstance(d, dict) and set(d) == {"title", "summary"}, "展示字段错误")
    for value, size in ((d["title"], 48), (d["summary"], 240)):
        need(isinstance(value, str) and value.strip() and len(value) <= size and
             all(unicodedata.category(c) not in ("Cc", "Cf", "Cs", "Zl", "Zp") for c in value),
             "标题或摘要无效")
    if script:
        need(m["runtime"] == "python-worker-v1" and
             m["entry"] in [f["path"] for f in m["files"] if f["role"] == "python"], "脚本入口错误")
        caps = m["capabilities"]
        need(isinstance(caps, list) and all(c in ("input.read", "output.propose") for c in caps)
             and len(caps) == len(set(caps)), "脚本能力错误")
        need(m["toolRequests"] in ([], [{"toolId": "calc.eval", "scope": "single-expression"}]),
             "工具申请错误")
    else:
        need(m["kind"] == "content" and m["runtime"] == "none"
             and m["capabilities"] == m["toolRequests"] == [], "资料包不能执行或申请权限")


def build(root, base, key_id, version=None):
    m = dict(base)
    m["files"] = scan(root)
    if version is not None:
        m["versionCode"] = int(version)
    m["keyId"] = key_id or "unsigned-draft"
    need(re.fullmatch("[a-z0-9-]{1,48}", m["keyId"]), "keyId 格式错误")
    validate(m)
    is_script = any(f["role"] == "python" for f in m["files"])
    need(is_script == (m.get("kind") == "script"), "有 src/*.py 就必须是 script 模块，反之亦然")
    if is_script:
        need(m.get("entry") in {f["path"] for f in m["files"]}, "entry 指向的脚本不存在")
    raw = (json.dumps(m, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    need(len(raw) <= 65536, "清单超过 64 KB")
    return m, raw


def main(argv=None):
    ap = argparse.ArgumentParser(description="FDS 模块 v2 离线打包")
    ap.add_argument("folder")
    ap.add_argument("--pubkey")
    ap.add_argument("--version", type=int)
    a = ap.parse_args(argv)
    root = Path(a.folder)
    mf = root / "module.json"
    need(not root.is_symlink() and root.is_dir(), "请选择真实目录")
    target = root / "sign-input.bin"
    need(not (root / "module.sig").exists(), "请先另存旧签名并移出模块目录")
    need(a.pubkey or not target.exists(), "生成草稿前请先移走旧签名输入")
    base = json.loads(read_bytes(mf, 65536).decode("utf-8"), object_pairs_hook=unique,
                      parse_float=reject_number, parse_constant=reject_number)
    need(isinstance(base, dict), "清单必须是对象")
    key_id = fp = None
    if a.pubkey:
        key_id, fp = key_info(read_pubkey(read_bytes(Path(a.pubkey), 1024).decode("ascii")))
        need(base.get("kind") == "content", "第三方脚本包仅支持无公钥草稿")
    m, raw = build(root, base, key_id, a.version)
    checked = "标准库检查通过"
    try:
        import jsonschema
    except ModuleNotFoundError as e:
        if e.name != "jsonschema":
            raise
    else:
        import check_v2
        check_v2.check(raw)
        checked = "格式检查通过"
    if target.exists():
        target.unlink()
    write_output(mf, raw)
    if fp:
        write_output(target, SIGN_PREFIX + raw)
    print(m["id"], "v" + str(m["versionCode"]), len(m["files"]), "个文件，" + checked)
    if fp:
        print("keyId:", key_id)
        print("完整指纹（公布给用户核对）：", " ".join(fp[i:i + 4] for i in range(0, 64, 4)))
        print("下一步：用你的私钥对 sign-input.bin 签名（SHA256withECDSA，DER），存为 module.sig")
    else:
        print("没给公钥：这只是草稿，keyId 为 unsigned-draft，不能签名发布")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError, RecursionError) as e:
        print("不行：" + str(e), file=sys.stderr)
        sys.exit(1)
