package me.prodoelmit.codejourney.diff

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.diff.comparison.DiffTooBigException
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pair
import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.Problem

/**
 * Everything that calls the IDE's diff module. A missing or inaccessible class of it is reported
 * instead of breaking the rest of the journey.
 */
object DiffOpener {
    sealed interface Comparison {
        data class Changes(val changes: List<LineChange>) : Comparison

        data class Failed(val problem: Problem) : Comparison
    }

    /** @param before with `\n` line separators, as is [after] */
    fun compare(before: String, after: String): Comparison = try {
        val fragments = ComparisonManager.getInstance()
            .compareLines(before, after, ComparisonPolicy.DEFAULT, EmptyProgressIndicator())
        Comparison.Changes(fragments.map { LineChange(it.startLine1, it.endLine1, it.startLine2, it.endLine2) })
    } catch (_: DiffTooBigException) {
        Comparison.Failed(Problem(BlockStatus.TOO_BIG, "The texts differ too much to be compared"))
    } catch (e: LinkageError) {
        Comparison.Failed(unavailable(e))
    }

    /**
     * Opens the IDE's diff viewer. EDT only.
     *
     * @param line 0-based line of the new text to scroll to
     * @return what went wrong, if the viewer could not be opened
     */
    fun show(
        project: Project,
        title: String,
        fileType: FileType,
        before: String,
        after: String,
        beforeTitle: String,
        afterTitle: String,
        line: Int?,
    ): Problem? = try {
        val contents = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            title,
            contents.create(project, before, fileType),
            contents.create(project, after, fileType),
            beforeTitle,
            afterTitle,
        )
        if (line != null) request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, Pair.create(Side.RIGHT, line))
        DiffManager.getInstance().showDiff(project, request)
        null
    } catch (e: LinkageError) {
        unavailable(e)
    }

    private fun unavailable(e: LinkageError) =
        Problem(BlockStatus.UNAVAILABLE, "The IDE's diff viewer cannot be used: ${e.javaClass.simpleName}")
}
