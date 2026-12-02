package me.prodoelmit.codejourney.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.fileSize
import kotlin.io.path.readLines
import kotlin.io.path.readText

class QuestionFeedTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { folder.root.toPath().resolve("cj") }

    private fun question(number: Int) = Question(
        "q-$number", "j-abc-123", 2, QuestionSelection(SelectionKind.PROSE, "secret selection"),
        "secret question", 0,
    )

    private fun line(number: Int, project: String = "/some/project") =
        """{"v":3,"question_id":"q-$number","project":"$project","kind":"journey","journey_id":"j-abc-123","step":2,"asked_at":"1970-01-01T00:00:00Z","parent_id":null,"thread_id":null,"intent":"ask"}"""

    private fun key(feed: QuestionFeed) =
        Files.readAttributes(feed.file, BasicFileAttributes::class.java).fileKey()

    @Test
    fun aLineHoldsOnlyIdsAndTheProjectAndIsAppended() {
        val feed = QuestionFeed(directory)
        feed.append(question(1), "/some/project")
        val first = feed.file.readText()
        val key = key(feed)
        // Another instance and another project, as after a restart.
        QuestionFeed(directory).append(question(2), "/other/project")

        assertEquals(line(1) + "\n", first)
        assertEquals(first + line(2, "/other/project") + "\n", feed.file.readText())
        assertEquals(key, key(feed))
        assertEquals("questions.jsonl", feed.file.fileName.toString())
    }

    @Test
    fun anEditorQuestionHasNoJourneyAndNoStep() {
        val asked = Question(
            "q-9", null, 0, QuestionSelection(SelectionKind.EDITOR, "secret selection", "src/a.cpp", 1, 1),
            "secret question", 0,
        )

        assertEquals(
            """{"v":3,"question_id":"q-9","project":"/p","kind":"editor","journey_id":null,"step":null,"asked_at":"1970-01-01T00:00:00Z","parent_id":null,"thread_id":null,"intent":"ask"}""",
            QuestionFeed.line(asked, "/p"),
        )
    }

    @Test
    fun aFollowUpNamesItsParentAndThreadAndAGivenIntent() {
        val followUp = Question(
            "q-5", "j-abc-123", 2, QuestionSelection(SelectionKind.ANSWER, "x", inReplyTo = "q-1"), "mark a TODO", 0,
            parentId = "q-3", threadId = "q-1", intent = QuestionIntent.REQUEST,
        )

        assertEquals(
            """{"v":3,"question_id":"q-5","project":"/p","kind":"journey","journey_id":"j-abc-123","step":2,"asked_at":"1970-01-01T00:00:00Z","parent_id":"q-3","thread_id":"q-1","intent":"request"}""",
            QuestionFeed.line(followUp, "/p"),
        )
    }

    @Test
    fun theFileIsPrivateAndTouchKeepsIt() {
        assumeTrue("posix" in directory.fileSystem.supportedFileAttributeViews())
        val feed = QuestionFeed(directory, maxBytes = 1)
        feed.touch()
        assertEquals(0, feed.file.fileSize())
        fun mode() = PosixFilePermissions.toString(Files.getPosixFilePermissions(feed.file))
        assertEquals("rw-------", mode())
        feed.append(question(1), "/some/project")
        feed.touch()
        feed.append(question(2), "/some/project")
        assertEquals("rw-------", mode())
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(directory)))
    }

    @Test
    fun aFullFeedIsReplacedByANewFileWithTheNewLine() {
        val size = (line(1) + "\n").length.toLong()
        val feed = QuestionFeed(directory, maxBytes = 2 * size)
        feed.append(question(1), "/some/project")
        feed.append(question(2), "/some/project")
        val key = key(feed)
        assertEquals(listOf(line(1), line(2)), feed.file.readLines())

        feed.append(question(3), "/some/project")

        assertEquals(listOf(line(3)), feed.file.readLines())
        assertNotEquals(key, key(feed))
        assertEquals(listOf(feed.file), Files.list(directory).use { it.toList() })
    }

    @Test
    fun instancesShareOneLockSoProjectsCanAppendConcurrently() {
        val feeds = List(4) { QuestionFeed(directory) }
        val threads = feeds.mapIndexed { index, feed ->
            thread { repeat(50) { feed.append(question(index * 100 + it), "/p$index") } }
        }
        threads.forEach { it.join() }
        val lines = feeds.first().file.readLines()
        assertEquals(200, lines.size)
        assertEquals(200, lines.toSet().size)
        assertTrue(lines.all { it.startsWith("{") && it.endsWith("}") })
    }

    /** The command of the skill against the real `tail`, over several rotations. */
    @Test
    fun theMonitorCommandSeesEveryLineOnceAcrossRotations() {
        assumeTrue(File("/usr/bin/tail").exists())
        val size = (line(10) + "\n").length.toLong()
        val feed = QuestionFeed(directory, maxBytes = 2 * size)
        feed.append(question(10), "/some/project")
        val process = ProcessBuilder(
            "sh", "-c", "tail -n0 -F \"$1\" | grep --line-buffered '\"question_id\"'", "sh", feed.file.toString(),
        ).start()
        val seen = CopyOnWriteArrayList<String>()
        val reader = thread { runCatching { process.inputStream.bufferedReader().forEachLine { seen += it } } }
        try {
            Thread.sleep(SETTLE_MILLIS)
            val expected = (11..17).map { number ->
                feed.append(question(number), "/some/project")
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (line(number) !in seen && System.nanoTime() < deadline) Thread.sleep(50)
                assertTrue("Line $number not seen: $seen", line(number) in seen)
                line(number)
            }
            Thread.sleep(SETTLE_MILLIS)
            assertEquals(expected, seen.toList())
        } finally {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            reader.join(5000)
        }
    }

    @Test
    fun theWatchInstructionNamesTheQuotedCommandAndTheRule() {
        assertEquals(null, QuestionFeed.watchInstruction(null))
        assertEquals(
            "tail -n0 -F '/h/it'\\''s/f.jsonl' 2>/dev/null | grep --line-buffered '\"question_id\"'",
            QuestionFeed.followCommand("/h/it's/f.jsonl"),
        )
        val watch = QuestionFeed.watchInstruction("/h/f.jsonl")!!
        assertTrue(watch, QuestionFeed.followCommand("/h/f.jsonl") in watch)
        listOf("Monitor", "1800000", "get_questions", "claim=true", "start it again", "plugin's monitor is already running")
            .forEach { assertTrue("$it in $watch", it in watch) }
    }

    /**
     * The plugin's monitor script, started from an unrelated working directory with no feed file or directory
     * yet, delivers the lines of every project, including one whose first question comes later.
     */
    @Test
    fun thePluginMonitorFollowsAllProjectsFromAnyDirectoryAndBeforeTheFeedExists() {
        assumeTrue(File("/usr/bin/tail").exists())
        val script = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "claude-plugin/monitors/follow-feed.sh") }
            .firstOrNull { it.exists() }
        assertTrue("claude-plugin/monitors/follow-feed.sh not found above ${System.getProperty("user.dir")}", script != null)
        script!!
        val feed = QuestionFeed(directory)
        val elsewhere = folder.newFolder("unrelated cwd")
        val builder = ProcessBuilder("sh", script.path, feed.file.toString()).directory(elsewhere)
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val process = builder.start()
        val seen = CopyOnWriteArrayList<String>()
        val reader = thread { runCatching { process.inputStream.bufferedReader().forEachLine { seen += it } } }
        fun awaitCount(count: Int) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (seen.size < count && System.nanoTime() < deadline) Thread.sleep(50)
        }
        try {
            // Neither the directory nor the file exist yet, and the script must still be running.
            Thread.sleep(SETTLE_MILLIS)
            assertTrue(process.isAlive)
            feed.append(question(1), "/some/project")
            // The first line says the monitor's owner id, for subscribe_questions.
            awaitCount(2)
            assertTrue(seen.first(), "Your owner id is mon-" in seen.first())
            // A project that never asked before.
            feed.append(question(2), "/Users/x/M/MuseScore")
            awaitCount(3)
            assertEquals(listOf(line(1), line(2, "/Users/x/M/MuseScore")), seen.drop(1))
        } finally {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            reader.join(5000)
        }
    }

    private companion object {
        const val SETTLE_MILLIS = 1500L
    }
}
