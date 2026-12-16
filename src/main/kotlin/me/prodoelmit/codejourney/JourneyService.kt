package me.prodoelmit.codejourney

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.diff.DiffOpener
import me.prodoelmit.codejourney.history.JourneyHistory
import me.prodoelmit.codejourney.history.JourneyRecord
import me.prodoelmit.codejourney.history.JourneySummary
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.questions.QuestionException
import me.prodoelmit.codejourney.questions.QuestionFeed
import me.prodoelmit.codejourney.questions.QuestionIntent
import me.prodoelmit.codejourney.questions.QuestionSubscriptions
import me.prodoelmit.codejourney.questions.QuestionSelection
import me.prodoelmit.codejourney.questions.SelectionKind
import me.prodoelmit.codejourney.model.StepReport
import me.prodoelmit.codejourney.model.journeyResult
import me.prodoelmit.codejourney.resolve.AnchorResolver
import me.prodoelmit.codejourney.resolve.LinkOutcome
import me.prodoelmit.codejourney.ui.PageSelection
import java.awt.Image
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** Holds the shown journey of a project and its history, resolves links and navigates to them. */
@Service(Service.Level.PROJECT)
class JourneyService(private val project: Project, private val scope: CoroutineScope) {
    /** Written on the EDT only. */
    @Volatile
    var journey: Journey? = null
        private set

    /** The history, newest first, as last read. Written on the EDT only. */
    @Volatile
    var entries: List<JourneySummary> = emptyList()
        private set

    /** Every question of the history, journeys' and editor's, in the order asked. Written on the EDT only. */
    @Volatile
    var questions: List<ShownQuestion> = emptyList()
        private set

    /** Those asked about code in the editor. */
    val editorQuestions: List<ShownQuestion> get() = questions.filter { it.question.journeyId == null }

    val history = JourneyHistory(project.getProjectDataPath(HISTORY_DIRECTORY))

    /** Where new questions of every project are announced. */
    val feed = QuestionFeed(QuestionFeed.defaultDirectory())

    private val questionRefresh = Mutex()

    /** Numbers the requests to show something; the latest one wins. */
    private val requests = AtomicLong()

    /** EDT only. */
    private var shownRequest = 0L
    private var entriesRevision = -1L

    private val files = JourneyFiles(project)
    private val blocks = JourneyBlocks(project, files)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * [listener] runs on the EDT whenever [journey], a part of it, [questions] or [entries] change,
     * until [parent] is disposed.
     */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        Disposer.register(parent) { listeners.remove(listener) }
    }

    /**
     * Shows a new journey and adds it to the history.
     *
     * @param replyTo a pending question this journey answers
     * @throws QuestionException if [replyTo] cannot be answered; nothing is shown then
     */
    suspend fun show(
        title: String,
        steps: List<JourneyStep>,
        root: String?,
        replyTo: String? = null,
    ): JourneyResult {
        val request = requests.incrementAndGet()
        val record = withContext(Dispatchers.IO) { saving { history.add(title, steps, root, replyTo) } }
        if (record == null && replyTo != null) {
            throw QuestionException("The journey history cannot be written, so the question cannot be answered")
        }
        refreshEntries()
        return display(record?.id, title, steps, root, replyTo, request, activate = true)
    }

    /** Saves a question about the selected text and announces it in the [feed]. */
    suspend fun ask(
        selection: PageSelection,
        text: String,
        intent: QuestionIntent = QuestionIntent.ASK,
    ): Question {
        val parentId = selection.selection.inReplyTo
        val question = withContext(Dispatchers.IO) {
            history.ask(selection.journeyId, selection.step, selection.selection, text, parentId, intent)
        }
        refreshQuestions()
        announce(question)
        return question
    }

    /**
     * Saves a reply in the thread of the question [toId], as a follow-up of it, and announces it in the [feed].
     * @param quote text of that message the reply is about, if it quotes
     */
    suspend fun reply(toId: String, text: String, intent: QuestionIntent, quote: String? = null): Question {
        val question = withContext(Dispatchers.IO) {
            val parent = history.question(toId) ?: throw QuestionException("This thread is not in the history any more")
            val selection = QuestionSelection(SelectionKind.ANSWER, quote.orEmpty(), inReplyTo = parent.id)
            val journeyId = parent.journeyId
            if (journeyId == null) history.askEditor(selection, text, parent.id, intent)
            else history.ask(journeyId, parent.step, selection, text, parent.id, intent)
        }
        refreshQuestions()
        announce(question)
        return question
    }

    /**
     * The user's approval of the proposal in the answer to [id]: saved in its thread and announced in the [feed]
     * like a message. Again returns the message of the first time and announces nothing.
     *
     * For the Approve link only; no MCP tool may call it.
     */
    suspend fun approve(id: String): Question {
        // Refreshed on refusal too: the view that offered the link is then behind.
        val approval = try {
            withContext(Dispatchers.IO) { history.approve(id) }
        } finally {
            refreshQuestions()
        }
        if (approval.created) announce(approval.question)
        return approval.question
    }

    /** Called once the question is saved and shown: whoever hears of it finds it. */
    private suspend fun announce(question: Question) {
        val failure = withContext(Dispatchers.IO) {
            failureOf { project.basePath?.let { feed.append(question, QuestionSubscriptions.normalize(it)) } }
        }
        failure?.let {
            withContext(Dispatchers.EDT) {
                warn("The question is saved, but the agent cannot be told: $it. Use Copy as prompt.")
            }
        }
    }

    /**
     * Saves a question about text of the code editor and announces it in the [feed]; it belongs to no journey.
     * @param selection `kind` editor, with project-relative `file`, lines, anchor and language
     * @param path of the file as the file system names it; with it the journey step the lines lie in is noted
     */
    suspend fun askEditor(
        selection: QuestionSelection,
        text: String,
        path: String? = null,
        intent: QuestionIntent = QuestionIntent.ASK,
        parentId: String? = null,
    ): Question {
        val first = selection.startLine
        val last = selection.endLine ?: first
        val touched = if (path != null && first != null && last != null) touchedBy(path, first, last) else null
        val noted = if (touched == null) selection else {
            selection.copy(touchesJourney = touched.first, touchesStep = touched.second)
        }
        val saved = withContext(Dispatchers.IO) { history.askEditor(noted, text, parentId, intent) }
        refreshQuestions()
        announce(saved)
        return saved
    }

    /** Opens the tool window on its Journey tab. EDT only. */
    fun showJourneyTab() {
        val window = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return
        window.show {
            window.contentManager.contents.firstOrNull { it.displayName != QUESTIONS_TAB }
                ?.let(window.contentManager::setSelectedContent)
        }
    }

    /**
     * The journey and step whose link or excerpt of the shown journey contains lines [first]..[last] of the file at
     * [path]; null if none does.
     */
    suspend fun touchedBy(path: String, first: Int, last: Int): Pair<String, Int>? {
        val shown = journey ?: return null
        val id = shown.id ?: return null
        val step = readAction {
            val files = FileDocumentManager.getInstance()
            shown.steps.indices.firstOrNull { step ->
                val inCode = shown.blocks[step].code.any { code ->
                    val from = code.firstLine
                    val to = code.lastLine
                    code.file?.path == path && from != null && to != null && first <= to && last >= from
                }
                inCode || shown.links[step].any { link ->
                    val marker = link.marker?.takeIf { it.isValid } ?: return@any false
                    val document = marker.document
                    files.getFile(document)?.path == path &&
                        document.getLineNumber(marker.startOffset) + 1 <= last &&
                        document.getLineNumber(marker.endOffset) + 1 >= first
                }
            }
        } ?: return null
        return id to step + 1
    }

    /**
     * Runs [ask] for the user interface; [done] gets on the EDT the saved question, or why there is none.
     */
    fun send(ask: suspend () -> Question, done: (Question?, String?) -> Unit): Job = scope.launch {
        var question: Question? = null
        val problem = try {
            question = ask()
            null
        } catch (e: QuestionException) {
            e.message
        } catch (e: IOException) {
            LOG.warn("Cannot save the question", e)
            e.message ?: e.javaClass.simpleName
        }
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) { done(question, problem) }
    }

    /**
     * Puts [answer] under the pending question [id] and reports on its links and blocks.
     *
     * @throws QuestionException if there is no such question or it is answered
     * @throws IOException if the answer cannot be saved
     */
    suspend fun answer(id: String, answer: JourneyStep, proposal: Boolean = false): Pair<Question, JourneyResult> {
        val (question, root) = withContext(Dispatchers.IO) {
            val question = history.pending(id)
            if (proposal) history.checkProposal(answer)
            question to question.journeyId?.let(history::get)?.root
        }
        val shown = locate(answer, root, proposal)
        val report = journeyResult(
            listOf(answer),
            listOf(shown.links.map { it.outcome }),
            reports(listOf(shown.blocks), listOf(shown.style)),
            question.journeyId,
            feed.file.toString(),
        )
        (shown.links + shown.blocks.code.map { it.target }).forEach { it.marker?.dispose() }
        val answered = withContext(Dispatchers.IO) { history.answer(id, answer, proposal) }
        refreshQuestions()
        return answered to report
    }

    /** What [selected] is about, located in the code: the file is relative to [root]; null if it is not about code. */
    private suspend fun targetOf(selected: QuestionSelection, root: String?): ResolvedLink? {
        val file = selected.file
        val anchor = selected.anchor
        // The removed lines of a diff are not in the file to be found.
        return if (file == null || anchor == null || selected.side == "before") null
        else resolve(JourneyLink(file, anchor, selected.startLine), root)
    }

    /** @param proposal whether to show every diff inline: the user approves what they see */
    private suspend fun locate(step: JourneyStep, root: String?, proposal: Boolean): ShownAnswer {
        val links = step.links.orEmpty().map { resolve(it, root) }
        val displayed = if (proposal) step.copy(diffs = step.diffs?.map { it.copy(inline = true) }) else step
        val loaded = blocks.load(listOf(displayed), root)
        return ShownAnswer(step, links, loaded.single(), blocks.style(loaded).single())
    }

    /** Reads all questions of the history and shows what has changed about them. */
    private suspend fun refreshQuestions() = questionRefresh.withLock {
        val known = questions.associateBy { it.question.id }
        val saved = withContext(Dispatchers.IO) {
            saving {
                val records = HashMap<String, JourneyRecord?>()
                fun record(id: String) = records.getOrPut(id) { history.get(id) }
                history.allQuestions().map { question ->
                    Saved(question, question.journeyId?.let(::record), question.answerJourneyId?.let(::record)?.title)
                }
            }
        } ?: return@withLock
        val found = saved.map { (question, journey, replyTitle) ->
            known[question.id]?.takeIf {
                it.question == question && it.replyTitle == replyTitle &&
                    it.root == journey?.root && it.journeyTitle == journey?.title
            } ?: ShownQuestion(
                question,
                targetOf(question.selection, journey?.root),
                question.answer?.let { locate(it, journey?.root, question.proposal) },
                replyTitle,
                journey?.root,
                journey?.title,
            )
        }
        // The one place where the markers of questions are disposed.
        withContext(Dispatchers.EDT) {
            val previous = questions
            (previous - found.toSet()).flatMap { it.markers() }.forEach { it.dispose() }
            val shown = journey
            val ofShown = found.filter { it.question.journeyId != null && it.question.journeyId == shown?.id }
            val journeyChanged = shown != null && shown.questions != ofShown
            if (found != previous || journeyChanged) {
                questions = found
                shown?.questions = ofShown
                changed()
            }
        }
    }

    private data class Saved(val question: Question, val journey: JourneyRecord?, val replyTitle: String?)

    /** Locates the saved questions, if nothing has been shown that would. */
    fun loadQuestions(): Job = scope.launch { refreshQuestions() }

    /** Shows a history entry again, locating everything in the current code; null if there is no such entry. */
    suspend fun reopen(id: String, activate: Boolean = true): JourneyResult? {
        val request = requests.incrementAndGet()
        val record = withContext(Dispatchers.IO) { history.get(id) }
        refreshEntries()
        return record?.let { display(it, request, activate) }
    }

    /**
     * Reads the history and shows the journey that was shown last, unless something has been asked
     * to be shown already.
     */
    fun restore(): Job = scope.launch {
        val first = requests.compareAndSet(0, 1)
        val record = if (first) {
            withContext(Dispatchers.IO) { history.lastShownId()?.let(history::get) }
        } else {
            null
        }
        refreshEntries()
        if (record != null) display(record, 1, activate = false)
        refreshQuestions()
    }

    /** Shows the history entry the user picked, and says so if it is gone. */
    fun select(id: String): Job = scope.launch {
        if (reopen(id, activate = false) == null) {
            withContext(Dispatchers.EDT) { warn("This journey is not in the history any more") }
        }
    }

    /** Removes an entry from the history; the view is cleared if it shows that entry. */
    fun delete(id: String): Job = scope.launch {
        val failure = withContext(Dispatchers.IO) { failureOf { history.delete(id) } }
        if (failure == null) {
            withContext(Dispatchers.EDT) {
                val shown = journey
                if (shown?.id == id) {
                    journey = null
                    shown.markers().forEach { it.dispose() }
                    changed()
                }
            }
        }
        refreshEntries()
        refreshQuestions()
        failure?.let { withContext(Dispatchers.EDT) { warn("Cannot delete the journey: $it") } }
    }

    fun export(id: String, target: Path): Job = scope.launch {
        var found = true
        val failure = withContext(Dispatchers.IO) { failureOf { found = history.export(id, target) } }
        val problem = failure?.let { "Cannot export the journey: $it" }
            ?: "This journey is not in the history any more".takeIf { !found }
        problem?.let { withContext(Dispatchers.EDT) { warn(it) } }
    }

    /** Shows the journey in [source] as a new one. */
    fun import(source: Path): Job = scope.launch {
        val input = try {
            withContext(Dispatchers.IO) { JourneyHistory.readInput(source) }
        } catch (e: JourneyHistory.ImportException) {
            withContext(Dispatchers.EDT) { warn("Cannot import the journey. ${e.message}") }
            return@launch
        }
        show(input.title, input.steps, input.root?.takeIf { it.isNotBlank() })
    }

    private suspend fun display(record: JourneyRecord, request: Long, activate: Boolean) =
        display(record.id, record.title, record.steps, record.root, record.replyTo, request, activate)

    /** Locates everything [steps] name and shows it, unless a later request has been shown meanwhile. */
    private suspend fun display(
        id: String?,
        title: String,
        steps: List<JourneyStep>,
        root: String?,
        replyTo: String?,
        request: Long,
        activate: Boolean,
    ): JourneyResult {
        withContext(Dispatchers.IO) { saving { feed.touch() } }
        val links = steps.map { step -> step.links.orEmpty().map { resolve(it, root) } }
        val loaded = blocks.load(steps, root)
        val styles = blocks.style(loaded)
        val parent = replyTo?.let {
            withContext(Dispatchers.IO) {
                saving {
                    history.question(it)?.journeyId?.let(history::get)
                        ?.let { record -> ParentJourney(record.id, record.title) }
                }
            }
        }
        val shown = Journey(id, title, steps, root, links, loaded, styles, parent)
        if (id != null) refreshQuestions()
        val current = withContext(Dispatchers.EDT) {
            if (request < shownRequest) {
                shown.markers().forEach { it.dispose() }
                return@withContext false
            }
            shownRequest = request
            val previous = journey
            if (id != null) shown.questions = questions.filter { it.question.journeyId == id }
            journey = shown
            previous?.markers()?.forEach { it.dispose() }
            changed()
            if (activate) ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null, false)
            true
        }
        if (current && id != null) {
            withContext(Dispatchers.IO) { saving { history.markShown(id, request) } }
        }
        return journeyResult(
            steps,
            links.map { step -> step.map { it.outcome } },
            reports(loaded, styles),
            id,
            feed.file.toString(),
        )
    }

    private suspend fun refreshEntries() {
        val snapshot = withContext(Dispatchers.IO) { saving { history.snapshot() } } ?: return
        withContext(Dispatchers.EDT) {
            if (snapshot.revision < entriesRevision) return@withContext
            entriesRevision = snapshot.revision
            if (entries != snapshot.entries) {
                entries = snapshot.entries
                changed()
            }
        }
    }

    private fun changed() = listeners.forEach { it() }

    /** A history that cannot be used must not keep a journey from being shown. */
    private fun <T> saving(action: () -> T): T? = try {
        action()
    } catch (e: IOException) {
        LOG.warn("Cannot use the journey history", e)
        null
    }

    private fun failureOf(action: () -> Unit): String? = try {
        action()
        null
    } catch (e: IOException) {
        LOG.warn("Cannot use the journey history", e)
        e.message ?: e.javaClass.simpleName
    }

    /** Highlights the shown journey again, after the colours have changed. */
    fun restyle() {
        val shown = journey
        scope.launch {
            val styles = shown?.let { blocks.style(it.blocks) }
            val answers = questions.mapNotNull { it.answer }
            val answerStyles = blocks.style(answers.map { it.blocks })
            withContext(Dispatchers.EDT) {
                if (shown != null && journey === shown && styles != null) shown.styles = styles
                answers.zip(answerStyles).forEach { (answer, style) -> answer.style = style }
                changed()
            }
        }
    }

    /** The image an answer in a thread shows under [url]. */
    fun answerImage(url: String): Image? = questions.firstNotNullOfOrNull { question ->
        question.answer?.blocks?.images?.firstOrNull { it.url == url }?.loaded?.image
    }

    /**
     * Opens a link of the shown journey and says so if the place is not certainly the intended one.
     */
    fun navigate(target: ResolvedLink) {
        val shown = journey ?: return
        navigate(target, shown.root) { journey === shown }
    }

    /** [navigate] for the code [question] is about, or a link of its answer. */
    fun navigate(target: ResolvedLink, question: ShownQuestion) = navigate(target, question.root) { true }

    private fun navigate(target: ResolvedLink, root: String?, stillShown: () -> Boolean) {
        scope.launch {
            val file = files.locate(target.link.file, root)
            var marker: RangeMarker? = null
            val outcome = if (file == null) {
                LinkOutcome.FILE_NOT_FOUND
            } else {
                marker = readAction {
                    target.marker?.takeIf { it.isValid && FileDocumentManager.getInstance().getFile(it.document) == file }
                }
                if (marker != null) {
                    target.outcome
                } else {
                    val previous = target.outcome
                    // The line of an unresolved link says nothing new about where to search.
                    val known = previous.line.takeIf { previous.status != LinkStatus.UNRESOLVED }
                    val found = find(file, target.link.anchor, known ?: target.link.line)
                    marker = found.marker
                    target.marker = marker
                    previous.relocated(found.outcome)
                }
            }
            withContext(Dispatchers.EDT) {
                if (target.outcome != outcome) {
                    target.outcome = outcome
                    if (stillShown()) changed()
                }
                if (file != null) open(file, marker, outcome.line ?: target.link.line)
                outcome.clickNotice(target.link)?.let(::warn)
            }
        }
    }

    /** Opens the diff in the IDE's viewer, or says why it cannot. EDT only. */
    fun openDiff(diff: ShownDiff) {
        val before = diff.before
        val after = diff.after
        if (before == null || after == null) {
            warn(diff.problems.joinToString(" ") { it.message })
            return
        }
        val problem = DiffOpener.show(
            project,
            diff.spec.label?.takeIf { it.isNotBlank() } ?: diff.fileName,
            FileTypeManager.getInstance().getFileTypeByFileName(diff.fileName),
            before,
            after,
            diff.beforeTitle,
            diff.afterTitle,
            diff.line,
        )
        problem?.let { warn(it.message) }
    }

    /** Opens the file behind a shown image, and says so if the image itself could not be shown. */
    fun openImage(image: ShownImage) {
        val path = image.loaded.file
        if (path == null) {
            image.loaded.problem?.let { warn(it.message) }
            return
        }
        scope.launch {
            val file = files.locate(path.toString(), null)
            withContext(Dispatchers.EDT) {
                if (file == null) warn("File not found: $path")
                else if (file.isValid) OpenFileDescriptor(project, file).navigate(true)
                image.loaded.problem?.let { warn(it.message) }
            }
        }
    }

    /** Shows a warning balloon at the tool window. EDT only. */
    fun warn(message: String) {
        ToolWindowManager.getInstance(project)
            .notifyByBalloon(TOOL_WINDOW_ID, MessageType.WARNING, StringUtil.escapeXmlEntities(message))
    }

    private fun reports(loaded: List<ShownStep>, styles: List<StepStyle>): List<StepReport> =
        loaded.zip(styles) { step, style ->
            StepReport(
                code = step.code.map { StepReport.Code(it.firstLine, it.lastLine, it.problems) },
                diffs = style.diffs.map { it.problems },
                images = step.images.map { StepReport.Target(it.ref.source, it.loaded.problem) },
                fences = step.fences.zip(style.fenceProblems) { fence, problem ->
                    StepReport.Target(fence.language, problem)
                },
            )
        }

    private fun open(file: VirtualFile, marker: RangeMarker?, fallbackLine: Int?) {
        if (!file.isValid) return
        val range = marker?.takeIf { it.isValid }
        val descriptor = if (range != null) {
            OpenFileDescriptor(project, file, range.startOffset)
        } else {
            // OpenFileDescriptor clamps a line past the end of the file.
            OpenFileDescriptor(project, file, ((fallbackLine ?: 1) - 1).coerceAtLeast(0), 0)
        }
        val editor = FileEditorManager.getInstance(project).openTextEditor(descriptor, true)
        if (editor == null) {
            descriptor.navigate(true)
        } else if (range != null && range.document == editor.document) {
            editor.selectionModel.setSelection(range.startOffset, range.endOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }
    }

    private suspend fun resolve(link: JourneyLink, root: String?): ResolvedLink {
        val file = files.locate(link.file, root) ?: return ResolvedLink(link, LinkOutcome.FILE_NOT_FOUND, null)
        val found = find(file, link.anchor, link.line)
        return ResolvedLink(link, found.outcome, found.marker)
    }

    private class Found(val outcome: LinkOutcome, val marker: RangeMarker?)

    private suspend fun find(file: VirtualFile, anchor: String, lineHint: Int?): Found {
        val searched = files.inDocument(file, { it.first.match }) { text ->
            val search = AnchorResolver.search(text, anchor, lineHint) { ensureActive() }
            // A document counts a final line break as starting another line.
            val lineCount = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
            search to LinkOutcome.of(search, anchor, lineHint, lineCount)
        }
        return when (searched) {
            is JourneyFiles.Searched.Failed -> Found(LinkOutcome.unsearched(searched.reason), null)
            is JourneyFiles.Searched.Done -> Found(searched.value.second, searched.marker)
        }
    }

    companion object {
        const val TOOL_WINDOW_ID = "Code Journey"

        /** Tab of the tool window that lists the threads. */
        const val QUESTIONS_TAB = "Questions"

        /** Under the IDE's system directory for the project. */
        const val HISTORY_DIRECTORY = "code-journey"
        private val LOG = logger<JourneyService>()
    }
}
