package dev.otherworld.shoppinglist.domain.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class TextBoxesTest {

    /** A [size] square map with a filled rectangle for each of [boxes]. */
    private fun mapOf(size: Int, vararg boxes: TextBox, value: Float = 0.9f) = FloatArray(size * size) { i ->
        val x = (i % size).toFloat()
        val y = (i / size).toFloat()
        val inside = boxes.any { b ->
            val u = (x - b.cx) * cos(b.angle) + (y - b.cy) * sin(b.angle)
            val v = -(x - b.cx) * sin(b.angle) + (y - b.cy) * cos(b.angle)
            abs(u) <= b.width / 2 && abs(v) <= b.height / 2
        }
        if (inside) value else 0f
    }

    private fun reading(text: String, cx: Float, cy: Float, width: Float = 100f, height: Float = 20f, angle: Float = 0f, confidence: Float = 0.9f) =
        Reading(TextBox(cx, cy, width, height, angle), text, confidence)

    private fun linesOf(readings: List<Reading>) = groupIntoLines(readings).map(::lineText)

    @Test
    fun `finds each patch of writing and grows it past the marked core`() {
        val found = findTextBoxes(mapOf(200, TextBox(100f, 50f, 100f, 20f, 0f), TextBox(100f, 150f, 60f, 20f, 0f)), 200, 200)
        assertEquals(2, found.size)
        assertEquals(100f, found[0].cx, 1f)
        assertEquals(50f, found[0].cy, 1f)
        assertTrue(found[0].width > 115f && found[0].height > 35f)
    }

    @Test
    fun `follows writing on a slope`() {
        val box = findTextBoxes(mapOf(300, TextBox(150f, 150f, 160f, 24f, -0.5f)), 300, 300).single()
        assertEquals(-0.5f, box.angle, 0.05f)
        assertEquals(150f, box.cx, 2f)
        assertTrue(!box.isVertical)
    }

    @Test
    fun `writing up the side of the photo is vertical`() {
        assertTrue(findTextBoxes(mapOf(200, TextBox(100f, 100f, 20f, 120f, 0f)), 200, 200).single().isVertical)
    }

    @Test
    fun `faint patches and specks are left out`() {
        assertTrue(findTextBoxes(mapOf(200, TextBox(100f, 100f, 100f, 20f, 0f), value = 0.3f), 200, 200).isEmpty())
        assertTrue(findTextBoxes(mapOf(200, TextBox(100f, 100f, 2f, 2f, 0f)), 200, 200).isEmpty())
    }

    @Test
    fun `a single point still has a box`() {
        assertEquals(TextBox(3f, 4f, 1f, 1f, 0f), smallestBox(listOf(3 to 4)))
    }

    @Test
    fun `lines read top to bottom whatever order they were found in`() {
        assertEquals(listOf("Milk", "Eggs"), linesOf(listOf(reading("Eggs", 50f, 100f), reading("Milk", 50f, 50f))))
    }

    @Test
    fun `an amount written apart from its item is on the same line`() {
        val lines = linesOf(listOf(reading("Milk", 100f, 52f, width = 60f), reading("2x", 40f, 50f, width = 30f)))
        assertEquals(listOf("2x Milk"), lines)
    }

    @Test
    fun `a second column stays separate`() {
        val lines = linesOf(listOf(reading("Milk", 50f, 50f, width = 60f), reading("Bread", 300f, 51f, width = 60f)))
        assertEquals(setOf("Milk", "Bread"), lines.toSet())
    }

    private fun column(cx: Float, width: Float, vararg names: String) =
        names.mapIndexed { i, name -> reading(name, cx, 50f + i * 40f, width = width) }

    @Test
    fun `columns close together are read one after the other`() {
        val left = column(100f, 200f, "Cottage pie", "Fish and chips", "Tomatoes", "Mangoes")
        val right = column(290f, 190f, "Chicken necks", "4 milk", "Bega cheese")
        assertEquals((left + right).map { it.text }, linesOf(right + left))
        // Even with a heading over both.
        val heading = reading("Saturday", 200f, 10f, width = 300f)
        val rest = column(100f, 200f, "Eggs", "Rice", "Pasta", "Flour", "Salt", "Bread", "Sugar") + right
        assertEquals(setOf("Saturday") + rest.map { it.text }, linesOf(rest + heading).toSet())
    }

    @Test
    fun `amounts and shops down one side stay with their items`() {
        val items = column(200f, 200f, "Milk", "Eggs", "Bread", "Butter")
        assertEquals(listOf("2 Milk", "12 Eggs", "1 Bread", "3 Butter"), linesOf(items + column(80f, 40f, "2", "12", "1", "3")))
        assertEquals(listOf("Milk 2", "Eggs 12", "Bread 1", "Butter 3"), linesOf(items + column(320f, 40f, "2", "12", "1", "3")))
        assertEquals(listOf("Aldi Milk", "Aldi Eggs", "Aldi Bread", "Aldi Butter"), linesOf(items + column(75f, 50f, "Aldi", "Aldi", "Aldi", "Aldi")))
    }

    @Test
    fun `a ringed amount is an amount`() {
        assertEquals("4 ", withoutRing("④"))
        assertEquals("20 ", withoutRing("⑳"))
        assertEquals("é", withoutRing("é"))
    }

    @Test
    fun `a tilted list still reads in order`() {
        // Written left to right on a page turned so that it runs downhill: "far" is lower in the
        // photo than the line under "near", but on the first line of the page.
        val a = 0.5f
        fun at(along: Float, down: Float, text: String) =
            reading(text, along * cos(a) - down * sin(a), along * sin(a) + down * cos(a), width = 80f, angle = a)
        assertEquals(
            listOf("near far", "under"),
            linesOf(listOf(at(50f, 60f, "under"), at(140f, 20f, "far"), at(50f, 20f, "near"))),
        )
    }

    @Test
    fun `smudges are dropped`() {
        assertEquals(
            listOf("Milk"),
            linesOf(listOf(reading("Milk", 50f, 50f), reading("hod", 50f, 90f, confidence = 0.3f), reading("—", 50f, 130f))),
        )
    }

    @Test
    fun `drawn bullets and boxes go, amounts and names stay`() {
        assertEquals("Milk", tidyLine("-Milk"))
        assertEquals("2 l Milk", tidyLine("□ 2 l  Milk"))
        assertEquals("7-Up", tidyLine("7-Up"))
    }

    @Test
    fun `repeats run together unless there is a gap between them`() {
        fun row(best: Int) = FloatArray(4) { if (it == best) 0.8f else 0.05f }
        val scores = listOf(1, 1, 0, 2, 0, 2, 3).flatMap { row(it).toList() }.toFloatArray()
        val read = decodeReading(scores, steps = 7, characters = listOf("e", "g", "s"))
        assertEquals("eggs", read.text)
        assertEquals(0.8f, read.confidence, 0.001f)
        assertEquals(listOf(0, 3, 5, 6), read.charSteps.toList())
    }

    @Test
    fun `a character list that doesn't match the model is refused`() {
        assertThrows(IllegalArgumentException::class.java) { decodeReading(FloatArray(8), steps = 2, characters = listOf("a")) }
    }
}
