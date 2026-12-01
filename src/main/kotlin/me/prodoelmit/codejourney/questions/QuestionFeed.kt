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
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.fileSize

/**
 * Announces new questions of one project to whoever follows [file] with `tail -F`: one JSON line each,
 * holding ids only. The questions themselves are in the history.
 *
 * The file is only ever appended to or, once it would grow beyond [maxBytes], atomically replaced by a new
 * file holding just the new line, which `tail -F` notices and reads from its start. Throws [IOException].
 */
class QuestionFeed(directory: Path, projectPath: String, private val maxBytes: Long = MAX_BYTES) {
    val file: Path = directory.resolve(fileName(projectPath))

    /** Creates the file if it is not there, so that it can be followed before the first question. */
    @Synchronized
    fun touch() {
        if (Files.exists(file)) return
        val directory = file.parent
        Files.createDirectories(directory, *permissions("rwx------"))
        try {
            Files.createFile(file, *permissions("rw-------"))
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            // Someone else made it meanwhile.
        }
    }

    @Synchronized
    fun append(question: Question) {
        touch()
        val bytes = (line(question) + "\n").toByteArray()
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

        /** Overrides the directory of the feeds, `~/.code-journey/feed`; for tests. */
        const val DIRECTORY_PROPERTY = "codejourney.feed.dir"

        fun defaultDirectory(): Path = System.getProperty(DIRECTORY_PROPERTY)?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".code-journey", "feed")

        /**
         * The first 16 hex digits of the SHA-256 of the project directory's path (UTF-8, `/` separators, no
         * trailing slash), so `printf %s "$dir" | shasum -a 256 | cut -c1-16` gives the same.
         */
        fun fileName(projectPath: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(projectPath.toByteArray())
            return digest.take(8).joinToString("") { "%02x".format(it) } + ".jsonl"
        }

        /** The shell command that follows [feed], printing a line per question and waiting for a file not yet there. */
        fun followCommand(feed: String): String =
            "tail -n0 -F '${feed.replace("'", "'\\''")}' 2>/dev/null | grep --line-buffered '\"question_id\"'"

        /** What an agent is told, next to the feed path, to hear of questions; null without a feed. */
        fun watchInstruction(feed: String?): String? = feed?.let {
            "To hear of questions: unless the Code Journey plugin's monitor is already running in this session, " +
                "start the Monitor tool with timeout_ms 1800000, description \"Code Journey questions\" and the " +
                "command `${followCommand(it)}`. Call get_questions on each line it prints, and once now for " +
                "the questions pending already. When the monitor expires, start it again; do not run two."
        }

        fun line(question: Question): String = buildJsonObject {
            put("v", 1)
            put("question_id", question.id)
            put("journey_id", question.journeyId)
            put("step", question.step)
            put("asked_at", Instant.ofEpochMilli(question.askedAt).toString())
        }.toString()
    }
}
