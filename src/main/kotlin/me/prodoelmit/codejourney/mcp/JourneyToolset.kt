package me.prodoelmit.codejourney.mcp

import com.intellij.mcpserver.McpToolset
import com.intellij.mcpserver.annotations.McpDescription
import com.intellij.mcpserver.annotations.McpTool
import com.intellij.mcpserver.mcpFail
import com.intellij.mcpserver.project
import com.intellij.openapi.components.service
import kotlinx.coroutines.currentCoroutineContext
import me.prodoelmit.codejourney.JourneyService
import me.prodoelmit.codejourney.model.JourneyResult
import me.prodoelmit.codejourney.model.JourneyStep

class JourneyToolset : McpToolset {
    override fun isExperimental(): Boolean = false

    // Otherwise the tool is router-only by default: callable through `execute_tool`, absent from the tool list.
    override fun alwaysIncluded(): Boolean = true

    @McpTool
    @McpDescription(
        description = """
        |Shows the user a guided code walkthrough in the IDE's "Code Journey" tool window: a title and
        |ordered steps of markdown prose with clickable links into the code. Use it to explain how code
        |works or to trace a flow, instead of listing file paths in chat. Each call replaces the previous journey.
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
}
