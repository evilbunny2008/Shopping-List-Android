package dev.otherworld.shoppinglist.domain.scan

import dev.otherworld.shoppinglist.domain.text.SmartInput
import kotlinx.serialization.Serializable

/** A name that was [read] off a photo and what the user changed it to, both without the amount. */
@Serializable
data class Correction(val read: String, val meant: String)

private const val MAX_CORRECTIONS = 200

private val BRACKETED = Regex("\\s*\\[[^\\]]*]")

/** An item name less anything in square brackets, which is a note ("Lasagna [On the menu]"). */
internal fun withoutNote(name: String): String = name.replace(BRACKETED, "").trim().ifEmpty { name.trim() }

/** The notes [withoutNote] takes off, if it takes any. */
internal fun noteOf(name: String): String? =
    BRACKETED.findAll(name).joinToString(" ") { it.value.trim() }.takeIf { it.isNotEmpty() && withoutNote(name) != name.trim() }

/** How [name] is compared: the same whatever its case, plural or note. */
internal fun SmartInput.scanKey(name: String): String = normalizeName(withoutNote(name))

/** What [learnt] from rows, and the keys of all the names [seen] in them, corrected or not. */
private class Lessons(val learnt: List<Correction>, val seen: Set<String>)

/** A row that was cleared or put in by hand teaches nothing. */
private fun lessonsOf(rows: List<ScanRow>, smartInput: SmartInput): Lessons {
    // A misread amount isn't part of the name.
    fun name(line: String): String {
        val plain = withoutPlus(line) ?: line
        return withoutNote(smartInput.parseIngredient(fixAmount(plain) ?: plain).name)
    }
    val seen = mutableSetOf<String>()
    val learnt = mutableListOf<Correction>()
    for (row in rows) {
        val read = name(row.read?.text ?: continue)
        val meant = name(row.text)
        if (read.isEmpty() || meant.isEmpty()) continue
        val key = smartInput.scanKey(read)
        seen += key
        if (key != smartInput.scanKey(meant)) learnt += Correction(read, meant)
    }
    return Lessons(learnt.distinctBy { smartInput.scanKey(it.read) }, seen)
}

/**
 * [known] with what can be learnt from [rows] having gone on a list, newest first. A row kept as
 * it was read takes back an earlier correction of it.
 */
fun learnCorrections(known: List<Correction>, rows: List<ScanRow>, smartInput: SmartInput): List<Correction> {
    val lessons = lessonsOf(rows, smartInput)
    return (lessons.learnt + known.filter { smartInput.scanKey(it.read) !in lessons.seen })
        .distinctBy { smartInput.scanKey(it.read) }
        .take(MAX_CORRECTIONS)
}

/** What to change in the corrections kept with a list: those [learnt], and the names [forgotten] ones were read as. */
data class CorrectionChanges(val learnt: List<Correction>, val forgotten: List<String>)

/** [learnCorrections] as only what it changes in [known], as others may have changed the rest since. */
fun correctionChanges(known: List<Correction>, rows: List<ScanRow>, smartInput: SmartInput): CorrectionChanges {
    val lessons = lessonsOf(rows, smartInput)
    return CorrectionChanges(
        learnt = lessons.learnt.filter { it !in known },
        forgotten = known.filter { smartInput.scanKey(it.read) in lessons.seen && it !in lessons.learnt }.map { it.read },
    )
}
