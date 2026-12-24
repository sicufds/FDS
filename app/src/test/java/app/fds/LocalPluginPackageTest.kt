package app.fds

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Test

class LocalPluginPackageTest {
    @Test fun digestChangesOnEditAndRejectsBadSizes() {
        val file = File.createTempFile("llm-test", ".apk")
        try {
            assertTrue(runCatching { LocalPluginPackage.digest(file) }.isFailure)
            file.writeText("abc")
            val original = LocalPluginPackage.digest(file)
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", original)
            file.writeText("abd")
            assertNotEquals(original, LocalPluginPackage.digest(file))
            assertNotEquals(LocalPluginPackage.HASH, LocalPluginPackage.digest(file))
            RandomAccessFile(file, "rw").use { it.setLength(LocalPluginPackage.SIZE_LIMIT + 1) }
            assertTrue(runCatching { LocalPluginPackage.digest(file) }.isFailure)
        } finally { file.delete() }
    }
}
