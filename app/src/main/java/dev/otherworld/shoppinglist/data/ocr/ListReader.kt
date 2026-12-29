package dev.otherworld.shoppinglist.data.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.otherworld.shoppinglist.data.photo.PhotoDecodeException
import dev.otherworld.shoppinglist.data.photo.PhotoProcessor
import dev.otherworld.shoppinglist.data.photo.shrunkSize
import dev.otherworld.shoppinglist.domain.ocr.ItemMatcher
import dev.otherworld.shoppinglist.domain.ocr.Reading
import dev.otherworld.shoppinglist.domain.ocr.ScannedLine
import dev.otherworld.shoppinglist.domain.ocr.TextBox
import dev.otherworld.shoppinglist.domain.ocr.decodeReading
import dev.otherworld.shoppinglist.domain.ocr.findTextBoxes
import dev.otherworld.shoppinglist.domain.ocr.groupIntoLines
import dev.otherworld.shoppinglist.domain.ocr.lineText
import dev.otherworld.shoppinglist.domain.ocr.withoutRing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads the lines of a shopping list off a photo, on the phone: nothing is sent anywhere. Two
 * PaddleOCR models do it, one finding the writing and one reading each piece (assets/ocr).
 */
@Singleton
class ListReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val photos: PhotoProcessor,
    private val knownItems: KnownItems,
) {
    /** The lines in the picture at [source], top to bottom; empty when there's no writing to be made out. */
    suspend fun read(source: Uri): List<ScannedLine> = withContext(Dispatchers.Default) {
        try {
            val photo = photos.decode(source, PHOTO_EDGE)
            val known = knownItems.load()
            // Loaded for each photo and let go after, as they take a lot of memory for something
            // used now and then.
            Models(context, known).use { models ->
                groupIntoLines(readEitherWay(models, photo)).map { line ->
                    ensureActive()
                    ScannedLine(lineText(line), models.matcher.suggest(line))
                }
            }
        } catch (e: OutOfMemoryError) {
            throw PhotoDecodeException(e)
        }
    }

    /**
     * A photo taken straight down is often saved on its side. When most of the writing runs up
     * or down the picture it's turned both ways, and the one that reads better is kept.
     */
    private fun CoroutineScope.readEitherWay(models: Models, photo: Bitmap): List<Reading> {
        val boxes = models.findText(photo)
        val (upright, sideways) = boxes.partition { !it.isVertical }
        if (sideways.size <= upright.size) return readAll(models, photo, upright)
        return listOf(90f, 270f).map { degrees ->
            val turned = Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, Matrix().apply { postRotate(degrees) }, true)
            readAll(models, turned, models.findText(turned).filter { !it.isVertical }).also { turned.recycle() }
        }.maxBy { readings -> readings.map { it.confidence }.average().takeUnless { it.isNaN() } ?: 0.0 }
    }

    private fun CoroutineScope.readAll(models: Models, photo: Bitmap, boxes: List<TextBox>): List<Reading> =
        boxes.map { box ->
            ensureActive()
            models.readText(photo, box)
        }

    private companion object {
        /** Sharp enough for a long list's small writing, without holding a full-size photo. */
        const val PHOTO_EDGE = 2400
    }
}

/** The two models, loaded. Their input sizes, colour order and scaling are those they were trained with. */
private class Models(context: Context, known: KnownItems.Names) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val finder: OrtSession
    private val reader: OrtSession
    private val characters: List<String>
    val matcher: ItemMatcher
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        fun asset(name: String) = context.assets.open("ocr/$name").use { it.readBytes() }
        // The model's last character is a space, which its own list leaves out.
        characters = asset("characters.txt").decodeToString().removeSuffix("\n").split('\n').map(::withoutRing) + " "
        matcher = ItemMatcher(known.own, known.common, characters, known.smartInput)
        OrtSession.SessionOptions().use { options ->
            finder = env.createSession(asset("det.ort"), options)
            reader = env.createSession(asset("rec.ort"), options)
        }
    }

    override fun close() {
        finder.close()
        reader.close()
    }

    /** Where the writing is in [photo], in its own pixels. */
    fun findText(photo: Bitmap): List<TextBox> {
        val (fitWidth, fitHeight) = shrunkSize(photo.width, photo.height, FIND_EDGE)
        val width = toMultiple(fitWidth)
        val height = toMultiple(fitHeight)
        val small = Bitmap.createScaledBitmap(photo, width, height, true)
        val input = pixels(small) { value, channel -> (value / 255f - FIND_MEAN[channel]) / FIND_SPREAD[channel] }
        if (small !== photo) small.recycle()
        val (map, _) = run(finder, input, height, width)
        val scaleX = photo.width.toFloat() / width
        val scaleY = photo.height.toFloat() / height
        // The two scales differ only by the rounding to a multiple, too little to change the angle.
        val scale = (scaleX + scaleY) / 2
        return findTextBoxes(map, width, height).map {
            TextBox(it.cx * scaleX, it.cy * scaleY, it.width * scale, it.height * scale, it.angle)
        }
    }

    /** What [box] says. It's cut out level, at the one height the model reads. */
    fun readText(photo: Bitmap, box: TextBox): Reading {
        // Cut out at a doubling of that height and then halved down to it, as shrinking further in
        // one go skips pixels and breaks up thin pen strokes.
        var zoom = 1
        while (READ_HEIGHT * zoom * 2 <= box.height) zoom *= 2
        val width = (READ_HEIGHT * box.width / box.height).roundToInt().coerceIn(READ_MIN_WIDTH, READ_MAX_WIDTH)
        var cut = Bitmap.createBitmap(width * zoom, READ_HEIGHT * zoom, Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply {
            postTranslate(-box.cx, -box.cy)
            postRotate(-Math.toDegrees(box.angle.toDouble()).toFloat())
            postScale(cut.width / box.width, cut.height / box.height)
            postTranslate(cut.width / 2f, cut.height / 2f)
        }
        Canvas(cut).apply {
            drawColor(Color.WHITE)
            drawBitmap(photo, matrix, paint)
        }
        while (cut.height > READ_HEIGHT) {
            val half = Bitmap.createScaledBitmap(cut, cut.width / 2, cut.height / 2, true)
            cut.recycle()
            cut = half
        }
        val input = pixels(cut) { value, _ -> value / 127.5f - 1f }
        cut.recycle()
        val (scores, shape) = run(reader, input, READ_HEIGHT, width)
        val steps = shape[1].toInt()
        val read = decodeReading(scores, steps, characters)
        return Reading(box, read.text, read.confidence, matcher.evidence(scores, steps, read.charSteps))
    }

    private fun run(model: OrtSession, input: FloatBuffer, height: Int, width: Int): Pair<FloatArray, LongArray> =
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, height.toLong(), width.toLong())).use { tensor ->
            model.run(mapOf(model.inputNames.first() to tensor)).use { result ->
                val output = result[0] as OnnxTensor
                val values = FloatArray(output.info.shape.fold(1L, Long::times).toInt())
                output.floatBuffer.get(values)
                values to output.info.shape
            }
        }

    /** The picture as the models take it: all the blue, then the green, then the red. */
    private inline fun pixels(bitmap: Bitmap, scale: (value: Int, channel: Int) -> Float): FloatBuffer {
        val size = bitmap.width * bitmap.height
        val colours = IntArray(size)
        bitmap.getPixels(colours, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val out = FloatArray(size * 3)
        for (i in 0 until size) {
            val colour = colours[i]
            out[i] = scale(Color.blue(colour), 0)
            out[size + i] = scale(Color.green(colour), 1)
            out[size * 2 + i] = scale(Color.red(colour), 2)
        }
        return FloatBuffer.wrap(out)
    }

    private fun toMultiple(size: Int): Int = max(1, (size / 32f).roundToInt()) * 32

    private companion object {
        /** Any smaller and lines written close together are taken for one. */
        const val FIND_EDGE = 1280
        val FIND_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val FIND_SPREAD = floatArrayOf(0.229f, 0.224f, 0.225f)
        const val READ_HEIGHT = 48
        const val READ_MIN_WIDTH = 16
        const val READ_MAX_WIDTH = 2000
    }
}
