// 在只有 JavaScript 和 WebAssembly 的环境里启动 Python。文件由宿主按名字给进来，读一次就没有。
globalThis.__py = (async () => {
  const g = globalThis, t0 = Date.now(), files = {}, log = [];
  const take = async n => new Uint8Array(await android.consumeNamedDataAsArrayBuffer(n));
  const say = (...a) => { if (log.length < 50) log.push(a.map(String).join(' ').slice(0, 500)) };
  g.console = { log: say, warn: say, error: say, info: say, debug() {} };
  g.crypto = { getRandomValues(a) { const s = take.seed; for (let i = 0; i < a.length; i++) a[i] = s ? s[i % s.length] ^ (Math.random() * 256) : Math.random() * 256; return a } };
  g.performance = { now: () => Date.now() };
  g.setTimeout = f => { Promise.resolve().then(f); return 1 }; g.clearTimeout = () => {};
  g.URL = class { constructor(u, b) { this.href = /^[a-z]+:/.test(u) ? u : String(b || '').replace(/[^/]*$/, '') + u; this.pathname = this.href.replace(/^[a-z]+:\/\//, '') } toString() { return this.href } };
  g.location = { href: 'file:///x/', toString() { return this.href } };
  const file = n => { const f = files[String(n).split('/').pop()]; if (!f) throw new Error('没有这个文件：' + n); return f };
  g.readbuffer = n => { const f = file(n); return f.buffer.slice(f.byteOffset, f.byteOffset + f.byteLength) };
  g.read = (n, m) => m === 'binary' ? file(n) : new TextDecoder().decode(file(n)); g.load = () => {};
  g.__imp = async () => ({ default: g._createPyodideModule });
  const js = async n => (0, eval)(new TextDecoder().decode(await take(n)));
  await js('asm.js'); await js('api.js'); const t1 = Date.now();
  files['pyodide.asm.wasm'] = await take('python.wasm'); files['python_stdlib.zip'] = await take('stdlib.zip');
  const t2 = Date.now();
  const out = [];
  const py = await loadPyodide({ indexURL: 'file:///x/', stdLibURL: 'file:///x/python_stdlib.zip', lockFileContents: { info: { abi_version: '2026_0', arch: 'wasm32', platform: 'emscripten_5_0_3', python: '3.14.2' }, packages: {} }, stdout: m => out.push(m), stderr: m => out.push(m) });
  delete files['pyodide.asm.wasm']; delete files['python_stdlib.zip'];
  return { py, out, log, times: [t1 - t0, t2 - t1, Date.now() - t2] };
})();
