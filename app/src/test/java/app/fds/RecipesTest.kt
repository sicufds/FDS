package app.fds

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RecipesTest {
    private fun o(vararg kv: Pair<String, Any>) = JsonObject(kv.associate { (k, v) ->
        k to when (v) {
            is List<*> -> JsonArray(v.map { JsonPrimitive(it.toString()) })
            is Boolean -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }
    })
    private val ro = setOf("screen.read", "screen.elements", "playbook")

    @Test fun calculatorRunBecomesARecipe() {
        val steps = listOf(
            Triple("playbook", o("action" to "get"), true),
            Triple("device.open_app", o("package" to "com.hihonor.calculator"), true),
            Triple("screen.read", o(), true),
            Triple("screen.tap", o("text" to "AC"), true),
            Triple("screen.tap_keys", o("keys" to listOf("1", "2", "8", "×", "3", "7", "=")), true),
            Triple("screen.wait", o("seconds" to 1), true)
        )
        val r = Recipes.fromRun("用计算器算 128 × 37", steps) { it in ro }
        assertNotNull(r)
        assertEquals(listOf("device.open_app", "screen.tap", "screen.tap_keys"), r!!.steps.map { it.first })
        val back = Recipes.parse(Recipes.toJson(listOf(r)))
        assertEquals(r.goal, back[0].goal)
        assertEquals(r.steps, back[0].steps)
    }

    @Test fun failedStepsAreSkipped() {
        val steps = listOf(
            Triple("device.open_app", o("package" to "a.b"), true),
            Triple("screen.tap", o("text" to "不存在"), false),
            Triple("screen.tap", o("text" to "确定"), true)
        )
        assertEquals(2, Recipes.fromRun("做个事", steps) { it in ro }!!.steps.size)
    }

    @Test fun brittleOrUnsafeRunsAreNotSaved() {
        val byNumber = listOf(
            Triple("device.open_app", o("package" to "a.b"), true),
            Triple("screen.tap", o("element" to 7), true)
        )
        assertNull(Recipes.fromRun("做个事", byNumber) { it in ro })
        val writesFile = listOf(
            Triple("device.open_app", o("package" to "a.b"), true),
            Triple("screen.tap", o("text" to "好"), true),
            Triple("files.write", o("name" to "x"), true)
        )
        assertNull(Recipes.fromRun("做个事", writesFile) { it in ro })
        // 只有一个动作不值得存
        assertNull(Recipes.fromRun("做个事", listOf(Triple("device.open_app", o("package" to "a.b"), true))) { it in ro })
    }

    @Test fun replayFixOrRedo() {
        val replay = listOf(
            Triple("device.open_app", o("package" to "calc"), true),
            Triple("screen.tap_keys", o("keys" to listOf("4", "6", "+", "8", "9")), true)
        )
        // AI 只补了一个等号：配方 + 等号
        val fix = replay + listOf(Triple("screen.read", o(), true), Triple("screen.tap", o("text" to "="), true))
        assertEquals(3, Recipes.afterReplay("算一下", fix, 2) { it in ro }!!.steps.size)
        // AI 从头重做了一遍：只留 AI 这次的做法，不拼两遍
        val redo = replay + listOf(Triple("screen.tap", o("text" to "4"), true), Triple("screen.tap", o("text" to "6"), true),
            Triple("screen.tap", o("text" to "="), true))
        assertEquals(3, Recipes.afterReplay("算一下", redo, 2) { it in ro }!!.steps.size)
    }

    @Test fun sameWordsMatch() {
        assertEquals(Recipes.norm("打开计算器，算 128×37！"), Recipes.norm("打开计算器 算128 × 37"))
    }
}
