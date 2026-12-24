package app.fds

import app.fds.core.tool.SchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaObjectArrayTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    private val schema = obj(
        """{"type":"object","properties":{"edits":{"type":"array","maxItems":2,"items":{"type":"object",
        "properties":{"old":{"type":"string"},"new":{"type":"string"}},"required":["old","new"]}}},"required":["edits"]}"""
    )

    @Test
    fun objectArrays() {
        assertTrue(SchemaValidator.validate(schema, obj("""{"edits":[{"old":"a","new":"b"}]}""")).isEmpty())
        assertTrue(SchemaValidator.validate(schema, obj("""{"edits":[{"old":"a"}]}""")).isNotEmpty())
        assertTrue(SchemaValidator.validate(schema, obj("""{"edits":[{"old":"a","new":"b","x":"c"}]}""")).isNotEmpty())
        assertTrue(SchemaValidator.validate(schema, obj("""{"edits":["a"]}""")).isNotEmpty())
        assertTrue(SchemaValidator.validate(schema, obj("""{"edits":[{"old":"a","new":"b"},{"old":"a","new":"b"},{"old":"a","new":"b"}]}""")).isNotEmpty())
    }
}
