package app.fds.core.policy

/**
 * User-initiated navigation only. Opening Settings never means the user
 * approved debugging, paired a device, or granted an action to FDS.
 * No probing of restricted Settings flags and no model/relay entry point.
 */
internal object BridgeSetupNavigation {
    enum class Destination { DEVELOPER_OPTIONS, SYSTEM_SETTINGS }
    enum class Status { OPENED, UNAVAILABLE, BLOCKED, FAILED }
    data class Result(val destination: Destination, val status: Status)

    /**
     * Fall back to the ordinary Settings home only when the exact screen is
     * missing. A denied or failed request must not be retried by another route.
     */
    fun open(launch: (Destination) -> Status): Result {
        val first = launch(Destination.DEVELOPER_OPTIONS)
        return if (first == Status.UNAVAILABLE) {
            Result(Destination.SYSTEM_SETTINGS, launch(Destination.SYSTEM_SETTINGS))
        } else {
            Result(Destination.DEVELOPER_OPTIONS, first)
        }
    }
}
