package app.fds.qqarchive

import org.junit.Assert.*
import org.junit.Test

class PersonalShareTest {
    @Test fun textOnlyRequiresVisibleNonSensitiveText() {
        assertNull(QqShareRules.plan(emptyList(), " \n\t"))
        val plan = requireNotNull(QqShareRules.plan(emptyList(), "见面聊"))
        assertEquals("text/plain", plan.type)
        assertFalse(plan.multiple)
        assertEquals(listOf("见面聊"), plan.notes())
    }

    @Test fun oneFileRetainsOptionalCaptionAndSpecificType() {
        val file = listOf("application/pdf")
        val plan = requireNotNull(QqShareRules.plan(file, "请看第二页\n谢谢"))
        assertFalse(plan.multiple)
        assertEquals(file.single(), plan.type)
        assertEquals(listOf("请看第二页\n谢谢"), plan.notes())
        assertTrue(requireNotNull(QqShareRules.plan(file, "")).notes().isEmpty())
    }

    @Test fun severalFilesUseOnlyOneCaptionInStreamOrder() {
        val pics = requireNotNull(QqShareRules.plan(listOf("image/png", "IMAGE/JPEG"), "给你两张"))
        assertTrue(pics.multiple)
        assertEquals("image/*", pics.type)
        assertEquals(listOf("给你两张", ""), pics.notes())
        assertEquals("video/mp4", QqShareRules.plan(List(2) { "video/mp4" }, "今天拍的")?.type)
        val mixed = requireNotNull(QqShareRules.plan(listOf("image/jpeg", "video/mp4", "application/pdf"), "资料"))
        assertEquals("*/*", mixed.type)
        assertEquals(listOf("资料", "", ""), mixed.notes())
    }

    @Test fun invalidMimeAndMisleadingFileNamesAreCleaned() {
        assertEquals("application/octet-stream", QqShareRules.mime("text/html\nimage/png"))
        assertEquals("application/octet-stream", QqShareRules.mime(null))
        assertEquals("未命名文件", QqShareRules.display(null))
        assertEquals("作业 .pdf", QqShareRules.display("作业\u202e.pdf"))
    }

    @Test fun anAttachmentCannotBypassMessageProtectionOrSizeLimits() {
        val file = listOf("image/webp")
        for (invalid in listOf("验证码 123456", "内容\u0000", "图\u202etxt", "x".repeat(8193)))
            assertNull(QqShareRules.plan(file, invalid))
        assertNotNull(QqShareRules.plan(List(QqShareRules.MAX_FILES) { "image/png" }, ""))
        assertNull(QqShareRules.plan(List(QqShareRules.MAX_FILES + 1) { "image/png" }, ""))
    }
}
