package me.prodoelmit.codejourney.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.awt.RelativePoint
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.ShownQuestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.event.MouseEvent
import javax.swing.Icon

/** An icon in the gutter of each open editor at the lines an editor thread is about; a click opens the thread. */
@Service(Service.Level.PROJECT)
internal class EditorThreadMarkers(private val project: Project) : Disposable {
    private val service = project.service<JourneyService>()
    private val highlighters = HashMap<Editor, List<RangeHighlighter>>()

    init {
        EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorCreated(event: EditorFactoryEvent) = update(event.editor)

            override fun editorReleased(event: EditorFactoryEvent) {
                highlighters.remove(event.editor)
            }
        }, this)
        service.addListener(this, ::updateAll)
        updateAll()
    }

    private fun updateAll() = EditorFactory.getInstance().allEditors.forEach(::update)

    private fun update(editor: Editor) {
        if (editor.project != project) return
        highlighters.remove(editor)?.forEach { if (it.isValid) editor.markupModel.removeHighlighter(it) }
        val path = FileDocumentManager.getInstance().getFile(editor.document)?.path ?: return
        val added = shownThreads(service.editorQuestions).mapNotNull { thread ->
            val line = line(thread.first(), editor, path) ?: return@mapNotNull null
            editor.markupModel.addLineHighlighter(null, line, HighlighterLayer.ADDITIONAL_SYNTAX).apply {
                gutterIconRenderer = Marker(thread.first().question.id, isWaiting(thread))
            }
        }
        if (added.isNotEmpty()) highlighters[editor] = added
    }

    /** The 0-based line of [editor], showing the file at [path], that the thread of [head] is at; null if none. */
    private fun line(head: ShownQuestion, editor: Editor, path: String): Int? {
        val document = editor.document
        val marker = head.target?.marker?.takeIf { it.isValid }
        if (marker != null) {
            return if (marker.document == document) document.getLineNumber(marker.startOffset) else null
        }
        val file = head.question.selection.file ?: return null
        val absolute = if (FileUtil.isAbsolute(file)) file else "${project.basePath}/$file"
        if (!FileUtil.pathsEqual(absolute, path) || document.lineCount == 0) return null
        return head.question.selection.startLine?.let { (it - 1).coerceIn(0, document.lineCount - 1) }
    }

    private data class Marker(val id: String, val waiting: Boolean) : GutterIconRenderer() {
        override fun getIcon(): Icon =
            if (waiting) AllIcons.General.BalloonWarning else AllIcons.General.BalloonInformation

        override fun getTooltipText() = if (waiting) "Thread: waiting for the agent" else "Thread: answered"

        override fun getClickAction(): AnAction = object : AnAction() {
            override fun actionPerformed(e: AnActionEvent) {
                val project = e.project ?: return
                val popup = ThreadPopup.open(project, id).popup
                val click = e.inputEvent as? MouseEvent
                if (click == null) popup.showCenteredInCurrentWindow(project) else popup.show(RelativePoint(click))
            }
        }

        override fun isNavigateAction() = true
    }

    override fun dispose() {
        highlighters.forEach { (editor, added) ->
            added.forEach { if (it.isValid) editor.markupModel.removeHighlighter(it) }
        }
        highlighters.clear()
    }
}

/** Puts the thread markers into editors before the tool window is first opened. */
internal class EditorThreadMarkersStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        withContext(Dispatchers.EDT) { project.service<EditorThreadMarkers>() }
        project.service<JourneyService>().loadQuestions().join()
    }
}
