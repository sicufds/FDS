package app.fds

import android.content.Context
import app.fds.core.ai.ChatBackend

@Suppress("UNUSED_PARAMETER")
internal object TaskFixture {
    const val observeReads = false
    fun pauseRead() = Unit
    fun readOutcome(copied: Boolean) = Unit
    fun workerReady(context: Context): Boolean = false
    fun modelFor(packageName: String): (() -> ChatBackend)? = null
}
