import { exchangeMailbox, MAX_ENVELOPE } from "./cipher-mailbox-wire.mjs";

// Create only AFTER admission, with a server-owned role object. This is not
// a public route or authentication middleware. One body reader per role.
export function createMailboxHttpAdapter(mailbox, role) {
  if (!mailbox.hasRole(role)) throw new TypeError("invalid admitted role");
  let busy = false;
  const response = (bytes, status = 200) => new Response(bytes, {
    status,
    headers: {
      "Content-Type": "application/octet-stream",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff"
    }
  });
  const denied = status => response(Uint8Array.of(6), status);
  return async request => {
    if (busy) return denied(409);
    if (!mailbox.tick()) return denied(410);
    if (request.method !== "POST" ||
        request.headers.get("content-type") !== "application/octet-stream" ||
        ![null, "identity"].includes(request.headers.get("content-encoding")) ||
        !request.body) return denied(400);
    const length = request.headers.get("content-length");
    if (length !== null && (!/^[1-9][0-9]{0,4}$/.test(length) ||
        Number(length) > MAX_ENVELOPE)) return denied(413);
    busy = true;
    let reader;
    try {
      reader = request.body.getReader();
      const buffer = new Uint8Array(MAX_ENVELOPE);
      let used = 0;
      let chunks = 0;
      while (true) {
        if (request.signal.aborted || !mailbox.tick()) return denied(410);
        const { done, value } = await reader.read();
        if (request.signal.aborted || !mailbox.tick()) return denied(410);
        if (done) break;
        if (!(value instanceof Uint8Array) || !value.length ||
            value.length > MAX_ENVELOPE - used || ++chunks > 1024) return denied(413);
        buffer.set(value, used);
        used += value.length;
      }
      if (!used || (length !== null && Number(length) !== used)) return denied(400);
      return response(exchangeMailbox(mailbox, role, buffer.buffer.slice(0, used)));
    } catch { return denied(400); }
    finally {
      // Do not await an untrusted/stalled stream cancellation.
      if (reader) {
        try { reader.cancel().catch(() => {}); } catch {}
        try { reader.releaseLock(); } catch {}
      }
      busy = false;
    }
  };
}
