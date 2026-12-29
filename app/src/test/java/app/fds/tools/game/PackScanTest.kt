package app.fds.tools.game

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PackScanTest {
    private fun row(id: Int, name: String, d: ByteArray, problem: String? = null) = PackScan.Row(id, name, d.size.toLong(), problem) { d }
    private val rows = listOf(row(0, "ui/Level_08.cfg", "x=1".toByteArray()), row(1, "a", "前面 射击演练 LEVEL_08 level_08".toByteArray()), row(2, "b", "射击演练".toByteArray(Charsets.UTF_16LE)), row(3, "c", "射击演练".toByteArray(charset("GBK"))), row(4, "d", ByteArray(9), "内容加密了（方式 1），不解密"))
    private fun go(r: List<PackScan.Row>, s: String) = PackScan.search(r.asSequence(), r.size, Json.parseToJsonElement(s).jsonObject)
    private fun ids(o: JsonObject) = o["hits"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content.toInt() }

    @Test fun textIsFoundInEveryUsualEncoding() {
        val r = go(rows, """{"query":"射击演练"}"""); assertEquals(listOf(1, 2, 3), ids(r)); assertEquals(listOf("UTF-8", "UTF-16LE", "GBK"), r["hits"]!!.jsonArray.map { it.jsonObject["encoding"]!!.jsonPrimitive.content })
        assertEquals("1", r["skipped"]!!.jsonObject["加密"]!!.jsonPrimitive.content); assertEquals("true", r["complete"]!!.jsonPrimitive.content)
        val l = go(rows, """{"query":"Level_08"}"""); assertEquals(listOf(1), ids(l)); assertEquals("2", l["hits"]!!.jsonArray[0].jsonObject["matches"]!!.jsonPrimitive.content); assertEquals(listOf(0), ids(go(rows, """{"query":"level_08","scope":"name"}""")))
    }
    @Test fun aLongListContinuesWhereItStopped() {
        val many = List(250) { row(it, "n$it", "命中".toByteArray()) }; val seen = ArrayList<Int>(); var at = 0
        while (true) { val r = go(many, """{"query":"命中","cursor":$at}"""); seen.addAll(ids(r)); at = r["next_cursor"]?.jsonPrimitive?.content?.toInt() ?: break }
        assertEquals((0 until 250).toList(), seen); assertTrue(ids(go(many, """{"query":"没有"}""")).isEmpty())
    }
}
