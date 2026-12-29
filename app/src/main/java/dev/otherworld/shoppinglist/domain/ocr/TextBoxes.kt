package dev.otherworld.shoppinglist.domain.ocr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A piece of writing in a photo: a rectangle [width] along the writing and [height] across it, turned by [angle] radians. */
data class TextBox(val cx: Float, val cy: Float, val width: Float, val height: Float, val angle: Float) {
    /** Much taller than wide, so the writing runs up or down the photo. */
    val isVertical: Boolean get() = height > width * VERTICAL_RATIO

    private companion object {
        const val VERTICAL_RATIO = 1.5f
    }
}

private const val PIXEL_THRESHOLD = 0.2f
private const val BOX_THRESHOLD = 0.45f
private const val UNCLIP_RATIO = 1.4f
private const val MIN_PIXELS = 10
private const val MIN_HEIGHT = 6f

/**
 * Finds the writing in the detection model's output: [map] holds, for each pixel of a
 * [width] x [height] picture, how likely it is to be text. Each connected patch becomes the
 * smallest rectangle around it, grown a little because the model marks a shrunken core. The
 * settings are the model's own (PP-OCRv6_tiny_det's inference.yml).
 */
fun findTextBoxes(map: FloatArray, width: Int, height: Int): List<TextBox> {
    require(map.size == width * height)
    val seen = BooleanArray(map.size)
    val stack = IntArray(map.size)
    val boxes = mutableListOf<TextBox>()
    for (start in map.indices) {
        if (seen[start] || map[start] <= PIXEL_THRESHOLD) continue
        var top = 0
        var count = 0
        var sum = 0f
        // Only each row's two ends can be on the outline, so the rest needn't be kept.
        val rowEnds = HashMap<Int, IntArray>()
        stack[top++] = start
        seen[start] = true
        while (top > 0) {
            val at = stack[--top]
            val x = at % width
            val y = at / width
            count++
            sum += map[at]
            val ends = rowEnds.getOrPut(y) { intArrayOf(x, x) }
            ends[0] = min(ends[0], x)
            ends[1] = max(ends[1], x)
            for (ny in max(0, y - 1)..min(height - 1, y + 1)) {
                for (nx in max(0, x - 1)..min(width - 1, x + 1)) {
                    val next = ny * width + nx
                    if (!seen[next] && map[next] > PIXEL_THRESHOLD) {
                        seen[next] = true
                        stack[top++] = next
                    }
                }
            }
        }
        if (count < MIN_PIXELS || sum / count < BOX_THRESHOLD) continue
        val outline = rowEnds.flatMap { (y, ends) -> listOf(ends[0] to y, ends[1] to y) }.distinct()
        val box = smallestBox(outline)
        val grow = box.width * box.height * UNCLIP_RATIO / (box.width + box.height)
        val grown = box.copy(width = box.width + grow, height = box.height + grow)
        if (min(grown.width, grown.height) >= MIN_HEIGHT) boxes += grown
    }
    return boxes
}

/** The smallest rectangle around [points] at any angle, described as leaning at most 45 degrees either way. */
internal fun smallestBox(points: List<Pair<Int, Int>>): TextBox {
    val hull = convexHull(points)
    var best: TextBox? = null
    for (i in hull.indices) {
        val (ax, ay) = hull[i]
        val (bx, by) = hull[(i + 1) % hull.size]
        // The smallest rectangle always has a side along one of the hull's edges.
        val box = boxAt(hull, if (ax == bx && ay == by) 0f else uprightAngle(atan2((by - ay).toFloat(), (bx - ax).toFloat())))
        if (best == null || box.width * box.height < best.width * best.height) best = box
    }
    return best!!
}

private fun boxAt(hull: List<Pair<Int, Int>>, angle: Float): TextBox {
    val c = cos(angle)
    val s = sin(angle)
    var minU = Float.MAX_VALUE
    var maxU = -Float.MAX_VALUE
    var minV = Float.MAX_VALUE
    var maxV = -Float.MAX_VALUE
    for ((x, y) in hull) {
        val u = x * c + y * s
        val v = -x * s + y * c
        minU = min(minU, u); maxU = max(maxU, u)
        minV = min(minV, v); maxV = max(maxV, v)
    }
    val u = (minU + maxU) / 2
    val v = (minV + maxV) / 2
    // A pixel has a size, so a single row of them is one high, not none.
    return TextBox(u * c - v * s, u * s + v * c, maxU - minU + 1, maxV - minV + 1, angle)
}

/** Any of a rectangle's four directions, as the one within 45 degrees of level. */
private fun uprightAngle(angle: Float): Float {
    val quarter = (PI / 2).toFloat()
    var a = angle
    while (a > quarter / 2) a -= quarter
    while (a <= -quarter / 2) a += quarter
    return a
}

private fun convexHull(points: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
    val sorted = points.sortedWith(compareBy({ it.first }, { it.second }))
    if (sorted.size < 3) return sorted
    fun half(from: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        for (p in from) {
            while (out.size >= 2 && turn(out[out.size - 2], out.last(), p) <= 0) out.removeAt(out.size - 1)
            out += p
        }
        return out.dropLast(1)
    }
    return half(sorted) + half(sorted.reversed())
}

private fun turn(o: Pair<Int, Int>, a: Pair<Int, Int>, b: Pair<Int, Int>): Long =
    (a.first - o.first).toLong() * (b.second - o.second) - (a.second - o.second).toLong() * (b.first - o.first)

/**
 * What was read in a [box], and how sure the model is of it, from 0 to 1. [evidence] is there to
 * suggest other readings from.
 */
class Reading(val box: TextBox, val text: String, val confidence: Float, val evidence: Evidence? = null)

/** Below this a reading is nearly always a smudge, a shadow or the pattern on the table. */
private const val MIN_CONFIDENCE = 0.5f

/**
 * Puts [readings] in reading order, a line of the list at a time, each left to right. Pieces side by side ("2x",
 * a gap, "Milk") are one line, unless the gap is wide. Columns are read one after the other. The photo's
 * tilt is taken out first, so a list shot at an angle still reads top to bottom.
 */
fun groupIntoLines(readings: List<Reading>): List<List<Reading>> {
    val kept = readings.filter { it.confidence >= MIN_CONFIDENCE && it.text.any(Char::isLetterOrDigit) }
    if (kept.isEmpty()) return emptyList()
    val tilt = kept.map { it.box.angle }.sorted()[kept.size / 2]
    val c = cos(tilt)
    val s = sin(tilt)
    return splitColumns(kept.map { Piece(it, c, s) }).flatMap(::linesOfColumn)
}

/** A [reading] placed on the page once its tilt is taken out. */
private class Piece(val reading: Reading, c: Float, s: Float) {
    val along = reading.box.cx * c + reading.box.cy * s
    val down = -reading.box.cx * s + reading.box.cy * c
    val height = reading.box.height
    val left = along - reading.box.width / 2
    val right = along + reading.box.width / 2

    /** Where the ink itself starts and stops: a box is grown past it by about this much. */
    val inkLeft = left + min(height * 0.3f, reading.box.width / 3)
    val inkRight = right - min(height * 0.3f, reading.box.width / 3)
    val isName = reading.text.count(Char::isLetter) >= 3
}

/**
 * The columns of a list written in more than one, left to right. There's a column where a line
 * can be drawn down the page with hardly anything written across it. Each side needs a few names
 * and a fair share of the page, or it's only amounts, or shops noted in the margin, that belong
 * with what's beside them.
 */
private fun splitColumns(pieces: List<Piece>): List<List<Piece>> {
    val start = pieces.minOf { it.inkLeft }
    val width = pieces.maxOf { it.inkRight } - start
    fun isColumn(side: List<Piece>) = side.count { it.isName } >= MIN_COLUMN_NAMES && side.count { it.isName } * 2 > side.size

    val cut = pieces.map { it.inkLeft }
        .filter { it - start in width * MIN_COLUMN_WIDTH..width * (1 - MIN_COLUMN_WIDTH) }
        .mapNotNull { x ->
            val left = pieces.filter { it.inkRight <= x }
            val right = pieces.filter { it.inkLeft >= x }
            val across = pieces.size - left.size - right.size
            // Beside each other, not a second list further down.
            val beside = left.isNotEmpty() && right.isNotEmpty() &&
                left.minOf { it.down } < right.maxOf { it.down } && right.minOf { it.down } < left.maxOf { it.down }
            if (beside && across <= pieces.size / 10 && isColumn(left) && isColumn(right)) Triple(x, across, min(left.size, right.size)) else null
        }
        .minWithOrNull(compareBy({ it.second }, { -it.third }))
        ?.first ?: return listOf(pieces)
    val (left, right) = pieces.partition { it.along < cut }
    return splitColumns(left) + splitColumns(right)
}

private const val MIN_COLUMN_NAMES = 3
private const val MIN_COLUMN_WIDTH = 0.25f

private fun linesOfColumn(pieces: List<Piece>): List<List<Reading>> {
    val lines = mutableListOf<MutableList<Piece>>()
    for (piece in pieces.sortedBy { it.left }) {
        val line = lines
            .filter { line ->
                val last = line.last()
                val small = min(last.height, piece.height)
                abs(last.down - piece.down) < small * 0.5f && piece.left - last.right < max(last.height, piece.height) * 1.2f
            }
            .minByOrNull { hypot(it.last().down - piece.down, it.last().right - piece.left) }
        if (line != null) line += piece else lines += mutableListOf(piece)
    }
    return lines
        .sortedBy { line -> line.map { it.down }.average() }
        .map { line -> line.map { it.reading } }
        .filter { lineText(it).isNotEmpty() }
}

/** The text of one of [groupIntoLines]'s lines. */
fun lineText(line: List<Reading>): String = tidyLine(line.joinToString(" ") { it.text.trim() })

/** Drops a bullet or tick box drawn hard against the word, which the add box only knows with a space after it. */
internal fun tidyLine(line: String): String =
    line.replace(DRAWN_BULLET, "").replace(SPACES, " ").trim()

private val DRAWN_BULLET = Regex("^\\s*[-–—•·*▪◦○●□☐■]+\\s*(?=[\\p{L}\\d])")
private val SPACES = Regex("\\s+")

/** The [text] read off a piece of writing, how sure the model is of it, and the step each character was read at. */
class Decoded(val text: String, val confidence: Float, val charSteps: IntArray)

/** The model knows "④" as one character, but it's an amount with a ring drawn round it. */
fun withoutRing(character: String): String =
    character.singleOrNull()?.takeIf { it in '①'..'⑳' }?.let { "${it - '①' + 1} " } ?: character

/**
 * Turns the reading model's output into text: for each of [steps] slices across the line, the
 * likeliest of [characters] (0 is "nothing here"), with repeats run together.
 */
fun decodeReading(scores: FloatArray, steps: Int, characters: List<String>): Decoded {
    val classes = scores.size / steps
    require(classes == characters.size + 1) { "The model knows $classes characters, the list has ${characters.size}" }
    val text = StringBuilder()
    val charSteps = mutableListOf<Int>()
    var sum = 0f
    var count = 0
    var previous = 0
    for (step in 0 until steps) {
        val row = step * classes
        var best = 0
        for (i in 1 until classes) if (scores[row + i] > scores[row + best]) best = i
        if (best != 0 && best != previous) {
            text.append(characters[best - 1])
            repeat(characters[best - 1].length) { charSteps += step }
            sum += scores[row + best]
            count++
        }
        previous = best
    }
    return Decoded(text.toString(), if (count == 0) 0f else sum / count, charSteps.toIntArray())
}
