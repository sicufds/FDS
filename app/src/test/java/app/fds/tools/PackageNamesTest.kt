package app.fds.tools

import app.fds.tools.device.isValidPackageName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageNamesTest {

    @Test
    fun acceptsNormalPackageNames() {
        assertTrue(isValidPackageName("com.android.deskclock"))
        assertTrue(isValidPackageName("app.fds.android"))
        assertTrue(isValidPackageName("com.example.my_app2"))
    }

    @Test
    fun rejectsMalformedPackageNames() {
        val bad = listOf(
            "", "com", "com..x", ".com.x", "com.x.", "1com.x", "com.1x",
            "com.x y", "com.x;rm -rf", "../etc/passwd", "com.x/y", "com.x\ncom.y",
            "a.".repeat(200) + "b"
        )
        for (name in bad) {
            assertFalse("should reject: $name", isValidPackageName(name))
        }
    }
}
