package me.prodoelmit.codejourney.model

import me.prodoelmit.codejourney.questions.QuestionFeed
import me.prodoelmit.codejourney.resolve.LinkOutcome
import me.prodoelmit.codejourney.ui.JourneyHtml

/** What is known about the blocks of one step; every list is in the order of the blocks. */
data class StepReport(
    val code: List<Code> = emptyList(),
    val diffs: List<List<Problem>> = emptyList(),
    val images: List<Target> = emptyList(),
    val fences: List<Target> = emptyList(),
) {
    data class Code(val firstLine: Int?, val lastLine: Int?, val problems: List<Problem>)

    /** An image or fence: what it names and what is wrong with it, if anything. */
    data class Target(val name: String, val problem: Problem?)
}

/**
 * What `show_journey` answers.
 *
 * @param outcomes parallel to [steps] and their links
 * @param reports parallel to [steps]; empty if there are no blocks
 */
fun journeyResult(
    steps: List<JourneyStep>,
    outcomes: List<List<LinkOutcome>>,
    reports: List<StepReport> = emptyList(),
    journeyId: String? = null,
    feed: String? = null,
): JourneyResult {
    val locations = mutableListOf<LinkLocation>()
    val problems = mutableListOf<LinkProblem>()
    val badReferences = mutableListOf<BadReference>()
    val code = mutableListOf<CodeLocation>()
    val blockProblems = mutableListOf<BlockProblem>()
    steps.forEachIndexed { stepIndex, step ->
        val number = stepIndex + 1
        val links = step.links.orEmpty()
        links.zip(outcomes[stepIndex]).forEachIndexed { linkIndex, (link, outcome) ->
            val status = outcome.status.wireName
            locations += LinkLocation(number, linkIndex + 1, link.file, status, outcome.line)
            if (outcome.status != LinkStatus.OK) {
                problems += LinkProblem(
                    step = number,
                    link = linkIndex + 1,
                    file = link.file,
                    anchor = link.anchor,
                    status = status,
                    line = outcome.line,
                    message = outcome.message.orEmpty(),
                )
            }
        }

        val diffs = step.diffs.orEmpty()
        JourneyHtml.deadReferences(step.text, links.size, diffs.size).forEach {
            val kind = it.substringBefore(':')
            val count = if (kind == "diff") diffs.size else links.size
            val valid = if (count == 0) "the step has no ${kind}s" else "use $kind:1 to $kind:$count"
            badReferences += BadReference(number, it, "No such $kind in this step; $valid")
        }

        val report = reports.getOrNull(stepIndex) ?: return@forEachIndexed
        fun add(kind: BlockKind, index: Int, target: String, problem: Problem) {
            blockProblems += BlockProblem(
                number, kind.wireName, index + 1, target, problem.status.wireName, problem.message,
            )
        }
        step.code.orEmpty().zip(report.code).forEachIndexed { index, (spec, shown) ->
            code += CodeLocation(
                number, index + 1, spec.file, codeStatus(shown.problems), shown.firstLine, shown.lastLine,
            )
            shown.problems.forEach { add(BlockKind.CODE, index, spec.file, it) }
        }
        diffs.zip(report.diffs).forEachIndexed { index, (spec, found) ->
            found.forEach { add(BlockKind.DIFF, index, spec.file, it) }
        }
        report.images.forEachIndexed { index, image ->
            image.problem?.let { add(BlockKind.IMAGE, index, image.name, it) }
        }
        report.fences.forEachIndexed { index, fence ->
            fence.problem?.let { add(BlockKind.FENCE, index, fence.name, it) }
        }
    }
    return JourneyResult(
        journey_id = journeyId,
        question_feed = feed,
        watch = QuestionFeed.watchInstruction(feed),
        total_links = locations.size,
        resolved = locations.size - problems.size,
        links = locations,
        problems = problems,
        bad_references = badReferences,
        code = code,
        block_problems = blockProblems,
    )
}

/** The gravest of the problems that say something about the excerpt as a whole. */
private fun codeStatus(problems: List<Problem>): String {
    val found = problems.mapTo(mutableSetOf()) { it.status }
    val status = listOf(
        BlockStatus.FILE_NOT_FOUND,
        BlockStatus.UNRESOLVED,
        BlockStatus.AMBIGUOUS,
        BlockStatus.FUZZY,
        BlockStatus.TRUNCATED,
    ).firstOrNull { it in found }
    return status?.wireName ?: LinkStatus.OK.wireName
}
