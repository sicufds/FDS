package app.fds.modules

import android.app.Activity

/** Phone content wizard only. No raw signing, arbitrary paths or implicit installation. */
interface ModuleMaker {
    enum class Role { REFERENCE, EXAMPLE, PROMPT }
    enum class Error { OFF, INVALID, STALE, CANCELLED, DENIED, FAILED }
    data class Source(val role: Role, val text: String)
    data class Draft(
        val title: String, val summary: String, val sources: List<Source>,
        // null creates a new ID. Updates must target a current, locally owned revision.
        val replacing: ModuleGateway.Ref? = null
    )
    data class FileInfo(val role: Role, val path: String, val bytes: Long, val sha256: String)
    data class Preview(
        val previewToken: String, val expiresAtElapsedMs: Long,
        val ref: ModuleGateway.Ref, val title: String, val summary: String,
        val fingerprintHex: String, val files: List<FileInfo>, val totalBytes: Long
    )
    data class Signed(
        val artifactToken: String, val expiresAtElapsedMs: Long,
        val ref: ModuleGateway.Ref, val fingerprintHex: String, val publicKeyPem: String
    )
    sealed class Reply<out T> {
        data class Ok<T>(val value: T) : Reply<T>()
        data class Failure(val error: Error, val message: String) : Reply<Nothing>()
    }

    val ready: Boolean
    /** Snapshot input before returning. Results are delivered on the main thread. */
    fun prepareContent(draft: Draft, onResult: (Reply<Preview>) -> Unit)
    /** Consume the preview and obtain fresh trusted confirmation for the frozen bytes. */
    fun signContent(activity: Activity, previewToken: String, onResult: (Reply<Signed>) -> Unit)
    /** Invalidate an unused preview or staged artifact. Safe to repeat. */
    fun discard(token: String)

    object Off : ModuleMaker {
        override val ready = false
        override fun prepareContent(draft: Draft, onResult: (Reply<Preview>) -> Unit) =
            onResult(Reply.Failure(Error.OFF, "未启用"))
        override fun signContent(activity: Activity, previewToken: String, onResult: (Reply<Signed>) -> Unit) =
            onResult(Reply.Failure(Error.OFF, "未启用"))
        override fun discard(token: String) = Unit
    }

    companion object {
        val current: ModuleMaker get() = if (ModuleHost.initialized) ModuleHost else Off
    }
}
