package app.fds

import app.fds.core.tool.SchemaValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaIntegerArrayTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun validate(value: String, type: String = "integer") =
        SchemaValidator.validate(
            obj("""{"properties":{"ids":{"type":"array","maxItems":500,"items":{"type":"$type"}}}}"""),
            obj("""{"ids":$value}""")
        )

    @Test fun acceptsIdsAndHonorsLimit() {
        assertTrue(validate("[0,1,2]").isEmpty())
        assertTrue(validate((0 until 500).toList().toString()).isEmpty())
        assertEquals(listOf("ids has too many items"), validate((0..500).toList().toString()))
    }

    @Test fun rejectsInvalidItemsWithoutEchoingValues() {
        for (bad in listOf("\"1\"", "true", "null", "1.5", "{}", "[]", "9223372036854775808")) {
            assertEquals(listOf("ids[1] must be an integer"), validate("[0,$bad]"))
        }
        assertEquals(listOf("ids must be an array"), validate("\"0,1\""))
    }

    @Test fun preservesOtherArrayRules() {
        assertTrue(validate("[\"a\"]", "string").isEmpty())
        assertTrue(validate("[1]", "string").isNotEmpty())
        assertTrue(validate("[]", "unknown").isNotEmpty())
    }
}
