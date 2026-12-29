package app.fds.core.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A deliberately small JSON-schema subset. Supported keywords:
 * "properties" (type: string | integer | number | boolean | array of string, integer or object, maxLength, minLength, maxItems),
 * "required", and "additionalProperties" (default: false).
 * Anything it does not understand is rejected (fail closed).
 * Error messages name fields but never echo argument values.
 */
object SchemaValidator {

    fun validate(schema: JsonObject, arguments: JsonObject): List<String> {
        val errors = mutableListOf<String>()
        val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
        val required = (schema["required"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: emptyList()
        val allowExtra = (schema["additionalProperties"] as? JsonPrimitive)?.booleanOrNull ?: false

        for (name in required) {
            if (name !in arguments) errors.add("missing required field: $name")
        }
        for ((name, value) in arguments) {
            val spec = properties[name] as? JsonObject
            if (spec == null) {
                if (!allowExtra) errors.add("unexpected field: $name")
                continue
            }
            checkValue(name, spec, value, errors)
        }
        return errors
    }

    private fun checkValue(name: String, spec: JsonObject, value: JsonElement, errors: MutableList<String>) {
        val type = (spec["type"] as? JsonPrimitive)?.contentOrNull
        val prim = value as? JsonPrimitive
        when (type) {
            "string" -> {
                if (prim == null || !prim.isString) {
                    errors.add("$name must be a string")
                    return
                }
                val max = (spec["maxLength"] as? JsonPrimitive)?.intOrNull
                val min = (spec["minLength"] as? JsonPrimitive)?.intOrNull
                if (max != null && prim.content.length > max) errors.add("$name is too long")
                if (min != null && prim.content.length < min) errors.add("$name is too short")
            }
            "integer" ->
                if (prim == null || prim.isString || prim.longOrNull == null) errors.add("$name must be an integer")
            "number" ->
                if (prim == null || prim.isString || prim.doubleOrNull == null) errors.add("$name must be a number")
            "boolean" ->
                if (prim == null || prim.isString || prim.booleanOrNull == null) errors.add("$name must be a boolean")
            "object" -> if (value !is JsonObject) errors.add("$name must be an object")
            "array" -> {
                val arr = value as? JsonArray
                if (arr == null) {
                    errors.add("$name must be an array")
                    return
                }
                val itemSpec = spec["items"] as? JsonObject
                val itemType = (itemSpec?.get("type") as? JsonPrimitive)?.contentOrNull
                val maxItems = (spec["maxItems"] as? JsonPrimitive)?.intOrNull ?: 100
                if (arr.size > maxItems) { errors.add("$name has too many items"); return }
                if (itemType == "object" && itemSpec != null) {
                    // 对象数组（如 code.edit 的 edits）：每一项按它自己的字段检查
                    val props = itemSpec["properties"] as? JsonObject ?: JsonObject(emptyMap())
                    val req = (itemSpec["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
                    for ((i, item) in arr.withIndex()) {
                        val o = item as? JsonObject
                        if (o == null) { errors.add("$name[$i] must be an object"); return }
                        for (r in req) if (r !in o) errors.add("$name[$i].$r is required")
                        for ((k, v) in o) {
                            val ps = props[k] as? JsonObject
                            if (ps == null) {
                                if (props.isNotEmpty()) errors.add("$name[$i].$k is not allowed")
                                continue
                            }
                            checkValue("$name[$i].$k", ps, v, errors)
                        }
                    }
                    return
                }
                if (itemType == "integer" && itemSpec != null) {
                    for ((i, item) in arr.withIndex()) {
                        val before = errors.size
                        checkValue("$name[$i]", itemSpec, item, errors)
                        if (errors.size != before) return
                    }
                    return
                }
                if (itemType != "string") {
                    errors.add("$name has an unsupported schema type")
                    return
                }
                for (item in arr) {
                    val ip = item as? JsonPrimitive
                    if (ip == null || !ip.isString) { errors.add("$name items must be strings"); break }
                    if (ip.content.length > 500) { errors.add("$name item is too long"); break }
                }
            }
            else -> errors.add("$name has an unsupported schema type")
        }
    }
}
