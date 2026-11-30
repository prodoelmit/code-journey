package me.prodoelmit.codejourney.model

import com.intellij.mcpserver.annotations.McpDescription
import kotlinx.serialization.Serializable

@Serializable
data class JourneyStep(
    @property:McpDescription(description = "Markdown prose of this step. Cite one of the step's links inline as [text](link:N), N being its 1-based position in `links`.")
    val text: String,
    @property:McpDescription(description = "Optional short heading of the step. Default: none.")
    val title: String? = null,
    @property:McpDescription(description = "Code locations this step talks about, listed under the prose. Default: empty.")
    // Nullable because the IDE's schema generator marks a non-null list as required despite its default.
    val links: List<JourneyLink>? = null,
)

@Serializable
data class JourneyLink(
    @property:McpDescription(description = "File path, absolute or relative to `root` (default root: the project directory).")
    val file: String,
    @property:McpDescription(description = "Snippet copied verbatim from the file, ideally one distinctive line (max 500 chars). It is what locates the link.")
    val anchor: String,
    @property:McpDescription(description = "Optional 1-based line number hint, used to choose between several matches of the anchor. Default: none.")
    val line: Int? = null,
    @property:McpDescription(description = "Optional text of the link. Default: file name and line.")
    val label: String? = null,
)

/** Result of `show_journey`. No defaults on purpose: the MCP serializer would omit defaulted fields. */
@Serializable
data class JourneyResult(
    val total_links: Int,
    @property:McpDescription(description = "Links found unambiguously, exactly or up to whitespace.")
    val resolved: Int,
    @property:McpDescription(description = "Every other link; fix its anchor or line hint and call the tool again if it matters.")
    val problems: List<LinkProblem>,
)

@Serializable
data class LinkProblem(
    @property:McpDescription(description = "1-based step number.")
    val step: Int,
    @property:McpDescription(description = "1-based link number within the step.")
    val link: Int,
    val file: String,
    val anchor: String,
    @property:McpDescription(description = "ambiguous, fuzzy, unresolved or file_not_found.")
    val status: String,
    @property:McpDescription(description = "1-based line the link opens at, if known.")
    val line: Int?,
    val message: String,
)

enum class LinkStatus(val wireName: String) {
    OK("ok"),
    AMBIGUOUS("ambiguous"),
    FUZZY("fuzzy"),
    UNRESOLVED("unresolved"),
    FILE_NOT_FOUND("file_not_found"),
}
