# 做内存快照前先跑一次：把常用的标准库加载好，以后启动时直接就有。
# 快照不能超过 30 MB（一开始就有的内存），所以 openpyxl、pypdf 不放进来，它们用编译好的文件加快。
import importlib, sys

for name in ("json", "re", "csv", "io", "os", "math", "random", "statistics", "datetime", "calendar", "time", "decimal", "fractions",
             "collections", "itertools", "functools", "operator", "string", "textwrap", "difflib", "unicodedata", "hashlib", "hmac", "secrets", "base64",
             "binascii", "struct", "array", "bisect", "heapq", "copy", "enum", "dataclasses", "typing", "abc", "contextlib", "traceback", "runpy",
             "pathlib", "glob", "fnmatch", "shutil", "tempfile", "zipfile", "gzip", "html", "html.parser", "urllib.parse", "xml.etree.ElementTree",
             "colorsys", "uuid", "pprint", "threading", "queue", "concurrent.futures", "logging", "argparse", "configparser", "locale", "platform",
             "inspect", "ast", "tokenize", "unittest", "sqlite3"):
    try:
        importlib.import_module(name)
    except Exception as e:  # 少一个库不影响其他的
        print("没有加载", name, e)

import gc
gc.collect()
