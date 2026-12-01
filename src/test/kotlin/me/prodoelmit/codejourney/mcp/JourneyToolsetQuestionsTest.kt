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
import com.intellij.openapi.components.service
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.questions.QuestionFeed
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.ui.PageSelection
import java.util.concurrent.Callable

/** The question tools, called the way the IDE's MCP server calls them. */
class JourneyToolsetQuestionsTest : BasePlatformTestCase() {
    private val tools by lazy { JourneyToolset().asTools(Json).associateBy { it.descriptor.name } }
    private val service get() = project.service<JourneyService>()

    override fun setUp() {
        super.setUp()
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
    }

    private fun <T> await(action: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { action() } })
        return PlatformTestUtil.waitForFuture(future, 30_000L)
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
        return await { withContext(McpCallAdditionalDataElement(info)) { tool.call(args) } }
    }

    private fun McpToolCallResult.json(): JsonObject {
        assertFalse(content.toString(), isError)
        val text = (content.single() as McpToolCallResultContent.Text).text
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun failure(name: String, arguments: String): String = runCatching { call(name, arguments) }
        .fold({ assertTrue(it.content.toString(), it.isError); it.content.toString() }, { it.toString() })

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.questions() = getValue("questions").jsonArray.map { it.jsonObject }

    private fun show(title: String, extra: String = "") =
        call("show_journey", """{"title":"$title","steps":[{"text":"prose of it","title":"S"}]$extra}""").json()

    private fun ask(journey: String, text: String) = await {
        val selection = QuestionSelection(SelectionKind.CODE, "x", "a.cpp", 4, 5, "x()")
        service.ask(PageSelection(journey, 1, selection), text)
    }

    fun testSchemas() {
        fun schema(name: String) = tools.getValue(name).descriptor.inputSchema
        assertEquals(
            setOf("journey_id", "status", "claim", "owner"),
            schema("get_questions").propertiesSchema.keys,
        )
        assertTrue(schema("get_questions").requiredProperties.isEmpty())
        // The question's own project decides, so that they work from any working directory.
        assertEquals(
            setOf("id", "markdown", "links", "code", "diffs"),
            schema("answer_question").propertiesSchema.keys,
        )
        assertTrue("projectPath" in schema("show_journey").propertiesSchema.keys)
        assertTrue("projectPath" in schema("list_journeys").propertiesSchema.keys)
        assertTrue("projectPath" in schema("reopen_journey").propertiesSchema.keys)
        assertEquals(setOf("id", "markdown"), schema("answer_question").requiredProperties)
        assertEquals(setOf("title", "steps"), schema("show_journey").requiredProperties)
        assertTrue("reply_to" in schema("show_journey").propertiesSchema.keys)
        assertTrue("owner" in schema("show_journey").propertiesSchema.keys)
    }

    fun testQuestionsAreClaimedByOneOwnerAndCarryTheirProject() {
        val journey = show("Claimed").text("journey_id")
        val question = ask(journey, "Who?")

        val plain = call("get_questions", "{}").json()
        val info = plain.questions().single()
        assertEquals(project.basePath, info.text("project_path"))
        assertEquals("null", info.text("claimed_by"))
        assertEquals("null", plain.text("owner"))

        val first = call("get_questions", """{"claim":true,"owner":"session-a"}""").json()
        assertEquals("session-a", first.text("owner"))
        assertEquals(question.id, first.questions().single().text("id"))
        assertEquals("session-a", first.questions().single().text("claimed_by"))
        assertTrue(call("get_questions", """{"claim":true,"owner":"session-b"}""").json().questions().isEmpty())
        // Listing without claiming shows who holds it.
        assertEquals("session-a", call("get_questions", "{}").json().questions().single().text("claimed_by"))
        // The holder gets it again, e.g. after a retry.
        assertEquals(1, call("get_questions", """{"claim":true,"owner":"session-a"}""").json().questions().size)
        // Without an owner one is made up and returned.
        assertTrue(call("get_questions", """{"claim":true}""").json().text("owner").startsWith("agent-"))
        assertTrue("pending" in failure("get_questions", """{"claim":true,"status":"all"}"""))

        call("answer_question", """{"id":"${question.id}","markdown":"Me."}""").json()
        assertTrue(call("get_questions", """{"claim":true,"owner":"session-b"}""").json().questions().isEmpty())
    }

    fun testAJourneyShownWithAnOwnerIsOfferedToItFirst() {
        val journey = show("Mine", ""","owner":"session-a"""").text("journey_id")
        ask(journey, "Whose?")

        assertTrue(call("get_questions", """{"claim":true,"owner":"session-b"}""").json().questions().isEmpty())
        assertEquals(1, call("get_questions", """{"claim":true,"owner":"session-a"}""").json().questions().size)
    }

    fun testQuestionIsFetchedAnsweredAndNoLongerPending() {
        val shown = show("Asked about")
        val journey = shown.text("journey_id")
        assertEquals(service.feed!!.file.toString(), shown.text("question_feed"))
        assertEquals(shown.text("question_feed"), call("list_journeys", "{}").json().text("question_feed"))
        val question = ask(journey, "Why?")

        val pending = call("get_questions", "{}").json()
        assertEquals(shown.text("question_feed"), pending.text("question_feed"))
        val watch = QuestionFeed.watchInstruction(shown.text("question_feed"))!!
        assertEquals(watch, shown.text("watch"))
        assertEquals(watch, call("list_journeys", "{}").json().text("watch"))
        assertEquals(watch, pending.text("watch"))
        assertEquals(watch, call("reopen_journey", """{"id":"$journey"}""").json().text("watch"))
        val info = pending.questions().single()
        val expected = mapOf(
            "id" to question.id, "status" to "pending", "question" to "Why?", "journey_id" to journey,
            "journey_title" to "Asked about", "step" to "1", "step_title" to "S", "step_text" to "prose of it",
            "selection_kind" to "code", "selected_text" to "x", "file" to "a.cpp", "start_line" to "4",
            "end_line" to "5", "anchor" to "x()", "answer" to "null",
        )
        assertEquals(expected, expected.keys.associateWith { info.text(it) })
        assertTrue(call("get_questions", """{"journey_id":"j-0-0"}""").json().questions().isEmpty())

        val answer = call(
            "answer_question",
            """{"id":"${question.id}","markdown":"See [it](link:1) and [no](link:2).",
                "links":[{"file":"missing.cpp","anchor":"x"}]}""",
        ).json()

        assertEquals(journey, answer.text("journey_id"))
        val report = answer.getValue("report").jsonObject
        assertEquals("file_not_found", report.getValue("links").jsonArray.single().jsonObject.text("status"))
        assertEquals("link:2", report.getValue("bad_references").jsonArray.single().jsonObject.text("reference"))
        assertTrue(call("get_questions", "{}").json().questions().isEmpty())
        val done = call("get_questions", """{"status":"answered"}""").json().questions().single()
        assertEquals("See [it](link:1) and [no](link:2).", done.text("answer"))
        assertEquals(1, call("get_questions", """{"status":"all"}""").json().questions().size)
        val again = failure("answer_question", """{"id":"${question.id}","markdown":"again"}""")
        assertTrue(again, "answered already" in again)
    }

    fun testShowJourneyRepliesToAQuestion() {
        val journey = show("Asked about").text("journey_id")
        val question = ask(journey, "All of it?")

        val reply = show("Reply", ""","reply_to":"${question.id}"""")

        val done = call("get_questions", """{"status":"all"}""").json().questions().single()
        assertEquals(reply.text("journey_id"), done.text("answer_journey_id"))
        val unknown = failure("show_journey", """{"title":"t","steps":[{"text":"t"}],"reply_to":"q-none"}""")
        assertTrue(unknown, "No question" in unknown)
        assertEquals("Reply", service.journey!!.title)
    }

    private fun askEditor(text: String) = await {
        val selection = QuestionSelection(SelectionKind.EDITOR, "int a;", "src/a.cpp", 1, 2, "int a;", language = "C++")
        service.askEditor(selection, text)
    }

    fun testEditorQuestionIsAnnouncedFetchedAndAnsweredWithoutAJourney() {
        service.feed.file.toFile().delete()
        val question = askEditor("What is a?")

        // The feed line names no journey and no step.
        val line = Json.parseToJsonElement(service.feed.file.toFile().readLines().single()).jsonObject
        assertEquals(
            mapOf("question_id" to question.id, "kind" to "editor", "journey_id" to "null", "step" to "null"),
            listOf("question_id", "kind", "journey_id", "step").associateWith { line.text(it) },
        )

        val info = call("get_questions", "{}").json().questions().single()
        val expected = mapOf(
            "id" to question.id, "kind" to "editor", "status" to "pending", "question" to "What is a?",
            "project_path" to project.basePath, "journey_id" to "null", "journey_title" to "null", "step" to "null",
            "step_text" to "", "selection_kind" to "editor", "selected_text" to "int a;", "file" to "src/a.cpp",
            "start_line" to "1", "end_line" to "2", "anchor" to "int a;", "language" to "C++",
            "touches_journey_id" to "null", "answer" to "null",
        )
        assertEquals(expected, expected.keys.associateWith { info.text(it) })
        // It can be claimed like any other.
        assertEquals(1, call("get_questions", """{"claim":true,"owner":"session-a"}""").json().questions().size)
        assertTrue(call("get_questions", """{"claim":true,"owner":"session-b"}""").json().questions().isEmpty())

        val answer = call(
            "answer_question",
            """{"id":"${question.id}","markdown":"It is [a](link:1).","links":[{"file":"src/a.cpp","anchor":"int a;"}]}""",
        ).json()

        assertEquals(question.id, answer.text("question_id"))
        assertEquals("null", answer.text("journey_id"))
        assertEquals("null", answer.text("step"))
        assertTrue(call("get_questions", "{}").json().questions().isEmpty())
        val done = call("get_questions", """{"status":"answered"}""").json().questions().single()
        assertEquals("It is [a](link:1).", done.text("answer"))
        PlatformTestUtil.waitWithEventsDispatching(
            "Not shown", { service.editorQuestions.singleOrNull()?.answer != null }, 30,
        )
        val again = failure("answer_question", """{"id":"${question.id}","markdown":"again"}""")
        assertTrue(again, "answered already" in again)
    }

    fun testQuestionsOfJourneysAndOfTheEditorAreListedTogetherOldestFirst() {
        val journey = show("Both").text("journey_id")
        val first = ask(journey, "From the journey?")
        val second = askEditor("From the editor?")

        val listed = call("get_questions", "{}").json().questions()

        assertEquals(listOf(first.id, second.id), listed.map { it.text("id") })
        assertEquals(listOf("journey", "editor"), listed.map { it.text("kind") })
        assertEquals(listOf(journey, "null"), listed.map { it.text("journey_id") })
    }

    fun testBadArguments() {
        assertTrue("status" in failure("get_questions", """{"status":"new"}"""))
        assertTrue("No question" in failure("answer_question", """{"id":"q-none","markdown":"m"}"""))
        assertTrue("blank" in failure("answer_question", """{"id":"q-none","markdown":" "}"""))
    }
}
