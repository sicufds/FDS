package app.fds.core.ai

import java.io.InputStream

/** 服务商不支持流式（或返回的不是流）时抛出：调用方改用一次性返回的老办法，不算失败。 */
internal class StreamFallback : Exception()

/** 读 "Server-Sent Events"：一条一条把 (事件名, 数据) 交给 [onData]。 */
internal object Sse {
    fun read(input: InputStream, onData: (event: String, data: String) -> Unit) {
        val r = input.bufferedReader(Charsets.UTF_8)
        var event = ""
        val data = StringBuilder()
        while (true) {
            val line = r.readLine() ?: break
            if (line.isEmpty()) {
                if (data.isNotEmpty()) onData(event, data.toString())
                event = ""
                data.setLength(0)
                continue
            }
            if (line.startsWith(":")) continue
            if (line.startsWith("event:")) event = line.substring(6).trim()
            else if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).trimStart())
            }
        }
        if (data.isNotEmpty()) onData(event, data.toString())
    }
}
