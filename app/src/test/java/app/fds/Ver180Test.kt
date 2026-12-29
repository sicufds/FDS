package app.fds

import app.fds.account.CloudAccount
import app.fds.tools.dev.Ship
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver180Test {
    @Test
    fun recoveryCodeFormats() {
        val raw = "abcd-efgh-jkmn-pqrs-tuv2"
        assertTrue(CloudAccount.valid(raw))
        assertEquals("ABCD-EFGH-JKMN-PQRS-TUV2", CloudAccount.pretty(" abcd efgh jkmn pqrs tuv2 "))
        assertFalse(CloudAccount.valid("abcd-efgh"))
        // O、0、I、1 不在字母表里，会被丢掉
        assertEquals("AB", CloudAccount.normalize("aO0I1b"))
    }

    @Test
    fun serverOrderAndErrors() {
        val bases = listOf("https://a", "https://b")
        assertEquals(listOf("https://b", "https://a"), CloudAccount.order(bases, "https://b"))
        assertEquals(bases, CloudAccount.order(bases, "https://gone"))
        assertEquals(bases, CloudAccount.order(bases, null))
        assertTrue(CloudAccount.explain(null).contains("无法连接"))
        assertTrue(CloudAccount.explain(CloudAccount.Reply(429, "{\"error\":\"rate_limited\"}")).contains("次数过多"))
        assertTrue(CloudAccount.explain(CloudAccount.Reply(403, "{\"error\":\"not_human\"}")).contains("人机验证"))
        assertTrue(CloudAccount.explain(CloudAccount.Reply(401, "{}")).contains("恢复码错误"))
        assertTrue(CloudAccount.Reply(404, "").reached)
        assertFalse(CloudAccount.Reply(502, "").reached)
    }

    @Test
    fun versionBump() {
        assertEquals("1.2.10", Ship.nextName("1.2.9"))
        assertEquals("2.0.1-beta", Ship.nextName("2.0.0-beta"))
        assertEquals("dev.1", Ship.nextName("dev"))
        val kts = "android {\n    defaultConfig {\n        versionCode = 243\n        versionName = \"1.7.9\"\n    }\n}"
        val (out, name) = Ship.bumpGradle(kts)!!
        assertEquals("1.7.10", name)
        assertTrue(out.contains("versionCode = 244"))
        assertTrue(out.contains("versionName = \"1.7.10\""))
        val groovy = Ship.bumpGradle("versionCode 7\nversionName \"0.3\"")!!
        assertEquals("versionCode 8\nversionName \"0.4\"", groovy.first)
        assertNull(Ship.bumpGradle("no version here"))
        assertTrue(Ship.advice(1).contains("bump=false"))
        assertTrue(Ship.advice(3).contains("停下来"))
    }
}
