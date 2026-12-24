package app.fds.update

import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.util.Properties

internal interface InstallerPort {
    fun ownSessions(): Set<Int>
    fun createParent(): Int
    fun createChild(pkg: String): Int
    fun open(id: Int): InstallSession
    fun abandon(id: Int)
}
internal interface InstallSession : Closeable {
    fun openWrite(name: String, bytes: Long): OutputStream
    fun fsync(out: OutputStream)
    fun addChild(id: Int)
    fun commit(tx: String)
}
internal interface UpdateStateStore {
    // Missing returns empty properties. Corruption or I/O errors throw, never return empty.
    fun read(): Properties
    fun replace(p: Properties)
}
internal fun interface InstalledPackages { fun snapshot(): Recovery.Pair2 }

internal class Tickets<T: Any> {
    private var current: T? = null
    @Synchronized fun replace(value: T?) { current = value }
    @Synchronized fun discard(value: T): Boolean {
        if (current !== value) return false
        current = null
        return true
    }
    @Synchronized fun consume(value: T) {
        check(current === value) { "这张安装确认已经过期，请重新检查" }
        current = null
    }
}

/** Called only under PairUpdater's monitor, with the admission gate closed. */
internal class PairTransaction(private val installer: InstallerPort, private val state: UpdateStateStore,
                               private val installed: InstalledPackages) {
    companion object {
        fun matches(p: Properties, tx: String?, id: Int): Boolean =
            !tx.isNullOrBlank() && id >= 0 && p.getProperty("pending.tx") == tx &&
            p.getProperty("pending.status") in setOf("committing","unknown") &&
            p.getProperty("pending.session")?.toIntOrNull() == id

        fun cleanup(port: InstallerPort, known: List<Int>): Boolean {
            val ids = (known + port.ownSessions()).distinct()
            for (id in ids.asReversed()) try { port.abandon(id) } catch (_: Exception) { /* verify below */ }
            return port.ownSessions().isEmpty()
        }
    }

    private fun allowed(p: Properties, m: PairRelease.Manifest, base: Recovery.Pair2, minimum: Long) {
        val k = "floor.${m.channel.wire}."
        val floor = if (p.stringPropertyNames().none { it.startsWith(k) }) null else
            PairRelease.Floor(p.getProperty(k+"sequence").toLong(), requireNotNull(p.getProperty(k+"digest")),
                p.getProperty(k+"host").toLong(), p.getProperty(k+"worker").toLong())
        check(base.host.sha != null && base.worker.sha != null && installed.snapshot() == base &&
            PairRelease.allowed(m,floor,base.host.version,base.worker.version,minimum,
                p.getProperty("high.host","0").toLong(),p.getProperty("high.worker","0").toLong())) {
            "已装版本或更新下限变化，请重新检查"
        }
    }

    fun submit(tx: String, m: PairRelease.Manifest, base: Recovery.Pair2, minimum: Long,
               host: File?, worker: File?, reopen: () -> Unit) {
        val ids = arrayListOf<Int>()
        var preparing = false
        var attempted = false
        try {
            val p = state.read()
            check(p.stringPropertyNames().none { it.startsWith("pending.") } && installer.ownSessions().isEmpty())
            allowed(p,m,base,minimum)
            fun target(a: PairRelease.Artifact) = Recovery.Snap(a.versionCode,a.sha256)
            check((host != null) == (base.host != target(m.host)) &&
                (worker != null) == (base.worker != target(m.worker)) && (host != null || worker != null))
            fun put(k: String, v: String) { p.setProperty("pending.$k",v) }
            put("tx",tx); put("status","preparing"); put("sessions","")
            put("channel",m.channel.wire); put("sequence",m.sequence.toString()); put("digest",m.digest)
            put("target.host",target(m.host).wire()); put("target.worker",target(m.worker).wire())
            put("base.host",base.host.wire()); put("base.worker",base.worker.wire())
            put("created",System.currentTimeMillis().toString())
            preparing = true
            state.replace(p)
            fun record(id: Int): Int {
                check(id >= 0 && id !in ids)
                ids += id
                put("sessions",ids.joinToString(","))
                state.replace(p)
                return id
            }
            val parentId = record(installer.createParent())
            installer.open(parentId).use { parent ->
                for ((a,f) in listOf(m.host to host,m.worker to worker)) {
                    if (f == null) continue
                    val childId = record(installer.createChild(a.packageName))
                    installer.open(childId).use { child ->
                        child.openWrite(a.packageName + ".apk",a.bytes).use { out ->
                            f.inputStream().use { PairRelease.copyVerified(a,it,out) }
                            child.fsync(out)
                        }
                    }
                    parent.addChild(childId)
                }
                check(installer.ownSessions() == ids.toSet())
                val disk = state.read()
                check(disk == p)
                allowed(disk,m,base,minimum)
                put("session",parentId.toString()); put("status","committing")
                state.replace(p)
                attempted = true
                parent.commit(tx)
            }
        } catch (e: Exception) {
            if (attempted) {
                try {
                    val p = state.read()
                    if (matches(p,tx,ids.first())) {
                        p.setProperty("pending.status","unknown")
                        state.replace(p)
                    }
                } catch (failure: Exception) { e.addSuppressed(failure) }
            } else {
                try {
                    val p = state.read()
                    val owner = p.getProperty("pending.tx")
                    check(owner == null || (preparing && owner == tx))
                    if (preparing) check(cleanup(installer,ids)) else check(installer.ownSessions().isEmpty())
                    if (owner == tx) {
                        p.stringPropertyNames().filter { it.startsWith("pending.") }.forEach { p.remove(it) }
                        state.replace(p)
                    }
                    check(state.read().stringPropertyNames().none { it.startsWith("pending.") })
                    check(installer.ownSessions().isEmpty())
                    reopen()
                } catch (failure: Exception) {
                    e.addSuppressed(failure)
                    throw IllegalStateException("清理未确认，任务保持暂停，请重新核实",e)
                }
            }
            throw e
        }
    }
}
