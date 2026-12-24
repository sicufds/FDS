package app.fds

import app.fds.tools.files.MediaKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaKindsTest {
    @Test
    fun classifiesByExtension() {
        assertEquals("image", MediaKinds.kindOf("a.PNG"))
        assertEquals("video", MediaKinds.kindOf("clip.mp4"))
        assertNull(MediaKinds.kindOf("notes.txt"))
    }

    @Test
    fun skipsTempFilesAndWrongKinds() {
        assertFalse(MediaKinds.matches("a.mp4.crdownload", "any"))
        assertFalse(MediaKinds.matches(".pending-123-a.jpg", "any"))
        assertFalse(MediaKinds.matches("a.png", "video"))
        assertTrue(MediaKinds.matches("a.png", "image"))
        assertTrue(MediaKinds.matches("a.mp4", "any"))
    }

    @Test
    fun uniqueNameAddsSuffix() {
        val taken = setOf("a.png", "a_2.png")
        assertEquals("a_3.png", MediaKinds.uniqueName("a.png") { it in taken })
        assertEquals("b.png", MediaKinds.uniqueName("b.png") { it in taken })
    }
}
