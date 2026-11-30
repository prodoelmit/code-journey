package me.prodoelmit.codejourney

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.ui.JourneyPanel
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Callable
import javax.imageio.ImageIO

/** The blocks of a journey from the call to the result. */
class JourneyServiceBlocksTest : BasePlatformTestCase() {
    private lateinit var directory: File

    override fun setUp() {
        super.setUp()
        directory = FileUtil.createTempDirectory("journey", null)
        File(directory, "sample.txt").writeText((1..30).joinToString("") { "row $it of the file\n" })
    }

    private fun show(vararg steps: JourneyStep): JourneyResult {
        val shown = ApplicationManager.getApplication().executeOnPooledThread(
            Callable { runBlocking { project.service<JourneyService>().show("Title", steps.toList(), directory.path) } },
        )
        return PlatformTestUtil.waitForFuture(shown, TIMEOUT_MILLIS.toLong())!!
    }

    /** What a 0.1.x client sends still works and reports nothing about blocks. */
    fun testOldCallsStillWork() {
        val json = """[{"title":"Old","text":"see [it](link:1)\n\n![](missing)","links":
            [{"file":"sample.txt","anchor":"row 7 of the file","line":7}]},{"text":"no links"}]"""
        val steps = Json.decodeFromString<List<JourneyStep>>(json)
        val result = show(*steps.toTypedArray())
        assertEquals(1, result.total_links)
        assertEquals(1, result.resolved)
        assertEquals(7, result.links.single().line)
        assertTrue(result.problems.isEmpty())
        assertTrue(result.bad_references.isEmpty())
        assertTrue(result.code.isEmpty())
        // Images were dropped silently before; now the missing file is said.
        assertEquals(listOf("image"), result.block_problems.map { it.kind })
    }

    fun testEveryBlockKindReportsItsProblems() {
        val step = JourneyStep(
            text = "[gone](diff:4)\n\n![x](nope.png)\n\n```no-such-language\nx\n```\n\n```diff\n+x\n```",
            code = listOf(
                JourneyCode("sample.txt", "row 3 of the file", line = 3, end_anchor = "row 5 of the file"),
                JourneyCode("absent.txt", "anything"),
            ),
            diffs = listOf(
                JourneyDiff("sample.txt", before_text = "a\nb\n", after_text = "a\nc\n", inline = true),
                JourneyDiff("sample.txt", before_text = "a"),
                JourneyDiff("sample.txt", before_text = "same", after_text = "same"),
            ),
        )
        val result = show(step)

        assertEquals(listOf("ok", "file_not_found"), result.code.map { it.status })
        assertEquals(3 to 5, result.code[0].first_line to result.code[0].last_line)
        assertNull(result.code[1].first_line)
        assertEquals(listOf("diff:4"), result.bad_references.map { it.reference })
        assertEquals(
            listOf(
                "code 2 file_not_found",
                "diff 2 invalid",
                "diff 3 empty_diff",
                "image 1 file_not_found",
                "fence 1 unknown_language",
            ),
            result.block_problems.map { "${it.kind} ${it.index} ${it.status}" },
        )

        val journey = project.service<JourneyService>().journey!!
        val style = journey.styles.single()
        val hunks = style.diffs[0].hunks!!.map { line -> line.runs.joinToString("") { it.text } }
        assertEquals(listOf("@@ -1,2 +1,2 @@", " a", "-b", "+c"), hunks)
        assertNull(style.diffs[1].hunks)
        assertEquals(
            "row 3 of the file",
            style.code[0].first().runs.joinToString("") { it.text },
        )
        assertEquals(3, style.code[0].size)
    }

    fun testDiffOfAWorkingTreeFileOutsideGitIsReported() {
        val result = show(JourneyStep("x", diffs = listOf(JourneyDiff("sample.txt", base_ref = "HEAD"))))
        assertEquals(listOf("git_failed"), result.block_problems.map { it.status })
    }

    fun testPanelRendersAndCodeHeaderOpensTheExcerpt() {
        @Suppress("UndesirableClassUsage")
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", File(directory, "a.png"))
        val step = JourneyStep(
            "![a](a.png)",
            code = listOf(JourneyCode("sample.txt", "row 9 of the file", lines_after = 0)),
        )
        assertTrue(show(step).block_problems.isEmpty())
        val service = project.service<JourneyService>()
        JourneyPanel(project, testRootDisposable)
        assertNotNull(service.journey!!.image(service.journey!!.blocks[0].images[0].url))

        service.navigate(service.journey!!.blocks[0].code[0].target)

        val manager = FileEditorManager.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching(
            "The header did not select the anchor",
            { manager.selectedTextEditor?.selectionModel?.selectedText == "row 9 of the file" },
            TIMEOUT_MILLIS / 1000,
        )
        manager.openFiles.forEach(manager::closeFile)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 30_000
    }
}
