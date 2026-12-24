package app.fds.modules

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ModuleMakerTest {
    private fun key() = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        ModuleKeyPolicy.Key.parse(Base64.getEncoder().encodeToString(generateKeyPair().public.encoded))
    }

    @Test fun offNeverStagesContent() {
        val maker = ModuleMaker.current
        assertFalse(maker.ready)
        val results = mutableListOf<ModuleMaker.Reply<ModuleMaker.Preview>>()
        maker.prepareContent(ModuleMaker.Draft("t", "s", listOf(
            ModuleMaker.Source(ModuleMaker.Role.PROMPT, "text")
        ))) { results.add(it) }
        assertEquals(ModuleMaker.Reply.Failure(ModuleMaker.Error.OFF, "未启用"), results.single())
        repeat(2) { maker.discard("unknown") }
    }

    @Test fun portableButBoundToVerifiedKey() {
        val owner = key()
        val imported = ModuleKeyPolicy.Key.parse(owner.spkiBase64)
        val other = key()
        with(ModuleKeyPolicy) {
            val name = phoneId(owner, "m" + "0".repeat(19))
            val rule = phonePrefix(owner) + ".*"
            assertEquals(64, name.length)
            assertEquals(listOf(rule), scopes(listOf(rule), emptyList(), imported))
            assertTrue(allowsContent(rule, name, imported))
            assertTrue(allowsContent(name, name, owner))
            assertFalse(allowsContent(rule, name, other))
            assertFalse(allowsContent(rule, name))
            assertFalse(allowsContent(rule, rule, owner))
            for (bad in listOf("fds.local", "fds.local.*", phonePrefix(owner), rule, name)) {
                assertThrows(IllegalArgumentException::class.java) { scopes(listOf(bad), emptyList(), other) }
            }
            for (bad in listOf("", "a.b", "*", "x".repeat(21), "A")) {
                assertThrows(IllegalArgumentException::class.java) { phoneId(owner, bad) }
            }
        }
    }
}
