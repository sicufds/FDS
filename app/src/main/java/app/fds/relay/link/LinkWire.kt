package app.fds.relay.link

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.serialization.json.*

/** 设备通道里的消息：4 字节长度 + JSON。字段多一个、少一个、类型不对、超长都算错，由调用方断开。 */
internal object LinkWire {
    const val MAX = 1_572_864
    data class Message(val type: String, val body: JsonObject) {
        fun long(k: String) = (body[k] as? JsonPrimitive)?.longOrNull
        fun text(k: String) = (body[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun flag(k: String) = (body[k] as? JsonPrimitive)?.booleanOrNull == true
        // 日志里只留类型
        override fun toString() = "LinkMessage($type)"
    }
    class Bad(why: String) : Exception(why)

    /** 解析之前先看嵌套层数，免得层层括号把解析器拖垮。 */
    private fun shallow(b: ByteArray, from: Int, n: Int): Boolean {
        var depth = 0; var quoted = false; var i = from
        while (i < from + n) {
            when (b[i].toInt().toChar()) {
                '\\' -> if (quoted) i++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted && ++depth > 32) return false
                '}', ']' -> if (!quoted) depth--
                else -> {}
            }
            i++
        }
        return true
    }

    private class Field(val need: Boolean, val ok: (JsonElement) -> Boolean)
    private fun str(max: Int, need: Boolean = true) = Field(need) { it is JsonPrimitive && it.isString && it.content.length <= max }
    private fun one(vararg v: String, need: Boolean = true) = Field(need) { it is JsonPrimitive && it.isString && it.content in v }
    private fun num(range: LongRange, need: Boolean = true) = Field(need) { it is JsonPrimitive && !it.isString && it.longOrNull?.let { n -> n in range } == true }
    private fun bool(need: Boolean = true) = Field(need) { it is JsonPrimitive && !it.isString && it.booleanOrNull != null }
    private fun list(need: Boolean = true) = Field(need) { it is JsonArray && it.size <= 32 && it.all { x -> x is JsonPrimitive && x.isString && x.content.length <= 32 } }
    private val seq = num(1..Long.MAX_VALUE)
    private val state = one(*StepLedger.State.values().map { it.name }.toTypedArray(), "EXPIRED")
    private val b32 = Field(true) { it is JsonPrimitive && it.isString && Regex("[A-Za-z0-9_-]{43}").matches(it.content) }

    /** 配对用和日常用分开，日常通道不接受配对消息，反过来也一样。 */
    private val PAIR = mapOf(
        "pair1" to mapOf("name" to str(80), "model" to str(80), "commit" to b32),
        "pair2" to mapOf("name" to str(80), "n" to b32),
        "pair3" to mapOf("n" to b32),
        "confirm" to mapOf("reverse" to Field(false) { it is JsonPrimitive && it.isString && LinkCode.normal(it.content) == it.content }),
        "linked" to mapOf("link" to b32, "tag" to b32, "device" to str(32))
    )
    private val DAILY = mapOf(
        "hello" to mapOf("proto" to num(1..1000L), "fds" to str(40), "sdk" to num(1..1000L), "max_message" to num(65_536L..MAX.toLong()),
            "max_inflight" to num(1..8L), "features" to list()),
        "ping" to emptyMap(), "tools" to emptyMap(), "tool_list" to mapOf("text" to str(200_000)),
        "call" to mapOf("seq" to seq, "tool" to str(80), "args" to Field(true) { it is JsonObject }),
        "status" to mapOf("seq" to seq),
        "stop" to mapOf("seq" to num(1..Long.MAX_VALUE, false), "all" to bool(false)),
        "progress" to mapOf("seq" to seq, "state" to state),
        "result" to mapOf("seq" to seq, "state" to state, "text" to str(200_000), "image" to str(900_000, false),
            "mime" to one("image/png", "image/jpeg", need = false), "holds" to list(false), "withheld" to bool(false), "partial" to bool(false)),
        "revoked" to emptyMap()
    )

    private fun check(m: Message, pairing: Boolean): Message {
        val spec = (if (pairing) PAIR else DAILY)[m.type] ?: throw Bad("未知消息")
        if (m.body.keys.any { it !in spec && it != "type" }) throw Bad("多余字段")
        for ((k, f) in spec) { val v = m.body[k]; if (v == null) { if (f.need) throw Bad("缺少 $k") } else if (!f.ok(v)) throw Bad("$k 不正确") }
        when (m.type) {
            "stop" -> if (("seq" in m.body) == m.flag("all")) throw Bad("stop 要么指定步骤，要么全部")
            "result" -> {
                if (("image" in m.body) != ("mime" in m.body)) throw Bad("图片缺少类型")
                if ("image" in m.body && (m.flag("withheld") || m.text("state") != StepLedger.State.SUCCEEDED.name)) throw Bad("这个结果不能带图片")
            }
        }
        return m
    }

    fun message(type: String, pairing: Boolean = false, build: JsonObjectBuilder.() -> Unit = {}): Message =
        check(Message(type, buildJsonObject { put("type", type); build() }), pairing)

    fun encode(m: Message): ByteArray {
        val b = m.body.toString().toByteArray()
        if (b.size > MAX) throw Bad("消息太长")
        return ByteBuffer.allocate(4 + b.size).putInt(b.size).put(b).array()
    }

    /** 把收到的明文字节拼成消息。出错后不再可用。 */
    class Reader(private val pairing: Boolean, private val max: Int = MAX) {
        private val buffer = ByteArrayOutputStream()
        private var dead = false
        fun feed(bytes: ByteArray): List<Message> {
            if (dead) throw Bad("通道已失效")
            try {
                buffer.write(bytes)
                val out = ArrayList<Message>(); val all = buffer.toByteArray(); var at = 0
                while (all.size - at >= 4) {
                    val n = ByteBuffer.wrap(all, at, 4).int
                    if (n !in 2..max) throw Bad("长度不正确")
                    if (all.size - at - 4 < n) break
                    if (!shallow(all, at + 4, n)) throw Bad("嵌套太深")
                    val o = try { Json.parseToJsonElement(all.decodeToString(at + 4, at + 4 + n, throwOnInvalidSequence = true)) as? JsonObject } catch (_: Exception) { null } ?: throw Bad("不是有效的消息")
                    out.add(check(Message((o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty(), o), pairing))
                    at += 4 + n
                }
                if (at > 0) { buffer.reset(); buffer.write(all, at, all.size - at) }
                return out
            } catch (e: Bad) { dead = true; throw e }
        }
    }
}
