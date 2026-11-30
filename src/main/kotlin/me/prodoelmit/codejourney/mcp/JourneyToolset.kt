package me.prodoelmit.codejourney.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.openapi.components.service
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.model.JourneyEntry
import me.prodoelmit.codejourney.model.JourneyList
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep
import java.io.IOException
import java.time.Instant

class JourneyToolset : McpToolset {
    override fun isExperimental(): Boolean = false

    // Otherwise the tool is router-only by default: callable through `execute_tool`, absent from the tool list.
    override fun alwaysIncluded(): Boolean = true

    @McpTool
    @McpDescription(
        description = """
        |Shows the user a guided code walkthrough in the IDE's "Code Journey" tool window: a title and
        |ordered steps of markdown prose with clickable links into the code. Use it to explain how code
        |works or to trace a flow, instead of listing file paths in chat. Each call replaces the shown journey and
        |is kept in the project's history; to show an earlier one again, use list_journeys and reopen_journey
        |instead of sending it again.
        |A link is located by its `anchor`, a snippet copied verbatim from the file; `line` is only a hint.
        |A step can also show: `code`, excerpts the IDE reads and highlights itself (anchor, optional
        |end_anchor), so never paste file contents into the prose; `diffs`, opened in the IDE's diff viewer,
        |from before/after texts or git revisions, optionally with inline hunks; local images with
        |![alt](path); and ```lang fenced blocks.
        |The result gives the line every link resolved to and the lines every excerpt shows, and lists the
        |links that could not be located reliably, the inline citations that point at nothing and what is
        |wrong with any block.
        """,
    )
    suspend fun show_journey(
        @McpDescription(description = "Title of the walkthrough.")
        title: String,
        @McpDescription(description = "Steps in reading order, at least one.")
        steps: List<JourneyStep>,
        @McpDescription(description = "Directory that relative link paths start from. Default: the project directory.")
        root: String? = null,
    ): JourneyResult {
        if (title.isBlank()) mcpFail("title must not be blank")
        if (steps.isEmpty()) mcpFail("steps must not be empty")
        val project = currentCoroutineContext().project
        return project.service<JourneyService>().show(title, steps, root?.takeIf { it.isNotBlank() })
    }

    @McpTool
    @McpDescription(
        description = """
        |Lists the walkthroughs shown earlier in this project with show_journey, newest first. They are kept
        |across IDE restarts, at most 30. Pass an `id` to reopen_journey to show one again.
        """,
    )
    suspend fun list_journeys(): JourneyList {
        val history = currentCoroutineContext().project.service<JourneyService>().history
        return withContext(Dispatchers.IO) {
            try {
                val last = history.lastShownId()
                JourneyList(
                    history.snapshot().entries.map {
                        val shownAt = Instant.ofEpochMilli(it.shownAt).toString()
                        JourneyEntry(it.id, it.title, shownAt, it.steps, it.id == last)
                    },
                )
            } catch (e: IOException) {
                mcpFail("Cannot read the journey history: ${e.message}")
            }
        }
    }

    @McpTool
    @McpDescription(
        description = """
        |Shows an earlier walkthrough from the history again in the IDE's "Code Journey" tool window, without
        |resending it. Everything is located anew in the current code; the result is that of show_journey,
        |so check it for links that no longer resolve.
        """,
    )
    suspend fun reopen_journey(
        @McpDescription(description = "Id of the journey, from list_journeys.")
        id: String,
    ): JourneyResult {
        val project = currentCoroutineContext().project
        return project.service<JourneyService>().reopen(id)
            ?: mcpFail("No journey with id $id in the history; see list_journeys")
    }
}
