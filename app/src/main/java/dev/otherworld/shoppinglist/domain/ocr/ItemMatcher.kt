package dev.otherworld.shoppinglist.domain.ocr

import dev.otherworld.shoppinglist.domain.text.SmartInput
import dev.otherworld.shoppinglist.domain.text.fold
import java.text.Normalizer
import kotlin.math.ln
import kotlin.math.max

/**
 * What the reading model made of a piece of writing, kept to the letters item names use: how
 * likely each is at each step along it ([letters], as logs, 0 is "nothing here"), how likely the
 * best of all was ([best]), and the step each character of the text was read at ([charSteps]).
 */
class Evidence(val letters: List<FloatArray>, val best: FloatArray, val charSteps: IntArray)

/**
 * Finds the known item names that fit a line's handwriting nearly as well as what was read. The
 * names are tried against the writing itself, not the text, so a name whose letters the model
 * nearly chose comes ahead of one that only happens to be spelt alike.
 *
 * [own] are the user's names and come first when it's close; [common] are the keyword pack's.
 */
class ItemMatcher(
    own: Collection<String>,
    common: Collection<String>,
    private val characters: List<String>,
    private val smartInput: SmartInput,
) {
    private class Name(val text: String, val own: Boolean, val codes: IntArray)

    private val known: Set<String>
    private val names: List<Name>
    private val words: List<Name>
    private val knownWords: Set<String>
    private val letterCount: Int

    /** For each of the model's classes the letter it counts as, or 0: "É", "é" and "E" are all "e". */
    private val letterOf: IntArray

    init {
        val readable = characters.map(::letterKey)
        val available = readable.toSet()
        val spellings = LinkedHashMap<String, Pair<String, Boolean>>()
        for ((list, isOwn) in listOf(own to true, common to false)) {
            for (name in list.map(String::trim)) {
                for (form in setOf(name, smartInput.pluralizeName(name))) spellings.putIfAbsent(key(form), form to isOwn)
            }
        }
        known = spellings.keys.toSet()
        val usable = spellings.filterKeys { name -> name.length in 3..MAX_NAME && name.all { it.toString() in available } }
        val codes = HashMap<String, Int>()
        for (name in usable.keys) for (c in name) codes.getOrPut(c.toString()) { codes.size + 1 }
        letterCount = codes.size
        letterOf = IntArray(characters.size + 1).also { for (i in readable.indices) it[i + 1] = codes[readable[i]] ?: 0 }

        fun name(key: String, text: String, isOwn: Boolean) =
            Name(text, isOwn, IntArray(key.length) { codes.getValue(key[it].toString()) })
        names = usable.map { (key, spelling) -> name(key, spelling.first, spelling.second) }
        val single = LinkedHashMap<String, Name>()
        for ((_, spelling) in usable) for (word in spelling.first.split(' ')) {
            val key = key(word)
            if (key.length >= 3) single.getOrPut(key) { name(key, word, spelling.second) }
        }
        knownWords = single.keys
        words = single.values.toList()
    }

    /** Keeps what's needed of the model's output for one piece of writing. */
    fun evidence(scores: FloatArray, steps: Int, charSteps: IntArray): Evidence {
        val classes = characters.size + 1
        val best = FloatArray(steps)
        val letters = List(steps) { step ->
            val row = FloatArray(letterCount + 1)
            val start = step * classes
            var top = 0f
            for (i in 0 until classes) {
                val score = scores[start + i]
                top = max(top, score)
                if (i == 0) row[0] = score else if (letterOf[i] != 0) row[letterOf[i]] += score
            }
            for (i in row.indices) {
                top = max(top, row[i])
                row[i] = ln(row[i] + FLOOR)
            }
            best[step] = ln(top + FLOOR)
            row
        }
        return Evidence(letters, best, charSteps)
    }

    /**
     * Other ways to read the line made up of [pieces], best first and complete with any amount;
     * none when it's already a known name, or nothing known fits.
     */
    fun suggest(pieces: List<Reading>): List<String> {
        val line = join(pieces) ?: return emptyList()
        val name = smartInput.parseIngredient(tidyLine(line.text)).name
        val start = line.text.lastIndexOf(name, ignoreCase = true)
        val key = key(name)
        if (key.length < 3 || start < 0 || key in known) return emptyList()
        val spans = WORD.findAll(line.text.substring(start, start + name.length))
            .map { start + it.range.first..start + it.range.last }.toList()
        if (spans.all { key(line.text.substring(it)) in knownWords }) return emptyList()

        val written = line.text.substring(start, start + name.length)
        val whole = line.steps(start, start + name.length)
        val found = names.mapNotNull { fit(it, line, whole, key.length, CUTOFF) }.toMutableList()
        // "Organk apples" has no name of its own to find, but one of its words does.
        if (spans.size > 1) {
            var changed = false
            var cost = 0f
            val mended = StringBuilder(written)
            for (span in spans.reversed()) {
                val word = line.text.substring(span)
                val wordKey = key(word)
                if (wordKey.length < 3 || wordKey in knownWords) continue
                val steps = line.steps(span.first, span.last + 1)
                val match = words.mapNotNull { fit(it, line, steps, wordKey.length, WORD_CUTOFF) }.minByOrNull { it.second } ?: continue
                mended.replace(span.first - start, span.last + 1 - start, sameCase(match.first, word))
                cost = max(cost, match.second)
                changed = true
            }
            if (changed) found += mended.toString() to cost
        }
        val before = line.text.substring(0, start)
        val after = line.text.substring(start + name.length)
        return found.sortedBy { it.second }
            // One of "carrot" and "carrots" is enough.
            .distinctBy { smartInput.normalizeName(it.first) }
            .take(MAX_SUGGESTIONS)
            .map { tidyLine(before + sameCase(it.first, written) + after) }
            .filter { it != tidyLine(line.text) }
    }

    /** [name] and how much worse it fits than what was read, for each letter; null when it doesn't fit. */
    private fun fit(name: Name, line: Line, steps: IntRange, readLength: Int, cutoff: Float): Pair<String, Float>? {
        val length = max(name.codes.size, readLength)
        val allowed = (if (name.own) cutoff + OWN_HEAD_START else cutoff) * length
        var best = 0f
        for (step in steps) best += line.best[step]
        val worse = best - score(name.codes, line.letters, steps)
        if (worse.isNaN() || worse >= allowed) return null
        return name.text to worse / length - if (name.own) OWN_HEAD_START else 0f
    }

    /** The likeliest way to spread [codes] over [steps], with a gap needed only between two the same. */
    private fun score(codes: IntArray, letters: List<FloatArray>, steps: IntRange): Float {
        val size = codes.size * 2 + 1
        val scores = FloatArray(size) { Float.NEGATIVE_INFINITY }
        scores[0] = letters[steps.first][0]
        scores[1] = letters[steps.first][codes[0]]
        for (step in steps.first + 1..steps.last) {
            val row = letters[step]
            // Backwards, so each still sees the step before's.
            for (i in size - 1 downTo 0) {
                var from = scores[i]
                if (i >= 1) from = max(from, scores[i - 1])
                if (i >= 3 && i % 2 == 1 && codes[i / 2] != codes[i / 2 - 1]) from = max(from, scores[i - 2])
                scores[i] = from + if (i % 2 == 0) row[0] else row[codes[i / 2]]
            }
        }
        return max(scores[size - 1], scores[size - 2])
    }

    private class Line(val text: String, val letters: List<FloatArray>, val best: FloatArray, val charSteps: IntArray) {
        /** The steps characters [from] until [to] were written over, up to half way to their neighbours. */
        fun steps(from: Int, to: Int): IntRange {
            val first = if (from == 0) 0 else (charSteps[from - 1] + charSteps[from]) / 2 + 1
            val last = if (to == text.length) best.lastIndex else (charSteps[to - 1] + charSteps[to]) / 2
            return minOf(first, charSteps[from])..max(last, charSteps[to - 1])
        }
    }

    /** The pieces of a line as one, with a step for the space between each. */
    private fun join(pieces: List<Reading>): Line? {
        val text = StringBuilder()
        val letters = mutableListOf<FloatArray>()
        val best = mutableListOf<Float>()
        val steps = mutableListOf<Int>()
        for (piece in pieces) {
            val evidence = piece.evidence ?: return null
            if (text.isNotEmpty()) {
                text.append(' ')
                steps += letters.size
                // The model's last character is the space. No name with one: it's a gap like any other.
                letters += FloatArray(letterCount + 1) { ln(FLOOR) }.also { it[letterOf.last()] = 0f }
                best += 0f
            }
            evidence.charSteps.mapTo(steps) { it + letters.size }
            text.append(piece.text)
            letters += evidence.letters
            evidence.best.forEach { best += it }
        }
        if (text.isEmpty()) return null
        return Line(text.toString(), letters, best.toFloatArray(), steps.toIntArray())
    }

    private companion object {
        // Set by trying a list of about 1,000 names on 900 real handwritten words: of those misread,
        // the right one was among the three suggested for 4 in 5, and for words not on the list
        // something was wrongly suggested for 1 in 12.
        const val FLOOR = 1e-4f
        const val CUTOFF = 2f
        // Stricter, as the rest of the line doesn't bear a single word out.
        const val WORD_CUTOFF = 1.3f
        const val OWN_HEAD_START = 0.2f
        const val MAX_SUGGESTIONS = 3
        const val MAX_NAME = 40
        val WORD = Regex("\\S+")

        fun key(text: String): String = Normalizer.normalize(fold(text), Normalizer.Form.NFC).trim().replace(Regex("\\s+"), " ")

        /** As [key], for one of the model's characters: the space is one of them. */
        fun letterKey(character: String): String = Normalizer.normalize(fold(character), Normalizer.Form.NFC)

        fun sameCase(name: String, written: String): String =
            if (written.firstOrNull()?.isUpperCase() == true) name.replaceFirstChar(Char::titlecase) else name
    }
}
