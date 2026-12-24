package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MemoryCharactersTest {
    private fun dir(): File = Files.createTempDirectory("fds-char").toFile().also { it.deleteOnExit() }

    @Test
    fun oldSingleFileIsMigratedAndRulesAreShared() {
        val d = dir()
        val facts = File(d, "memory.json")
        val rules = File(d, "memory_rules.json")
        // 老格式：铁律和事实在一个文件
        val old = MemoryStore(facts) { 1L }
        old.addRule("不碰银行")
        old.addFactByUser("喜欢深色模式")

        val s = MemoryStore(facts, rules) { 2L }
        assertEquals(listOf("不碰银行"), s.rules().map { it.text })
        assertEquals(listOf("喜欢深色模式"), s.facts().map { it.text })
        assertTrue(rules.exists())
        // 重新打开：数据还在，没有重复
        val again = MemoryStore(facts, rules) { 3L }
        assertEquals(1, again.rules().size)
        assertEquals(1, again.facts().size)
    }

    @Test
    fun factsAreIsolatedPerCharacterButRulesAreShared() {
        val d = dir()
        val s = MemoryStore(Characters.factsFile(d, "lumi"), Characters.rulesFile(d)) { 1L }
        s.addRule("发消息前先问我")
        s.addFactByUser("我叫小明")

        s.useFactsFile(Characters.factsFile(d, "c1"))
        assertTrue(s.facts().isEmpty())
        assertEquals(1, s.rules().size)
        s.addFactByUser("我喜欢猫")

        s.useFactsFile(Characters.factsFile(d, "lumi"))
        assertEquals(listOf("我叫小明"), s.facts().map { it.text })
        s.useFactsFile(Characters.factsFile(d, "c1"))
        assertEquals(listOf("我喜欢猫"), s.facts().map { it.text })
    }

    @Test
    fun idsStayUniqueAcrossRulesAndFacts() {
        val d = dir()
        val s = MemoryStore(Characters.factsFile(d, "lumi"), Characters.rulesFile(d)) { 1L }
        s.addRule("规则一")
        s.addFactByUser("事实一")
        s.useFactsFile(Characters.factsFile(d, "c2"))
        s.addFactByUser("另一个角色的事实")
        val ids = (s.rules() + s.facts()).map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun unsafeIdsFallBackToDefault() {
        val d = dir()
        assertEquals("memory.json", Characters.factsFile(d, "../evil").name)
        assertEquals("memory_c1.json", Characters.factsFile(d, "c1").name)
        assertEquals("conversation_c1.json", Characters.chatFile(d, "c1").name)
        assertFalse(Characters.safeId("A B") == "A B")
    }
}
