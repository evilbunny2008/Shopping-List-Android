package dev.otherworld.shoppinglist.data.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.otherworld.shoppinglist.data.local.AppDatabase
import dev.otherworld.shoppinglist.data.photo.PhotoProcessor
import dev.otherworld.shoppinglist.domain.text.SmartInput
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the real models on a phone, so it covers the native library and the models it was cut down to fit. */
@RunWith(AndroidJUnit4::class)
class ListReaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val reader = ListReader(context, PhotoProcessor(context), KnownItems(context, db, Json, SmartInput.english()))
    private val list = listOf("2 Milk", "Bread", "Eggs", "Butter")

    @After
    fun close() = db.close()

    private fun page(lines: List<String>): Bitmap {
        val page = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 30, 90)
            textSize = 110f
            typeface = Typeface.SANS_SERIF
        }
        Canvas(page).apply {
            drawColor(Color.rgb(245, 243, 235))
            lines.forEachIndexed { i, line -> drawText(line, 150f, 300f + i * 260f, pen) }
        }
        return page
    }

    private fun read(picture: Bitmap): List<String> {
        val file = File.createTempFile("list", ".png", context.cacheDir)
        try {
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return runBlocking { reader.read(Uri.fromFile(file)) }.map { it.text }
        } finally {
            file.delete()
        }
    }

    private fun Bitmap.turned(degrees: Float) =
        Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees) }, true)

    @Test
    fun readsAListInOrder() = assertEquals(list, read(page(list)))

    @Test
    fun readsAListOnItsSide() {
        assertEquals(list, read(page(list).turned(90f)))
        assertEquals(list, read(page(list).turned(270f)))
    }

    @Test
    fun anEmptyPageHasNoLines() = assertEquals(emptyList<String>(), read(page(emptyList())))

    @Test
    fun aFileThatIsNotAPictureIsRefused() {
        val file = File.createTempFile("list", ".txt", context.cacheDir).apply { writeText("not a picture") }
        assertThrows(dev.otherworld.shoppinglist.data.photo.PhotoDecodeException::class.java) {
            runBlocking { reader.read(Uri.fromFile(file)) }
        }
        file.delete()
    }
}
