package me.prodoelmit.codejourney

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.ui.HistoryBar
import me.prodoelmit.codejourney.ui.JourneyPanel
import java.io.File
import java.util.concurrent.Callable

/** The history from the service: what survives a restart and how it is shown again. */
class JourneyServiceHistoryTest : BasePlatformTestCase() {
    private lateinit var directory: File
    private lateinit var source: File
    private val scopes = mutableListOf<CoroutineScope>()

    override fun setUp() {
        super.setUp()
        // The light project, and so its history, outlives a test.
        FileUtil.delete(project.getProjectDataPath(JourneyService.HISTORY_DIRECTORY).toFile())
        directory = FileUtil.createTempDirectory("journey", null)
        source = File(directory, "sample.txt")
        source.writeText((1..30).joinToString("") { "row $it of the file\n" })
    }

    override fun tearDown() {
        try {
            scopes.forEach { it.cancel() }
        } finally {
            super.tearDown()
        }
    }

    /** A service as a freshly started IDE has it: nothing but what is on the disk. */
    private fun restarted(): JourneyService {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        return JourneyService(project, scope)
    }

    private fun <T> await(action: suspend () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runBlocking { action() } })
        return PlatformTestUtil.waitForFuture(future, TIMEOUT_MILLIS)
    }

    private fun await(job: Job) = PlatformTestUtil.waitWithEventsDispatching(
        "The job did not finish", { job.isCompleted }, (TIMEOUT_MILLIS / 1000).toInt(),
    )

    private fun JourneyService.showRows(title: String, vararg rows: Int): JourneyResult {
        val step = JourneyStep(
            "text",
            links = rows.map { JourneyLink("sample.txt", "row $it of the file", line = it) },
            code = listOf(JourneyCode("sample.txt", "row ${rows.first()} of the file", lines_after = 0)),
        )
        return await { show(title, listOf(step), directory.path) }
    }

    fun testRestoreShowsTheLastShownJourney() {
        val before = restarted()
        before.showRows("First", 3)
        before.showRows("Second", 4)
        val first = before.entries.last()
        await { before.reopen(first.id) }

        val after = restarted()
        await(after.restore())

        assertEquals("First", after.journey!!.title)
        assertEquals(first.id, after.journey!!.id)
        assertEquals(listOf("Second", "First"), after.entries.map { it.title })
    }

    fun testRestoreResolvesAnchorsAgainstTheChangedFile() {
        restarted().showRows("Moved", 10, 20)
        source.writeText(
            "new line\n".repeat(5) + source.readText().replace("row 20 of the file\n", "something else\n"),
        )

        val after = restarted()
        await(after.restore())

        val journey = after.journey!!
        val (moved, gone) = journey.links.single().map { it.outcome }
        assertEquals(LinkStatus.OK to 15, moved.status to moved.line)
        assertTrue(gone.status.toString(), gone.status != LinkStatus.OK)
        assertNotNull(gone.message)
        assertEquals(15, journey.blocks.single().code.single().firstLine)

        val reopened = await { after.reopen(journey.id!!) }!!
        assertEquals(15, reopened.links.first().line)
        assertEquals(listOf(2), reopened.problems.map { it.link })
    }

    fun testRestoreDoesNotReplaceAJourneyAlreadyAskedFor() {
        restarted().showRows("Old", 1)
        val service = restarted()
        service.showRows("New", 2)
        await(service.restore())
        assertEquals("New", service.journey!!.title)
    }

    fun testNothingToRestore() {
        val service = restarted()
        await(service.restore())
        assertNull(service.journey)
        assertTrue(service.entries.isEmpty())
    }

    fun testDeletingTheShownEntryClearsTheView() {
        val service = restarted()
        service.showRows("First", 1)
        service.showRows("Second", 2)
        val (second, first) = service.entries

        await(service.delete(first.id))
        assertEquals("Second", service.journey!!.title)
        await(service.delete(second.id))
        assertNull(service.journey)
        assertTrue(service.entries.isEmpty())

        val after = restarted()
        await(after.restore())
        assertNull(after.journey)
        assertNull(await { after.reopen(second.id) })
    }

    fun testExportedJourneyIsImportedAsANewEntry() {
        val service = restarted()
        service.showRows("Shared", 7)
        val original = service.entries.single().id
        val file = File(directory, "shared.json")
        await(service.export(original, file.toPath()))
        await(service.delete(original))

        await(service.import(file.toPath()))

        assertEquals("Shared", service.journey!!.title)
        assertEquals(7, service.journey!!.links.single().single().outcome.line)
        assertTrue(service.entries.single().id != original)
    }

    fun testPanelRestoresAndThePickerSwitchesEntries() {
        val writer = restarted()
        writer.showRows("First", 1)
        writer.showRows("Second", 2)
        val service = project.service<JourneyService>()
        // The project service may have shown journeys in other tests; start it afresh.
        await { service.reopen(writer.entries.first().id) }
        val panel = JourneyPanel(project, testRootDisposable)
        val picker = UIUtil.findComponentOfType(panel, HistoryBar::class.java)!!.picker
        PlatformTestUtil.waitWithEventsDispatching("No entries", { picker.itemCount == 2 }, 30)
        assertEquals(service.entries.first(), picker.selectedItem)

        picker.selectedIndex = 1

        PlatformTestUtil.waitWithEventsDispatching("Not switched", { service.journey?.title == "First" }, 30)
        assertEquals(service.entries[1], picker.selectedItem)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 30_000L
    }
}
