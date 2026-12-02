package me.prodoelmit.codejourney.questions

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.io.path.fileSize

/**
 * Announces new questions of every project to whoever follows [file] with `tail -F`: one JSON line each,
 * holding ids and the project's path only. The questions themselves are in the history.
 *
 * The file is only ever appended to or, once it would grow beyond [maxBytes], atomically replaced by a new
 * file holding just the new line, which `tail -F` notices and reads from its start. Throws [IOException].
 * All instances in a process serialise on one lock, so projects of one IDE can share the file.
 */
class QuestionFeed(directory: Path, private val maxBytes: Long = MAX_BYTES) {
    val file: Path = directory.resolve(FILE_NAME)

    /** Creates the file if it is not there, so that it can be followed before the first question. */
    fun touch(): Unit = synchronized(LOCK) {
        if (Files.exists(file)) return
        val directory = file.parent
        Files.createDirectories(directory, *permissions("rwx------"))
        try {
            Files.createFile(file, *permissions("rw-------"))
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            // Someone else made it meanwhile.
        }
    }

    /** Announces [question], asked in the project at [projectPath]. */
    fun append(question: Question, projectPath: String): Unit = synchronized(LOCK) {
        touch()
        val bytes = (line(question, projectPath) + "\n").toByteArray()
        val size = file.fileSize()
        if (size == 0L || size + bytes.size <= maxBytes) {
            Files.write(file, bytes, StandardOpenOption.APPEND)
            return
        }
        // A new file is created with owner-only permissions.
        val replacement = Files.createTempFile(file.parent, "feed", ".tmp")
        try {
            Files.write(replacement, bytes)
            Files.move(replacement, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(replacement)
        }
    }

    private fun permissions(mode: String): Array<FileAttribute<*>> =
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode)))
        } else {
            emptyArray()
        }

    companion object {
        const val MAX_BYTES = 64L * 1024
        const val FILE_NAME = "questions.jsonl"
        private val LOCK = Any()

        /** Overrides the directory of the feed, `~/.code-journey`; for tests. */
        const val DIRECTORY_PROPERTY = "codejourney.feed.dir"

        fun defaultDirectory(): Path = System.getProperty(DIRECTORY_PROPERTY)?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".code-journey")

        /** The shell command that follows [feed], printing a line per question and waiting for a file not yet there. */
        fun followCommand(feed: String): String =
            "tail -n0 -F '${feed.replace("'", "'\\''")}' 2>/dev/null | grep --line-buffered '\"question_id\"'"

        /** What an agent is told, next to the feed path, to hear of questions; null without a feed. */
        fun watchInstruction(feed: String?): String? = feed?.let {
            "To hear of questions: unless the Code Journey plugin's monitor is already running in this session, " +
                "start the Monitor tool with timeout_ms 1800000, description \"Code Journey questions\" and the " +
                "command `${followCommand(it)}`. The feed is shared by all projects: on each line call " +
                "get_questions with claim=true (and owner=<your session id>), and once now for the questions " +
                "pending already. A session that works on certain projects only calls subscribe_questions first and " +
                "is then woken by their questions only. When the monitor expires, start it again; do not run two."
        }

        fun line(question: Question, projectPath: String): String = buildJsonObject {
            put("v", 3)
            put("question_id", question.id)
            put("project", projectPath)
            // An editor question belongs to no journey: journey_id and step are null.
            put("kind", if (question.journeyId == null) "editor" else "journey")
            put("journey_id", question.journeyId)
            put("step", question.step.takeIf { question.journeyId != null })
            put("asked_at", Instant.ofEpochMilli(question.askedAt).toString())
            // A follow-up in a thread: the root and the question it follows; both null for a root question.
            put("parent_id", question.parentId)
            put("thread_id", question.threadId)
            put("intent", question.intent.name.lowercase())
        }.toString()
    }
}
