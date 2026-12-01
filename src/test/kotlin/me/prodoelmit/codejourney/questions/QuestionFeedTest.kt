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

    private val directory by lazy { folder.root.toPath().resolve("feed") }

    private fun question(number: Int) = Question(
        "q-$number", "j-abc-123", 2, QuestionSelection(SelectionKind.PROSE, "secret selection"),
        "secret question", 0,
    )

    private fun line(number: Int) =
        """{"v":1,"question_id":"q-$number","journey_id":"j-abc-123","step":2,"asked_at":"1970-01-01T00:00:00Z"}"""

    private fun key(feed: QuestionFeed) =
        Files.readAttributes(feed.file, BasicFileAttributes::class.java).fileKey()

    @Test
    fun aLineHoldsOnlyIdsAndIsAppended() {
        val feed = QuestionFeed(directory, "/some/project")
        feed.append(question(1))
        val first = feed.file.readText()
        val key = key(feed)
        // Another instance, as after a restart.
        QuestionFeed(directory, "/some/project").append(question(2))

        assertEquals(line(1) + "\n", first)
        assertEquals(first + line(2) + "\n", feed.file.readText())
        assertEquals(key, key(feed))
    }

    @Test
    fun theFileIsPrivateAndTouchKeepsIt() {
        assumeTrue("posix" in directory.fileSystem.supportedFileAttributeViews())
        val feed = QuestionFeed(directory, "/some/project", maxBytes = 1)
        feed.touch()
        assertEquals(0, feed.file.fileSize())
        fun mode() = PosixFilePermissions.toString(Files.getPosixFilePermissions(feed.file))
        assertEquals("rw-------", mode())
        feed.append(question(1))
        feed.touch()
        feed.append(question(2))
        assertEquals("rw-------", mode())
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(directory)))
    }

    @Test
    fun aFullFeedIsReplacedByANewFileWithTheNewLine() {
        val size = (line(1) + "\n").length.toLong()
        val feed = QuestionFeed(directory, "/some/project", maxBytes = 2 * size)
        feed.append(question(1))
        feed.append(question(2))
        val key = key(feed)
        assertEquals(listOf(line(1), line(2)), feed.file.readLines())

        feed.append(question(3))

        assertEquals(listOf(line(3)), feed.file.readLines())
        assertNotEquals(key, key(feed))
        assertEquals(listOf(feed.file), Files.list(directory).use { it.toList() })
    }

    @Test
    fun theNameFollowsFromTheProjectPath() {
        val path = "/Users/someone/My Project ü"
        assumeTrue(File("/usr/bin/shasum").exists())
        val shell = ProcessBuilder("sh", "-c", "printf %s \"$1\" | shasum -a 256 | cut -c1-16", "sh", path).start()
        val expected = shell.inputStream.bufferedReader().readText().trim()
        assertEquals("$expected.jsonl", QuestionFeed.fileName(path))
    }

    /** The command of the skill against the real `tail`, over several rotations. */
    @Test
    fun theMonitorCommandSeesEveryLineOnceAcrossRotations() {
        assumeTrue(File("/usr/bin/tail").exists())
        val size = (line(10) + "\n").length.toLong()
        val feed = QuestionFeed(directory, "/some/project", maxBytes = 2 * size)
        feed.append(question(10))
        val process = ProcessBuilder(
            "sh", "-c", "tail -n0 -F \"$1\" | grep --line-buffered '\"question_id\"'", "sh", feed.file.toString(),
        ).start()
        val seen = CopyOnWriteArrayList<String>()
        val reader = thread { runCatching { process.inputStream.bufferedReader().forEachLine { seen += it } } }
        try {
            Thread.sleep(SETTLE_MILLIS)
            val expected = (11..17).map { number ->
                feed.append(question(number))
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
        listOf("Monitor", "1800000", "get_questions", "start it again", "plugin's monitor is already running")
            .forEach { assertTrue("$it in $watch", it in watch) }
    }

    /** The plugin's monitor script derives the same file as the IDE, from the project path alone, and waits for it. */
    @Test
    fun thePluginMonitorFollowsTheFeedBeforeItExists() {
        assumeTrue(File("/usr/bin/tail").exists())
        val script = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "claude-plugin/monitors/follow-feed.sh") }
            .firstOrNull { it.exists() }
        assertTrue("claude-plugin/monitors/follow-feed.sh not found above ${System.getProperty("user.dir")}", script != null)
        script!!
        val projectPath = "/Users/someone/My Project ü"
        val feed = QuestionFeed(directory, projectPath)
        val builder = ProcessBuilder("sh", script.path, "$projectPath/")
        builder.environment()["CODE_JOURNEY_FEED_DIR"] = directory.toString()
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val process = builder.start()
        val seen = CopyOnWriteArrayList<String>()
        val reader = thread { runCatching { process.inputStream.bufferedReader().forEachLine { seen += it } } }
        try {
            // Neither the directory nor the file exist yet, and the script must still be running.
            Thread.sleep(SETTLE_MILLIS)
            assertTrue(process.isAlive)
            feed.append(question(1))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (seen.isEmpty() && System.nanoTime() < deadline) Thread.sleep(50)
            assertEquals(listOf(line(1)), seen.toList())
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
