package me.prodoelmit.codejourney.model

import me.prodoelmit.codejourney.resolve.LinkOutcome
import me.prodoelmit.codejourney.ui.JourneyHtml

/**
 * What `show_journey` answers.
 *
 * @param outcomes parallel to [steps] and their links
 */
fun journeyResult(steps: List<JourneyStep>, outcomes: List<List<LinkOutcome>>): JourneyResult {
    val locations = mutableListOf<LinkLocation>()
    val problems = mutableListOf<LinkProblem>()
    val badReferences = mutableListOf<BadReference>()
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
        JourneyHtml.deadReferences(step.text, links.size).forEach {
            val valid = if (links.isEmpty()) "the step has no links" else "use link:1 to link:${links.size}"
            badReferences += BadReference(number, it, "No such link in this step; $valid")
        }
    }
    return JourneyResult(
        total_links = locations.size,
        resolved = locations.size - problems.size,
        links = locations,
        problems = problems,
        bad_references = badReferences,
    )
}
