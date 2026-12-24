package app.fds.assistant

import app.fds.assistant.skins.BallSkin
import app.fds.assistant.skins.LumiSkin

/**
 * The list of available skins. To add a skin: write a class implementing AssistantSkin
 * in assistant/skins/, then add ONE line below.
 */
object SkinRegistry {
    const val DEFAULT_ID = "lumi"

    private val factories: Map<String, () -> AssistantSkin> = linkedMapOf(
        "lumi" to { LumiSkin() },
        "ball" to { BallSkin() }
        // "pet" to { PetSkin() },
    )

    fun ids(): List<String> = factories.keys.toList()

    /** Unknown ids fall back to the default ball, so a typo can never leave the user without one. */
    fun create(id: String?): AssistantSkin = (factories[id] ?: factories.getValue(DEFAULT_ID))()
}
