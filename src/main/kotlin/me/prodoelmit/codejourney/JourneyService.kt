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
import com.intellij.openapi.util.Disposer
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
import me.prodoelmit.codejourney.model.LinkProblem
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.resolve.AnchorMatch
import me.prodoelmit.codejourney.resolve.AnchorResolver
import me.prodoelmit.codejourney.resolve.MatchKind
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** A link of the shown journey together with what is currently known about its target. */
class ResolvedLink(
    val link: JourneyLink,
    val status: LinkStatus,
    /** 1-based line the link opens at. */
    val line: Int?,
    val message: String?,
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

    /** [listener] runs on the EDT whenever [journey] is replaced, until [parent] is disposed. */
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
        return report(shown)
    }

    fun navigate(target: ResolvedLink) {
        val root = journey?.root
        scope.launch {
            val file = locate(target.link.file, root) ?: return@launch
            var marker = target.marker?.takeIf { it.isValid && FileDocumentManager.getInstance().getFile(it.document) == file }
            if (marker == null) {
                marker = find(file, target.link.anchor, target.line ?: target.link.line).marker
                target.marker = marker
            }
            withContext(Dispatchers.EDT) { open(file, marker, target.line ?: target.link.line) }
        }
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
        val file = locate(link.file, root)
            ?: return ResolvedLink(link, LinkStatus.FILE_NOT_FOUND, link.line, "No such file", null)
        val found = find(file, link.anchor, link.line)
        val match = found.match
            ?: return ResolvedLink(link, LinkStatus.UNRESOLVED, link.line, found.failure, null)
        val status = when {
            match.kind == MatchKind.FUZZY || match.kind == MatchKind.PARTIAL -> LinkStatus.FUZZY
            match.ambiguous -> LinkStatus.AMBIGUOUS
            else -> LinkStatus.OK
        }
        val message = when (status) {
            LinkStatus.FUZZY -> if (match.kind == MatchKind.PARTIAL) {
                "The anchor only occurs inside a longer identifier"
            } else {
                "Only an approximate match of the anchor"
            } + if (match.candidates > 1) ", one of ${match.candidates} similar places" else ""

            LinkStatus.AMBIGUOUS -> "The anchor matches ${match.candidates} lines and the line hint does not " +
                "single one out; picked line ${match.line}. Use a longer anchor or a closer line hint"

            else -> null
        }
        return ResolvedLink(link, status, match.line, message, found.marker)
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
        file.takeIf { it.isValid && !it.isDirectory }
    }

    private class Found(val match: AnchorMatch?, val marker: RangeMarker?, val failure: String?)

    private class Snapshot(val document: Document, val text: CharSequence, val stamp: Long)

    /** Matches outside of the read lock and retries if the document changes meanwhile. */
    private suspend fun find(file: VirtualFile, anchor: String, lineHint: Int?): Found {
        if (file.length > MAX_FILE_BYTES) return Found(null, null, "File is larger than 5 MB")
        repeat(RESOLVE_ATTEMPTS) {
            val snapshot = readAction {
                FileDocumentManager.getInstance().getDocument(file)
                    ?.let { Snapshot(it, it.immutableCharSequence, it.modificationStamp) }
            } ?: return Found(null, null, "Not a text file")
            val search = withContext(Dispatchers.Default) {
                AnchorResolver.search(snapshot.text, anchor, lineHint) { ensureActive() }
            }
            val match = search.match ?: return Found(
                null,
                null,
                when {
                    anchor.isBlank() -> "Empty anchor"
                    search.gaveUp -> "Anchor not found verbatim, and the approximate search stopped at its cost limit"
                    else -> "Anchor not found in the file"
                },
            )
            val marker = readAction {
                if (snapshot.document.modificationStamp != snapshot.stamp) null
                else snapshot.document.createRangeMarker(match.startOffset, match.endOffset)
            }
            if (marker != null) return Found(match, marker, null)
        }
        return Found(null, null, "File kept changing while the anchor was being located")
    }

    private fun report(shown: Journey): JourneyResult {
        val problems = shown.links.flatMapIndexed { step, links ->
            links.mapIndexedNotNull { index, resolved ->
                if (resolved.status == LinkStatus.OK) return@mapIndexedNotNull null
                LinkProblem(
                    step = step + 1,
                    link = index + 1,
                    file = resolved.link.file,
                    anchor = resolved.link.anchor,
                    status = resolved.status.wireName,
                    line = resolved.line,
                    message = resolved.message.orEmpty(),
                )
            }
        }
        val total = shown.links.sumOf { it.size }
        return JourneyResult(total_links = total, resolved = total - problems.size, problems = problems)
    }

    companion object {
        const val TOOL_WINDOW_ID = "Code Journey"
        private const val MAX_FILE_BYTES = 5L * 1024 * 1024
        private const val RESOLVE_ATTEMPTS = 3
    }
}
