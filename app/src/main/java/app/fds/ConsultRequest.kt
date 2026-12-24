package app.fds

import kotlinx.serialization.json.*

/** One immutable, user-reviewed question. No history, persona, files or tool definitions. */
internal class ConsultRequest(val agent: String, val model: String, val destination: String, val question: String) {
    init { require(question.isNotBlank() && question.length <= 600 && destination.isNotBlank()) }
    fun checkBeforeSend(currentAgent: String, currentModel: String?, target: String, sensitive: Boolean) {
        check(agent == currentAgent && model == currentModel && destination == target && !sensitive)
    }
    fun messages(): JsonArray = buildJsonArray {
        add(buildJsonObject { put("role", "user"); put("content", question) })
    }
}