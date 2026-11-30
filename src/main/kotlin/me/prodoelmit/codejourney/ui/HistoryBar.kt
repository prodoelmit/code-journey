package me.prodoelmit.codejourney.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.JBUI
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.history.JourneySummary
import java.awt.BorderLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.Icon
import javax.swing.JPanel

/** Picks a past journey, and deletes, exports and imports journeys. */
internal class HistoryBar(private val project: Project, private val service: JourneyService) :
    JPanel(BorderLayout()) {
    private val model = DefaultComboBoxModel<JourneySummary>()
    val picker = ComboBox(model)
    private var updating = false

    init {
        border = JBUI.Borders.empty(2, 4)
        picker.setMinimumAndPreferredWidth(JBUI.scale(160))
        picker.toolTipText = "Journey history"
        picker.renderer = SimpleListCellRenderer.create { label, entry, _ ->
            // Titles come from agents: never read one as HTML.
            label.putClientProperty("html.disable", true)
            label.text = entry?.let(::describe) ?: if (model.size == 0) "No past journeys" else "Pick a journey"
        }
        picker.addActionListener {
            if (updating) return@addActionListener
            val id = (model.selectedItem as? JourneySummary)?.id ?: return@addActionListener
            if (id != service.journey?.id) service.select(id)
        }
        add(picker, BorderLayout.CENTER)

        val actions = DefaultActionGroup(
            action("Delete from History", AllIcons.General.Remove, needsEntry = true, ::delete),
            action("Export Journey…", AllIcons.ToolbarDecorator.Export, needsEntry = true, ::export),
            action("Import Journey…", AllIcons.ToolbarDecorator.Import, needsEntry = false) { import() },
        )
        val toolbar = ActionManager.getInstance().createActionToolbar("CodeJourney.History", actions, true)
        toolbar.targetComponent = this
        add(toolbar.component, BorderLayout.EAST)
    }

    /** Follows the history and the shown journey of the service. */
    fun update() {
        updating = true
        try {
            val entries = service.entries
            model.removeAllElements()
            entries.forEach(model::addElement)
            model.selectedItem = entries.firstOrNull { it.id == service.journey?.id }
            picker.isEnabled = entries.isNotEmpty()
        } finally {
            updating = false
        }
    }

    private fun describe(entry: JourneySummary) =
        "${entry.title}  ·  ${DateFormatUtil.formatDateTime(entry.shownAt)}"

    private fun shown(): JourneySummary? {
        val id = service.journey?.id ?: return null
        return service.entries.firstOrNull { it.id == id }
    }

    private fun delete(entry: JourneySummary?) {
        if (entry == null) return
        val confirmed = MessageDialogBuilder
            .yesNo("Delete Journey", "Delete \"${entry.title}\" from the history?")
            .ask(project)
        if (confirmed) service.delete(entry.id)
    }

    private fun export(entry: JourneySummary?) {
        if (entry == null) return
        val descriptor = FileSaverDescriptor("Export Journey", "Save the journey as a JSON file")
        val name = FileUtil.sanitizeFileName(entry.title).take(60) + ".json"
        val chosen = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(name) ?: return
        service.export(entry.id, chosen.file.toPath())
    }

    private fun import() {
        val descriptor = FileChooserDescriptorFactory.createSingleFileDescriptor("json")
            .withTitle("Import Journey")
        val chosen = FileChooser.chooseFile(descriptor, project, null) ?: return
        service.import(chosen.toNioPath())
    }

    /** @param needsEntry whether the action works on the shown history entry */
    private fun action(text: String, icon: Icon, needsEntry: Boolean, run: (JourneySummary?) -> Unit) =
        object : DumbAwareAction(text, null, icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = !needsEntry || shown() != null
            }

            override fun actionPerformed(e: AnActionEvent) = run(shown())
        }
}
