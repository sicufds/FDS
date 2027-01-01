package app.fds.relay.pair

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Phone-only identity service. A successful verify never grants tool access. */
internal class PairingCore(
    val resource: String,
    private val store: Store,
    private val wall: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    /** 写进活动日志。只写发生了什么，不带任何凭据。 */
    private val note: (String) -> Unit = {}
) {
    interface Store {
        fun load(): List<Connection>
        fun save(rows: List<Connection>)
    }
    class Connection(val id: String, val clientId: String, val resource: String, val name: String,
                     val created: Long, val last: Long, val hash: String, val used: List<String>,
                     /** 换出现在这一份时用的是哪一把（只存哈希）；对方用过新的一份以后清空。 */
                     val from: String = "")
    class Identity(val id: String, val name: String, val created: Long, val last: Long)
    class Txn(val clientId: String, val redirect: String, val challenge: String, val resource: String,
              val state: String, val scope: String)
    class Pending(val id: String, val name: String, val txn: Txn, val until: Long)
    class Tokens(val access: String, val refresh: String)
    class Decision(val txn: Txn, val code: String?)
    class Session(val gen: Long)
    private class Client(val name: String, val redirects: Set<String>, val until: Long)
    private class Grant(val p: Pending, val until: Long)
    private class Access(val id: String, val until: Long)
    private class Rotated(val id: String, val tokens: Tokens, val until: Long)
    private val random = SecureRandom()
    private val clients = mutableMapOf<String, Client>()
    private val codes = mutableMapOf<String, Grant>()
    private val access = mutableMapOf<String, Access>()
    // 只在内存里，不落盘：刚被换掉的钥匙 -> 换出来的那一份
    private val rotated = mutableMapOf<String, Rotated>()
    private var session: Session? = null
    private var pair: String? = null
    private var until = 0L
    private var failures = 0
    private var waiting: Pending? = null
    private var rows = emptyList<Connection>()
    private var broken = false
    private var lastTime = 0L
    private var lastTick = 0L

    init {
        val uri = URI(resource)
        require(https(resource) && uri.rawQuery == null && uri.rawPath.matches(Regex("/mcp-v3/[A-Za-z0-9_-]{32}")))
        val loaded = store.load()
        require(loaded.size <= MAX_CONNECTIONS && loaded.distinctBy { it.id }.size == loaded.size)
        val seen = hashSetOf<String>()
        for (c in loaded) {
            require(c.resource == resource && valid(c.id) && valid(c.clientId) && c.name == label(c.name))
            require(c.created in 1..c.last && c.used.size <= ROTATIONS)
            require((c.used + c.hash).all { valid(it) && seen.add(it) })
            require(c.from.isEmpty() || c.from in c.used)
            lastTime = maxOf(lastTime, c.last)
        }
        rows = loaded.toList()
        tick()
    }

    private fun tick(): Long {
        check(!broken)
        val n = elapsed()
        // 自动校时会把系统时间往回拨。配对的时间只往前走：拨回去时按开机计时接着算，不停用服务，期限也不会因此变长
        val now = maxOf(wall(), if (n >= lastTick && lastTick > 0) lastTime + (n - lastTick) else lastTime)
        if (n < lastTick || now !in 1..Long.MAX_VALUE - FAMILY ||
            n > Long.MAX_VALUE - FAMILY) {
            broken = true
            error("配对时钟异常")
        }
        lastTime = now
        lastTick = n
        if (n >= until) pair = null
        if (waiting?.let { n >= it.until } == true) waiting = null
        clients.entries.removeAll { n >= it.value.until }
        codes.entries.removeAll { n >= it.value.until }
        access.entries.removeAll { n >= it.value.until }
        rotated.entries.removeAll { n >= it.value.until }
        return n
    }

    private fun active(c: Connection) = lastTime - c.created < FAMILY && lastTime - c.last < IDLE
    private fun persist(next: List<Connection>) {
        broken = true
        store.save(next)
        rows = next
        broken = false
    }

    private fun clearFlow() {
        pair = null
        waiting = null
        codes.clear()
    }

    // Identity comparison also handles a hub restarting its numeric generation at 1.
    @Synchronized fun open(gen: Long): Session {
        require(gen > 0)
        tick()
        clearFlow()
        return Session(gen).also { session = it }
    }

    @Synchronized fun close(s: Session) {
        if (s === session) { clearFlow(); session = null }
    }

    @Synchronized fun register(s: Session, name: String, redirects: List<String>): String? {
        val n = tick()
        if (session !== s || clients.size >= 64 || redirects.size !in 1..5 ||
            !redirects.all { https(it) && URI(it).rawQuery == null }) return null
        val id = token()
        clients[id] = Client(label(name), redirects.toSet(), n + 3_600_000)
        return id
    }

    @Synchronized fun newCode(s: Session): String {
        val n = tick()
        check(session === s)
        waiting = null
        failures = 0
        until = n + 120_000
        return String(CharArray(8) { ALPHABET[random.nextInt(ALPHABET.length)] }).also { pair = it }
    }

    @Synchronized fun codeActive(value: String): Boolean {
        tick()
        return value == pair
    }

    @Synchronized fun cancelCode() { pair = null; waiting = null }

    @Synchronized fun submit(s: Session, input: String, tx: Txn): String? {
        val n = tick()
        if (session !== s) return null
        // 登记只在内存里存一小时，AI 那边却会一直用同一个编号：过期或 FDS 重启后，配对码再对也过不了。
        // 登记本来就不需要授权（谁都能登记任何回调地址），所以不认识的编号按回调站点当新来的处理；
        // 真正的把关是一次性配对码 + 手机上确认，确认框里会显示回调站点。
        val c = clients[tx.clientId] ?: if (valid(tx.clientId) && https(tx.redirect) && URI(tx.redirect).rawQuery == null)
            Client(label(URI(tx.redirect).host), setOf(tx.redirect), n) else return null
        if (tx.redirect !in c.redirects || tx.resource != resource || tx.scope != SCOPE ||
            !valid(tx.challenge) || tx.state.length > 512 || tx.state.any { it.isISOControl() }) return null
        val expected = pair ?: return null
        if (input.length != 8 || !MessageDigest.isEqual(expected.toByteArray(), input.toByteArray())) {
            if (++failures >= 5) pair = null
            return null
        }
        pair = null
        return token().also { waiting = Pending(it, c.name, tx, n + 120_000) }
    }

    @Synchronized fun pending(): Pending? { tick(); return waiting }

    /** Only the local authenticated action may pass approve=true. The callback holds the original Session. */
    @Synchronized fun decide(s: Session, id: String, approve: Boolean): Decision? {
        val n = tick()
        val p = waiting ?: return null
        if (session !== s || p.id != id) return null
        waiting = null
        if (!approve) return Decision(p.txn, null)
        if (codes.size >= 8 || rows.count(::active) >= MAX_CONNECTIONS) return null
        val code = token()
        codes[sha(code)] = Grant(p, n + 60_000)
        return Decision(p.txn, code)
    }

    @Synchronized fun exchange(s: Session, code: String, clientId: String, redirect: String,
                               verifier: String, audience: String): Tokens? {
        val n = tick()
        if (s !== session || !valid(code)) return null
        val g = codes.remove(sha(code)) ?: return null
        val tx = g.p.txn
        if (clientId != tx.clientId || redirect != tx.redirect || audience != resource ||
            !VERIFIER.matches(verifier) || !MessageDigest.isEqual(sha(verifier).toByteArray(),
                tx.challenge.toByteArray()) || rows.count(::active) >= MAX_CONNECTIONS) return null
        return issue(token(), clientId, g.p.name, lastTime, emptyList(), n)
    }

    private fun issue(id: String, client: String, name: String, created: Long, used: List<String>, n: Long, from: String = ""): Tokens {
        val t = Tokens(token(), token())
        val row = Connection(id, client, resource, name, created, lastTime, sha(t.refresh), used, from)
        persist(rows.filter { active(it) && it.id != id } + row)
        access.entries.removeAll { it.value.id == id || rows.none { c -> c.id == it.value.id } }
        access[sha(t.access)] = Access(id, n + 900_000)
        return t
    }

    @Synchronized fun refresh(s: Session, refresh: String, clientId: String, audience: String): Tokens? {
        val n = tick()
        if (session !== s || !valid(refresh) || audience != resource) return null
        val hash = sha(refresh)
        val old = rows.firstOrNull { hash in it.used }
        if (old != null) {
            // 同一个 AI 的几个对话会同时拿同一把钥匙来换；或者换好了但回复在路上丢了。
            // 60 秒内、同一个客户端、且只落后一步：给回同一份，不当成盗用。其余情况照旧整个撤销。
            val r = rotated[hash]
            if (r != null && r.id == old.id && old.clientId == clientId && active(old) &&
                old.hash == sha(r.tokens.refresh)) return r.tokens
            // 新的一份发出去了，对方却从没用过，又拿同一把旧的来换：是回复在路上丢了，或 FDS 正好被系统关闭。
            // 重新发一份，丢掉的那份作废；谁要是再拿丢掉的那份来用，仍然整个撤销。
            if (old.from == hash && old.clientId == clientId && active(old) && old.used.size < ROTATIONS) {
                note("「${old.name}」上次更换登录凭据未完成，已重新发放")
                return issue(old.id, clientId, old.name, old.created, old.used + old.hash, n, hash)
                    .also { rotated[hash] = Rotated(old.id, it, n + ROTATE_GRACE) }
            }
            revoke(old.id)
            note("「${old.name}」使用了已失效的登录凭据，已自动撤销，需重新配对")
            return null
        }
        val c = rows.firstOrNull { it.hash == hash } ?: return null
        if (c.clientId != clientId) return null
        if (!active(c) || c.used.size >= ROTATIONS) { revoke(c.id); note("「${c.name}」的配对已到期，需重新配对"); return null }
        return issue(c.id, clientId, c.name, c.created, c.used + c.hash, n, c.hash)
            .also { rotated[hash] = Rotated(c.id, it, n + ROTATE_GRACE) }
    }

    @Synchronized fun verify(s: Session, bearer: String, audience: String): String? {
        tick()
        if (session !== s || audience != resource || !valid(bearer)) return null
        val id = access[sha(bearer)]?.id ?: return null
        val row = rows.singleOrNull { it.id == id && active(it) } ?: return null
        // 对方已经在用新的一份：从现在起，旧的再出现就是不该有的
        if (row.from.isNotEmpty()) persist(rows.map { if (it !== row) it else
            Connection(it.id, it.clientId, it.resource, it.name, it.created, it.last, it.hash, it.used) })
        return id
    }

    /** A reference to the exact access record, never the bearer. */
    internal inner class Lease internal constructor(
        val connectionId: String, val clientId: String, val name: String,
        private val checkRecord: () -> Boolean
    ) {
        fun live() = synchronized(this@PairingCore) {
            tick()
            checkRecord()
        }

        // Linearize the last check and the nonblocking socket enqueue with revoke/rotate.
        fun deliver(send: () -> Unit): Boolean = synchronized(this@PairingCore) {
            if (!live()) false else { send(); true }
        }
    }

    @Synchronized fun lease(s: Session, bearer: String, audience: String): Lease? {
        val id = verify(s, bearer, audience) ?: return null
        val key = sha(bearer)
        val record = access.getValue(key)
        val row = rows.single { it.id == id }
        return Lease(id, row.clientId, row.name) {
            session === s && access[key] === record && rows.any { it === row && active(it) }
        }
    }

    @Synchronized fun connections(): List<Identity> {
        tick()
        return rows.filter(::active).map { Identity(it.id, it.name, it.created, it.last) }
    }

    @Synchronized fun revoke(id: String) {
        tick()
        if (rows.none { it.id == id }) return
        persist(rows.filterNot { it.id == id })
        access.entries.removeAll { it.value.id == id }
        rotated.entries.removeAll { it.value.id == id }
    }

    @Synchronized fun revokeAll() {
        tick()
        clearFlow()
        clients.clear()
        access.clear()
        rotated.clear()
        persist(emptyList())
    }

    private fun token() = encode(ByteArray(32).also { random.nextBytes(it) })
    companion object {
        const val SCOPE = "fds:invoke"
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val FAMILY = 30L * 86400000
        private const val IDLE = 7L * 86400000
        private const val ROTATIONS = 1024
        private const val ROTATE_GRACE = 60_000L
        private const val MAX_CONNECTIONS = 32
        private val VERIFIER = Regex("[A-Za-z0-9._~-]{43,128}")
        private val TOKEN = Regex("[A-Za-z0-9_-]{43}")
        private fun valid(v: String) = TOKEN.matches(v)
        private fun encode(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun sha(v: String) = encode(MessageDigest.getInstance("SHA-256").digest(v.toByteArray()))
        private fun label(name: String) = name.filter { !it.isISOControl() &&
            Character.getType(it) != Character.FORMAT.toInt() && !it.isSurrogate() }.take(80).ifBlank { "外部 AI" }
        private fun https(v: String): Boolean = try {
            val u = URI(v)
            v.length <= 2048 && u.scheme == "https" && !u.host.isNullOrBlank() &&
                u.rawUserInfo == null && u.rawFragment == null && (u.port == -1 || u.port in 1..65535)
        } catch (_: Exception) { false }
    }
}
