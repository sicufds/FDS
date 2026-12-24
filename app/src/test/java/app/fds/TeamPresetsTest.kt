package app.fds

import app.fds.team.TeamPresets
import org.junit.Assert.assertEquals
import org.junit.Test

class TeamPresetsTest {
    @Test
    fun smartBossCheapWorkers() {
        val m = TeamPresets.assign(TeamPresets.Preset.FULL, listOf("deepseek", "anthropic"), "deepseek")
        assertEquals("anthropic", m[Team.ROLE_SUP])
        assertEquals("deepseek", m[Team.ROLE_EXEC])
        assertEquals("deepseek", m[Team.ROLE_RESEARCH])
        assertEquals("deepseek", m[Team.ROLE_POLISH])
    }

    @Test
    fun bossOnlyAndSolo() {
        val b = TeamPresets.assign(TeamPresets.Preset.BOSS, listOf("gemini", "kimi"), "kimi")
        assertEquals("gemini", b[Team.ROLE_SUP])
        assertEquals("kimi", b[Team.ROLE_EXEC])
        assertEquals("", b[Team.ROLE_RESEARCH])
        val s = TeamPresets.assign(TeamPresets.Preset.SOLO, listOf("gemini"), "gemini")
        assertEquals("", s[Team.ROLE_SUP])
    }

    @Test
    fun singleProviderStillWorks() {
        val m = TeamPresets.assign(TeamPresets.Preset.BOSS, listOf("deepseek"), "deepseek")
        assertEquals("deepseek", m[Team.ROLE_SUP])
        assertEquals("deepseek", m[Team.ROLE_EXEC])
    }
}
