package me.prodoelmit.codejourney

import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.vfs.VirtualFile
import me.prodoelmit.codejourney.diff.LineChange
import me.prodoelmit.codejourney.image.ImageStore
import me.prodoelmit.codejourney.model.JourneyCode
import me.prodoelmit.codejourney.model.JourneyDiff
import me.prodoelmit.codejourney.model.JourneyLink
import me.prodoelmit.codejourney.model.JourneyStep
import me.prodoelmit.codejourney.model.Problem
import me.prodoelmit.codejourney.questions.Question
import me.prodoelmit.codejourney.resolve.LinkOutcome
import me.prodoelmit.codejourney.ui.Fence
import me.prodoelmit.codejourney.ui.ImageRef
import me.prodoelmit.codejourney.ui.StyledLine

/** A link of the shown journey together with what is currently known about its target. */
class ResolvedLink(
    val link: JourneyLink,
    /** Replaced when the link has to be located again; written on the EDT only. */
    @Volatile var outcome: LinkOutcome,
    /** Follows the matched text through later edits. */
    @Volatile var marker: RangeMarker?,
)

/**
 * A code excerpt as it was when the journey was shown.
 *
 * @param target where the header of the excerpt leads
 * @param text the whole file; empty if there is nothing to show
 * @param firstLine 1-based, null if there is nothing to show
 */
class ShownCode(
    val spec: JourneyCode,
    val target: ResolvedLink,
    val file: VirtualFile?,
    val text: CharSequence,
    val firstLine: Int?,
    val lastLine: Int?,
    val problems: List<Problem>,
)

/**
 * The two sides of a diff as they were when the journey was shown.
 *
 * @param before null, as is [after], if the diff cannot be opened
 * @param changes null unless the hunks are shown inline
 * @param line 0-based line of [after] the viewer scrolls to
 */
class ShownDiff(
    val spec: JourneyDiff,
    val before: String?,
    val after: String?,
    val beforeTitle: String,
    val afterTitle: String,
    val changes: List<LineChange>?,
    val line: Int?,
    val problems: List<Problem>,
) {
    val fileName: String get() = spec.file.replace('\\', '/').substringAfterLast('/')
}

/** @param url what the pane knows the loaded image by */
class ShownImage(
    val ref: ImageRef,
    val url: String,
    val loaded: ImageStore.Loaded,
)

class ShownStep(
    val code: List<ShownCode>,
    val diffs: List<ShownDiff>,
    val images: List<ShownImage>,
    val fences: List<Fence>,
)

/** The highlighted lines of a step's blocks; depends on the colour scheme. */
class StepStyle(
    val code: List<List<StyledLine>>,
    val diffs: List<DiffStyle>,
    val fences: List<List<StyledLine>>,
    /** What highlighting the fences found wrong, parallel to [fences]. */
    val fenceProblems: List<Problem?>,
) {
    /** @param hunks null unless the diff is shown inline */
    class DiffStyle(val hunks: List<StyledLine>?, val problems: List<Problem>)
}

/** The answer under a question, located in the code like a step. */
class ShownAnswer(
    val step: JourneyStep,
    val links: List<ResolvedLink>,
    val blocks: ShownStep,
    @Volatile var style: StepStyle,
)

/**
 * @param target where the selected code is; null for a selection that is not of code
 * @param replyTitle title of the journey answering the question; null if there is none in the history
 */
class ShownQuestion(
    val question: Question,
    val target: ResolvedLink?,
    val answer: ShownAnswer?,
    val replyTitle: String?,
) {
    fun markers(): List<RangeMarker> {
        val targets = listOfNotNull(target) +
            answer?.let { it.links + it.blocks.code.map(ShownCode::target) }.orEmpty()
        return targets.mapNotNull { it.marker }
    }
}

/** The journey that asked the question this journey answers. */
data class ParentJourney(val id: String, val title: String)

/**
 * The shown journey. Its steps and the answers under its questions are its *units*, numbered through:
 * first the [steps], then one per entry of [questions].
 *
 * @param id of the history entry this was shown from; null if it could not be saved
 */
class Journey(
    val id: String?,
    val title: String,
    val steps: List<JourneyStep>,
    val root: String?,
    /** Parallel to [steps] and their links. */
    val links: List<List<ResolvedLink>>,
    /** Parallel to [steps]. */
    val blocks: List<ShownStep>,
    /** Parallel to [steps]; replaced on the EDT when the colour scheme changes. */
    @Volatile var styles: List<StepStyle>,
    val parent: ParentJourney? = null,
) {
    /** In the order asked; written on the EDT only once the journey is shown. */
    @Volatile
    var questions: List<ShownQuestion> = emptyList()

    private val stepImages by lazy { images(blocks) }

    fun image(url: String) = stepImages[url] ?: images(questions.mapNotNull { it.answer?.blocks })[url]

    private fun images(shown: List<ShownStep>) =
        shown.flatMap { it.images }.mapNotNull { image -> image.loaded.image?.let { image.url to it } }.toMap()

    private fun answer(unit: Int) = questions.getOrNull(unit - steps.size)?.answer

    fun shownLinks(unit: Int): List<ResolvedLink>? = links.getOrNull(unit) ?: answer(unit)?.links

    fun shownBlocks(unit: Int): ShownStep? = blocks.getOrNull(unit) ?: answer(unit)?.blocks

    fun markers(): List<RangeMarker> =
        (links.flatten() + blocks.flatMap { step -> step.code.map { it.target } }).mapNotNull { it.marker } +
            questions.flatMap { it.markers() }
}
