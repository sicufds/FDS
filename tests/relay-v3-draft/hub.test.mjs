// PhoneHub + routeV3 集成测试（Node 22，模拟 Workers 的 WebSocketPair / Durable Object ctx）
// node hub.test.mjs
import assert from "node:assert/strict";
import { b64u, deviceIdOf, helloInput } from "./v3.mjs";

// ---- Workers 环境模拟 ----
const BaseResponse = globalThis.Response;
globalThis.Response = class extends BaseResponse {
  constructor(body, init) {
    if (init && init.status === 101) { super(null, { status: 200 }); this.ws101 = init.webSocket; }
    else super(body, init);
  }
};
class MockWS {
  constructor() { this.sent = []; this.closed = null; this.att = null; this.tags = []; this.onSend = null; }
  send(m) { if (this.closed) throw new Error("closed"); this.sent.push(JSON.parse(m)); if (this.onSend) this.onSend(JSON.parse(m)); }
  close(code) { this.closed = code; }
  serializeAttachment(a) { this.att = JSON.parse(JSON.stringify(a)); }
  deserializeAttachment() { return this.att; }
}
globalThis.WebSocketPair = class { constructor() { this[0] = new MockWS(); this[1] = new MockWS(); } };

const { default: worker, PhoneHub } = await import("./index.js");

const sockets = [];
const ctx = {
  acceptWebSocket(ws, tags) { ws.tags = tags; sockets.push(ws); },
  getWebSockets(tag) { return sockets.filter(w => w.tags.includes(tag) && !w.closed); },
  getTags(ws) { return ws.tags; },
};
const hub = new PhoneHub(ctx, {});
const env = { FDS_V3: "1", HUB: { idFromName: n => n, get: () => ({ fetch: (u, i) => hub.fetch(new Request(u, i)) }) } };
const ORIGIN = "https://relay.test";
const call = (path, init = {}) => worker.fetch(new Request(ORIGIN + path, init), env);

// ---- 手机密钥 ----
const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const spki = new Uint8Array(await crypto.subtle.exportKey("spki", kp.publicKey));
const ID = await deviceIdOf(spki);
function rawToDer(raw) {
  const int = (b) => { let i = 0; while (i < b.length - 1 && b[i] === 0) i++; let v = b.slice(i); if (v[0] & 0x80) v = Uint8Array.of(0, ...v); return Uint8Array.of(2, v.length, ...v); };
  const r = int(raw.slice(0, 32)), s = int(raw.slice(32));
  return Uint8Array.of(0x30, r.length + s.length, ...r, ...s);
}
async function connectPhone(key = kp) {
  await call("/phone-v3/" + ID, { headers: { Upgrade: "websocket" } });
  const ws = sockets[sockets.length - 1];
  const ch = ws.sent[0];
  assert.equal(ch.type, "challenge");
  const raw = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key.privateKey, helloInput(ID, ORIGIN, ch.nonce)));
  await hub.webSocketMessage(ws, JSON.stringify({ type: "hello", spki: b64u(spki), sig: b64u(rawToDer(raw)) }));
  return ws;
}

// 1. 未开 v3 时全部 404
assert.equal((await worker.fetch(new Request(ORIGIN + "/oauth/" + ID + "/authorize"), { ...env, FDS_V3: "0" })).status, 404);

// 2. 错误签名的握手被关闭
const bad = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const badWs = await connectPhone(bad);
assert.equal(badWs.closed, 4001);

// 3. 正确握手
const phone = await connectPhone();
assert.equal(phone.closed, null);
const welcome = phone.sent.find(m => m.type === "welcome");
assert.ok(welcome && welcome.gen >= 1);
const GEN = welcome.gen;

// 手机端模拟：收到 oauth 请求就按类型回复
const seen = [];
phone.onSend = (m) => {
  if (m.type === "oauth") {
    seen.push(m);
    assert.equal(m.gen, GEN);
    assert.equal(m.resource, ORIGIN + "/mcp-v3/" + ID);
    const reply = { type: "reply", requestId: m.requestId, gen: GEN };
    if (m.kind === "register") Object.assign(reply, { ok: true, client_id: "cli_1" });
    if (m.kind === "submit") Object.assign(reply, m.data.code === "ABCD2345" ? { ok: true, pending: "pend_0123456789abcdef" } : { ok: false, text: "不对", status: 400 });
    if (m.kind === "token") Object.assign(reply, { ok: true, token: { access_token: "a".repeat(43), token_type: "Bearer", expires_in: 900, refresh_token: "r".repeat(43) } });
    if (m.kind === "verify") Object.assign(reply, { ok: m.data.token === "a".repeat(43) });
    queueMicrotask(() => hub.webSocketMessage(phone, JSON.stringify(reply)));
  }
  if (m.type === "call") {
    seen.push(m);
    queueMicrotask(() => hub.webSocketMessage(phone, JSON.stringify({ type: "result", id: m.id, gen: GEN, ok: true, text: "done:" + m.tool })));
  }
};

// 4. 注册
let r = await call("/oauth/" + ID + "/register", { method: "POST", body: JSON.stringify({ client_name: "ChatGPT", redirect_uris: ["https://chatgpt.com/cb"] }) });
assert.equal(r.status, 201);
assert.equal((await r.json()).client_id, "cli_1");

// 5. 授权页
const RES = ORIGIN + "/mcp-v3/" + ID;
const q = new URLSearchParams({ response_type: "code", client_id: "cli_1", redirect_uri: "https://chatgpt.com/cb", code_challenge: "c".repeat(43), code_challenge_method: "S256", state: "st", resource: RES });
r = await call("/oauth/" + ID + "/authorize?" + q);
assert.equal(r.status, 200);
assert.match(r.headers.get("content-security-policy"), /default-src 'none'/);
const dup = new URLSearchParams(q); dup.append("redirect_uri", "https://evil/cb");
assert.equal((await call("/oauth/" + ID + "/authorize?" + dup)).status, 400);
const nores = new URLSearchParams(q); nores.delete("resource");
assert.equal((await call("/oauth/" + ID + "/authorize?" + nores)).status, 400);

const form = (extra) => { const f = new URLSearchParams(q); for (const [k, v] of Object.entries(extra)) f.set(k, v); return f; };
// 不带 Origin 的提交被拒
assert.equal((await call("/oauth/" + ID + "/authorize", { method: "POST", body: form({ pair_code: "ABCD2345" }) })).status, 403);
// 错码
r = await call("/oauth/" + ID + "/authorize", { method: "POST", headers: { Origin: ORIGIN }, body: form({ pair_code: "ZZZZ2345" }) });
assert.equal(r.status, 400);
// 对码 → 等待页 + 会话 cookie
r = await call("/oauth/" + ID + "/authorize", { method: "POST", headers: { Origin: ORIGIN }, body: form({ pair_code: "abcd2345" }) });
assert.equal(r.status, 200);
const cookie = r.headers.get("set-cookie");
assert.match(cookie, /^fds_w=[A-Za-z0-9_-]{43}; Path=\/oauth\/.+; HttpOnly; Secure; SameSite=Strict/);
const sess = cookie.split(";")[0];
const waitBody = new URLSearchParams({ p: "pend_0123456789abcdef" });
const wait = (h) => call("/oauth/" + ID + "/wait", { method: "POST", headers: { Origin: ORIGIN, ...h }, body: waitBody });

// 6. 还没确认：等待；没有 cookie / 别的 cookie：拿不到
assert.equal((await wait({ Cookie: sess })).status, 200);
assert.equal((await wait({})).status, 400);
assert.equal((await wait({ Cookie: "fds_w=" + "x".repeat(43) })).status, 410);
// 旧代次的审批事件无效
await hub.webSocketMessage(phone, JSON.stringify({ type: "oauth_event", op: "approved", pending: "pend_0123456789abcdef", gen: GEN + 99, location: "https://chatgpt.com/cb?code=X&state=st" }));
assert.equal((await wait({ Cookie: sess })).status, 200);
// 手机确认 → 302 回到 AI
await hub.webSocketMessage(phone, JSON.stringify({ type: "oauth_event", op: "approved", pending: "pend_0123456789abcdef", gen: GEN, location: "https://chatgpt.com/cb?code=X&state=st" }));
r = await wait({ Cookie: sess });
assert.equal(r.status, 302);
assert.equal(r.headers.get("location"), "https://chatgpt.com/cb?code=X&state=st");
// 只能拿一次
assert.equal((await wait({ Cookie: sess })).status, 410);

// 7. 换令牌：resource 必填
const tok = (extra) => call("/oauth/" + ID + "/token", { method: "POST", body: new URLSearchParams({ grant_type: "authorization_code", code: "X", redirect_uri: "https://chatgpt.com/cb", code_verifier: "v".repeat(43), client_id: "cli_1", ...extra }) });
r = await tok({});
assert.equal(r.status, 400);
assert.equal((await r.json()).error, "invalid_target");
r = await tok({ resource: RES });
assert.equal(r.status, 200);
assert.equal(r.headers.get("cache-control"), "no-store");
assert.equal((await r.json()).token_type, "Bearer");

// 8. MCP：没凭证 401，错凭证 401，对的可以调工具，工具调用带凭证和代次
const rpc = (auth, body) => call("/mcp-v3/" + ID, { method: "POST", headers: auth ? { Authorization: "Bearer " + auth } : {}, body: JSON.stringify(body) });
r = await rpc(null, { jsonrpc: "2.0", id: 1, method: "initialize", params: {} });
assert.equal(r.status, 401);
assert.match(r.headers.get("www-authenticate"), /resource_metadata="https:\/\/relay\.test\/\.well-known\/oauth-protected-resource\/mcp-v3\//);
assert.equal((await rpc("b".repeat(43), { jsonrpc: "2.0", id: 1, method: "ping" })).status, 401);
r = await rpc("a".repeat(43), { jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "screen_read", arguments: {} } });
assert.equal(r.status, 200);
const out = await r.json();
assert.equal(out.result.content[0].text, "done:screen_read");
const sentCall = seen.filter(m => m.type === "call").pop();
assert.equal(sentCall.auth, "a".repeat(43));
assert.equal(sentCall.gen, GEN);

// 9. 元数据
r = await call("/.well-known/oauth-protected-resource/mcp-v3/" + ID);
assert.equal((await r.json()).resource, RES);
r = await call("/.well-known/oauth-authorization-server/oauth/" + ID);
assert.deepEqual((await r.json()).code_challenge_methods_supported, ["S256"]);

// 10. 新手机连接握手后顶掉旧的
const phone2 = await connectPhone();
assert.equal(phone.closed, 4000);
assert.equal(phone2.closed, null);

console.log("hub ok");

// Simulate the legacy 110s deadline without sleeping or calling a phone.
for (const [phase, expected] of [[null, "未收到手机进度"], ["queued", "排队"],
    ["approval", "等你确认"], ["running", "仍在运行"], ["done", "成功"]]) {
  const ws = new MockWS();
  const h = new PhoneHub({ getWebSockets: () => [ws], getTags: () => ["phone"] }, {});
  const original = globalThis.setTimeout;
  let expire;
  try {
    globalThis.setTimeout = (fn, ms, ...args) => {
      if (ms !== 110000) return original(fn, ms, ...args);
      assert.equal(expire, undefined);
      expire = fn;
      return 123;
    };
    const call = h.fetch(new Request("https://hub/call", {method:"POST",
      body: JSON.stringify({tool:"fds_call", args:{tool:"gh.push"}})}));
    await new Promise(resolve => setImmediate(resolve));
    const {id} = ws.sent[0];
    const send = (w, phase) => h.webSocketMessage(w, JSON.stringify({type:"progress",id,phase}));
    await send(new MockWS(), "running");
    await send(ws, "bogus");
    if (phase) await send(ws, phase);
    if (phase === "running") await send(ws, "approval");
    if (phase === "done") await h.webSocketMessage(ws, JSON.stringify({type:"result", id, ok:true, text:"成功"}));
    else expire();
    const res = await (await call).json();
    assert.equal(res.ok, phase === "done");
    assert.ok(res.text.includes(expected), res.text);
    assert.equal(h.pending.size, 0);
    await send(ws, "running");
    assert.equal(h.pending.size, 0);
  } finally { globalThis.setTimeout = original; }
}
