package app.fds

import app.fds.core.runtime.DirectoryBoundary
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectoryBoundaryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun comparisonUsesWholeSegmentsAndAcceptsSystemAliases() {
        val root = tmp.newFolder("ws")
        val alias = Files.createSymbolicLink(File(tmp.root, "alias").toPath(), root.toPath()).toFile()
        assertTrue(DirectoryBoundary.contains(alias, File(root, "ok")))
        assertFalse(DirectoryBoundary.contains(alias, root))
        assertFalse(DirectoryBoundary.contains(root, File(tmp.root, "ws-other/file")))
    }

    @Test fun extractionRejectsTraversalAndLinkComponents() {
        val ws = tmp.newFolder("ws")
        val out = File(ws, "files/unz/book").apply { mkdirs() }
        val link = File(out, "link")
        Files.createSymbolicLink(link.toPath(), File(tmp.root, "missing").toPath())
        assertEquals(File(out, "a/b"), DirectoryBoundary.extractionFile(ws, "book", "a/b"))
        for (path in listOf("../book-other/x", "link", "link/x", "/x"))
            assertNull(DirectoryBoundary.extractionFile(ws, "book", path))
        assertNull(DirectoryBoundary.extractionFile(ws, "..", "x"))
    }
}
