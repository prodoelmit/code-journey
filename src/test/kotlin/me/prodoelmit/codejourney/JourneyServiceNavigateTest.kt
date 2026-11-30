package me.prodoelmit.codejourney

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import java.io.File

/** The platform test logger fails a test on a threading assertion, which the IDE only logs. */
class JourneyServiceNavigateTest : BasePlatformTestCase() {
    fun testClickingResolvedLinkSelectsAnchor() {
        val file = File(FileUtil.createTempDirectory("journey", null), "sample.txt")
        file.writeText("first\nsecond line\nthird\n")
        val service = project.service<JourneyService>()
        val step = JourneyStep("Step", "Text", listOf(JourneyLink(file.path, "second line")))
        val shown = ApplicationManager.getApplication().executeOnPooledThread {
            runBlocking { service.show("Title", listOf(step), null) }
        }
        PlatformTestUtil.waitForFuture(shown, TIMEOUT_MILLIS.toLong())

        service.navigate(service.journey!!.links[0][0])

        val manager = FileEditorManager.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching(
            "The link did not select its anchor",
            { manager.selectedTextEditor?.selectionModel?.selectedText == "second line" },
            TIMEOUT_MILLIS / 1000,
        )
        manager.openFiles.forEach(manager::closeFile)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 30_000
    }
}
