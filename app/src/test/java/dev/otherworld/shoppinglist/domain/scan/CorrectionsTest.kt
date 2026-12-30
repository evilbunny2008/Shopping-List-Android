package dev.otherworld.shoppinglist.domain.scan

import dev.otherworld.shoppinglist.domain.text.SmartInput
import org.junit.Assert.assertEquals
import org.junit.Test

class CorrectionsTest {
    private val smartInput = SmartInput.english()

    /** Learns from lines that were read as the first of each pair and added as the second. */
    private fun learn(vararg rows: Pair<String?, String>, known: List<Correction> = emptyList()) = learnCorrections(
        known,
        rows.mapIndexed { i, (read, text) -> ScanRow(i, text, read?.let { ScannedLine(it) }) },
        smartInput,
    )

    @Test
    fun `learns what a line was changed to, without its amount`() {
        assertEquals(
            listOf(Correction("Bego Cheese", "Bega Cheese")),
            learn("2 Bego Cheese" to "2 Bega Cheese", "Tomatoes" to "Tomatoes"),
        )
    }

    @Test
    fun `learns any change, however far out it was read`() {
        assertEquals(listOf(Correction("Waterarmagnara", "Chicken Parmigiana")), learn("Waterarmagnara" to "Chicken Parmigiana"))
    }

    @Test
    fun `a line cleared or put in by hand teaches nothing`() {
        assertEquals(emptyList<Correction>(), learn("Barbecue" to " ", null to "Eggs"))
    }

    @Test
    fun `only changing the amount, the case or a plural isn't a correction`() {
        assertEquals(emptyList<Correction>(), learn("4 Milk" to "2 Milk", "lka Mince" to "1kg Mince", "chicken neck" to "Chicken necks"))
    }

    @Test
    fun `a newer correction takes over, and keeping the line takes it back`() {
        val known = listOf(Correction("Bego Cheese", "Bega Cheese"), Correction("Lasagno", "Lasagna"))
        assertEquals(
            listOf(Correction("Bego Cheese", "Begum Cheese"), Correction("Lasagno", "Lasagna")),
            learn("Bego Cheese" to "Begum Cheese", known = known),
        )
        assertEquals(listOf(Correction("Lasagno", "Lasagna")), learn("Bego Cheese" to "Bego Cheese", known = known))
    }

    @Test
    fun `a row offers its choices until it's typed over, and comes back as it was saved`() {
        val row = ScanRow(0, "Lasagno", ScannedLine("Lasagno", listOf("Lasagna")))
        assertEquals(listOf("Lasagno", "Lasagna"), row.copy(text = "Lasagna").choices)
        assertEquals(emptyList<String>(), row.copy(text = "Lasagn").choices)
        listOf(row, ScanRow(1, "", ScannedLine("Milk")), ScanRow(2, "Eggs"), ScanRow(3, "")).forEach {
            assertEquals(it, ScanRow.restore(it.id, it.save()))
        }
    }

    @Test
    fun `an item over several lines is joined, and learnt as one`() {
        val rows = listOf("Milk", "Peckish Am Bake", "Original Rice", "Cracks").mapIndexed { i, line -> ScanRow(i, line, ScannedLine(line)) }
        val joined = joinRow(joinRow(rows, 2), 3)
        assertEquals(listOf("Milk", "Peckish Am Bake Original Rice Cracks"), joined.map { it.text })
        assertEquals(rows, joinRow(rows, 0))
        val fixed = joined.map { if (it.id == 1) it.copy(text = "Peckish Air Bake Original Rice Crackers") else it }
        assertEquals(
            listOf(Correction("Peckish Am Bake Original Rice Cracks", "Peckish Air Bake Original Rice Crackers")),
            learnCorrections(emptyList(), fixed, smartInput),
        )
    }

    @Test
    fun `a list's corrections are only told what has changed`() {
        val known = listOf(
            Correction("Bego Cheese", "Bega Cheese"), Correction("Lasagno", "Lasagna"), Correction("Mikl", "Milk"), Correction("Egs", "Eggs"),
        )
        val rows = listOf("Bego Cheese" to "Begum Cheese", "Lasagno" to "Lasagno", "Mikl" to "Milk", "Tomatos Red" to "Red Tomatoes")
            .mapIndexed { i, (read, text) -> ScanRow(i, text, ScannedLine(read)) }
        val changes = correctionChanges(known, rows, smartInput)
        assertEquals(listOf(Correction("Bego Cheese", "Begum Cheese"), Correction("Tomatos Red", "Red Tomatoes")), changes.learnt)
        // The one read right goes. The one with a new correction does too, to make way for it.
        assertEquals(listOf("Bego Cheese", "Lasagno"), changes.forgotten)
    }

    @Test
    fun `nothing is shared when nothing was fixed`() {
        val rows = listOf(ScanRow(0, "Milk", ScannedLine("Milk")), ScanRow(1, "Eggs"))
        assertEquals(CorrectionChanges(emptyList(), emptyList()), correctionChanges(emptyList(), rows, smartInput))
    }

    @Test
    fun `new offers for a row leave what the user has picked or typed`() {
        val row = ScanRow(0, "Lasagno", ScannedLine("Lasagno", listOf("Lasagna")))
        val now = ScannedLine("Lasagno", listOf("Lasagne sheets"))
        assertEquals(listOf("Lasagno", "Lasagne sheets"), row.offering(now).choices)
        val picked = row.copy(text = "Lasagna").offering(now)
        assertEquals("Lasagna", picked.text)
        assertEquals(listOf("Lasagno", "Lasagne sheets", "Lasagna"), picked.choices)
        val typed = row.copy(text = "Large tray").offering(now)
        assertEquals("Large tray", typed.text)
        assertEquals(emptyList<String>(), typed.choices)
        assertEquals(row, row.offering(ScannedLine("Milk")))
    }
}
