package me.prodoelmit.codejourney.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.readLines

class QuestionSubscriptionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { folder.root.toPath().resolve("subscriptions") }
    private val subscriptions by lazy { QuestionSubscriptions(directory) }

    private fun project(name: String) = folder.newFolder(name).toPath().toRealPath().toString()

    @Test
    fun withoutASubscriptionEveryProjectCounts() {
        assertNull(subscriptions.projectsOf("session-a"))
        assertTrue(subscriptions.accepts("session-a", "/anywhere"))
        assertTrue(subscriptions.accepts("session-a", null))
    }

    @Test
    fun onlyTheExactProjectsCountAndSettingReplaces() {
        val muse = project("MuseScore")
        val worktree = project("MuseScore-s2")
        val sub = Files.createDirectory(java.nio.file.Path.of(muse, "sub")).toString()
        subscriptions.set("session-a", listOf(muse))

        assertTrue(subscriptions.accepts("session-a", muse))
        // Neither another checkout of the same repository nor a path below the project counts.
        assertFalse(subscriptions.accepts("session-a", worktree))
        assertFalse(subscriptions.accepts("session-a", sub))
        assertFalse(subscriptions.accepts("session-a", null))
        // Other sessions are not bound by it.
        assertTrue(subscriptions.accepts("session-b", worktree))

        subscriptions.set("session-a", listOf(worktree))
        assertFalse(subscriptions.accepts("session-a", muse))
        assertTrue(subscriptions.accepts("session-a", worktree))
    }

    @Test
    fun anEmptyListUnsubscribes() {
        val muse = project("MuseScore")
        subscriptions.set("session-a", listOf(muse))
        assertEquals(listOf(muse), subscriptions.projectsOf("session-a"))

        assertEquals(emptyList<String>(), subscriptions.set("session-a", emptyList()))

        assertNull(subscriptions.projectsOf("session-a"))
        assertFalse(directory.resolve("session-a.json").exists())
        assertFalse(directory.resolve("session-a.patterns").exists())
        assertTrue(subscriptions.accepts("session-a", "/anywhere"))
    }

    @Test
    fun pathsAreNormalisedBeforeTheyAreComparedAndStored() {
        val muse = project("MuseScore")
        val link = folder.root.toPath().resolve("link")
        Files.createSymbolicLink(link, java.nio.file.Path.of(muse))

        val stored = subscriptions.set("session-a", listOf("$muse/", "$muse/../MuseScore", link.toString()))

        assertEquals(listOf(muse), stored)
        assertTrue(subscriptions.accepts("session-a", link.toString()))
    }

    @Test
    fun theMonitorGetsOneFeedLinePatternPerProject() {
        val muse = project("MuseScore")
        val other = project("other")
        subscriptions.set("session-a", listOf(muse, other))

        assertEquals(
            listOf(QuestionSubscriptions.pattern(muse), QuestionSubscriptions.pattern(other)),
            directory.resolve("session-a.patterns").readLines(),
        )
        assertEquals("\"project\":\"$muse\"", QuestionSubscriptions.pattern(muse))
        // The pattern is how the project is spelt in a feed line.
        val line = QuestionFeed.line(
            Question("q-1", null, 0, QuestionSelection(SelectionKind.EDITOR, "x"), "?", 0), muse,
        )
        assertTrue(line.contains(QuestionSubscriptions.pattern(muse)))
    }

    @Test
    fun anOwnerCannotLeadOutOfTheDirectory() {
        assertThrows(QuestionException::class.java) { subscriptions.set("../x", listOf("/p")) }
        assertThrows(QuestionException::class.java) { subscriptions.set("a/b", listOf("/p")) }
        assertThrows(QuestionException::class.java) { subscriptions.set("..", listOf("/p")) }
        assertThrows(QuestionException::class.java) { subscriptions.projectsOf("") }
    }
}
