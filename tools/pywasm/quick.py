# 每次启动都要做的准备（内存快照里已经带着）。
def _no_threads():
    """这里只有一条线：开线程改成当场跑完，结果和次序都确定。"""
    import concurrent.futures as cf, concurrent.futures.thread as ct, threading

    def start(self):
        if self._started.is_set():
            raise RuntimeError("threads can only be started once")
        self._started.set()
        try:
            self.run()
        except SystemExit:
            pass
        except Exception:
            import traceback
            traceback.print_exc()

    def join(self, timeout=None):
        if not self._started.is_set():
            raise RuntimeError("cannot join thread before it is started")

    threading.Thread.start = start
    threading.Thread.join = join
    threading.Thread.is_alive = lambda self: False

    class Pool(cf.Executor):
        def __init__(self, max_workers=None, *args, initializer=None, initargs=(), **kw):
            if initializer:
                initializer(*initargs)

        def submit(self, fn, /, *args, **kw):
            f = cf.Future()
            try:
                f.set_result(fn(*args, **kw))
            except Exception as e:
                f.set_exception(e)
            return f

    cf.ThreadPoolExecutor = cf.ProcessPoolExecutor = ct.ThreadPoolExecutor = Pool


_no_threads()
import fds_sandbox
