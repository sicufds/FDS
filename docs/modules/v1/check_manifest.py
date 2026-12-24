"""Offline v1 format check only. Requires jsonschema >= 4.18. No files are installed."""
import hashlib
import json
from pathlib import Path
import re
import sys

from jsonschema import Draft202012Validator

BASE = Path(__file__).resolve().parent
SCHEMA = json.loads((BASE / "module.schema.json").read_text(encoding="utf-8"))
Draft202012Validator.check_schema(SCHEMA)
VALIDATOR = Draft202012Validator(SCHEMA)


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON key")
        result[key] = value
    return result


def reject_float(_):
    raise ValueError("plain integer required")


def check(raw):
    require(len(raw) <= 65536, "manifest exceeds 64 KiB")
    obj = json.loads(raw.decode("utf-8"), object_pairs_hook=unique,
                     parse_float=reject_float, parse_constant=reject_float)
    failure = next(VALIDATOR.iter_errors(obj), None)
    if failure:
        raise ValueError("schema mismatch at " + failure.json_path)
    for value in (obj["id"], obj["keyId"]):
        require(value.isascii() and value.isprintable(), "invalid identifier")
    paths = set()
    for item in obj["files"]:
        path = item["path"]
        require(path.isascii() and path.isprintable(), "unsafe path")
        require(path not in paths, "duplicate path")
        paths.add(path)
        require(path.endswith("." + item["format"]), "extension mismatch")
        require(re.fullmatch("[0-9a-f]{64}", item["sha256"]), "invalid digest")
    if obj["kind"] == "script":
        require(obj["entry"] in paths, "entry not listed")
    cap = 8 if obj["kind"] == "script" else 512
    require(sum(item["bytes"] for item in obj["files"]) <= cap * 1024 * 1024, "over budget")
    return obj


def check_file(path):
    with path.open("rb") as stream:
        raw = stream.read(65537)
    obj = check(raw)
    print(obj["id"], obj["versionCode"], hashlib.sha256(raw).hexdigest(),
          "FORMAT ONLY - signature and payload not verified")


if __name__ == "__main__":
    for item in (list(map(Path, sys.argv[1:])) or [BASE / "resource.example.json", BASE / "script.example.json"]):
        check_file(item)
