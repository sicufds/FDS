# FDS 的 Python 沙箱：在独立进程里运行工作区里的一个 .py 文件。
# 防护（纵深防御，不是绝对安全，所以每次运行仍要用户确认）：
#   不能联网；不能起子进程；不能用 ctypes；只能读写工作区，只能读 Python 自己的标准库。
import sys, os, io, json, traceback, runpy


def _java_name(name):
    return name == "java" or name.startswith("java.") or name == "com.chaquo" or name.startswith("com.chaquo.")


def _under(p, base):
    return p == base or p.startswith(base + os.sep)


_NET = ("socket.connect", "socket.bind", "socket.sendto", "socket.sendmsg", "socket.getaddrinfo",
        "socket.gethostbyname", "socket.gethostbyaddr", "socket.getnameinfo")
_WRITE = ("os.remove", "os.rmdir", "os.mkdir", "os.chmod", "os.chown", "os.truncate", "os.utime",
          "os.mkfifo", "os.mknod", "os.symlink", "os.link", "os.rename", "os.replace")


def _install_fds(bridge):
    """手机脚本模式：让脚本里能 import fds，用它遥控手机。每个函数都走 FDS 原有的屏幕工具，规则和确认一样。"""
    import types, time
    m = types.ModuleType("fds")

    class FdsError(Exception):
        pass

    def call(tool, **kw):
        kw = {k: v for k, v in kw.items() if v is not None}
        raw = str(bridge.call(tool, json.dumps(kw, ensure_ascii=False)))
        try:
            r = json.loads(raw)
        except Exception:
            raise FdsError("FDS 返回的内容读不懂")
        if not r.get("ok"):
            raise FdsError(str(r.get("message") or r.get("code") or "操作失败"))
        return r.get("data") or {}

    def say(text):
        bridge.call("__say", json.dumps({"text": str(text)[:120]}, ensure_ascii=False))

    def open_app(package, twin=False):
        return call("device.open_app", package=package, twin=bool(twin) or None)

    def read():
        return call("screen.read")

    def elements():
        return call("screen.elements")

    def tap(text=None, index=None, element=None):
        return call("screen.tap", text=text, index=index, element=element)

    def type_text(text):
        return call("screen.type_text", text=text)

    def scroll(direction="down"):
        return call("screen.scroll", direction=direction)

    def back():
        return call("screen.back")

    def wait_for(appears=None, gone=None, timeout=20):
        return call("screen.wait_for", appears=appears, gone=gone, timeout=min(int(timeout), 60))

    def find(query=None, ext=None, path=None):
        return call("fs.search", query=query, ext=ext, path=path)

    def list_dir(path="/"):
        return call("fs.list", path=path)

    def import_file(path, name=None):
        """把手机上的文件复制进工作区，返回工作区里的路径，如 files/报表.xlsx。"""
        return call("ws.import", path=path, name=name).get("ws_path")

    def export_file(name, to):
        """把工作区里处理好的文件存回手机，例如 export_file('files/结果.xlsx', 'Documents/结果.xlsx')。"""
        return call("ws.export", name=name, to=to)

    def swipe(x1, y1, x2, y2, duration_ms=400):
        return call("screen.swipe", x1=int(x1), y1=int(y1), x2=int(x2), y2=int(y2), duration_ms=int(duration_ms))

    def long_press(text=None, index=None, element=None, x=None, y=None):
        return call("screen.long_press", text=text, index=index, element=element, x=x, y=y)

    def ocr():
        """截图并识别屏幕文字（读不到文字的游戏、图片界面用它）。返回的每段文字有编号 n，可交给 tap_point(n=…)。"""
        return call("screen.read_image")

    def tap_point(n=None, x=None, y=None):
        return call("screen.tap_point", n=n, x=x, y=y)

    def clipboard_get():
        return call("clipboard.read")

    def clipboard_set(text):
        return call("clipboard.write", text=str(text)[:2000])

    def notifications():
        return call("notifications.read")

    def web_search(query):
        return call("web.search", query=query)

    def web_fetch(url):
        return call("web.fetch", url=url)

    def ask(question, options=None):
        """弹窗问用户一个问题，等用户回答（不确定、要拍板时用，别自己猜）。"""
        return call("user.ask", question=question, options=options)

    def sleep(seconds):
        time.sleep(min(float(seconds), 10.0))

    # ---- 命令：fds.file.ls(...) 就是 fds file ls ...，写法和权限都和命令一样 ----
    import re
    GLOBS = ("mv", "cp", "rm", "hash")
    TABLES = (("file", "ls"), ("file", "find"), ("app", "list"), ("screen", "read"), ("screen", "ocr"))

    def quote(s):
        return "'" + s.replace("'", "'\"'\"'") + "'"

    def word(v, glob=False):
        if isinstance(v, (tuple, list)) and len(v) == 2:
            return "%d,%d" % (int(v[0]), int(v[1]))
        if isinstance(v, int):
            return "#%d" % v
        s = os.fspath(v) if hasattr(v, "__fspath__") else str(v)
        return "".join(p if p[:1] in ("*", "?") else quote(p) for p in re.split(r"([*?]+)", s) if p) or "''" if glob else quote(s)

    def run(command):
        """执行一段 fds 命令，返回它的输出。没做成就抛 FdsError。"""
        return call("__fds", command=str(command)).get("text", "")

    def do(noun, verb, args, opts):
        w = ["fds", noun] + ([verb] if verb else [])
        w += [word(a, noun == "file" and verb in GLOBS) for a in args]
        for k, v in opts.items():
            k = k.replace("_", "-")
            if v is True:
                w.append("--" + k)
            elif v is not None and v is not False:
                w.append("--" + k + "=" + (str(v) if isinstance(v, int) else quote(str(v))))
        return " ".join(w)

    def cat(path, offset=None, page=None, find=None):
        if offset is not None or find is not None:
            return run(do("file", "cat", (path,), {"offset": offset, "page": page, "find": find}))
        text, at = [], None
        for _ in range(60):
            r = json.loads(run(do("file", "cat", (path,), {"json": True, "offset": at, "page": page})))
            text.append(r["text"])
            at = r.get("next")
            if at is None:
                return "".join(text)
        raise FdsError("文件太长，一次读不完。用 offset 分段读，或用 fds.import_file 拷进来再处理。")

    class Noun:
        def __init__(self, noun):
            self._noun = noun

        def __getattr__(self, verb):
            if verb.startswith("_"):
                raise AttributeError(verb)
            noun = self._noun
            if (noun, verb) == ("file", "cat"):
                return cat

            def go(*args, **opts):
                table = (noun, verb) in TABLES
                out = run(do(noun, verb.replace("_", "-"), args, dict(opts, json=True) if table else opts))
                return json.loads(out) if table else out
            return go

    for n in ("file", "app", "screen", "web", "browser"):
        setattr(m, n, Noun(n))
    m.undo = lambda *ids: run(do("undo", "", ids, {}))
    m.help = lambda *about: run("fds help " + " ".join(quote(str(a)) for a in about))

    for f in (run, call, say, open_app, read, elements, tap, type_text, scroll, back, wait_for, find, list_dir, import_file, export_file, swipe, long_press, ocr, tap_point, clipboard_get, clipboard_set, notifications, web_search, web_fetch, ask, sleep):
        setattr(m, f.__name__, f)
    m.FdsError = FdsError
    sys.modules["fds"] = m


def _cap_process_limit(resource, kind, ceiling):
    soft, hard = resource.getrlimit(kind)
    cap = min([ceiling] + [v for v in (soft, hard) if v != resource.RLIM_INFINITY])
    resource.setrlimit(kind, (cap, cap))
    if resource.getrlimit(kind) != (cap, cap):
        raise RuntimeError("limit verification failed")
    return cap


def _limit_compute_address_space():
    # ART reserves large virtual ranges, so use the trusted post-import baseline.
    # RLIMIT_AS limits NEW virtual mappings, not resident memory or existing arenas.
    import resource
    page = os.sysconf("SC_PAGE_SIZE")
    with open("/proc/self/statm", "r", encoding="ascii") as f:
        baseline = int(f.read(256).split()[0]) * page
    if page <= 0 or baseline <= 0:
        raise RuntimeError("address-space baseline unavailable")
    cap = _cap_process_limit(resource, resource.RLIMIT_AS, baseline + 256 * 1024 * 1024)
    if cap < baseline:
        raise RuntimeError("address-space limit below baseline")


class _ComputeOutput(io.TextIOBase):
    """Append-only, shared stdout/stderr prefix; no seeks or expanding buffer."""
    def __init__(self):
        super().__init__()
        self._parts = []
        self._remaining = 4000
        self.truncated = False

    def writable(self):
        return True

    def write(self, text):
        if not isinstance(text, str):
            raise TypeError("text required")
        length = len(text)
        n = min(length, self._remaining)
        if n:
            self._parts.append(text[:n])
            self._remaining -= n
        if n < length:
            self.truncated = True
        return length

    def getvalue(self):
        return "".join(self._parts)


def run_compute(ws, main):
    """Test-only brokerless worker. Install hard per-process limits before user Python."""
    try:
        import resource
        for kind, ceiling in ((resource.RLIMIT_CPU, 15),
                              (resource.RLIMIT_FSIZE, 2 * 1024 * 1024),
                              (resource.RLIMIT_CORE, 0)):
            # Never loosen a tighter device limit. RLIM_INFINITY may be negative.
            _cap_process_limit(resource, kind, ceiling)
    except (ImportError, AttributeError, OSError, ValueError, RuntimeError):
        return json.dumps({"ok": False, "error": "计算隔离实验：系统资源限制不可用", "output": ""}, ensure_ascii=False)
    return run(ws, main, compute=True)


def live(ws, main, host):
    """在隔离进程里运行，中途可以停下来等手机的回答。host 是 box.js 给的几个函数。"""
    from pyodide.ffi import run_sync
    import time

    class Bridge:
        @staticmethod
        def call(tool, args):
            return str(run_sync(host.call(tool, args)))

    def fetch(p):
        kept = host.missing(p)
        if kept:
            run_sync(host.fetch(kept))

    time.sleep = lambda s: run_sync(host.sleep(float(s))) and None
    return run(ws, main, bridge=Bridge, isolated=True, fetch=fetch)


def run(ws, main, bridge=None, undo=None, compute=False, isolated=False, fetch=None, out=None, finish=None):
    """isolated：在系统的隔离进程里（PyBox），那里只有这个工作区的一份拷贝。下面的检查只剩把话说清楚的作用。
    out：打印的内容交给它，结果里不再带 output；finish：脚本正常跑完后做的收尾，出错算脚本出错。"""
    if bridge is not None:
        _install_fds(bridge)
    ws = os.path.realpath(ws)
    if os.path.isabs(main) or not _under(os.path.realpath(os.path.join(ws, main)), ws):
        return json.dumps({"ok": False, "error": "PermissionError: 脚本不在工作区内", "output": ""})
    read_ok = []
    for p in list(sys.path):
        if p and os.path.exists(p):
            read_ok.append(os.path.realpath(p))
    read_ok += ["/dev/urandom", "/dev/null", "/system", "/apex", "/etc", "/usr/share"]
    # 1.8.19：第三方库（Pillow 等）的 .so 和代码被 Chaquopy 解压在 App 私有目录和安装目录里，之前没放行，导致 PIL 用不了。
    app_files = os.path.dirname(ws)
    # 1.9.14：用户装了「Python 加料包」时，库在 files/pylib
    for pl in (os.path.join(app_files, "pylib"), os.path.join(os.path.dirname(app_files), "files", "pylib")):
        if os.path.isdir(pl) and pl not in sys.path:
            sys.path.append(pl)
            read_ok.append(os.path.realpath(pl))
    for extra in (os.path.join(app_files, "chaquopy"), os.path.join(os.path.dirname(app_files), "code_cache"),
                  sys.prefix, sys.exec_prefix, "/data/app"):
        if extra:
            read_ok.append(os.path.realpath(extra))
            # 1.9.19：标准库里的原生模块按 /data/data/... 这种不展开的路径加载，只放行展开后的路径会被拦
            read_ok.append(os.path.abspath(extra))
            if extra.startswith('/data/user/0/'):
                read_ok.append('/data/data/' + extra[len('/data/user/0/'):])
    # 先把常用库加载好（在沙箱生效前），脚本里再 import 就不用读文件
    for mod in () if isolated else ("PIL.Image", "PIL.PngImagePlugin", "PIL.JpegImagePlugin", "PIL.ImageDraw", "PIL.ImageOps", "PIL.ImageEnhance", "openpyxl", "pypdf",
                "heapq", "statistics", "random", "bisect", "colorsys", "csv", "datetime", "decimal", "fractions", "hashlib", "base64",
                "struct", "array", "math", "itertools", "functools", "textwrap", "difflib", "unicodedata", "re._casefix", "fds_tex"):
        try:
            __import__(mod)
        except BaseException:
            pass
    for m in list(sys.modules.values()):
        f = getattr(m, "__file__", None)
        if f:
            d = os.path.realpath(os.path.dirname(f))
            if d not in read_ok and not _under(d, ws):
                read_ok.append(d)

    if compute:
        try:
            _limit_compute_address_space()
        except (ImportError, AttributeError, OSError, ValueError, RuntimeError, IndexError, OverflowError):
            return json.dumps({"ok": False, "error": "计算隔离实验：内存地址空间限制不可用", "output": ""}, ensure_ascii=False)

    def deny(what, p):
        raise PermissionError("FDS 沙箱不允许" + what + "：" + str(p))

    # 隔离进程里的 /tmp 只在内存里，跑完就没了
    write_ok = [ws, "/tmp"] if isolated else [ws]

    def writable(p):
        return any(_under(p, a) for a in write_ok)

    def readable(p):
        return writable(p) or any(_under(p, a) for a in read_ok)

    # 1.8.20：代码里写 Documents/…、Download/… 这类“手机路径”只会落在工作区里，还会撑爆工作区。直接拦住并说清楚正确做法。
    phone_dirs = ("mydocuments", "documents", "download", "downloads", "dcim", "pictures", "music", "movies", "sdcard", "storage", "我的文档")

    def phone_like(p):
        if not _under(p, ws):
            return False
        first = os.path.relpath(p, ws).split(os.sep)[0].lower()
        return first in phone_dirs

    def deny_phone(p):
        raise PermissionError("这是手机上的路径（" + os.path.relpath(p, ws) + "），代码写不到手机上。正确做法：结果写到 files/out/，再用 ws.export（names 一次多个文件）存到手机")

    def before(path):
        # 只传工作区相对路径。主进程重新校验，并在备份落盘后才应答。
        raw = os.fsdecode(path)
        p = os.path.realpath(raw)
        if not _under(p, ws) or os.path.islink(raw):
            deny("备份路径", raw)
        rel = os.path.relpath(p, ws)
        rel.encode("utf-8", "strict")
        if not undo.beforeWrite(rel):
            raise PermissionError("撤回备份未完成，已阻止修改：" + rel)

    if hasattr(os, "open"):
        # CPython 的 open 审计事件不带 dir_fd，不能把相对路径误算到 cwd 下。
        raw_open = os.open

        def guarded_open(path, flags, mode=0o777, *, dir_fd=None):
            writing = flags & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC | os.O_APPEND)
            if dir_fd is not None:
                deny("相对目录描述符打开", path)
            return raw_open(path, flags, mode, dir_fd=dir_fd)

        os.open = guarded_open

    def hook(event, args):
        if event == "open":
            path = args[0] if args else None
            if path is None or isinstance(path, int):
                return
            p = os.path.realpath(os.fsdecode(path))
            mode = args[1] if len(args) > 1 and args[1] else "r"
            flags = args[2] if len(args) > 2 and isinstance(args[2], int) else 0
            writing = any(c in str(mode) for c in "wax+") or bool(
                flags & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC | os.O_APPEND))
            if writing and phone_like(p):
                deny_phone(p)
            if not (writable(p) if writing else readable(p)):
                deny("访问文件", p)
            if writing and undo is not None:
                before(path)
            # 内容还在手机那边的文件，打开之前先拿过来
            if fetch is not None and not str(mode).startswith("w"):
                fetch(p)
        elif event in _WRITE:
            for a in args[:2]:
                if isinstance(a, (str, bytes)):
                    rp = os.path.realpath(os.fsdecode(a))
                    if event == "os.mkdir" and phone_like(rp):
                        deny_phone(rp)
                    if not writable(rp):
                        deny("修改文件", os.fsdecode(a))
            if event in ("os.symlink", "os.link"):
                deny("创建文件别名", event)
            if event in ("os.remove", "os.rmdir", "os.rename", "os.replace", "os.mkdir", "os.chmod", "os.chown", "os.utime", "os.truncate"):
                if isinstance(args[0], int):
                    deny("通过描述符修改", event)
                if event != "os.truncate" and args[-1] not in (-1, None):
                    deny("通过目录描述符修改", event)
                if event in ("os.rename", "os.replace") and args[-2] not in (-1, None):
                    deny("通过目录描述符修改", event)
            if undo is not None:
                if event in ("os.remove", "os.rename", "os.replace", "os.truncate"):
                    count = 2 if event in ("os.rename", "os.replace") else 1
                    if event != "os.truncate" and any(fd not in (-1, None) for fd in args[count:]):
                        deny("通过目录描述符修改", event)
                    if isinstance(args[0], int):
                        deny("通过描述符截断", event)
                    # 两端都通过范围检查才备份。目标即使不存在也要记录新建。
                    for path in args[:count]:
                        before(path)
        elif event == "import" and args and isinstance(args[0], str) and _java_name(args[0]):
            deny("调用 Android/Java 接口", args[0])
        elif compute and event in ("resource.setrlimit", "resource.prlimit"):
            # Never let an experiment alter resource limits of sibling same-UID processes.
            # The hard limits themselves are enforced by the kernel, not this audit hook.
            deny("修改系统资源限制", event)
        elif event in ("os.listdir", "os.scandir", "os.chdir"):
            target = args[0] if args and args[0] is not None else "."
            if isinstance(target, int) or not readable(os.path.realpath(os.fsdecode(target))):
                deny("访问目录", target)
        elif isolated and (event in ("os.putenv", "os.unsetenv") or event.startswith("ctypes.")):
            pass  # 只碰得到隔离环境自己的内存，边界是隔离进程；NumPy 载入时会用到
        elif event in _NET or event.startswith("socket.") or event in ("os.putenv", "os.unsetenv", "os.startfile"):

            deny("联网", event)
        elif event.startswith(("subprocess.", "ctypes.", "os.exec", "os.fork", "os.posix_spawn",
                               "os.spawn", "os.system", "os.kill", "os.forkpty")):
            deny("这个操作", event)

    # 1.9.193：AI 写的代码不能碰 Java 桥（from java import jclass 能直接改 FDS 的权限开关、读内部数据，等于自我授权）。
    # 运行期间把已加载的 java / com.chaquo 模块暂时拿走，重新 import 会被上面的钩子拦下；跑完再放回去。
    hidden_java = {k: sys.modules.pop(k) for k in [k for k in sys.modules if _java_name(k)]}
    class Output(io.StringIO):
        def write(self, text):
            remaining = 4001 - self.tell()
            if remaining > 0:
                super().write(text[:remaining])
            return len(text)
        def writelines(self, lines):
            for line in lines:
                self.write(line)
    buf = out if out is not None else _ComputeOutput() if compute else Output()
    old = (sys.stdout, sys.stderr, sys.stdin, os.getcwd())
    sys.stdout = sys.stderr = buf
    sys.stdin = io.StringIO("")
    sys.argv = [main]
    os.chdir(ws)
    sys.path.insert(0, ws)
    # 「文件没关」的提醒不是脚本的输出，混进去会让人以为出错了
    import warnings
    warnings.simplefilter("ignore", ResourceWarning)
    sys.addaudithook(hook)
    result = {"ok": True}
    try:
        try:
            runpy.run_path(os.path.join(ws, main), run_name="__main__")
        except SystemExit as e:
            if finish is not None and e.code in (None, 0):
                finish()
            raise
        if finish is not None:
            finish()
    except SystemExit as e:
        if compute:
            if e.code is not None and not (type(e.code) is int and e.code == 0):
                result = {"ok": False, "error": "计算程序主动退出"}
        elif e.code not in (None, 0):
            result = {"ok": False, "error": "程序以退出码 %s 结束" % (e.code,)}
    except BaseException as e:
        # Compute errors never stringify arbitrary user objects or extract long tracebacks.
        if compute:
            result = {"ok": False, "error": "计算内存分配失败" if isinstance(e, MemoryError) else "计算程序执行失败"}
        else:
            result = {"ok": False, "error": "%s: %s" % (type(e).__name__, e)}
        try:
            if compute:
                raise RuntimeError("skip user traceback")
            if isinstance(e, SyntaxError) and e.filename and _under(os.path.realpath(e.filename), ws):
                result["where"] = "%s 第 %s 行" % (os.path.relpath(os.path.realpath(e.filename), ws), e.lineno)
                result["source_line"] = (e.text or "").strip()[:160]
            else:
                mine = [f for f in traceback.extract_tb(e.__traceback__) if _under(os.path.realpath(f.filename), ws)]
                if mine:
                    f = mine[-1]
                    result["where"] = "%s 第 %d 行" % (os.path.relpath(os.path.realpath(f.filename), ws), f.lineno)
                    result["source_line"] = (f.line or "").strip()[:160]
        except BaseException:
            pass
    finally:
        sys.modules.update(hidden_java)
        sys.stdout, sys.stderr, sys.stdin = old[0], old[1], old[2]
        try:
            os.chdir(old[3])
        except BaseException:
            pass
    if out is not None:
        try:
            out.flush()
        except Exception:
            pass
        return json.dumps(result, ensure_ascii=False)
    out = buf.getvalue()
    if compute:
        result["output"] = out[:4000]
        result["truncated"] = buf.truncated or len(out) > 4000
    else:
        result["output"] = out[:4000] + ("\n……（输出太长，已截断）" if len(out) > 4000 else "")
    return json.dumps(result, ensure_ascii=False)
