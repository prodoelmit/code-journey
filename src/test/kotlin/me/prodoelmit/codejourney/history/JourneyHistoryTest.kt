package me.prodoelmit.codejourney.history

import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path

class JourneyHistoryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val directory: Path get() = temporary.root.toPath().resolve("history")

    /** A clock that stands still: the order of the entries must not depend on it moving. */
    private fun history() = JourneyHistory(directory) { 1_000_000L }

    private val steps = listOf(
        JourneyStep(
            text = "see [it](link:1) — \"quoted\" ünicode\n```kotlin\nval x = 1\n```",
            title = "First",
            links = listOf(JourneyLink("a.kt", "val x", line = 3, label = "x")),
            code = listOf(JourneyCode("a.kt", "val x", end_anchor = "}", lines_before = 1, lines_after = 0)),
            diffs = listOf(JourneyDiff("a.kt", before_text = "", after_text = "b\n", inline = true)),
        ),
        JourneyStep("bare"),
    )

    @Test
    fun savedInputComesBackFromANewInstance() {
        val saved = history().add("Title", steps, "sub/dir")
        history().markShown(saved.id, 1)

        val loaded = history()
        assertEquals(JourneyRecord(saved.id, "Title", 1_000_000L, steps, "sub/dir"), loaded.get(saved.id))
        assertEquals(saved.id, loaded.lastShownId())
        assertEquals(listOf(JourneySummary(saved.id, "Title", 1_000_000L, 2)), loaded.snapshot().entries)
    }

    @Test
    fun onlyTheLast30AreKept() {
        val history = history()
        val ids = (1..35).map { history.add("Journey $it", steps, null).id }

        assertEquals(ids.takeLast(30).reversed(), history().snapshot().entries.map { it.id })
        assertNull(history.get(ids[4]))
        assertEquals(30, directory.toFile().listFiles()!!.size)
    }

    @Test
    fun deletingTheLastShownForgetsIt() {
        val history = history()
        val first = history.add("First", steps, null).id
        val second = history.add("Second", steps, null).id
        history.markShown(second, 1)

        assertTrue(history.delete(first))
        assertEquals(second, history.lastShownId())
        assertTrue(history.delete(second))
        assertNull(history.lastShownId())
        assertFalse(history.delete(second))
        assertTrue(history.snapshot().entries.isEmpty())
    }

    @Test
    fun anEarlierRequestDoesNotOverrideALaterOne() {
        val history = history()
        val first = history.add("First", steps, null).id
        val second = history.add("Second", steps, null).id
        history.markShown(second, 2)
        history.markShown(first, 1)
        assertEquals(second, history.lastShownId())
        history.markShown(first, 3)
        assertEquals(first, history.lastShownId())
    }

    @Test
    fun unreadableFilesAndForeignIdsAreIgnored() {
        val history = history()
        val id = history.add("Good", steps, null).id
        directory.toFile().resolve("j-1-ab.json").writeText("{ half")
        directory.toFile().resolve("notes.txt").writeText("x")
        temporary.root.resolve("outside.json").writeText(directory.toFile().resolve("$id.json").readText())

        assertEquals(listOf(id), history.snapshot().entries.map { it.id })
        assertNull(history.get("j-1-ab"))
        assertNull(history.get("../outside"))
        assertFalse(history.delete("../outside"))
        assertTrue(temporary.root.resolve("outside.json").exists())
    }

    @Test
    fun exportedAndBareInputsCanBeImported() {
        val history = history()
        val id = history.add("Title", steps, null).id
        val exported = temporary.root.toPath().resolve("exported.json")

        assertTrue(history.export(id, exported))
        assertEquals(JourneyInput("Title", steps, null), JourneyHistory.readInput(exported))
        assertFalse(history.export("j-0-0", exported))

        val bare = temporary.newFile("bare.json")
        bare.writeText("""{"title":"Bare","root":"r","steps":[{"text":"t"}]}""")
        assertEquals(JourneyInput("Bare", listOf(JourneyStep("t")), "r"), JourneyHistory.readInput(bare.toPath()))
    }

    @Test
    fun badImportsAreRefused() {
        val file = temporary.newFile("bad.json")
        for (text in listOf("nonsense", "[]", """{"title":"x"}""", """{"title":" ","steps":[{"text":"t"}]}""",
            """{"title":"x","steps":[]}""")) {
            file.writeText(text)
            assertThrows(text, JourneyHistory.ImportException::class.java) { JourneyHistory.readInput(file.toPath()) }
        }
        assertThrows(JourneyHistory.ImportException::class.java) {
            JourneyHistory.readInput(directory.resolve("absent.json"))
        }
    }

    @Test
    fun storyFileKeepsRussianAndIgnoresEnglishKeys() {
        val story = temporary.newFile("story.json")
        story.writeText(
            """{"title":"Заголовок","title_en":"Title","root":"sub","ticket":{"number":1},
              |"page":{"base":"a","head":"b","public_base":"c"},"story":[{"title":"t","text":"x","text_en":"y"}],
              |"steps":[{"title":"Шаг","title_en":"Step","text":"Текст","text_en":"Text",
              |"code":[{"file":"a.cpp","anchor":"x","label":"метка","label_en":"label"}]}]}""".trimMargin(),
        )
        val input = JourneyHistory.readInput(story.toPath())
        assertEquals("Заголовок", input.title)
        assertEquals("Шаг", input.steps.single().title)
        assertEquals("Текст", input.steps.single().text)
        assertEquals("метка", input.steps.single().code!!.single().label)
    }

    @Test
    fun journeyFileArgumentIsResolved() {
        val base = temporary.newFolder("project")
        val nested = base.resolve("docs").apply { mkdirs() }
        nested.resolve("s.json").writeText("""{"title":"T","root":"src","steps":[{"text":"t"}]}""")
        nested.resolve("abs.json").writeText("""{"title":"T","root":"/abs/dir","steps":[{"text":"t"}]}""")
        val home = temporary.newFolder("home")
        home.resolve("h.json").writeText("""{"title":"H","steps":[{"text":"t"}]}""")
        val b = base.path

        assertEquals(nested.resolve("src").path, JourneyHistory.readInputFile("docs/s.json", b, home.path).root)
        assertEquals("/abs/dir", JourneyHistory.readInputFile(nested.resolve("abs.json").path, null, home.path).root)
        assertEquals("explicit", JourneyHistory.readInputFile("docs/s.json", b, home.path, "explicit").root)
        assertEquals("H", JourneyHistory.readInputFile("~/h.json", null, home.path).title)
        assertNull(JourneyHistory.readInputFile("~/h.json", null, home.path).root)
        assertThrows(JourneyHistory.ImportException::class.java) { JourneyHistory.readInputFile("docs/s.json", null, home.path) }
        assertThrows(JourneyHistory.ImportException::class.java) { JourneyHistory.readInputFile("nope.json", b, home.path) }
        nested.resolve("bad.json").writeText("{nonsense")
        assertThrows(JourneyHistory.ImportException::class.java) { JourneyHistory.readInputFile("docs/bad.json", b, home.path) }
    }
}
