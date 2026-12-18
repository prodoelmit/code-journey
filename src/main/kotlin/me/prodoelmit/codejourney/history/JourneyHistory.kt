package me.prodoelmit.codejourney.history

import com.intellij.openapi.diagnostic.logger
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.questions.ProposalState
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionException
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.QuestionStatus
import me.prodoelmit.codejourney.questions.QuestionThread
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.questions.proposalState
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * A `show_journey` call as it was made, with when it was made. Also the format of exported files.
 *
 * @param shownAt milliseconds since the epoch; distinct within a history
 * @param replyTo the id of the question this journey answers
 */
@Serializable
data class JourneyRecord(
    val id: String,
    val title: String,
    @SerialName("shown_at") val shownAt: Long,
    val steps: List<JourneyStep>,
    val root: String? = null,
    @SerialName("reply_to") val replyTo: String? = null,
)

/** The questions about one journey, oldest first. */
@Serializable
private data class QuestionFile(val questions: List<Question>)

/** The `show_journey` input read from an imported file; anything else in the file is ignored. */
@Serializable
data class JourneyInput(
    val title: String,
    val steps: List<JourneyStep>,
    val root: String? = null,
)

data class JourneySummary(val id: String, val title: String, val shownAt: Long, val steps: Int)

/**
 * The past journeys of a project, one JSON file each in [directory], and which of them was shown last.
 * The questions about a journey are in a second file beside it and go when the journey goes.
 * Everything here blocks on the disk and throws [IOException] if it cannot be written; not for the EDT.
 */
class JourneyHistory(private val directory: Path, private val clock: () -> Long = System::currentTimeMillis) {
    /** @param revision grows with every change, to tell which of two snapshots is newer */
    data class Snapshot(val revision: Long, val entries: List<JourneySummary>)

    private var revision = 0L
    private var marked = 0L

    /** Newest first. Files that cannot be read as a journey are left alone and not listed. */
    @Synchronized
    fun snapshot(): Snapshot =
        Snapshot(revision, records().map { JourneySummary(it.id, it.title, it.shownAt, it.steps.size) })

    /**
     * Saves a new entry and drops the oldest ones beyond [LIMIT].
     *
     * @param replyTo a pending question the new journey answers
     */
    @Synchronized
    fun add(title: String, steps: List<JourneyStep>, root: String?, replyTo: String? = null): JourneyRecord {
        val answered = replyTo?.let(::pending)
        val older = records()
        val shownAt = maxOf(clock(), (older.firstOrNull()?.shownAt ?: Long.MIN_VALUE) + 1)
        val id = "j-${shownAt.toString(36)}-${UUID.randomUUID().toString().take(6)}"
        val record = JourneyRecord(id, title, shownAt, steps, root, replyTo)
        write(file(id)!!, format.encodeToString(record))
        revision++
        if (answered != null) {
            replace(answered.copy(status = QuestionStatus.ANSWERED, answeredAt = clock(), answerJourneyId = id))
        }
        older.drop(LIMIT - 1).forEach {
            Files.deleteIfExists(file(it.id)!!)
            Files.deleteIfExists(questionFile(it.id))
        }
        return record
    }

    @Synchronized
    fun get(id: String): JourneyRecord? = file(id)?.let(::read)

    @Synchronized
    fun delete(id: String): Boolean {
        val file = file(id) ?: return false
        if (!Files.deleteIfExists(file)) return false
        Files.deleteIfExists(questionFile(id))
        revision++
        if (lastShownId() == id) Files.deleteIfExists(pointer)
        return true
    }

    /**
     * Remembers that the entry [id] is the one shown now.
     *
     * @param order calls with a lower number than an earlier one come too late and are ignored
     */
    @Synchronized
    fun markShown(id: String, order: Long) {
        if (order < marked || get(id) == null) return
        marked = order
        write(pointer, id)
    }

    /** Null if nothing was shown yet or the entry shown last has been deleted. */
    @Synchronized
    fun lastShownId(): String? = try {
        pointer.readText().trim().takeIf { file(it)?.let(Files::exists) == true }
    } catch (_: NoSuchFileException) {
        null
    } catch (e: IOException) {
        LOG.warn("Cannot read $pointer", e)
        null
    }

    /** Writes the entry [id] to [target]; false if there is no such entry. */
    @Synchronized
    fun export(id: String, target: Path): Boolean {
        val record = get(id) ?: return false
        target.writeText(format.encodeToString(record))
        return true
    }

    /** The questions about the journey [journeyId], oldest first. */
    @Synchronized
    fun questions(journeyId: String): List<Question> {
        if (file(journeyId)?.let(Files::exists) != true) return emptyList()
        val file = questionFile(journeyId)
        return try {
            format.decodeFromString<QuestionFile>(file.readText()).questions.map { it.copy(journeyId = journeyId) }
        } catch (_: NoSuchFileException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            // Never written over: that would lose whatever it holds.
            throw IOException("Not a question file: $file", e)
        }
    }

    /** The questions asked about code in the editor, which belong to no journey, oldest first. */
    @Synchronized
    fun editorQuestions(): List<Question> {
        val file = editorFile
        return try {
            format.decodeFromString<QuestionFile>(file.readText()).questions.map { it.copy(journeyId = null) }
        } catch (_: NoSuchFileException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            throw IOException("Not a question file: $file", e)
        }
    }

    /** The questions about every journey and those from the editor, oldest first; unreadable files are left out. */
    @Synchronized
    fun allQuestions(): List<Question> = (records().flatMap {
        try {
            questions(it.id)
        } catch (e: IOException) {
            LOG.warn("Cannot read the questions of ${it.id}", e)
            emptyList()
        }
    } + try {
        editorQuestions()
    } catch (e: IOException) {
        LOG.warn("Cannot read the editor questions", e)
        emptyList()
    }).sortedBy { it.askedAt }

    fun question(id: String): Question? = allQuestions().firstOrNull { it.id == id }

    /** The question [id], which must still be waiting for its answer. */
    @Synchronized
    fun pending(id: String): Question {
        val question = question(id) ?: throw QuestionException("No question with id $id; see get_questions")
        if (question.status != QuestionStatus.PENDING) {
            throw QuestionException("Question $id has been answered already")
        }
        return question
    }

    /** Saves a new question about step [step] (1-based) of the journey [journeyId]. */
    @Synchronized
    fun ask(
        journeyId: String,
        step: Int,
        selection: QuestionSelection,
        text: String,
        parentId: String? = null,
        intent: QuestionIntent = QuestionIntent.ASK,
    ): Question {
        val journey = get(journeyId) ?: throw QuestionException("This journey is not in the history any more")
        if (step !in 1..journey.steps.size) throw QuestionException("The journey has no step $step")
        val older = questions(journeyId)
        val parent = parentId?.let { parentOf(it, journeyId) }
        val askedAt = clock()
        val id = "q-${askedAt.toString(36)}-${UUID.randomUUID().toString().take(6)}"
        val question = Question(
            id, journeyId, step, selection, text, askedAt,
            parentId = parent?.id, threadId = parent?.let { threadOf(it, older) }, intent = intent,
        )
        writeQuestions(journeyId, older + question)
        return question
    }

    /**
     * Saves a new question about [selection] of the editor; the question belongs to no journey.
     * Only the newest [EDITOR_LIMIT] are kept, answered ones going first.
     */
    @Synchronized
    fun askEditor(
        selection: QuestionSelection,
        text: String,
        parentId: String? = null,
        intent: QuestionIntent = QuestionIntent.ASK,
    ): Question {
        val older = editorQuestions()
        val parent = parentId?.let { parentOf(it, null) }
        val askedAt = maxOf(clock(), (older.lastOrNull()?.askedAt ?: Long.MIN_VALUE) + 1)
        val id = "q-${askedAt.toString(36)}-${UUID.randomUUID().toString().take(6)}"
        val question = Question(
            id, null, 0, selection, text, askedAt,
            parentId = parent?.id, threadId = parent?.let { threadOf(it, older) }, intent = intent,
        )
        addEditor(older, question)
        return question
    }

    private fun addEditor(older: List<Question>, question: Question) {
        var kept = older + question
        while (kept.size > EDITOR_LIMIT) {
            // Whole threads go, fully answered ones first; never the one just asked in.
            val others = QuestionThread.of(kept).filter { thread -> thread.messages.none { it.id == question.id } }
            val dropped = others.firstOrNull { !it.waiting } ?: others.firstOrNull() ?: break
            val ids = dropped.messages.mapTo(HashSet()) { it.id }
            kept = kept.filterNot { it.id in ids }
        }
        writeEditor(kept)
    }

    private fun threadOf(question: Question, questions: List<Question>): String =
        QuestionThread.of(questions).firstOrNull { thread -> thread.messages.any { it.id == question.id } }?.id
            ?: question.id

    /** The question [id] that a follow-up in [journeyId] (null: the editor) may be asked under. */
    private fun parentOf(id: String, journeyId: String?): Question {
        val parent = question(id) ?: throw QuestionException("No question with id $id to follow up")
        if (parent.journeyId != journeyId) throw QuestionException("Question $id belongs to another journey, so it cannot be followed up here")
        return parent
    }

    /**
     * Puts [answer] under the pending question [id].
     *
     * @param proposal whether the diffs of the answer are offered for approval; they must then carry both texts
     */
    @Synchronized
    fun answer(id: String, answer: JourneyStep, proposal: Boolean = false): Question {
        val pending = pending(id)
        if (proposal) checkProposal(answer)
        val answered = pending.copy(
            status = QuestionStatus.ANSWERED, answer = answer, answeredAt = clock(), proposal = proposal,
        )
        replace(answered)
        return answered
    }

    /** What is approved must be what was shown, so the diffs may not depend on anything read later. */
    internal fun checkProposal(answer: JourneyStep) {
        fun fail(message: String): Nothing = throw QuestionException("Not a proposal: $message")
        val diffs = answer.diffs.orEmpty()
        if (diffs.isEmpty()) fail("the answer has no diffs")
        diffs.forEachIndexed { index, diff ->
            val name = "diff ${index + 1}"
            val before = diff.before_text
            val after = diff.after_text
            if (diff.file.isBlank()) fail("$name has a blank file")
            if (diff.base_ref != null || diff.head_ref != null) fail("$name uses base_ref or head_ref; give both texts")
            if (before == null || after == null) fail("$name needs before_text and after_text")
            if (before == after) fail("$name changes nothing")
            if ('\u0000' in before || '\u0000' in after) fail("$name holds binary content")
            if (maxOf(utf8Size(before), utf8Size(after)) > MAX_PROPOSAL_BYTES) fail("$name is larger than 1 MB")
        }
    }

    private fun utf8Size(text: String): Int = text.encodeToByteArray().size

    /** A message and whether it was made by this call. */
    data class Approval(val question: Question, val created: Boolean)

    /**
     * Saves the user's consent to the proposal in the answer to [id], as a message of its thread. A proposal is
     * approved once: again returns the message made the first time.
     *
     * For the user interface only: nothing an agent calls may lead here.
     */
    @Synchronized
    fun approve(id: String): Approval {
        val proposal = question(id) ?: throw QuestionException("This proposal is not in the history any more")
        val answer = proposal.answer
        if (!proposal.proposal || answer == null) throw QuestionException("Question $id has no proposal")
        val journeyId = proposal.journeyId
        val older = if (journeyId == null) editorQuestions() else questions(journeyId)
        val thread = QuestionThread.of(older).first { thread -> thread.messages.any { it.id == id } }
        when (proposalState(proposal, thread.messages)) {
            ProposalState.APPROVED -> return Approval(thread.messages.first { it.approves == id }, created = false)
            ProposalState.REPLACED -> throw QuestionException("A newer proposal replaced this one")
            ProposalState.OPEN -> {}
        }
        // Later than the newest, so that it is the last message even within one millisecond.
        val askedAt = maxOf(clock(), older.maxOf { it.askedAt } + 1)
        val files = answer.diffs.orEmpty().map { it.file }.distinct().joinToString(", ")
        val approval = Question(
            "q-${askedAt.toString(36)}-${UUID.randomUUID().toString().take(6)}",
            journeyId,
            proposal.step,
            QuestionSelection(SelectionKind.ANSWER, "", inReplyTo = id),
            "Approved. Apply the diffs of your answer to $id: $files. Nothing else is approved.",
            askedAt,
            parentId = id,
            threadId = thread.id,
            intent = QuestionIntent.REQUEST,
            approves = id,
        )
        if (journeyId == null) addEditor(older, approval) else writeQuestions(journeyId, older + approval)
        return Approval(approval, created = true)
    }

    private fun replace(question: Question) {
        val journeyId = question.journeyId
        if (journeyId == null) {
            writeEditor(editorQuestions().map { if (it.id == question.id) question else it })
        } else {
            writeQuestions(journeyId, questions(journeyId).map { if (it.id == question.id) question else it })
        }
    }

    private fun writeQuestions(journeyId: String, questions: List<Question>) =
        write(questionFile(journeyId), format.encodeToString(QuestionFile(questions)))

    private fun writeEditor(questions: List<Question>) =
        write(editorFile, format.encodeToString(QuestionFile(questions)))

    /** Not named like a journey's file, so that it is never taken for one. */
    private val editorFile: Path get() = directory.resolve("editor.questions.json")

    private fun questionFile(journeyId: String): Path = directory.resolve("$journeyId.questions.json")

    private val pointer: Path get() = directory.resolve("last-shown")

    /** Null for anything but an id of this class's making, so that no id leads out of [directory]. */
    private fun file(id: String): Path? = if (ID.matches(id)) directory.resolve("$id.json") else null

    private fun records(): List<JourneyRecord> {
        if (!Files.isDirectory(directory)) return emptyList()
        val files = Files.list(directory).use { stream ->
            stream.filter { it.extension == "json" && ID.matches(it.nameWithoutExtension) }.toList()
        }
        return files.mapNotNull(::read).sortedByDescending { it.shownAt }
    }

    private fun read(file: Path): JourneyRecord? = try {
        // The file name is what identifies an entry.
        format.decodeFromString<JourneyRecord>(file.readText()).copy(id = file.nameWithoutExtension)
    } catch (_: NoSuchFileException) {
        null
    } catch (e: IOException) {
        LOG.warn("Cannot read $file", e)
        null
    } catch (e: IllegalArgumentException) {
        LOG.warn("Not a journey: $file", e)
        null
    }

    /** Replaces [file] in one step, so that a crash never leaves half of it. */
    private fun write(file: Path, text: String) {
        Files.createDirectories(directory)
        val temporary = Files.createTempFile(directory, "write", ".tmp")
        try {
            temporary.writeText(text)
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    class ImportException(message: String) : Exception(message)

    companion object {
        const val LIMIT = 30
        const val EDITOR_LIMIT = 200
        private const val MAX_PROPOSAL_BYTES = 1024 * 1024
        private const val MAX_IMPORT_BYTES = 20L * 1024 * 1024
        private val ID = Regex("j-[0-9a-z]+-[0-9a-f]+")
        private val LOG = logger<JourneyHistory>()
        private val format = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            prettyPrint = true
        }

        /** Reads an exported journey, or a bare `show_journey` input. */
        fun readInput(file: Path): JourneyInput {
            val input = try {
                if (file.fileSize() > MAX_IMPORT_BYTES) throw ImportException("The file is larger than 20 MB")
                format.decodeFromString<JourneyInput>(file.readText().removePrefix("﻿"))
            } catch (e: IOException) {
                throw ImportException("Cannot read the file: ${e.message}")
            } catch (e: SerializationException) {
                throw ImportException("Not a journey: ${e.message?.lineSequence()?.firstOrNull()}")
            }
            if (input.title.isBlank()) throw ImportException("The journey has a blank title")
            if (input.steps.isEmpty()) throw ImportException("The journey has no steps")
            return input
        }

        /**
         * Reads a journey file given as the `file` argument of `show_journey`: `~/` is the home directory, a
         * relative path starts at [projectBase]. A relative `root` inside the file starts at the file's directory;
         * an explicit [rootArgument] wins over the file's `root`.
         */
        fun readInputFile(path: String, projectBase: String?, home: String, rootArgument: String? = null): JourneyInput {
            val expanded = if (path == "~" || path.startsWith("~/")) home + path.removePrefix("~") else path
            val file = try {
                val given = Path.of(expanded)
                if (given.isAbsolute) given
                else Path.of(projectBase ?: throw ImportException("A relative file path needs an open project directory"))
                    .resolve(given)
            } catch (e: InvalidPathException) {
                throw ImportException("Not a path: $path")
            }
            val input = readInput(file)
            val root = rootArgument?.takeIf { it.isNotBlank() } ?: input.root?.takeIf { it.isNotBlank() }?.let {
                val given = try { Path.of(it) } catch (e: InvalidPathException) { return@let it }
                if (given.isAbsolute) it else file.toAbsolutePath().parent.resolve(given).normalize().toString()
            }
            return input.copy(root = root)
        }
    }
}
