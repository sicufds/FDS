package app.fds.local

/** How a model expects a conversation to be written out. Different model families use different markers. */
enum class ChatFormat(val label: String, private val stops: List<String>) {
    CHATML("ChatML（Qwen 等）", listOf("<|im_end|>")),
    LLAMA3("Llama 3", listOf("<|eot_id|>")),
    GEMMA("Gemma", listOf("<end_of_turn>")),
    MISTRAL("Mistral / Llama 2", listOf("</s>")),
    PHI3("Phi", listOf("<|end|>"));

    /** [turns] are ("user" | "assistant", text) in order. Returns a prompt that ends where the model should start writing. */
    fun render(system: String, turns: List<Pair<String, String>>): String {
        // (The start-of-text marker is added by the engine itself, so it is left out here.)
        val sb = StringBuilder()
        when (this) {
            CHATML -> {
                sb.append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
                for ((r, t) in turns) sb.append("<|im_start|>").append(r).append('\n').append(t).append("<|im_end|>\n")
                sb.append("<|im_start|>assistant\n")
            }
            LLAMA3 -> {
                sb.append("<|start_header_id|>system<|end_header_id|>\n\n").append(system).append("<|eot_id|>")
                for ((r, t) in turns) sb.append("<|start_header_id|>").append(r).append("<|end_header_id|>\n\n").append(t).append("<|eot_id|>")
                sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n")
            }
            GEMMA -> {
                // Gemma has no system role: the instructions go in front of the first user message.
                var first = true
                for ((r, t) in turns) {
                    val role = if (r == "assistant") "model" else "user"
                    sb.append("<start_of_turn>").append(role).append('\n')
                    if (first && role == "user") sb.append(system).append("\n\n")
                    first = false
                    sb.append(t).append("<end_of_turn>\n")
                }
                sb.append("<start_of_turn>model\n")
            }
            MISTRAL -> {
                var first = true
                for ((r, t) in turns) {
                    if (r == "assistant") {
                        sb.append(t).append("</s>")
                    } else {
                        sb.append("[INST] ")
                        if (first) sb.append(system).append("\n\n")
                        sb.append(t).append(" [/INST]")
                    }
                    first = false
                }
            }
            PHI3 -> {
                sb.append("<|system|>\n").append(system).append("<|end|>\n")
                for ((r, t) in turns) sb.append("<|").append(r).append("|>\n").append(t).append("<|end|>\n")
                sb.append("<|assistant|>\n")
            }
        }
        return sb.toString()
    }

    /** Removes end-of-turn markers the model may print at the end of its answer. */
    fun clean(text: String): String {
        var t = text
        for (s in ALL_STOPS) t = t.replace(s, "")
        return t.replace(Regex("(?s)<think>.*?</think>"), "").trim()
    }

    companion object {
        private val ALL_STOPS = listOf("<|im_end|>", "<|eot_id|>", "<end_of_turn>", "</s>", "<|end|>", "<|endoftext|>")

        /** Picks the format from the model's own chat template, or from its family when there is none. */
        fun detect(template: String?, arch: String?): ChatFormat {
            val t = template.orEmpty()
            return when {
                "<|im_start|>" in t -> CHATML
                "<|start_header_id|>" in t -> LLAMA3
                "<start_of_turn>" in t -> GEMMA
                "[INST]" in t -> MISTRAL
                "<|assistant|>" in t && "<|end|>" in t -> PHI3
                arch == "gemma" || arch == "gemma2" || arch == "gemma3" -> GEMMA
                arch == "phi3" -> PHI3
                arch == "mistral" -> MISTRAL
                arch == "llama" -> LLAMA3
                else -> CHATML
            }
        }
    }
}
