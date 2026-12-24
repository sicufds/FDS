// Binary adapter for an already admitted mailbox role. No HTTP route,
// credential issuance or role lookup here. Never use a caller-supplied role.
export const MAX_ENVELOPE = 65541;
const reply = code => Uint8Array.of(code).buffer;
export function exchangeMailbox(mailbox, role, request) {
  if (!(request instanceof ArrayBuffer) || request.byteLength < 1 ||
      request.byteLength > MAX_ENVELOPE || !mailbox.hasRole(role) || !mailbox.tick()) return reply(6);
  const bytes = new Uint8Array(request);
  const op = bytes[0];
  if (op === 2) {
    if (bytes.length !== 1) return reply(6);
    // Caller must already be bound to the exact role before invoking this.
    const frame = mailbox.pull(role);
    if (mailbox.closed) return reply(6);
    if (!frame) return reply(3);
    const out = new Uint8Array(5 + frame.bytes.byteLength);
    out[0] = 4;
    new DataView(out.buffer).setUint32(1, frame.sequence);
    out.set(new Uint8Array(frame.bytes), 5);
    return out.buffer;
  }
  if ((op !== 1 && op !== 3) || bytes.length < 5) return reply(6);
  const seq = new DataView(request).getUint32(1);
  if (seq < 1 || seq > 1024) return reply(6);
  if (op === 1) {
    if (bytes.length < 6) return reply(6);
    const status = mailbox.offer(role, seq, request.slice(5));
    return reply(status === "accepted" ? 1 : status === "already-acked" ? 2 : 6);
  }
  if (bytes.length !== 5) return reply(6);
  return reply(mailbox.ack(role, seq) ? 5 : 6);
}
