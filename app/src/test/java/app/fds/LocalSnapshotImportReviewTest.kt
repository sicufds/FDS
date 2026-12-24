package app.fds

import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalSnapshotBroker
import app.fds.relay.LocalSnapshotImportReview
import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class LocalSnapshotImportReviewTest {
    private var now = 1000L
    private val grants = LocalGrantGate({ 1000L }, "import-test")
    private val broker = LocalSnapshotBroker(grants)
    private val review = LocalSnapshotImportReview(broker) { now }

    @Test fun onlyExactTicketAndDisplayedContentCanImport() {
        val ticket = requireNotNull(review.begin())
        assertNull(review.begin())
        val data = byteArrayOf(1, 2, 3)
        val p = requireNotNull(review.stage(ticket, data))
        data.fill(9)
        assertEquals(3, p.size)
        assertEquals("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81", p.sha256)
        assertTrue(broker.inventoryLocally().isEmpty())
        assertNull(review.confirm(LocalSnapshotImportReview.Ticket(), p))
        val id = requireNotNull(review.confirm(ticket, p))
        assertEquals(mapOf(id to 3), broker.inventoryLocally())
        assertNull(review.confirm(ticket, p))
        assertTrue(grants.listLocally().isEmpty())
    }

    @Test fun mismatchedPreviewCancelsWithoutImport() {
        val ticket = requireNotNull(review.begin())
        val p = requireNotNull(review.stage(ticket, byteArrayOf(1)))
        assertNull(review.confirm(ticket, p.copy(size = 2)))
        assertFalse(review.active(ticket))
        assertNull(review.confirm(ticket, p))
        assertTrue(broker.inventoryLocally().isEmpty())
    }

    @Test fun cancelledExpiredOrClosedTicketsCannotDeliverLateBytes() {
        val a = requireNotNull(review.begin())
        review.cancel(a)
        val b = requireNotNull(review.begin())
        assertNull(review.stage(a, byteArrayOf(1)))
        assertTrue(review.active(b))
        val p = requireNotNull(review.stage(b, byteArrayOf(2)))
        now += 120_000
        assertNull(review.confirm(b, p))
        val c = requireNotNull(review.begin())
        review.close()
        assertNull(review.stage(c, byteArrayOf(3)))
        assertNull(review.begin())
        assertTrue(broker.inventoryLocally().isEmpty())
    }

    @Test fun clockRollbackPermanentlyClosesReview() {
        val ticket = requireNotNull(review.begin())
        now += 100
        assertTrue(review.active(ticket))
        now--
        assertNull(review.stage(ticket, byteArrayOf(1)))
        now += 1000
        assertNull(review.begin())
        assertTrue(broker.inventoryLocally().isEmpty())
    }

    @Test fun boundedStreamRejectsEmptyOversizedAndNoProgress() {
        val limit = LocalSnapshotImportReview.MAX_BYTES
        fun read(n: Int) = ByteArrayInputStream(ByteArray(n) { 7 }).use {
            LocalSnapshotImportReview.readBounded(it)
        }
        assertNull(read(0))
        assertArrayEquals(ByteArray(1) { 7 }, read(1))
        assertEquals(limit, requireNotNull(read(limit)).size)
        assertNull(read(limit + 1))
        val stalled = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertNull(LocalSnapshotImportReview.readBounded(stalled))
        val ticket = requireNotNull(review.begin())
        assertNull(review.stage(ticket, ByteArray(limit + 1)))
        assertFalse(review.active(ticket))
    }

    @Test fun boundedReadChecksCancellationBetweenChunks() {
        var calls = 0
        val stream = object : InputStream() {
            override fun read(): Int = error("unexpected")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                calls++
                b[off] = 1
                return 1
            }
        }
        assertNull(LocalSnapshotImportReview.readBounded(stream) { calls < 2 })
        assertEquals(2, calls)
    }

    @Test fun fullBrokerRejectsConfirmationAndDiscardsReview() {
        repeat(4) { assertNotNull(broker.importLocally(ByteArray(262144))) }
        val ticket = requireNotNull(review.begin())
        val preview = requireNotNull(review.stage(ticket, byteArrayOf(1)))
        assertNull(review.confirm(ticket, preview))
        assertFalse(review.active(ticket))
        assertEquals(4, broker.inventoryLocally().size)
    }
}
