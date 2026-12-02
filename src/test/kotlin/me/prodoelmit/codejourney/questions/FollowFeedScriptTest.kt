package me.prodoelmit.codejourney.questions

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The plugin's monitor script, run for real against a feed in a temporary directory. */
class FollowFeedScriptTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val script = File("claude-plugin/monitors/follow-feed.sh").absoluteFile
    private val feed by lazy { folder.root.toPath().resolve("questions.jsonl") }
    private var process: Process? = null
    private val output = LinkedBlockingQueue<String>()

    @Before
    fun requireShell() {
        assumeTrue(script.isFile && File("/bin/sh").exists())
        Files.createFile(feed)
    }

    @After
    fun stop() {
        process?.destroy()
        process?.waitFor(5, TimeUnit.SECONDS)
    }

    private fun start(owner: String = "mon-test") {
        val builder = ProcessBuilder("sh", script.path, feed.toString())
        builder.environment()["CODE_JOURNEY_OWNER"] = owner
        builder.redirectErrorStream(true)
        val started = builder.start()
        process = started
        thread(isDaemon = true) {
            started.inputStream.bufferedReader().use { reader: BufferedReader ->
                reader.lineSequence().forEach(output::add)
            }
        }
        // The first line announces the owner id.
        val ready = output.poll(20, TimeUnit.SECONDS)
        assertTrue(ready.toString(), ready!!.contains("Your owner id is $owner"))
        // tail -n0 must have opened the file before lines are appended.
        Thread.sleep(1500)
    }

    private fun line(id: String, project: String) = QuestionFeed.line(
        Question(id, null, 0, QuestionSelection(SelectionKind.EDITOR, "x"), "?", 0), project,
    )

    private fun append(vararg lines: String) =
        Files.writeString(feed, lines.joinToString("") { it + "\n" }, StandardOpenOption.APPEND)

    private fun heard(count: Int): List<String> = (1..count).map {
        output.poll(20, TimeUnit.SECONDS) ?: error("Only ${it - 1} of $count lines arrived")
    }

    private fun ids(lines: List<String>) = lines.map { Regex("\"question_id\":\"([^\"]*)\"").find(it)!!.groupValues[1] }

    @Test
    fun withoutASubscriptionEveryProjectIsHeard() {
        start()
        append(line("q-1", "/p/one"), "not a question", line("q-2", "/p/two"))

        assertEquals(listOf("q-1", "q-2"), ids(heard(2)))
    }

    @Test
    fun withASubscriptionOnlyItsProjectsAreHeardAndItChangesLive() {
        val subscriptions = QuestionSubscriptions(folder.root.toPath().resolve("subscriptions"))
        start()
        subscriptions.set("mon-test", listOf("/p/one"))
        // An exact path, not a prefix, and not another session's subscription.
        subscriptions.set("someone-else", listOf("/p/two"))
        append(line("q-1", "/p/one"), line("q-2", "/p/one/sub"), line("q-3", "/p/two"), line("q-4", "/p/one"))

        assertEquals(listOf("q-1", "q-4"), ids(heard(2)))

        subscriptions.set("mon-test", emptyList())
        append(line("q-5", "/p/two"))
        assertEquals(listOf("q-5"), ids(heard(1)))
    }
}
