package app.fds.update

import java.io.*
import java.util.Properties
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairTransactionTest {
    @get:Rule val folder = TemporaryFolder()
    private val fixture by lazy { PairReleaseTest.fixture() }
    private val base = Recovery.Pair2(Recovery.Snap(400,"a".repeat(64)),Recovery.Snap.MISSING)
    private class Death : Error()
    private class FakeInstaller : InstallerPort {
        val sessions = linkedMapOf<Int,ByteArrayOutputStream>()
        val children = mutableListOf<Int>()
        var attempts = 0
        var accepted = 0
        var stubborn = false
        var hook: (String) -> Unit = {}
        override fun ownSessions() = sessions.keys.toSet()
        private fun create(): Int {
            val id = sessions.size+1
            hook("create$id")
            sessions[id] = ByteArrayOutputStream()
            hook("created$id")
            return id
        }
        override fun createParent() = create()
        override fun createChild(pkg: String) = create()
        override fun abandon(id: Int) { if (!stubborn) sessions.remove(id) }
        override fun open(id: Int): InstallSession {
            hook("open$id")
            val target = sessions.getValue(id)
            return object : InstallSession {
                override fun openWrite(name: String, bytes: Long): OutputStream {
                    hook("stream$id")
                    return object : OutputStream() {
                        override fun write(b: Int) { target.write(b); hook("write$id") }
                    }
                }
                override fun fsync(out: OutputStream) { hook("sync$id") }
                override fun addChild(id: Int) { children += id; hook("add$id") }
                override fun commit(tx: String) {
                    attempts++
                    hook("commit")
                    check(children == listOf(2,3))
                    accepted++
                    hook("accepted")
                }
                override fun close() { hook("close$id") }
            }
        }
    }
    private class FaultStore : UpdateStateStore {
        var disk = Properties().apply { setProperty("high.host","400") }
        var writes = 0
        var hook: (String) -> Unit = {}
        override fun read() = disk.clone() as Properties
        override fun replace(p: Properties) {
            writes++
            hook("before$writes")
            disk = p.clone() as Properties
            hook("after$writes")
        }
    }
    private inner class Run {
        val port = FakeInstaller()
        val store = FaultStore()
        var installed = base
        var closed = true
        val host = folder.newFile().apply { writeBytes(fixture.second) }
        val worker = folder.newFile().apply { writeBytes(fixture.second) }
        fun submit() = PairTransaction(port,store,InstalledPackages { installed })
            .submit("tx",fixture.first,base,1,host,worker) { closed = false }
        fun failAt(name: String) {
            port.hook = { if (it == name) throw IOException(name) }
            store.hook = port.hook
        }
        fun rejected() {
            assertTrue(runCatching { submit() }.exceptionOrNull() is Exception)
            assertEquals(0,port.attempts)
            assertEquals("400",store.disk["high.host"])
        }
        fun cleared() {
            assertFalse(closed)
            assertTrue(port.sessions.isEmpty())
            assertEquals(setOf("high.host"),store.disk.stringPropertyNames())
        }
    }
    @Test fun t01t02RaceAndStaleTicket() {
        val r = Run()
        val tickets = Tickets<Any>()
        val old = Any()
        val now = Any()
        tickets.replace(old)
        tickets.replace(now)
        assertTrue(runCatching { tickets.consume(old) }.isFailure)
        val start = CyclicBarrier(2)
        val ok = AtomicInteger()
        val threads = List(2) { kotlin.concurrent.thread {
            start.await(5,java.util.concurrent.TimeUnit.SECONDS)
            if (runCatching { tickets.consume(now); r.submit() }.isSuccess) ok.incrementAndGet()
        } }
        threads.forEach { it.join(5000); assertFalse(it.isAlive) }
        assertEquals(1,ok.get())
        assertEquals(1,r.port.attempts)
        assertEquals(1,r.port.accepted)
        assertTrue(r.closed)
        assertEquals("committing",r.store.disk["pending.status"])
        for (i in 2..3) assertArrayEquals(fixture.second,r.port.sessions.getValue(i).toByteArray())
    }
    @Test fun t03t11VersionsAndFloor() {
        Run().apply { installed = base.copy(host = Recovery.Snap(400,"b".repeat(64))); rejected(); cleared() }
        Run().apply {
            store.disk["high.worker"]="3"
            rejected()
            assertEquals("3",store.disk["high.worker"])
        }
        Run().apply {
            val p = store.disk
            p["floor.stable.sequence"]="7"
            p["floor.stable.digest"]="f".repeat(64)
            p["floor.stable.host"]="407"
            p["floor.stable.worker"]="2"
            rejected()
            assertEquals("7",store.disk["floor.stable.sequence"])
        }
        Run().apply {
            port.hook = { if (it == "add3") installed = base.copy(worker = Recovery.Snap(1,"c".repeat(64))) }
            rejected(); cleared()
        }
    }
    @Test fun t04Stream() {
        for (bytes in listOf(fixture.second.copyOf(3),fixture.second + 0.toByte(),ByteArray(fixture.second.size)))
            Run().apply { worker.writeBytes(bytes); rejected(); cleared() }
    }
    @Test fun t05Failures() {
        val points = (1..3).flatMap { listOf("create$it","created$it","open$it") } +
            (2..3).flatMap { listOf("stream$it","write$it","sync$it","add$it","close$it") } +
            (1..5).flatMap { listOf("before$it","after$it") }
        for (point in points) Run().apply { failAt(point); rejected(); cleared() }
    }
    @Test fun t05UntrackedAndUnremovable() {
        Run().apply {
            port.stubborn = true
            failAt("created2")
            rejected()
            assertTrue(closed)
            assertEquals("preparing",store.disk["pending.status"])
            assertEquals(setOf(1,2),port.ownSessions())
            assertFalse(PairTransaction.cleanup(port,listOf(1)))
            port.stubborn = false
            assertTrue(PairTransaction.cleanup(port,listOf(1)))
            assertTrue(port.sessions.isEmpty())
        }
    }
    @Test fun t06NeverRetry() {
        for (point in listOf("commit","accepted","close1")) Run().apply {
            failAt(point)
            assertTrue(runCatching { submit() }.isFailure)
            assertEquals("unknown",store.disk["pending.status"])
            assertEquals(if (point=="commit") 0 else 1,port.accepted)
            assertTrue(runCatching { submit() }.isFailure)
            assertEquals(1,port.attempts)
            assertTrue(closed)
            assertEquals(setOf(1,2,3),port.ownSessions())
        }
    }
    @Test fun t07Receipts() {
        val r = Run()
        r.submit()
        val p = r.store.read()
        assertTrue(PairTransaction.matches(p,"tx",1))
        assertFalse(PairTransaction.matches(p,"old",1))
        assertFalse(PairTransaction.matches(p,"tx",2))
        p["pending.status"]="preparing"
        assertFalse(PairTransaction.matches(p,"tx",1))
        p.remove("pending.session")
        assertFalse(PairTransaction.matches(p,"tx",-1))
    }
    @Test fun t12CleanupRecordFailure() {
        for (point in listOf("before3","after3")) Run().apply {
            failAt(point)
            port.hook = { if (it=="open1") throw IOException() }
            rejected()
            assertTrue(closed)
            assertTrue(port.sessions.isEmpty())
        }
    }
    @Test fun t14DeathBeforeIdPersisted() {
        for (id in 1..3) Run().apply {
            port.hook = { if (it=="created$id") throw Death() }
            assertTrue(runCatching { submit() }.exceptionOrNull() is Death)
            assertTrue(closed)
            assertEquals("preparing",store.read()["pending.status"])
            assertEquals(0,port.attempts)
            val known = store.read().getProperty("pending.sessions").split(',').mapNotNull { it.toIntOrNull() }
            assertFalse(id in known)
            assertTrue(PairTransaction.cleanup(port,known))
            assertTrue(port.sessions.isEmpty())
        }
    }
    @Test fun t12SchemaRejectsInconsistentFields() {
        val r = Run()
        r.submit()
        val p = r.store.read()
        p["pending.tx"] = java.util.UUID.randomUUID().toString()
        assertTrue(UpdateRecord.valid(p))
        for ((key,value) in mapOf("pending.sessions" to "1,2,2","pending.session" to "2",
            "pending.status" to "done","pending.base.host" to "400:?",
            "pending.channel" to "other","pending.target.worker" to "0:-",
            "high.host" to "-1","floor.preview.sequence" to "8","pending.tx" to "",
            "pending.digest" to "bad","pending.extra" to "unexpected")) {
            val bad = p.clone() as Properties
            bad[key] = value
            assertFalse(key,UpdateRecord.valid(bad))
        }
        for (k in p.stringPropertyNames().filter { it.startsWith("pending.") }) {
            val bad = p.clone() as Properties
            bad.remove(k)
            assertFalse(k,UpdateRecord.valid(bad))
        }
        assertTrue(UpdateRecord.valid(Properties()))
    }
    @Test fun t13OriginalSurvivesArchiveAndLateApproval() {
        val f = folder.newFile()
        val bad = "damaged".toByteArray()
        f.writeBytes(bad)
        val port = FakeInstaller()
        port.createParent()
        assertTrue(runCatching { UpdateRecord.archiveCorrupt(f,bad,port) }.isFailure)
        port.abandon(1)
        assertTrue(runCatching { UpdateRecord.archiveCorrupt(f,byteArrayOf(),port) }.isFailure)
        val copy = UpdateRecord.archiveCorrupt(f,bad,port)
        assertArrayEquals(bad,f.readBytes())
        assertArrayEquals(bad,copy.readBytes())
        f.writeText("new")
        assertArrayEquals(bad,copy.readBytes())
    }
}
