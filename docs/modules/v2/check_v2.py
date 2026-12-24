"""Offline developer format checks. No signatures, downloads, imports or installation."""
from pathlib import Path
import json
import hashlib
import sys
import unicodedata
from jsonschema import Draft202012Validator

base = Path(__file__).resolve().parent
schema = json.loads((base / "module.schema.json").read_text("utf8"))
Draft202012Validator.check_schema(schema)
validator = Draft202012Validator(schema)


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def unique(pairs):
    require(len(pairs) == len(dict(pairs)), "duplicate key")
    return dict(pairs)


def reject(_):
    raise ValueError("plain integers only")


def check(raw):
    require(0 < len(raw) <= 65536, "manifest size")
    try:
        m = json.loads(raw.decode("utf8"), object_pairs_hook=unique, parse_float=reject, parse_constant=reject)
    except RecursionError as exc:
        raise ValueError("excess nesting") from exc
    err = next(validator.iter_errors(m), None)
    if err:
        raise ValueError("schema mismatch at " + err.json_path)
    for s in [m["id"], m["keyId"], *m["display"].values(),
              *(f[k] for f in m["files"] for k in ("path", "sha256"))]:
        require(s.strip() and not any(unicodedata.category(x) in ("Cc","Cf","Cs","Zl","Zp") for x in s),
                "unsafe text")
    files = {f["path"]: f for f in m["files"]}
    require(len(files) == len(m["files"]), "duplicate path")
    require(sum(f["bytes"] for f in files.values()) <= 8 * 1024**2, "package size")
    if m["kind"] == "script":
        require(m["entry"] in files, "entry missing")
    return m


def example(kind):
    root = base / kind
    with (root / "module.json").open("rb") as stream:
        m = check(stream.read(65537))
    for f in m["files"]:
        path = root / f["path"]
        require(not path.is_symlink() and not path.parent.is_symlink(), "link")
        with path.open("rb") as stream:
            data = stream.read(f["bytes"] + 1)
        require(len(data) == f["bytes"] and hashlib.sha256(data).hexdigest() == f["sha256"], "payload")
        require(not data.startswith(b"\xef\xbb\xbf") and "\x00" not in data.decode("utf8"), "text")
    return m


if __name__ == "__main__":
    for kind in ("content", "script"):
        print(example(kind)["id"], "example format + bytes OK, unsigned")
    for arg in sys.argv[1:]:
        with Path(arg).open("rb") as stream:
            print(check(stream.read(65537))["id"], "manifest format only, unsigned")
