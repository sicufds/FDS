package app.fds.core.execution

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Worker-local checks for local proofs and explicitly scoped Relay calls.
 * This is not a process sandbox. No implicit propagation to another thread.
 */
internal object ScopedResourceContext {
    private class State(val screenAllowed: ((String) -> Boolean)?, val folders: Set<String>?,
                        val inputAllowed: ((AccessibilityNodeInfo) -> Boolean)?)
    private val current = ThreadLocal<State>()
    fun active(): Boolean = current.get() != null
    fun allowsScreen(packageName: String): Boolean {
        val state = current.get() ?: return false
        if (packageName.isBlank()) return false
        return try { state.screenAllowed?.invoke(packageName) == true } catch (_: Exception) { false }
    }
    fun allowsInput(node: AccessibilityNodeInfo): Boolean =
        try { current.get()?.inputAllowed?.invoke(node) == true } catch (_: Exception) { false }

    fun relayFolders(): Set<String>? = current.get()?.folders
    fun <T> withScope(screenAllowed: ((String) -> Boolean)?, folders: Set<String>? = null,
                      inputAllowed: ((AccessibilityNodeInfo) -> Boolean)? = null, block: () -> T): T {
        check(current.get() == null) { "nested scope requires explicit delegation" }
        current.set(State(screenAllowed, folders, inputAllowed))
        return try { block() } finally { current.remove() }
    }
}
