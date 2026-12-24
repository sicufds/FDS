package app.fds.modules

import android.content.Context

/** UI contract only. Bind to a host-owned instance. Never parse module bytes in the UI. */
interface ModuleGateway {
    enum class Kind { CONTENT, SCRIPT }
    enum class Status { AVAILABLE, DISABLED, ENABLED, BLOCKED, REVOKED, BROKEN }
    enum class Action { INSTALL, UPDATE, ENABLE, DISABLE, UNINSTALL }
    enum class Outcome { APPLIED, OFF, DENIED, STALE, FAILED }

    data class Ref(val id: String, val versionCode: Int, val manifestSha256: String)
    data class ToolRequest(val toolId: String, val scope: String)
    data class Details(
        val ref: Ref, val kind: Kind, val title: String, val summary: String,
        val signerLabel: String, val keyId: String, val bytes: Long,
        val contents: List<String>, val capabilities: List<String>, val requests: List<ToolRequest>
    )

    /** Missing or damaged entries may expose only the host's id and diagnostic. */
    data class Item(
        val id: String, val status: Status, val installed: Details?, val candidate: Details?,
        val availableActions: Set<Action>, val reason: String?
    )

    /** revision is an opaque local state token, not the catalog version. */
    data class Snapshot(val ready: Boolean, val revision: String, val items: List<Item>, val reason: String?)

    /** For INSTALL/UPDATE target the candidate. Otherwise target the installed ref. */
    data class Command(val revision: String, val target: Ref, val action: Action)
    data class Result(val outcome: Outcome, val message: String)

    /** Cached display snapshot. No network or disk work on the caller's thread. */
    fun snapshot(): Snapshot

    /** Main-thread subscription. Invoke the returned function on UI disposal. */
    fun observe(listener: (Snapshot) -> Unit): () -> Unit

    /** Main-thread UI entry. The kernel re-resolves the command and owns trusted confirmation. */
    fun request(context: Context, command: Command, onResult: (Result) -> Unit)

    object Off : ModuleGateway {
        private val off = Snapshot(false, "", emptyList(), "未启用")
        override fun snapshot() = off
        override fun observe(listener: (Snapshot) -> Unit): () -> Unit {
            listener(off)
            return {}
        }
        override fun request(context: Context, command: Command, onResult: (Result) -> Unit) =
            onResult(Result(Outcome.OFF, "未启用"))
    }

    companion object {
        // No mutable service locator, test switch, downloader or installation path.
        val current: ModuleGateway get() = if (ModuleHost.initialized) ModuleHost else Off
    }
}
