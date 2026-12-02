package me.prodoelmit.codejourney.mcp

import com.intellij.mcpserver.ClientInfo
import com.intellij.mcpserver.McpCallAdditionalDataElement
import com.intellij.mcpserver.McpCallInfo
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolCallResultContent
import com.intellij.mcpserver.McpToolFilter
import com.intellij.mcpserver.emptyMcpCallHeaders
import com.intellij.mcpserver.impl.McpServerService
import com.intellij.mcpserver.impl.util.asTools
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.prodoelmit.codejourney.JourneyService
import java.io.File
import java.util.concurrent.Callable

/** The history tools, called the way the IDE's MCP server calls them. */
class JourneyToolsetHistoryTest : BasePlatformTestCase() {
    private val tools by lazy { JourneyToolset().asTools(Json).associateBy { it.descriptor.name } }

    override fun setUp() {
        super.setUp()
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
    }

    private fun call(name: String, arguments: String): McpToolCallResult {
        val tool = tools.getValue(name)
        val args = Json.parseToJsonElement(arguments) as JsonObject
        val info = McpCallInfo(
            callId = 1,
            clientInfo = ClientInfo("test", "1"),
            project = project,
            mcpToolDescriptor = tool.descriptor,
            rawArguments = args,
            meta = JsonObject(emptyMap()),
            mcpSessionOptions = McpServerService.McpSessionOptions(
                McpServerService.AskCommandExecutionMode.DONT_ASK,
                McpToolFilter.AllowAll,
            ),
            headers = emptyMcpCallHeaders(),
            sessionId = null,
            toolCallId = com.intellij.mcpserver.McpToolCallId("1"),
        )
        val future = ApplicationManager.getApplication().executeOnPooledThread(
            Callable { runBlocking { withContext(McpCallAdditionalDataElement(info)) { tool.call(args) } } },
        )
        return PlatformTestUtil.waitForFuture(future, 30_000L)
    }

    private fun McpToolCallResult.json(): JsonObject {
        assertFalse(content.toString(), isError)
        val text = (content.single() as McpToolCallResultContent.Text).text
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    fun testToolsAndTheirSchemas() {
        assertEquals(
            setOf("show_journey", "list_journeys", "reopen_journey", "get_questions", "answer_question", "subscribe_questions"),
            tools.keys,
        )
        // The IDE adds `projectPath` to every tool.
        val list = tools.getValue("list_journeys").descriptor.inputSchema
        assertEquals(setOf("projectPath"), list.propertiesSchema.keys)
        assertTrue(list.requiredProperties.isEmpty())
        val reopen = tools.getValue("reopen_journey").descriptor.inputSchema
        assertEquals(setOf("id", "projectPath"), reopen.propertiesSchema.keys)
        assertEquals(setOf("id"), reopen.requiredProperties)
    }

    fun testShownJourneyIsListedAndReopenedById() {
        val directory = FileUtil.createTempDirectory("journey", null)
        val source = File(directory, "sample.txt")
        source.writeText("one\nthe target line\n")
        val root = Json.encodeToString(directory.path)
        for (title in listOf("First", "Second")) {
            call(
                "show_journey",
                """{"title":"$title","root":$root,
                    "steps":[{"text":"t","links":[{"file":"sample.txt","anchor":"the target line"}]}]}""",
            ).json()
        }

        val listed = call("list_journeys", "{}").json().getValue("journeys").jsonArray.map { it.jsonObject }
        assertEquals(listOf("Second", "First"), listed.map { it.text("title") })
        assertEquals(listOf("true", "false"), listed.map { it.text("last_shown") })
        assertEquals("1", listed[0].text("steps"))
        java.time.Instant.parse(listed[0].text("shown_at"))

        source.writeText("zero\none\nthe target line\n")
        val reopened = call("reopen_journey", """{"id":"${listed[1].text("id")}"}""").json()

        val link = reopened.getValue("links").jsonArray.single().jsonObject
        assertEquals(3, link.getValue("line").jsonPrimitive.int)
        val after = call("list_journeys", "{}").json().getValue("journeys").jsonArray.map { it.jsonObject }
        assertEquals(listOf("false", "true"), after.map { it.text("last_shown") })
    }

    fun testUnknownIdIsAnError() {
        val failure = runCatching { call("reopen_journey", """{"id":"../nope"}""") }
        val message = failure.fold({ assertTrue(it.isError); it.content.toString() }, { it.toString() })
        assertTrue(message, "list_journeys" in message)
    }
}
