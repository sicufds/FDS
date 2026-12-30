"""后台任务里的 `import fds`。和手机脚本的同名模块不是一回事：这里只能读写任务登记过的输入和输出，没有任何手机操作。

运行在系统的隔离进程里（PyBox.task）。每次读写都由宿主核对任务、来源、位置和额度，这里的检查只负责把话说清楚。
"""
import io
import json
import sys
import time
import types

CHUNK = 1 << 20
LOG = 8000  # 每包日志的字数。表情等占两个单位，最多 16000 个，不超过宿主一次收下的 20000 个
LIMIT = 64 * 1024


def live(ws, main, host, start):
    """host 是 box.js 给的几个函数；start 是宿主给的任务说明（JSON）。"""
    import fds_sandbox
    from pyodide.ffi import run_sync, to_js

    info = json.loads(start)
    state = {"cancel": False, "result": False, "asked": 0.0, "told": 0.0, "wait": None}

    class FdsError(Exception):
        """宿主拒绝了这一步。code 是固定的错误代号。"""

        def __init__(self, code, message):
            super().__init__(message)
            self.code = code

    def refuse(text):
        r = json.loads(text)
        raise FdsError(str(r.get("code") or "failed"), str(r.get("message") or "操作未完成"))

    def ask(kind, **more):
        r = json.loads(str(run_sync(host.ask(json.dumps(dict(more, kind=kind), ensure_ascii=False, allow_nan=False)))))
        state["cancel"] = bool(r.get("cancel"))
        state["asked"] = time.monotonic()
        if r.get("code"):
            raise FdsError(str(r["code"]), str(r.get("message") or "操作未完成"))
        return r

    class Log(io.TextIOBase):
        """打印的内容分批交给宿主。交出去时会等宿主收下，所以打印再快也不会堆在内存里。"""

        def __init__(self):
            self.parts, self.size, self.last = [], 0, time.monotonic()

        def writable(self):
            return True

        def write(self, text):
            if not isinstance(text, str):
                raise TypeError("print 只能写文字")
            at = 0
            while at < len(text):
                piece = text[at:at + LOG - self.size]
                self.parts.append(piece)
                self.size += len(piece)
                at += len(piece)
                if self.size >= LOG:
                    self.flush()
            if self.size and time.monotonic() - self.last > 0.5:
                self.flush()
            return len(text)

        def flush(self):
            if self.parts:
                text, self.parts, self.size = "".join(self.parts), [], 0
                self.last = time.monotonic()
                ask("log", text=text.encode("utf-8", "replace").decode("utf-8"))

    class _Input(io.RawIOBase):
        def __init__(self, handle, size, name):
            self._handle, self._size, self.name, self._at = handle, size, name, 0

        def readable(self):
            return True

        def seekable(self):
            return True

        def seek(self, offset, whence=0):
            at = offset + (0 if whence == 0 else self._at if whence == 1 else self._size)
            if at < 0:
                raise ValueError("位置不能小于 0")
            self._at = at
            return at

        def tell(self):
            return self._at

        def readinto(self, out):
            view = memoryview(out).cast("B")
            n = min(len(view), max(0, self._size - self._at), 4 * CHUNK)
            if not n:
                return 0
            got = run_sync(host.read(self._handle, self._at, n))
            if isinstance(got, str):
                refuse(got)
            got.assign_to(view[:n])
            self._at += n
            return n

    def open_handle(r, name):
        return io.BufferedReader(_Input(r["handle"], r["size"], name), CHUNK)

    class _Output(io.RawIOBase):
        def __init__(self, name, at):
            self.name, self._at = name, at

        def writable(self):
            return True

        def tell(self):
            return self._at

        def write(self, data):
            view = memoryview(data).cast("B")[:3 * CHUNK]
            if not len(view):
                return 0
            got = str(run_sync(host.write(self.name, to_js(view), self._at)))
            if got:
                refuse(got)
            self._at += len(view)
            return len(view)

    outputs = {}

    m = types.ModuleType("fds", "FDS 后台任务：读取登记过的输入，写出结果")
    m.FdsError = FdsError
    m.inputs = tuple(info["inputs"])

    def stat(alias):
        """输入的大小、修改时间和类型。"""
        r = ask("stat", alias=alias)
        r.pop("cancel", None)
        return r

    def open_input(alias):
        """以二进制方式打开一个输入，可以 seek，按需读取，不会整个读进内存。"""
        return open_handle(ask("open", alias=alias), alias)

    def copy_input(alias):
        """把较小的输入放到 /tmp，返回路径。给只认文件路径的库用（如 sqlite3）。"""
        import os
        import shutil
        os.makedirs("/tmp/fds", exist_ok=True)
        path = "/tmp/fds/" + alias
        with open_input(alias) as src:
            if src.raw._size > 200 * CHUNK:
                raise FdsError("quota_exceeded", "文件超过 200 MB，不能整个放进内存，请用 open_input 分段读取")
            with open(path, "wb") as dst:
                shutil.copyfileobj(src, dst, CHUNK)
        return path

    def iter_entries(alias):
        """逐个列出压缩包或资源包中的文件：id、name、size、readability（readable 或 protected、unsupported）。"""
        at = 0
        while True:
            r = ask("entries", alias=alias, offset=at)
            yield from r["entries"]
            at = r.get("next")
            if at is None:
                return

    def open_entry(alias, *, by_id=None, by_name=None):
        """打开包中的一个文件。by_id 和 by_name 必须且只能写一个。"""
        if (by_id is None) == (by_name is None):
            raise ValueError("by_id 和 by_name 必须且只能写一个")
        if by_id is not None and (isinstance(by_id, bool) or not isinstance(by_id, int)):
            raise TypeError("by_id 必须是整数")
        if by_name is not None and not isinstance(by_name, str):
            raise TypeError("by_name 必须是文字")
        return open_handle(ask("entry", alias=alias, by_id=by_id, by_name=by_name), by_name if by_id is None else str(by_id))

    def open_output(name):
        """打开一个输出文件，只能顺序写。name 必须在任务的 outputs 里。从检查点恢复时接着写。"""
        old = outputs.get(name)
        if old is not None:
            raise FdsError("conflict", "输出 %s 已打开过" % name)
        r = ask("output", name=name)
        f = outputs[name] = io.BufferedWriter(_Output(name, r["at"]), CHUNK)
        return f

    def progress(done, total=None, stage=""):
        """报告进度。调用得再频繁，也最多每 0.3 秒交给宿主一次；最后一次一定会交。"""
        state["wait"] = dict(done=done, total=total, stage=str(stage)[:80])
        if time.monotonic() - state["told"] >= 0.3 or (total is not None and done >= total):
            tell()

    def tell():
        last, state["wait"] = state["wait"], None
        if last:
            state["told"] = time.monotonic()
            ask("progress", **last)

    def cancelled():
        """用户是否要求停止。为真时应尽快收尾；几秒后仍未结束会被直接中止。"""
        if not state["cancel"] and time.monotonic() - state["asked"] >= 0.3:
            ask("ping")
        return state["cancel"]

    def small(value, what):
        text = json.dumps(value, ensure_ascii=False, allow_nan=False)
        if len(text.encode()) > LIMIT:
            raise FdsError("quota_exceeded", "%s超过 64 KB，较大的内容请写入 open_output" % what)
        return text

    def checkpoint(value):
        """保存检查点。已写出的内容一并记录，恢复时从这里接着写，不会重复。"""
        for f in outputs.values():
            if not f.closed:
                f.flush()
        ask("checkpoint", value=small(value, "检查点"))

    def load_checkpoint():
        """恢复运行时返回上次的检查点；第一次运行返回 None。"""
        return json.loads(info["checkpoint"]) if info.get("checkpoint") else None

    def result(value):
        """交回结果，只能调用一次。内容为普通的 JSON 数据，不超过 64 KB。"""
        if state["result"]:
            raise FdsError("conflict", "结果已提交，只能提交一次")
        ask("result", value=small(value, "结果"))
        state["result"] = True

    for f in (stat, open_input, copy_input, iter_entries, open_entry, open_output, progress, cancelled, checkpoint, load_checkpoint, result):
        setattr(m, f.__name__, f)
    sys.modules["fds"] = m

    time.sleep = lambda s: run_sync(host.sleep(float(s))) and None
    log = Log()

    def finish():
        # 忘了 close 的输出也要落下来；写不进去算出错
        for f in outputs.values():
            if not f.closed:
                f.close()
        tell()

    return fds_sandbox.run(ws, main, isolated=True, out=log, finish=finish)
