// 在只有 JavaScript 和 WebAssembly 的环境里运行 Python（系统 WebView 的隔离进程，见 PyBox.kt）。
// 这里没有网页、文件和网络。工作区的文件由宿主给进来，改动列成清单交回去，由宿主决定写不写。
// 宿主不信任这里交回的任何东西：用户的代码和这段脚本在同一个环境里。
(() => {
  const g = globalThis, A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const put = (k, v) => { if (g[k] === undefined) Object.defineProperty(g, k, { value: v, writable: true, configurable: true }) };
  const log = [], out = m => { if (log.length < 50) log.push(String(m).slice(0, 500)) };
  put('TextEncoder', class {
    encode(t = '') { return Uint8Array.from(unescape(encodeURIComponent(String(t).toWellFormed ? String(t).toWellFormed() : String(t))), c => c.charCodeAt(0)) }
    encodeInto(t, u) { const b = this.encode(t), n = Math.min(b.length, u.length); u.set(b.subarray(0, n)); return { read: t.length, written: n } }
  });
  put('TextDecoder', class {
    decode(b = []) {
      const u = b instanceof Uint8Array ? b : ArrayBuffer.isView(b) ? new Uint8Array(b.buffer, b.byteOffset, b.byteLength) : new Uint8Array(b); let s = '';
      for (let i = 0; i < u.length; i += 8192) s += String.fromCharCode(...u.subarray(i, i + 8192));
      return decodeURIComponent(escape(s));
    }
  });
  const say = (...a) => out(a.map(String).join(' '));
  g.console = { log: say, warn: say, error: say, info: say, debug() { } };
  // 随机数用宿主给的（系统的安全随机源），用完了再和 Math.random 混着用
  let seed = null, at = 0;
  g.crypto = { getRandomValues(a) { const b = new Uint8Array(a.buffer, a.byteOffset, a.byteLength); for (let i = 0; i < b.length; i++) b[i] = seed && at < seed.length ? seed[at++] : (seed ? seed[(at = at + 1) % seed.length] : 0) ^ (Math.random() * 256); return a } };
  g.performance = { now: () => Date.now() };
  g.setTimeout = f => { Promise.resolve().then(() => { f() }); return 1 }; g.clearTimeout = () => { };
  g.URL = class {
    constructor(u, b) { this.href = /^[a-z]+:/.test(u) ? u : String(b || '').replace(/[^/]*$/, '') + u; this.pathname = this.href.replace(/^[a-z]+:\/\//, '') }
    toString() { return this.href }
  };
  // WebAssembly 的内存不算在系统给隔离环境的堆上限里，不拦会一直涨到几 GB。到了用户设定的上限就让 Python 报 MemoryError
  let cap = 512 * 1048576; const grow = WebAssembly.Memory.prototype.grow;
  WebAssembly.Memory.prototype.grow = function (n) { if (this.buffer.byteLength + n * 65536 > cap) throw new RangeError('内存超过上限'); return grow.call(this, n) };
  g.location = { href: 'file:///x/', toString() { return this.href } };
  const boot = {}, file = n => { const f = boot[String(n).split('/').pop()]; if (!f) throw new Error('没有这个文件：' + n); return f };
  g.readbuffer = n => { const f = file(n); return f.buffer.slice(f.byteOffset, f.byteOffset + f.byteLength) };
  g.read = (n, m) => m === 'binary' ? file(n) : new TextDecoder().decode(file(n)); g.load = () => { };
  g.__imp = async () => ({ default: g._createPyodideModule });
  const take = async n => new Uint8Array(await android.consumeNamedDataAsArrayBuffer(n));
  const text = async n => new TextDecoder().decode(await take(n));

  let py, FS, need = new Set(), was = new Map(), dirs = new Set(), root = '', all = null;

  /** opts：memory 内存上限（MB）；snapshot 有做好的内存快照；make 这次是为了做快照；libs 第三方库的文件名。 */
  async function start(opts) {
    const t0 = Date.now(); if (opts.memory > 0) cap = opts.memory * 1048576;
    seed = await take('seed');
    for (const n of ['asm.js', 'api.js']) (0, eval)(await text(n));
    boot['pyodide.asm.wasm'] = await take('python.wasm'); boot['python_stdlib.zip'] = await take('stdlib.zip');
    const t1 = Date.now(), o = { indexURL: 'file:///x/', stdLibURL: 'file:///x/python_stdlib.zip', stdout: out, stderr: out, lockFileContents: { info: opts.info, packages: {} } };
    if (opts.make) o._makeSnapshot = true;
    if (opts.snapshot) o._loadSnapshot = await take('snapshot');
    py = await loadPyodide(o); FS = py.FS;
    for (const n of Object.keys(boot)) delete boot[n];
    const t2 = Date.now();
    const site = py.runPython('import site; site.getsitepackages()[0]');
    for (const n of opts.libs) { const b = await take(n); py.unpackArchive(b.buffer, 'zip', { extractDir: site }) }
    // 快照里的随机状态每次都一样，要重新取
    if (opts.make) py.runPython(await text('warm.py'));
    py.runPython(opts.snapshot ? 'import random; random.seed()' : await text('quick.py'));
    return [t1 - t0, t2 - t1, Date.now() - t2];
  }

  /** 宿主说这个文件在，但还没把内容给进来：列目录、看大小都正常，一打开就记下来，宿主补上后重新运行。 */
  function lazy(path, size) {
    const n = FS.mknod(path, 0o100644, 0), ops = n.node_ops, miss = () => { need.add(path); throw new FS.ErrnoError(5) };
    n.usedBytes = size; n.lazy = path;
    n.stream_ops = Object.assign({}, n.stream_ops, { open(s) { if (n.lazy && n.usedBytes > 0) miss() } });
    n.node_ops = Object.assign({}, ops, { setattr(x, a) { if (a.size > 0 && a.size !== n.usedBytes) miss(); if (a.size === 0) n.lazy = null; ops.setattr(x, a) } });
    return n;
  }

  /** 按清单摆好工作区。manifest：{root, dirs:[路径], files:[[路径, 大小, 修改时间, 在 blob 里的位置或 -1]], extra:[同样的，只读]}。 */
  async function mount() {
    const m = JSON.parse(await text('manifest')), blob = await take('blob'); root = m.root;
    FS.mkdirTree(root);
    for (const d of m.dirs) { FS.mkdirTree(root + '/' + d); dirs.add(d) }
    const add = (path, [, size, time, off]) => {
      let n;
      if (off < 0 && size > 0) n = lazy(path, size);
      else { n = FS.mknod(path, 0o100644, 0); n.contents = blob.subarray(off < 0 ? 0 : off, (off < 0 ? 0 : off) + size); n.usedBytes = size }
      n.mtime = n.atime = n.ctime = time; return n;
    };
    for (const f of m.files) { const n = add(root + '/' + f[0], f); was.set(f[0], { n, size: f[1], time: f[2] }) }
    for (const f of m.extra) { FS.mkdirTree(f[0].replace(/\/[^/]*$/, '')); add(f[0], f) }
    return m.files.length;
  }

  function run(main) {
    const f = py.runPython('import fds_sandbox\nlambda ws, main: fds_sandbox.run(ws, main, isolated=True)');
    const r = f(root, main); f.destroy();
    return JSON.stringify({ result: r, need: [...need] });
  }

  // ---- 一边跑一边问宿主（手机脚本、文件程序） ----
  // Python 停在原地等回答，要靠 WebAssembly 的 JSPI。旧的 WebView 没有，由宿主改用别的办法。
  const queue = [], waits = new Map(); let wake = null, asked = 0;
  const push = m => { queue.push(m); if (wake) { const w = wake; wake = null; w(JSON.stringify(queue.splice(0))) } };
  const ask = m => new Promise(ok => { const id = ++asked; waits.set(id, ok); push({ id, ...m }) });
  const canWait = () => typeof WebAssembly.Suspending === 'function' && typeof WebAssembly.promising === 'function';
  function live(main) {
    const f = py.runPython('import fds_sandbox\nfds_sandbox.live');
    const host = {
      call: (tool, args) => ask({ tool, args }), sleep: s => ask({ sleep: Number(s) || 0 }),
      missing: p => { try { const n = FS.lookupPath(p, { follow: true }).node; return n.lazy && n.usedBytes > 0 ? n.lazy : '' } catch (e) { return '' } },
      fetch: p => ask({ file: p })
    };
    f.callPromising(root, main, host).then(r => push({ done: r }), e => push({ done: JSON.stringify({ ok: false, error: String(e && e.message || e).slice(0, 400), output: '' }) }));
    return 1;
  }
  // ---- 后台任务：没有工作区，只有登记过的输入和输出，见 fds_task.py ----
  const held = new Map();
  function task(root, main, start) {
    const f = py.runPython('import fds_task\nfds_task.live');
    const host = {
      ask: t => ask({ ask: t }), sleep: s => ask({ sleep: Number(s) || 0 }),
      read: (handle, at, n) => ask({ read: [handle, at, n] }),
      write: (name, u, at) => { const id = asked + 1; held.set(id, u.slice()); return ask({ write: [name, at, u.length] }) }
    };
    f.callPromising(root, main, host, start).then(r => push({ done: r }), e => push({ done: JSON.stringify({ ok: false, error: String(e && e.message || e).slice(0, 400), output: '' }) }));
    return 1;
  }
  /** 宿主把读到的一段交进来。 */
  async function feed(id, name) { return answer(id, await take(name)) }
  /** 宿主取走一段要写的内容。 */
  function grab(id) { const u = held.get(id); held.delete(id); return base64(u) }
  const next = () => queue.length ? Promise.resolve(JSON.stringify(queue.splice(0))) : new Promise(r => { wake = r });
  const answer = (id, t) => { const w = waits.get(id); waits.delete(id); if (w) w(t); return 1 };
  /** 宿主补上一个文件的内容，然后让 Python 接着走。 */
  async function fill(id, path, name) { const b = await take(name), n = FS.lookupPath(path, { follow: true }).node; if (n.lazy) { n.contents = b; n.usedBytes = b.length; n.lazy = null } return answer(id, '') }
  /** 宿主已经把到现在为止的改动写回去了：从这里重新记起。 */
  function settle() {
    was = new Map(); dirs = new Set();
    const walk = (dir, rel) => { for (const [name, n] of Object.entries(dir.contents)) { const p = rel ? rel + '/' + name : name; if (FS.isDir(n.mode)) { dirs.add(p); walk(n, p) } else if (FS.isFile(n.mode)) { if (n.lazy) n.lazy = root + '/' + p; was.set(p, { n, size: n.usedBytes, time: n.mtime }) } } };
    walk(FS.lookupPath(root).node, ''); return 1;
  }
  /** 手机那边新放进来或改过的文件：[[路径, 大小, 修改时间]]。 */
  function arrive(list) {
    for (const [p, size, time] of list) {
      const at = root + '/' + p, up = p.split('/').slice(0, -1); FS.mkdirTree(at.replace(/\/[^/]*$/, '')); up.forEach((_, i) => dirs.add(up.slice(0, i + 1).join('/')));
      try { FS.unlink(at) } catch (e) { }
      const n = size > 0 ? lazy(at, size) : FS.mknod(at, 0o100644, 0); n.mtime = n.atime = n.ctime = time; was.set(p, { n, size, time });
    }
    return 1;
  }

  /** 和开始时比，列出改动；内容接成一长串，宿主按位置分段取走。 */
  function changes() {
    const list = [], parts = [], now = new Set(), nowDirs = new Set(); let size = 0;
    const walk = (dir, rel) => {
      for (const [name, n] of Object.entries(dir.contents)) {
        const p = rel ? rel + '/' + name : name;
        if (FS.isDir(n.mode)) { nowDirs.add(p); if (!dirs.has(p)) list.push({ k: 'dir', p }); walk(n, p); continue }
        if (!FS.isFile(n.mode)) continue;
        now.add(p); const o = was.get(p);
        if (n.lazy) { const from = n.lazy.slice(root.length + 1); if (from !== p) list.push({ k: 'move', p, from }); continue }
        if (o && o.n === n && o.time === n.mtime && o.size === n.usedBytes) continue;
        list.push({ k: 'write', p, at: size, n: n.usedBytes }); parts.push(n.contents.subarray(0, n.usedBytes)); size += n.usedBytes;
      }
    };
    walk(FS.lookupPath(root).node, '');
    for (const p of was.keys()) if (!now.has(p)) list.push({ k: 'gone', p });
    for (const p of dirs) if (!nowDirs.has(p)) list.push({ k: 'nodir', p });
    all = parts; return JSON.stringify({ size, list });
  }

  /** 从接好的内容里取一段，Base64。 */
  function pull(from, count) {
    const u = new Uint8Array(count); let pos = 0, got = 0;
    for (const b of all) {
      const s = Math.max(from + got - pos, 0);
      if (s < b.length && got < count) { const k = b.subarray(s, s + count - got); u.set(k, got); got += k.length }
      pos += b.length;
    }
    return base64(u.subarray(0, got));
  }
  function base64(u) {
    const o = []; let s = '';
    for (let i = 0; i < u.length; i += 3) {
      const n = u[i] << 16 | (u[i + 1] || 0) << 8 | (u[i + 2] || 0);
      s += A[n >> 18] + A[n >> 12 & 63] + (i + 1 < u.length ? A[n >> 6 & 63] : '=') + (i + 2 < u.length ? A[n & 63] : '=');
      if (s.length > 8192) { o.push(s); s = '' }
    }
    o.push(s); return o.join('');
  }
  /** 把启动好、常用库也加载好的内存存成快照，下次直接用。 */
  function freeze() { all = [py.makeMemorySnapshot()]; return String(all[0].length) }
  /** 把第三方库编译好，下次不用再从源码编译。要在 freeze 之后做：编译会占内存，快照就太大了。 */
  function compile() { const f = py.runPython(PACK), b = f(); all = [b.toJs()]; b.destroy(); f.destroy(); return String(all[0].length) }
  const PACK = `
def pack():
    import io, os, py_compile, site, zipfile
    top = site.getsitepackages()[0]; buf = io.BytesIO(); out = '/tmp/x.pyc'
    with zipfile.ZipFile(buf, 'w', zipfile.ZIP_DEFLATED) as z:
        for d, _, names in os.walk(top):
            for n in sorted(names):
                p = os.path.join(d, n)
                if n.endswith('.py'):
                    py_compile.compile(p, out, dfile=p, doraise=True, invalidation_mode=py_compile.PycInvalidationMode.UNCHECKED_HASH)
                    z.write(out, os.path.join(os.path.relpath(d, top), '__pycache__', n[:-3] + '.cpython-314.pyc'))
    return buf.getvalue()
pack`;

  Object.defineProperty(g, '__box', { value: Object.freeze({ start, mount, run, live, next, answer, fill, task, feed, grab, settle, arrive, canWait, changes, pull, freeze, compile, log: () => JSON.stringify(log) }) });
})();
