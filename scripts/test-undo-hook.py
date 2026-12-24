"""Run from any directory with python3. Audit hooks last for the process."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

cases = [
    ("open('a').read()", {}, True),
    ("open('a','w').write('x');open('a','a').write('y')", {"a":"old"}, True),
    ("open('a','r+b').write(b'x')", {"a":"old"}, True),
    ("open('b','ab').close()", {"b":"target"}, True),
    ("os.close(os.open('a',os.O_TRUNC|os.O_WRONLY))", {"a":"old"}, True),
    ("os.truncate('a', 1)", {"a":"old"}, True),
    ("os.unlink(b'a')", {"a":"old"}, True),
    ("os.rename('a','新文件')", {"a":"old","新文件":None}, True),
    ("os.replace('a','b')", {"a":"old","b":"target"}, True),
    ("open('new','x').close();os.remove('new')", {"new":None}, True),
    ("os.replace('a','blocked')", {"a":"old","blocked":"stay"}, False),
    ("open('blocked','w')", {"blocked":"stay"}, False),
    ("os.remove('blocked')", {"blocked":"stay"}, False),
    ("os.rename('a','../outside')", {}, False),
    ("os.open('a',os.O_TRUNC|os.O_WRONLY,dir_fd=os.open('.',os.O_RDONLY))", {}, False),
    ("os.unlink('a',dir_fd=os.open('.',os.O_RDONLY))", {}, False),
    ("os.link('a','hard')", {}, False),
    ("open('Download/bad','w')", {}, False),
    ("open('a','w').close()", None, True),
    ("os.link('a','hard')", None, False),
    ("os.symlink('a','sym')", None, False),
    ("os.listdir('..')", None, False),
    ("os.unlink('a',dir_fd=os.open('.',os.O_RDONLY))", None, False),
    ("os.open('a',os.O_TRUNC|os.O_WRONLY,dir_fd=os.open('.',os.O_RDONLY))", None, False),
    ("print('x'*20000)", None, True),
]

if len(sys.argv) == 1:
    for i in range(len(cases)):
        with tempfile.TemporaryDirectory() as ws:
            subprocess.run([sys.executable, "-B", __file__, str(i), ws], check=True)
    print(len(cases), "sandbox cases passed")
    sys.exit()

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "shared/python"))
import fds_sandbox

src, expected, ok = cases[int(sys.argv[1])]
root = Path(sys.argv[2])
for name, data in {"a":"old", "b":"target", "blocked":"stay", "main.py":"import os\n"+src}.items():
    (root/name).write_text(data)
seen = {}

class Bridge:
    def beforeWrite(self, path):
        f = root/path
        seen.setdefault(path, f.read_text() if f.exists() else None)
        return path != "blocked"

result = json.loads(fds_sandbox.run(str(root), "main.py", None, Bridge() if expected is not None else None))
assert result["ok"] == ok and seen == (expected or {}), (src, result, seen)
if not ok:
    assert "PermissionError" in result["error"], result
    assert (root/"a").read_text() == "old" and (root/"blocked").read_text() == "stay"

if src.startswith("print("):
    assert 4000 < len(result["output"]) < 4100
