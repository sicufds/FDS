package app.fds.relay

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

/**
 * Optional, local-only public fingerprint history. This is display metadata,
 * NOT an allowlist, pairing proof, credential, or grant. A restored or modified
 * history entry must never influence an authorization decision.
 *
 * One owner per file, synchronized inside this instance. Never export this
 * file through FDS's custom backup. No active grants or secrets are serialized.
 */
internal class LocalClientHistory private constructor(file: File) {
    private val storage = AtomicFile(file)

    /** Null denotes unavailable/malformed storage, not a trusted empty history. */
    @Synchronized
    fun listLocally(): Set<String>? {
        val bytes = try {
            storage.openRead().use { input ->
                val buffer = ByteArray(MAX_BYTES + 1)
                var n = 0
                while (n < buffer.size) {
                    val count = input.read(buffer, n, buffer.size - n)
                    if (count < 0) break
                    if (count == 0) return null
                    n += count
                }
                if (n > MAX_BYTES) return null
                buffer.copyOf(n)
            }
        } catch (_: FileNotFoundException) {
            return if (!storage.baseFile.exists()) emptySet() else null
        } catch (_: Exception) { return null }
        if (bytes.isEmpty()) return emptySet()
        if (bytes.any { it.toInt() !in 0..127 }) return null
        val raw = String(bytes, Charsets.US_ASCII)
        if (!raw.endsWith("\n")) return null
        val lines = raw.dropLast(1).split('\n')
        if (lines.size > LIMIT || lines.any { !FINGERPRINT.matches(it) } ||
            lines.toSet().size != lines.size || lines != lines.sorted()) return null
        return lines.toSet()
    }

    /** Caller must have separate local user consent to retain this public identifier. */
    @Synchronized
    fun rememberLocally(fingerprint: String): Boolean {
        if (!FINGERPRINT.matches(fingerprint)) return false
        val prior = listLocally() ?: return false
        if (fingerprint in prior) return true
        if (prior.size >= LIMIT) return false
        return write(prior + fingerprint)
    }

    @Synchronized
    fun forgetLocally(fingerprint: String): Boolean {
        if (!FINGERPRINT.matches(fingerprint)) return false
        val prior = listLocally() ?: return false
        return write(prior - fingerprint)
    }

    /** Explicit local deletion also permits recovery from a malformed history. */
    @Synchronized
    fun clearLocally(): Boolean = write(emptySet())

    private fun write(values: Set<String>): Boolean {
        val bytes = values.sorted().joinToString("") { "$it\n" }.toByteArray(Charsets.US_ASCII)
        val out = try { storage.startWrite() } catch (_: Exception) { return false }
        return try {
            out.write(bytes)
            storage.finishWrite(out)
            listLocally() == values
        } catch (_: Exception) {
            try { storage.failWrite(out) } catch (_: Exception) { }
            false
        }
    }

    companion object {
        private const val LIMIT = 128
        private const val MAX_BYTES = LIMIT * 65
        private val FINGERPRINT = Regex("[a-f0-9]{64}")
        private var instance: LocalClientHistory? = null

        @Synchronized
        fun openLocally(context: Context): LocalClientHistory =
            instance ?: LocalClientHistory(File(context.applicationContext.noBackupFilesDir,
                "fds-client-fingerprint-history-v1")).also { instance = it }

        // Test fixtures only, using an isolated temporary file.
        internal fun forTest(file: File) = LocalClientHistory(file)
    }
}
