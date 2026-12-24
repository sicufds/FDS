// node tests/v3.mjs
import assert from "node:assert/strict";
import { verifyHello, deviceIdOf, derToRaw, helloInput, readTxn, Counter, b64u, unb64u, esc } from "./v3.mjs";

function rawToDer(raw) {
  const int = (b) => { let i = 0; while (i < b.length - 1 && b[i] === 0) i++; let v = b.slice(i); if (v[0] & 0x80) v = Uint8Array.of(0, ...v); return Uint8Array.of(2, v.length, ...v); };
  const r = int(raw.slice(0, 32)), s = int(raw.slice(32));
  return Uint8Array.of(0x30, r.length + s.length, ...r, ...s);
}

const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const spki = new Uint8Array(await crypto.subtle.exportKey("spki", kp.publicKey));
const id = await deviceIdOf(spki);
assert.match(id, /^[A-Za-z0-9_-]{32}$/);
const origin = "https://relay.example";
const nonce = b64u(crypto.getRandomValues(new Uint8Array(32)));
const raw = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, kp.privateKey, helloInput(id, origin, nonce)));
const der = rawToDer(raw);
assert.deepEqual(derToRaw(der), raw);

// 正确握手通过
assert.equal(await verifyHello(id, origin, nonce, b64u(spki), b64u(der)), true);
// 换 nonce / origin / 房间号都不行
assert.equal(await verifyHello(id, origin, nonce + "x", b64u(spki), b64u(der)), false);
assert.equal(await verifyHello(id, "https://evil.example", nonce, b64u(spki), b64u(der)), false);
const other = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const spki2 = new Uint8Array(await crypto.subtle.exportKey("spki", other.publicKey));
// 别人的公钥抢不了这个房间
assert.equal(await verifyHello(id, origin, nonce, b64u(spki2), b64u(der)), false);
// 乱码不抛异常
assert.equal(await verifyHello(id, origin, nonce, "!!", "??"), false);

// /authorize 参数
const res = origin + "/mcp-v3/" + id;
const good = { response_type: "code", client_id: "c1", redirect_uri: "https://chatgpt.com/cb", code_challenge: "a".repeat(43),
  code_challenge_method: "S256", state: "s", resource: res, scope: "fds:invoke" };
assert.ok(readTxn(good, res));
assert.equal(readTxn({ ...good, code_challenge_method: "plain" }, res), null);
assert.equal(readTxn({ ...good, redirect_uri: "http://x" }, res), null);
assert.equal(readTxn({ ...good, resource: origin + "/mcp-v3/other" }, res), null);

// 次数
const c = new Counter();
for (let i = 0; i < 5; i++) assert.ok(c.hit("k", 5, 1000));
assert.equal(c.hit("k", 5, 1000), false);
assert.ok(c.hit("k", 5, 62000));

assert.equal(esc('<a href="x">'), "&lt;a href=&quot;x&quot;&gt;");
assert.deepEqual(unb64u(b64u(Uint8Array.of(1, 2, 250))), Uint8Array.of(1, 2, 250));
console.log("v3 ok");

{
const res = "https://r/mcp-v3/x";
const q = new URLSearchParams({ response_type: "code", client_id: "c", redirect_uri: "https://a/cb", code_challenge: "b".repeat(43), code_challenge_method: "S256", state: "s", resource: res });
assert.ok(readTxn(q, res));
const dup = new URLSearchParams(q); dup.append("redirect_uri", "https://evil/cb");
assert.equal(readTxn(dup, res), null);
const nores = new URLSearchParams(q); nores.delete("resource");
assert.equal(readTxn(nores, res), null);
const c2 = new Counter();
for (let i = 0; i < 5100; i++) c2.hit("k" + i, 5, 0);
assert.equal(c2.hit("k0", 1, 1000), false);
console.log("v3 dup/resource/counter ok");
}
