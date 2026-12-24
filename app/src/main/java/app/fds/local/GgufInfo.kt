package app.fds.local

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream

/** Reads facts about a .gguf model from its header, without loading the model. */
object GgufInfo {
    /** Families the built-in engine is known to handle. Newer families may crash it, so they are refused by default. */
    val KNOWN_OK = setOf("llama", "qwen2", "qwen3", "gemma", "gemma2", "gemma3", "phi3", "mistral")

    class Info(val arch: String?, val chatTemplate: String?)

    fun architecture(file: File): String? = read(file, needTemplate = false).arch

    fun isKnownOk(arch: String?): Boolean = arch != null && arch in KNOWN_OK

    /** The model family and, if [needTemplate], the model's own chat template text (it sits after the long word list). */
    fun read(file: File, needTemplate: Boolean): Info {
        var arch: String? = null
        var template: String? = null
        try {
            DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 16)).use { s ->
                if (int(s) != 0x46554747) return Info(null, null) // "GGUF"
                int(s) // version
                long(s) // number of tensors
                val count = long(s)
                var i = 0L
                while (i < count && i < 2000) {
                    val key = string(s, 4096)
                    val type = int(s)
                    if (key == "general.architecture" && type == 8) {
                        arch = string(s, 4096)
                    } else if (key == "tokenizer.chat_template" && type == 8) {
                        template = string(s, 200_000)
                    } else {
                        skip(s, type)
                    }
                    if (arch != null && (!needTemplate || template != null)) break
                    i++
                }
            }
        } catch (e: Exception) {
            // unreadable or unusual file: what was found so far is used
        }
        return Info(arch, template)
    }

    private fun int(s: DataInputStream): Int = Integer.reverseBytes(s.readInt())
    private fun long(s: DataInputStream): Long = java.lang.Long.reverseBytes(s.readLong())

    private fun string(s: DataInputStream, max: Int): String {
        val len = long(s)
        if (len < 0 || len > max) throw IllegalStateException("bad string")
        val bytes = ByteArray(len.toInt())
        s.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun skipBytes(s: DataInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val skipped = s.skip(left)
            if (skipped <= 0) {
                if (s.read() < 0) throw EOFException()
                left--
            } else {
                left -= skipped
            }
        }
    }

    private fun skip(s: DataInputStream, type: Int) {
        when (type) {
            0, 1, 7 -> skipBytes(s, 1)
            2, 3 -> skipBytes(s, 2)
            4, 5, 6 -> skipBytes(s, 4)
            10, 11, 12 -> skipBytes(s, 8)
            8 -> {
                val len = long(s)
                if (len < 0) throw IllegalStateException("bad string")
                skipBytes(s, len)
            }
            9 -> {
                val elementType = int(s)
                val count = long(s)
                if (count < 0 || count > 5_000_000) throw IllegalStateException("too long")
                when (elementType) {
                    0, 1, 7 -> skipBytes(s, count)
                    2, 3 -> skipBytes(s, count * 2)
                    4, 5, 6 -> skipBytes(s, count * 4)
                    10, 11, 12 -> skipBytes(s, count * 8)
                    else -> for (k in 0 until count) skip(s, elementType)
                }
            }
            else -> throw IllegalStateException("unknown type")
        }
    }
}
