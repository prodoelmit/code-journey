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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.questions.QuestionFeed
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionPrompt
import me.prodoelmit.codejourney.questions.QuestionSubscriptions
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

    fun testAProjectQuestionSaysThereIsNoFileOrJourneyAndItsReplyDoesToo() {
        val service = project.service<JourneyService>()
        val question = await { service.askEditor(QuestionSelection(SelectionKind.PROJECT, ""), "Where is main?") }

        val listed = call("get_questions", "{}").json().questions().single()

        assertEquals("project", listed.text("kind"))
        assertEquals("project", listed.text("selection_kind"))
        assertEquals(project.basePath, listed.text("project_path"))
        for (key in listOf("journey_id", "file", "root", "step", "start_line")) {
            assertTrue(key, listed[key].let { it == null || it is JsonNull })
        }

        call("answer_question", """{"id":"${question.id}","markdown":"In main.cpp."}""").json()
        val reply = await { service.reply(question.id, "And the tests?", QuestionIntent.ASK) }
        val followUp = call("get_questions", "{}").json().questions().single()
        assertEquals(reply.id, followUp.text("id"))
        assertEquals("project", followUp.text("kind"))
        assertTrue(tools.getValue("get_questions").descriptor.description.contains("`project`"))
    }

    fun testApprovalCarriesTheDiffsAndTypedTextDoesNot() {
        val journey = show("Proposals").text("journey_id")
        val question = ask(journey, "Fix?")
        val diffs = """[{"file":"a.cpp","label":"one","before_text":"x","after_text":"y"}]"""
        assertTrue(
            failure("answer_question", """{"id":"${question.id}","markdown":"m","proposal":true}""")
                .contains("Not a proposal"),
        )
        call("answer_question", """{"id":"${question.id}","markdown":"m","diffs":$diffs,"proposal":true}""").json()
        val typed = await { service.reply(question.id, "Approved.", QuestionIntent.REQUEST) }
        val approval = await { service.approve(question.id) }

        val listed = call("get_questions", "{}").json().questions().associateBy { it.text("id") }

        assertFalse(listed.getValue(typed.id)["approves"] is JsonObject)
        val approves = listed.getValue(approval.id).getValue("approves").jsonObject
        assertEquals(question.id, approves.text("question_id"))
        assertEquals(
            Json.parseToJsonElement(diffs), approves.getValue("diffs"),
        )
        val thread = listed.getValue(approval.id).getValue("thread").jsonArray.map { it.jsonObject }
        assertEquals("true", thread.first().text("proposal"))
        assertEquals(question.id, thread.last().text("approves"))
        val parameters = tools.getValue("answer_question").descriptor.inputSchema.propertiesSchema.keys
        assertTrue("proposal" in parameters && "approves" !in parameters)
    }

    fun testSchemas() {
        fun schema(name: String) = tools.getValue(name).descriptor.inputSchema
        // The IDE resolves a project for EVERY call before the tool runs (McpSessionHandler's call handler ->
        // McpSessionProjectResolverImpl.resolveSessionProject) and answers "Unable to determine the target project"
        // without projectPath, a header or client roots, even for includeProjectPath=false. So every tool has to offer it;
        // the two question tools ignore its value and look in all open projects.
        assertEquals(
            setOf("journey_id", "status", "claim", "owner", "projectPath"),
            schema("get_questions").propertiesSchema.keys,
        )
        // It needs projectPath like every tool: the IDE resolves a project first.
        assertEquals(setOf("owner", "projects", "projectPath"), schema("subscribe_questions").propertiesSchema.keys)
        assertEquals(setOf("owner", "projects"), schema("subscribe_questions").requiredProperties)
        assertTrue(schema("get_questions").requiredProperties.isEmpty())
        assertEquals(
            setOf("id", "markdown", "links", "code", "diffs", "proposal", "projectPath"),
            schema("answer_question").propertiesSchema.keys,
        )
        assertTrue("projectPath" in schema("show_journey").propertiesSchema.keys)
        assertTrue("projectPath" in schema("list_journeys").propertiesSchema.keys)
        assertTrue("projectPath" in schema("reopen_journey").propertiesSchema.keys)
        assertEquals(setOf("id", "markdown"), schema("answer_question").requiredProperties)
        assertTrue(schema("show_journey").requiredProperties.isEmpty()) // title+steps or file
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

    private fun JsonObject.array(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    fun testClaimingHonoursTheSubscriptionOfTheOwner() {
        val journey = show("Subscribed").text("journey_id")
        val question = ask(journey, "Mine or yours?")
        val other = java.nio.file.Files.createTempDirectory("foreign").toRealPath().toString()
        try {
            val own = QuestionSubscriptions.normalize(project.basePath!!)

            val subscribed = call("subscribe_questions", """{"owner":"session-foreign","projects":["$other"]}""").json()
            assertEquals(listOf(other), subscribed.array("projects"))
            assertEquals("false", subscribed.text("all_projects"))
            // A stray wake-up of a session that follows another project cannot take the question ...
            assertTrue(call("get_questions", """{"claim":true,"owner":"session-foreign"}""").json().questions().isEmpty())
            assertEquals("null", call("get_questions", "{}").json().questions().single().text("claimed_by"))
            // ... which stays for the one that follows this project, and for one with no subscription.
            call("subscribe_questions", """{"owner":"session-own","projects":["${project.basePath}/"]}""").json()
            assertEquals(listOf(own), QuestionSubscriptions(subscriptionsDirectory()).projectsOf("session-own"))
            assertEquals(question.id, call("get_questions", """{"claim":true,"owner":"session-own"}""").json().questions().single().text("id"))
            // A subscription replaces; an empty list is all projects again.
            call("subscribe_questions", """{"owner":"session-foreign","projects":[]}""").json()
            assertEquals(question.id, call("get_questions", """{"claim":true,"owner":"session-own"}""").json().questions().single().text("id"))
            assertTrue(call("get_questions", """{"claim":true,"owner":"session-foreign"}""").json().questions().isEmpty())
            service.history.answer(question.id, me.prodoelmit.codejourney.model.JourneyStep("done"))
            assertEquals(
                "true",
                call("subscribe_questions", """{"owner":"session-own","projects":[]}""").json().text("all_projects"),
            )
        } finally {
            QuestionSubscriptions(subscriptionsDirectory()).run {
                set("session-foreign", emptyList())
                set("session-own", emptyList())
            }
            java.io.File(other).delete()
        }
        assertTrue("owner" in failure("subscribe_questions", """{"owner":"../x","projects":[]}"""))
    }

    private fun subscriptionsDirectory() =
        QuestionSubscriptions.defaultDirectory(QuestionFeed.defaultDirectory())

    fun testAThreadRoundTripsFromFollowUpToNestedAnswer() {
        val journey = show("Threaded").text("journey_id")
        val root = ask(journey, "Why?")
        call("answer_question", """{"id":"${root.id}","markdown":"A pre-existing issue, out of scope."}""").json()
        PlatformTestUtil.waitWithEventsDispatching(
            "Not shown", { service.journey?.questions?.singleOrNull()?.answer != null }, 30,
        )
        service.feed.file.toFile().delete()

        // The user selects text of the answer and asks for an action: the page puts it in reply to the question.
        val selection = QuestionSelection(SelectionKind.ANSWER, "pre-existing issue", inReplyTo = root.id)
        val followUp = await { service.ask(PageSelection(journey, 1, selection), "mark a TODO", QuestionIntent.REQUEST) }

        // The feed line names the parent, the thread and the intent.
        val line = Json.parseToJsonElement(service.feed.file.toFile().readLines().single()).jsonObject
        assertEquals(
            mapOf("question_id" to followUp.id, "parent_id" to root.id, "thread_id" to root.id, "intent" to "request"),
            listOf("question_id", "parent_id", "thread_id", "intent").associateWith { line.text(it) },
        )
        // get_questions carries the parent and its answer, so that the agent has the context.
        val info = call("get_questions", "{}").json().questions().single()
        val expected = mapOf(
            "id" to followUp.id, "parent_id" to root.id, "thread_id" to root.id, "intent" to "request",
            "parent_question" to "Why?", "parent_answer" to "A pre-existing issue, out of scope.",
            "in_reply_to" to root.id, "selection_kind" to "answer", "quote" to "pre-existing issue",
        )
        assertEquals(expected, expected.keys.associateWith { info.text(it) })
        // The place is that of the first message, and the whole thread comes along.
        val place = info.getValue("place").jsonObject
        assertEquals(listOf("code", "x"), listOf(place.text("selection_kind"), place.text("selected_text")))
        val thread = info.getValue("thread").jsonArray.map { it.jsonObject }
        assertEquals(listOf(root.id, followUp.id), thread.map { it.text("id") })
        assertEquals(listOf("A pre-existing issue, out of scope.", "null"), thread.map { it.text("answer") })
        assertEquals(listOf("null", "pre-existing issue"), thread.map { it.text("quote") })
        // A root question has none of it.
        val rootInfo = call("get_questions", """{"status":"all"}""").json().questions().first { it.text("id") == root.id }
        assertEquals("null", rootInfo.text("parent_id"))
        assertEquals("ask", rootInfo.text("intent"))
        assertEquals(listOf("null", "null"), listOf(rootInfo.text("quote"), rootInfo.text("place")))

        call("answer_question", """{"id":"${followUp.id}","markdown":"Marked a TODO in a.cpp."}""").json()
        PlatformTestUtil.waitWithEventsDispatching(
            "Not shown", { service.journey?.questions?.size == 2 && service.journey?.questions?.all { it.answer != null } == true }, 30,
        )

        val shown = service.journey!!.questions.map { it.question }
        assertEquals(listOf(root.id, followUp.id), shown.map { it.id })
        assertEquals(QuestionIntent.REQUEST, shown[1].intent)
        // A follow-up cannot name another journey's question.
        val other = show("Other").text("journey_id")
        val foreign = runCatching {
            await { service.ask(PageSelection(other, 1, selection), "no") }
        }
        assertTrue(foreign.exceptionOrNull().toString(), "belongs to another journey" in foreign.exceptionOrNull().toString())
    }

    fun testARequestSurvivesInTheHistory() {
        val journey = show("Requests").text("journey_id")
        val request = await {
            service.ask(PageSelection(journey, 1, QuestionSelection(SelectionKind.PROSE, "x")), "add a TODO", QuestionIntent.REQUEST)
        }

        val info = call("get_questions", "{}").json().questions().single()
        assertEquals("request", info.text("intent"))
        assertEquals(request.id, info.text("id"))
        assertEquals(QuestionIntent.REQUEST, service.history.question(request.id)!!.intent)
        assertTrue(QuestionPrompt.of(request, "Requests", null).contains("Request: add a TODO"))
        val editor = await {
            service.askEditor(QuestionSelection(SelectionKind.EDITOR, "int a;", "src/a.cpp", 1, 1), "mark it", null, QuestionIntent.REQUEST)
        }
        assertEquals("request", call("get_questions", "{}").json().questions().first { it.text("id") == editor.id }.text("intent"))
    }

    fun testBadArguments() {
        assertTrue("status" in failure("get_questions", """{"status":"new"}"""))
        assertTrue("No question" in failure("answer_question", """{"id":"q-none","markdown":"m"}"""))
        assertTrue("blank" in failure("answer_question", """{"id":"q-none","markdown":" "}"""))
    }
}
