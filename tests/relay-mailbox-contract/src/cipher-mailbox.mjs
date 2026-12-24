// Disconnected, bounded pull transport for inner TLS bytes.
// One slot per direction; no push/send queue and no unbounded pending fetches.
// Role capabilities are trusted in-process object references, not wire tokens.
// A future HTTP adapter must authenticate admission, bind exact sessions, cap
// body sizes BEFORE allocation, and serialize operations. No production route.
export class CipherMailbox {
  #phone;
  #client;
  #clock;
  #started;
  #last;
  #idle;
  #closed = false;
  #bytes = 0;
  #frames = 0;
  #directions = [
    { next: 1, acked: 0, pending: null },
    { next: 1, acked: 0, pending: null }
  ];
  constructor(phone, client, clock) {
    if (!phone || !client || phone === client ||
        typeof phone !== "object" || typeof client !== "object" || typeof clock !== "function")
      throw new TypeError("invalid mailbox endpoints");
    this.#phone = phone;
    this.#client = client;
    this.#clock = clock;
    this.#started = this.#last = this.#idle = clock();
    if (!Number.isSafeInteger(this.#started) || this.#started < 0)
      throw new TypeError("invalid clock");
  }
  get closed() { return this.#closed; }
  hasRole(owner) { return this.#role(owner) >= 0; }
  #role(owner) {
    return owner === this.#phone ? 0 : owner === this.#client ? 1 : -1;
  }
  tick() {
    if (this.#closed) return false;
    let now;
    try { now = this.#clock(); } catch { this.close(); return false; }
    if (!Number.isSafeInteger(now) || now < this.#last ||
        now - this.#started >= 120_000 || now - this.#idle >= 30_000) {
      this.close();
      return false;
    }
    this.#last = now;
    return true;
  }
  // Returns only a stable outcome, never the other endpoint's capability.
  // An accepted frame can be retried if the response was lost. Identical
  // sequence/data is idempotent while pending. Conflicts terminate the session.
  offer(owner, sequence, bytes) {
    const role = this.#role(owner);
    if (role < 0 || !this.tick()) return "denied";
    if (!Number.isSafeInteger(sequence) || sequence < 1 ||
        !(bytes instanceof ArrayBuffer) || bytes.byteLength < 1 || bytes.byteLength > 65_536) {
      this.close();
      return "closed";
    }
    const dir = this.#directions[role];
    if (sequence === dir.acked && sequence > 0) return "already-acked";
    if (dir.pending) {
      if (sequence !== dir.pending.sequence) return "busy";
      const a = new Uint8Array(dir.pending.bytes), b = new Uint8Array(bytes);
      if (a.length !== b.length || a.some((v, i) => v !== b[i])) {
        this.close();
        return "closed";
      }
      return "accepted";
    }
    if (sequence !== dir.next || this.#bytes + bytes.byteLength > 4_194_304 ||
        this.#frames >= 1024) {
      this.close();
      return "closed";
    }
    // Defensive copy: sender cannot mutate bytes after acceptance.
    dir.pending = { sequence, bytes: bytes.slice(0), delivered: false, reads: 0 };
    this.#bytes += bytes.byteLength;
    this.#frames++;
    this.#idle = this.#last;
    return "accepted";
  }
  // A receiver explicitly pulls a single slot. The same sequence may be
  // returned after a lost response; receiver must deduplicate BEFORE feeding TLS.
  // Retries are bounded to avoid repeatedly copying the same payload.
  pull(owner) {
    const role = this.#role(owner);
    if (role < 0 || !this.tick()) return null;
    const slot = this.#directions[1 - role].pending;
    if (!slot) return null;
    if (slot.reads >= 3) {
      this.close();
      return null;
    }
    slot.reads++;
    slot.delivered = true;
    return { sequence: slot.sequence, bytes: slot.bytes.slice(0) };
  }
  // ACK is flow control only, not proof of TLS processing or authorization.
  ack(owner, sequence) {
    const role = this.#role(owner);
    if (role < 0 || !this.tick()) return false;
    const dir = this.#directions[1 - role];
    if (Number.isSafeInteger(sequence) && sequence > 0 && sequence === dir.acked) return true;
    if (!dir.pending || !dir.pending.delivered || sequence !== dir.pending.sequence) {
      this.close();
      return false;
    }
    dir.acked = sequence;
    dir.next = sequence + 1;
    dir.pending = null;
    this.#idle = this.#last;
    return true;
  }
  disconnected(owner) {
    if (this.#role(owner) < 0) return false;
    this.close();
    return true;
  }
  close() {
    if (this.#closed) return;
    this.#closed = true;
    for (const dir of this.#directions) dir.pending = null;
  }
}
