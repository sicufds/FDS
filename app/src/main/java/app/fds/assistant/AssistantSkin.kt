package app.fds.assistant

import android.content.Context
import android.view.WindowManager

/** What the assistant is doing right now. FDS tells the skin; the skin decides how to show it. */
enum class AssistantState {
    /** Nothing is running (the starting state; also use it to return to rest after DONE). */
    IDLE,

    /** The AI is thinking (waiting for its reply). */
    THINKING,

    /** The AI asked FDS to do something (open an app, read the screen, type...). */
    WORKING,

    /** The task finished successfully. Return to rest yourself after a moment. */
    DONE,

    /** The user is speaking (voice input is listening). */
    LISTENING,

    /** FDS is waiting for the user: an approval box or a question is open. */
    WAITING,

    /** The task failed or could not start. Return to rest yourself after a moment. */
    ERROR,

    /** Resting for a long time (e.g. late at night). */
    SLEEPING
}

/** A facial expression the AI (or a care reminder) wants to show for a few seconds. Skins may ignore it. */
enum class AssistantEmotion {
    HAPPY, TSUNDERE, CURIOUS, CONFUSED, SHY, PROUD, WORRIED, SLEEPY, ANGRY, SURPRISED, SAD, HELPLESS
}

/**
 * Everything a skin is allowed to ask FDS to do. This is the ONLY door from a skin into FDS.
 * A skin cannot call tools, change settings or see the API key.
 */
interface AssistantHost {
    /** For adding the skin's own overlay windows. Use TYPE_APPLICATION_OVERLAY. */
    val windowManager: WindowManager

    /** Opens FDS's standard input panel (text box + run button). */
    fun openInput()

    /** Starts a task with this text, as if the user had typed it in the input panel. */
    fun submitCommand(text: String)

    /** Shows FDS's standard message strip. durationMs = 0 keeps it until the next message. */
    fun showMessage(text: String, durationMs: Long)

    /** Starts voice input (listens, then runs what the user said). Call it when the user long-presses the character. */
    fun startVoice()

    /** True while a task is running. */
    val isRunning: Boolean
}

/**
 * A look for the floating assistant (a ball, a desktop pet, ...).
 * All methods are called on the main thread.
 */
interface AssistantSkin {
    /** Create and show your views here. Keep them small and never block the main thread. */
    fun attach(context: Context, host: AssistantHost)

    /** Remove EVERY view/window you added. Called when the user turns the assistant off. */
    fun detach()

    /** FDS reports what is happening. [message] is a short line for the user, may be null. */
    fun onState(state: AssistantState, message: String?)

    /** Show this expression for a few seconds. Optional: the default does nothing. */
    fun onEmotion(emotion: AssistantEmotion) {}
}
