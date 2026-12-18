package me.prodoelmit.codejourney.mcp

import com.intellij.mcpserver.McpToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.reflect.KCallable
import kotlin.reflect.KParameter

/** Checks the input schema as the IDE's own generator builds it. */
class JourneyToolsetSchemaTest {
    private val properties: JsonElement = JsonObject(generate().propertiesSchema)

    /** The generator is internal to the MCP server plugin, hence reflection. */
    private fun generate(): McpToolSchema = Class.forName("com.intellij.mcpserver.impl.util.Schema_utilKt")
        .getMethod("parametersSchema", KCallable::class.java, Array<KParameter>::class.java)
        .invoke(null, JourneyToolset::show_journey, emptyArray<KParameter>()) as McpToolSchema

    private fun JsonElement.required(): List<String> =
        (jsonObject["required"] as? JsonArray)?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    @Test
    fun defaultedStepFieldsAreOptional() {
        val step = properties.jsonObject.getValue("steps").jsonObject.getValue("items")
        assertEquals(step.toString(), listOf("text"), step.required())
        val link = step.jsonObject.getValue("properties").jsonObject.getValue("links").jsonObject.getValue("items")
        assertEquals(link.toString(), listOf("file", "anchor"), link.required())
        val code = step.jsonObject.getValue("properties").jsonObject.getValue("code").jsonObject.getValue("items")
        assertEquals(code.toString(), listOf("file", "anchor"), code.required())
        val diff = step.jsonObject.getValue("properties").jsonObject.getValue("diffs").jsonObject.getValue("items")
        assertEquals(diff.toString(), listOf("file"), diff.required())
    }

    @Test
    fun topLevelInputsAreAllOptional() {
        assertTrue(properties.toString(), generate().requiredProperties.isEmpty())
        assertTrue(properties.jsonObject.containsKey("file"))
    }
}
