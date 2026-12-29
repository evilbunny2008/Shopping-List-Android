package dev.otherworld.shoppinglist.domain.ocr

import dev.otherworld.shoppinglist.data.ocr.packNames
import dev.otherworld.shoppinglist.data.ocr.parsePack
import dev.otherworld.shoppinglist.domain.text.SmartInput
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class ItemMatcherTest {
    private val characters = (('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('é', '-', ' ')).map(Char::toString)
    private val box = TextBox(0f, 0f, 100f, 20f, 0f)

    private fun matcher(vararg common: String, own: List<String> = emptyList()) =
        ItemMatcher(own, common.toList(), characters, SmartInput.english())

    /** Writing read as [text], with [nearly] the second choice for its characters: index to letter. */
    private fun ItemMatcher.written(text: String, nearly: Map<Int, Char> = emptyMap()): Reading {
        val classes = characters.size + 1
        val scores = FloatArray(classes * (text.length * 2 + 1))
        fun set(step: Int, char: Char?, score: Float) {
            scores[step * classes + if (char == null) 0 else characters.indexOf(char.toString()) + 1] = score
        }
        for (step in 0..text.length * 2) {
            if (step % 2 == 0) set(step, null, 0.99f) else {
                val i = step / 2
                set(step, text[i], if (i in nearly) 0.6f else 0.99f)
                nearly[i]?.let { set(step, it, 0.35f) }
            }
        }
        val steps = text.length * 2 + 1
        val read = decodeReading(scores, steps, characters)
        assertEquals(text, read.text)
        return Reading(box, read.text, read.confidence, evidence(scores, steps, read.charSteps))
    }

    @Test
    fun `the letter the model nearly chose decides between names spelt alike`() {
        val m = matcher("beans", "beams")
        assertEquals("beans", m.suggest(listOf(m.written("beavs", mapOf(3 to 'n')))).first())
        assertEquals("beams", m.suggest(listOf(m.written("beavs", mapOf(3 to 'm')))).first())
    }

    @Test
    fun `a known name is left alone, whatever its case, accents or number`() {
        val m = matcher("crème", "carrot", "red", "apples")
        for (text in listOf("creme", "Carrots", "2 carrot", "red apples")) {
            assertEquals(text, emptyList<String>(), m.suggest(listOf(m.written(text))))
        }
    }

    @Test
    fun `nothing is suggested when nothing fits`() {
        val m = matcher("milk", "tuna", "butter")
        assertEquals(emptyList<String>(), m.suggest(listOf(m.written("tahini"))))
        assertEquals(emptyList<String>(), matcher().let { it.suggest(listOf(it.written("milk"))) })
    }

    @Test
    fun `the amount and the capital stay as they were written`() {
        val m = matcher("onions")
        assertEquals(listOf("2 kg Onions"), m.suggest(listOf(m.written("2 kg Omions", mapOf(6 to 'n')))))
        // The amount in a box of its own.
        assertEquals(listOf("2 onions"), m.suggest(listOf(m.written("2"), m.written("omions", mapOf(1 to 'n')))))
    }

    @Test
    fun `one word of a name is put right on its own`() {
        val m = matcher("organic milk", "apples")
        assertEquals("organic apples", m.suggest(listOf(m.written("organik apples", mapOf(6 to 'c')))).first())
    }

    @Test
    fun `the user's own name wins when it's close`() {
        val m = matcher("beans", own = listOf("Beany"))
        assertEquals("Beany", m.suggest(listOf(m.written("beanv"))).first())
    }

    @Test
    fun `a line keeps its choices until it's typed over`() {
        val scanned = listOf(ScannedLine("shodow", listOf("shadow")), ScannedLine("Milk"), ScannedLine("bred", listOf("bread", "red")))
        val choices = openChoices("shodow\nMilk\nbred", scanned)
        assertEquals(listOf(0, 2), choices.map { it.index })
        val text = choose("shodow\nMilk\nbred", choices[1], "bread")
        assertEquals("shodow\nMilk\nbread", text)
        // It can still be put back.
        assertEquals("bread", openChoices(text, scanned)[1].chosen)
        assertEquals(listOf(1), openChoices("Milk\nbred", scanned).map { it.index })
        assertEquals(emptyList<Int>(), openChoices("Milk\nbreadcrumbs", scanned).map { it.index })
    }

    @Test
    fun `two lines read the same are chosen for separately`() {
        val scanned = List(2) { ScannedLine("bred", listOf("bread")) }
        assertEquals(listOf(0, 1), openChoices("bred\nbred", scanned).map { it.index })
    }

    @Test
    fun `packs are found by language and all parse`() {
        assertEquals(listOf("no_NO", "no", "en"), packNames(Locale.forLanguageTag("nb-NO")))
        assertEquals("pt_BR", packNames(Locale.forLanguageTag("pt-BR")).first())
        val packs = File("src/main/assets/keywords").listFiles { f -> f.extension == "json" }!!
        assertTrue(packs.size > 30)
        for (pack in packs) assertTrue(pack.name, parsePack(Json, pack.readText()).size > 200)
        assertEquals(listOf("milk", "egg", "eggs"), parsePack(Json, """{"Dairy": "milk, egg\neggs", "Other": ""}"""))
    }
}
