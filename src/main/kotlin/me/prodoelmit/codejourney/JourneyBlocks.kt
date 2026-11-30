package me.prodoelmit.codejourney

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.prodoelmit.codejourney.diff.DiffHunks
import me.prodoelmit.codejourney.diff.DiffOpener
import me.prodoelmit.codejourney.diff.GitContent
import me.prodoelmit.codejourney.diff.LineChange
import me.prodoelmit.codejourney.highlight.CodeHighlighter
import me.prodoelmit.codejourney.image.ImageStore
import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.LinkStatus
import me.prodoelmit.codejourney.model.Problem
import me.prodoelmit.codejourney.resolve.AnchorMatch
import me.prodoelmit.codejourney.resolve.AnchorResolver
import me.prodoelmit.codejourney.resolve.CodeRange
import me.prodoelmit.codejourney.resolve.LinkOutcome
import me.prodoelmit.codejourney.ui.JourneyHtml
import me.prodoelmit.codejourney.ui.StyledCode
import me.prodoelmit.codejourney.ui.StyledLine
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

/** Reads everything the blocks of a journey show, and highlights it. */
internal class JourneyBlocks(private val project: Project, private val files: JourneyFiles) {
    private val highlighter = CodeHighlighter(project)

    suspend fun load(steps: List<JourneyStep>, root: String?): List<ShownStep> {
        // Distinct per journey, so that the pane never takes an image for an earlier one.
        val journey = SEQUENCE.incrementAndGet()
        return steps.mapIndexed { stepIndex, step ->
            ShownStep(
                code = step.code.orEmpty().map { code(it, root) },
                diffs = step.diffs.orEmpty().map { diff(it, root) },
                images = JourneyHtml.images(step.text).mapIndexed { index, ref ->
                    val loaded = withContext(Dispatchers.IO) { ImageStore.load(ref.source, files.base(root)) }
                    ShownImage(ref, "$IMAGE_URL$journey/$stepIndex/$index.png", loaded)
                },
                fences = JourneyHtml.fences(step.text),
            )
        }
    }

    suspend fun style(steps: List<ShownStep>): List<StepStyle> = steps.map { step ->
        readAction {
            val fences = step.fences.map { highlighter.fence(it.language, it.code) }
            StepStyle(
                code = step.code.map(::style),
                diffs = step.diffs.map(::style),
                fences = fences.map { it.lines },
                fenceProblems = fences.map { it.problem },
            )
        }
    }

    private fun style(code: ShownCode): List<StyledLine> {
        val first = code.firstLine ?: return emptyList()
        val last = code.lastLine ?: return emptyList()
        val file = code.file ?: return emptyList()
        val starts = CodeRange.lineStarts(code.text)
        val start = starts[first - 1]
        val end = CodeRange.lineEnd(code.text, starts, last)
        val lines = if (file.isValid) {
            highlighter.excerpt(file, code.text, start, end)
        } else {
            StyledCode.plain(code.text.substring(start, end))
        }
        return lines.map { StyledCode.cut(it, CodeRange.MAX_LINE_LENGTH) }
    }

    private fun style(diff: ShownDiff): StepStyle.DiffStyle {
        val before = diff.before
        val after = diff.after
        val changes = diff.changes
        if (before == null || after == null || changes == null) {
            val hunks = emptyList<StyledLine>().takeIf { diff.spec.inline == true }
            return StepStyle.DiffStyle(hunks, diff.problems)
        }
        val built = DiffHunks.build(
            highlighter.detached(diff.fileName, before),
            highlighter.detached(diff.fileName, after),
            changes,
            highlighter.diffPalette(),
        )
        val lines = built.lines.map { StyledCode.cut(it, CodeRange.MAX_LINE_LENGTH) }
        val cut = Problem(BlockStatus.TRUNCATED, "Only the first ${DiffHunks.MAX_LINES} lines are shown inline")
        return StepStyle.DiffStyle(lines, if (built.truncated) diff.problems + cut else diff.problems)
    }

    private suspend fun code(spec: JourneyCode, root: String?): ShownCode {
        val link = JourneyLink(spec.file, spec.anchor, spec.line, spec.label)
        fun nothing(outcome: LinkOutcome, status: BlockStatus) = ShownCode(
            spec, ResolvedLink(link, outcome, null), null, "", null, null,
            listOf(Problem(status, outcome.message.orEmpty())),
        )

        val file = files.locate(spec.file, root)
            ?: return nothing(LinkOutcome.FILE_NOT_FOUND, BlockStatus.FILE_NOT_FOUND)
        val searched = files.inDocument(file, { it.match }) { text ->
            CodeRange.resolve(text, spec) { ensureActive() }.let { CodeSearch(it, it.anchorMatch) }
        }
        return when (searched) {
            is JourneyFiles.Searched.Failed ->
                nothing(LinkOutcome.unsearched(searched.reason), BlockStatus.UNRESOLVED)

            is JourneyFiles.Searched.Done -> {
                val range = searched.value.range
                ShownCode(
                    spec,
                    ResolvedLink(link, range.outcome, searched.marker),
                    file,
                    if (range.firstLine == null) "" else searched.text,
                    range.firstLine,
                    range.lastLine,
                    range.problems,
                )
            }
        }
    }

    private class CodeSearch(
        val range: CodeRange.Result,
        val match: AnchorMatch?,
    )

    private class Side(val text: String?, val problem: Problem?) {
        constructor(problem: Problem) : this(null, problem)
    }

    private suspend fun diff(spec: JourneyDiff, root: String?): ShownDiff {
        val base = spec.base_ref?.takeIf { it.isNotBlank() }
        val head = spec.head_ref?.takeIf { it.isNotBlank() }
        val texts = spec.before_text != null || spec.after_text != null
        val beforeTitle = base ?: "before"
        val afterTitle = head ?: if (texts) "after" else "working tree"
        fun failed(problem: Problem) =
            ShownDiff(spec, null, null, beforeTitle, afterTitle, null, null, listOf(problem))
        fun invalid(message: String) = failed(Problem(BlockStatus.INVALID, message))

        val refs = base != null || head != null
        val sides = when {
            texts == refs -> return invalid("Give either before_text and after_text, or base_ref")
            texts -> {
                val before = spec.before_text
                val after = spec.after_text
                if (before == null || after == null) return invalid("before_text and after_text go together")
                Side(before, null) to Side(after, null)
            }

            else -> {
                if (base == null) return invalid("head_ref needs base_ref")
                val path = files.path(spec.file, root)
                    ?: return failed(Problem(BlockStatus.FILE_NOT_FOUND, "Not a usable file path"))
                val before = atRevision(path, base)
                before.problem?.let { return failed(it) }
                before to if (head == null) workingTree(spec.file, root) else atRevision(path, head)
            }
        }
        sides.second.problem?.let { return failed(it) }
        val before = StringUtil.convertLineSeparators(sides.first.text.orEmpty()).removePrefix("﻿")
        val after = StringUtil.convertLineSeparators(sides.second.text.orEmpty()).removePrefix("﻿")
        for (text in listOf(before, after)) {
            if (text.toByteArray().size > GitContent.MAX_BYTES) {
                return failed(Problem(BlockStatus.TOO_BIG, "A side of the diff is larger than 1 MB"))
            }
            if ('\u0000' in text) return failed(Problem(BlockStatus.BINARY, "Binary content cannot be compared"))
        }

        val problems = mutableListOf<Problem>()
        if (before == after) problems += Problem(BlockStatus.EMPTY_DIFF, "Both sides are the same")
        var changes: List<LineChange>? = null
        if (spec.inline == true) {
            when (val compared = withContext(Dispatchers.Default) { DiffOpener.compare(before, after) }) {
                is DiffOpener.Comparison.Changes -> changes = compared.changes
                is DiffOpener.Comparison.Failed -> problems += compared.problem
            }
        }
        var line = spec.line?.let { (it - 1).coerceAtLeast(0) }
        val anchor = spec.anchor?.takeIf { it.isNotBlank() }
        if (anchor != null) {
            val search = withContext(Dispatchers.Default) {
                AnchorResolver.search(after, anchor, spec.line) { ensureActive() }
            }
            val outcome = LinkOutcome.of(search, anchor, spec.line, CodeRange.lineStarts(after).size)
            search.match?.let { line = it.line - 1 }
            val status = when (outcome.status) {
                LinkStatus.AMBIGUOUS -> BlockStatus.AMBIGUOUS
                LinkStatus.FUZZY -> BlockStatus.FUZZY
                LinkStatus.UNRESOLVED -> BlockStatus.UNRESOLVED
                else -> null
            }
            if (status != null) problems += Problem(status, "New side: ${outcome.message.orEmpty()}")
        }
        return ShownDiff(spec, before, after, beforeTitle, afterTitle, changes, line, problems)
    }

    private suspend fun atRevision(path: Path, ref: String): Side =
        when (val read = withContext(Dispatchers.IO) { GitContent.read(path, ref) }) {
            is GitContent.Result.Text -> Side(read.text, null)
            is GitContent.Result.Failed -> Side(read.problem)
        }

    private suspend fun workingTree(path: String, root: String?): Side {
        val file = files.locate(path, root)
            ?: return Side(Problem(BlockStatus.FILE_NOT_FOUND, "No such file in the working tree"))
        return readAction {
            if (file.length > GitContent.MAX_BYTES) {
                Side(Problem(BlockStatus.TOO_BIG, "The file is larger than 1 MB"))
            } else {
                val document = FileDocumentManager.getInstance().getDocument(file)
                if (document == null) Side(Problem(BlockStatus.BINARY, "Not a text file"))
                else Side(document.text, null)
            }
        }
    }

    private companion object {
        /** The reserved domain never resolves, should anything try to fetch it. */
        const val IMAGE_URL = "http://code-journey.invalid/"
        val SEQUENCE = AtomicLong()
    }
}
