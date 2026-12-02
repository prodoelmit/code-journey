package me.prodoelmit.codejourney.questions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Which projects an agent session wants to hear questions of. Each owner (a session id) has a file
 * `<directory>/<owner>.json` with the exact project paths; no file means every project.
 *
 * Next to it, `<owner>.patterns` holds one line `"project":"<path as a JSON string>"` per project, which is how
 * the project appears in a feed line, so that the plugin's shell monitor can filter with `grep -F -f`.
 *
 * Paths are matched exactly after [normalize]: no prefixes, and no repository or worktree identity, as several
 * checkouts of one repository can have different agents on them.
 */
class QuestionSubscriptions(val directory: Path) {
    @Serializable
    private data class Stored(val owner: String, val projects: List<String>)

    /** Replaces the projects [owner] follows; an empty list removes the subscription (all projects again). */
    fun set(owner: String, projects: List<String>): List<String> = synchronized(LOCK) {
        val name = fileName(owner)
        val normalized = projects.filter { it.isNotBlank() }.map(::normalize).distinct()
        val json = directory.resolve("$name.json")
        val patterns = directory.resolve("$name.patterns")
        if (normalized.isEmpty()) {
            Files.deleteIfExists(json)
            Files.deleteIfExists(patterns)
            return emptyList()
        }
        Files.createDirectories(directory, *permissions("rwx------"))
        // The patterns first: a reader of the json never sees a subscription the monitor does not know of.
        write(patterns, normalized.joinToString("") { pattern(it) + "\n" })
        write(json, format.encodeToString(Stored.serializer(), Stored(owner, normalized)))
        normalized
    }

    /** The normalised projects [owner] follows; null: all. */
    fun projectsOf(owner: String): List<String>? = synchronized(LOCK) {
        val file = directory.resolve("${fileName(owner)}.json")
        if (!file.exists()) return null
        try {
            format.decodeFromString(Stored.serializer(), file.readText()).projects
        } catch (e: IllegalArgumentException) {
            throw IOException("Not a subscription file: $file", e)
        }
    }

    /** Whether a question asked in [projectPath] concerns [owner]. */
    fun accepts(owner: String, projectPath: String?): Boolean {
        val projects = projectsOf(owner) ?: return true
        return projectPath != null && normalize(projectPath) in projects
    }

    private fun write(file: Path, text: String) {
        val temporary = Files.createTempFile(directory, "sub", ".tmp")
        try {
            Files.writeString(temporary, text)
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun permissions(mode: String) =
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode)))
        } else {
            emptyArray()
        }

    companion object {
        private val LOCK = Any()
        private val SAFE = Regex("[A-Za-z0-9._-]{1,128}")
        private val format = Json { prettyPrint = true }

        const val DIRECTORY_NAME = "subscriptions"

        fun defaultDirectory(feedDirectory: Path): Path = feedDirectory.resolve(DIRECTORY_NAME)

        /** The file name an owner's files carry; rejects ids that could lead out of the directory. */
        fun fileName(owner: String): String {
            if (owner == "." || owner == ".." || !SAFE.matches(owner)) {
                throw QuestionException("owner must be 1-128 characters of letters, digits, '.', '_' or '-'")
            }
            return owner
        }

        /** `~` expanded, made absolute, `.`/`..` removed and, if the path exists, symbolic links resolved. */
        fun normalize(path: String): String {
            val trimmed = path.trim()
            val expanded = when {
                trimmed == "~" -> System.getProperty("user.home")
                trimmed.startsWith("~/") -> System.getProperty("user.home") + trimmed.substring(1)
                else -> trimmed
            }
            val absolute = Path.of(expanded).toAbsolutePath().normalize()
            val real = try {
                absolute.toRealPath()
            } catch (_: IOException) {
                absolute
            }
            return real.toString()
        }

        /** The text of a feed line that names [project] (normalised): `"project":"…"`. */
        fun pattern(project: String): String = "\"project\":" + JsonPrimitive(project).toString()
    }
}
