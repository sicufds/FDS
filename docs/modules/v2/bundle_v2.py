"""Finish an FDS v2 signed text extension. Requires cryptography and pack_v2.py."""
import argparse
import hashlib
import io
import json
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.exceptions import InvalidSignature

from pack_v2 import (read_bytes, read_pubkey, key_info, need, unique, validate,
                     scan, SIGN_PREFIX, MAX_FILE)


def package(root, public_key, output):
    need(output.suffix == ".fdsmod", "输出文件名需以 .fdsmod 结尾")
    need(root.resolve() not in output.resolve().parents, "请保存到模块目录之外")
    raw = read_bytes(root / "module.json", 65536)
    sig = read_bytes(root / "module.sig", 72)
    der = read_pubkey(read_bytes(public_key, 1024).decode("ascii"))
    key_id, fingerprint = key_info(der)
    key = serialization.load_der_public_key(der)
    need(isinstance(key, ec.EllipticCurvePublicKey) and isinstance(key.curve, ec.SECP256R1), "需要 P-256 公钥")
    key.verify(sig, SIGN_PREFIX + raw, ec.ECDSA(hashes.SHA256()))
    obj = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    need(isinstance(obj, dict) and obj.get("kind") == "content" and obj.get("keyId") == key_id, "仅接受匹配签名的资料模块")
    validate(obj)
    actual = scan(root)
    need(sorted(obj["files"], key=lambda f: f["path"]) == sorted(actual, key=lambda f: f["path"]), "签名后文件清单发生变化")
    buf = io.BytesIO()
    with ZipFile(buf, "w", ZIP_DEFLATED) as z:
        z.writestr("module.json", raw)
        z.writestr("module.sig", sig)
        for f in obj["files"]:
            data = read_bytes(root / f["path"], MAX_FILE)
            need(len(data) == f["bytes"] and hashlib.sha256(data).hexdigest() == f["sha256"], "正文发生变化")
            z.writestr(f["path"], data)
    data = buf.getvalue()
    need(len(data) <= 9 * 1024 * 1024, "压缩包超过 9 MiB")
    with output.open("xb") as out:
        out.write(data)
    print(obj["id"], "v" + str(obj["versionCode"]), "公钥指纹", fingerprint)
    print("SHA-256", hashlib.sha256(data).hexdigest(), output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("folder", "public_key", "output"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    try:
        package(args.folder, args.public_key, args.output)
    except InvalidSignature:
        parser.error("签名无效")
    except (ValueError, KeyError, TypeError, OSError) as exc:
        parser.error(str(exc))
