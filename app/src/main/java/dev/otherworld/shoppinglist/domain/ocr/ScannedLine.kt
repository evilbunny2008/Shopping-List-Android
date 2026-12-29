package dev.otherworld.shoppinglist.domain.ocr

/** A line read off a photo, and the known items it might say instead, best first. */
data class ScannedLine(val text: String, val suggestions: List<String> = emptyList()) {
    /** Everything the line can be set to, as it was read first. */
    val choices: List<String> get() = listOf(text) + suggestions
}

/** A [line] with suggestions, and [index], the line of the edited text that it's on. */
data class OpenChoice(val line: ScannedLine, val index: Int, val chosen: String)

/**
 * The lines of [text] there's still a choice to make for. One the user has typed over or taken
 * out is theirs now, and has none.
 */
fun openChoices(text: String, scanned: List<ScannedLine>): List<OpenChoice> {
    val lines = text.split('\n').map(String::trim)
    val taken = mutableSetOf<Int>()
    return scanned.filter { it.suggestions.isNotEmpty() }.mapNotNull { line ->
        val index = lines.indices.firstOrNull { it !in taken && lines[it] in line.choices } ?: return@mapNotNull null
        taken += index
        OpenChoice(line, index, lines[index])
    }.sortedBy { it.index }
}

/** [text] with [choice]'s line changed to [pick]. */
fun choose(text: String, choice: OpenChoice, pick: String): String =
    text.split('\n').mapIndexed { i, line -> if (i == choice.index) pick else line }.joinToString("\n")
