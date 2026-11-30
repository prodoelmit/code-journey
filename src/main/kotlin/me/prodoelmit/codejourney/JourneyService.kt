package me.prodoelmit.codejourney

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.diff.DiffOpener
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.StepReport
import me.prodoelmit.codejourney.model.journeyResult
import me.prodoelmit.codejourney.resolve.AnchorResolver
import me.prodoelmit.codejourney.resolve.LinkOutcome
import java.util.concurrent.CopyOnWriteArrayList

/** Holds the last journey of a project, resolves its links and navigates to them. */
@Service(Service.Level.PROJECT)
class JourneyService(private val project: Project, private val scope: CoroutineScope) {
    /** Written on the EDT only. */
    @Volatile
    var journey: Journey? = null
        private set

    private val files = JourneyFiles(project)
    private val blocks = JourneyBlocks(project, files)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** [listener] runs on the EDT whenever [journey] or a part of it changes, until [parent] is disposed. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        Disposer.register(parent) { listeners.remove(listener) }
    }

    suspend fun show(title: String, steps: List<JourneyStep>, root: String?): JourneyResult {
        val links = steps.map { step -> step.links.orEmpty().map { resolve(it, root) } }
        val loaded = blocks.load(steps, root)
        val styles = blocks.style(loaded)
        val shown = Journey(title, steps, root, links, loaded, styles)
        withContext(Dispatchers.EDT) {
            val previous = journey
            journey = shown
            previous?.markers()?.forEach { it.dispose() }
            listeners.forEach { it() }
            ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null, false)
        }
        return journeyResult(steps, links.map { step -> step.map { it.outcome } }, reports(loaded, styles))
    }

    /** Highlights the shown journey again, after the colours have changed. */
    fun restyle() {
        val shown = journey ?: return
        scope.launch {
            val styles = blocks.style(shown.blocks)
            withContext(Dispatchers.EDT) {
                if (journey !== shown) return@withContext
                shown.styles = styles
                listeners.forEach { it() }
            }
        }
    }

    /** Opens the link and says so if the place is not certainly the intended one. */
    fun navigate(target: ResolvedLink) {
        val shown = journey ?: return
        scope.launch {
            val file = files.locate(target.link.file, shown.root)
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
                    if (journey === shown) listeners.forEach { it() }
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
    }
}
