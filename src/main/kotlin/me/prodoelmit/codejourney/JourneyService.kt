package me.prodoelmit.codejourney

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.journeyResult
import me.prodoelmit.codejourney.resolve.AnchorResolver
import me.prodoelmit.codejourney.resolve.LinkOutcome
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** A link of the shown journey together with what is currently known about its target. */
class ResolvedLink(
    val link: JourneyLink,
    /** Replaced when the link has to be located again; written on the EDT only. */
    @Volatile var outcome: LinkOutcome,
    /** Follows the matched text through later edits. */
    @Volatile var marker: RangeMarker?,
)

class Journey(
    val title: String,
    val steps: List<JourneyStep>,
    val root: String?,
    /** Parallel to [steps] and their links. */
    val links: List<List<ResolvedLink>>,
)

/** Holds the last journey of a project, resolves its links and navigates to them. */
@Service(Service.Level.PROJECT)
class JourneyService(private val project: Project, private val scope: CoroutineScope) {
    /** Written on the EDT only. */
    @Volatile
    var journey: Journey? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** [listener] runs on the EDT whenever [journey] or a link of it changes, until [parent] is disposed. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        Disposer.register(parent) { listeners.remove(listener) }
    }

    suspend fun show(title: String, steps: List<JourneyStep>, root: String?): JourneyResult {
        val links = steps.map { step -> step.links.orEmpty().map { resolve(it, root) } }
        val shown = Journey(title, steps, root, links)
        withContext(Dispatchers.EDT) {
            val previous = journey
            journey = shown
            previous?.links?.flatten()?.forEach { it.marker?.dispose() }
            listeners.forEach { it() }
            ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null, false)
        }
        return journeyResult(steps, links.map { step -> step.map { it.outcome } })
    }

    /** Opens the link and says so if the place is not certainly the intended one. */
    fun navigate(target: ResolvedLink) {
        val shown = journey ?: return
        scope.launch {
            val file = locate(target.link.file, shown.root)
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

    /** Shows a warning balloon at the tool window. EDT only. */
    fun warn(message: String) {
        ToolWindowManager.getInstance(project)
            .notifyByBalloon(TOOL_WINDOW_ID, MessageType.WARNING, StringUtil.escapeXmlEntities(message))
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
        val file = locate(link.file, root) ?: return ResolvedLink(link, LinkOutcome.FILE_NOT_FOUND, null)
        val found = find(file, link.anchor, link.line)
        return ResolvedLink(link, found.outcome, found.marker)
    }

    private suspend fun locate(path: String, root: String?): VirtualFile? = withContext(Dispatchers.IO) {
        val nioPath = try {
            val requested = Path.of(path)
            if (requested.isAbsolute) {
                requested
            } else {
                val base = project.basePath?.let { Path.of(it) }
                val directory = if (root == null) base else base?.resolve(root) ?: Path.of(root)
                directory?.resolve(requested)
            }
        } catch (_: InvalidPathException) {
            null
        }
        if (nioPath == null || !nioPath.isAbsolute) return@withContext null
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(nioPath.normalize())
            ?: return@withContext null
        // The file may just have been edited outside the IDE.
        VfsUtil.markDirtyAndRefresh(false, false, false, file)
        readAction { file.takeIf { it.isValid && !it.isDirectory } }
    }

    private class Found(val outcome: LinkOutcome, val marker: RangeMarker?)

    private class Snapshot(val document: Document, val text: CharSequence, val stamp: Long, val lineCount: Int)

    /** Matches outside of the read lock and retries if the document changes meanwhile. */
    private suspend fun find(file: VirtualFile, anchor: String, lineHint: Int?): Found {
        if (readAction { file.length } > MAX_FILE_BYTES) return Found(LinkOutcome.unsearched("File is larger than 5 MB"), null)
        repeat(RESOLVE_ATTEMPTS) {
            val snapshot = readAction {
                FileDocumentManager.getInstance().getDocument(file)
                    ?.let { Snapshot(it, it.immutableCharSequence, it.modificationStamp, it.lineCount) }
            } ?: return Found(LinkOutcome.unsearched("Not a text file"), null)
            val search = withContext(Dispatchers.Default) {
                AnchorResolver.search(snapshot.text, anchor, lineHint) { ensureActive() }
            }
            val outcome = LinkOutcome.of(search, anchor, lineHint, snapshot.lineCount)
            val match = search.match ?: return Found(outcome, null)
            val marker = readAction {
                if (snapshot.document.modificationStamp != snapshot.stamp) null
                else snapshot.document.createRangeMarker(match.startOffset, match.endOffset)
            }
            if (marker != null) return Found(outcome, marker)
        }
        return Found(LinkOutcome.unsearched("File kept changing while the anchor was being located"), null)
    }

    companion object {
        const val TOOL_WINDOW_ID = "Code Journey"
        private const val MAX_FILE_BYTES = 5L * 1024 * 1024
        private const val RESOLVE_ATTEMPTS = 3
    }
}
