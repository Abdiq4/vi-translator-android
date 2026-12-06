package app.vitranslator.phone.read

import android.graphics.Bitmap
import android.util.Log
import app.vitranslator.phone.core.Recognizer
import app.vitranslator.phone.core.Word
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * Google ML Kit's text recognition (Latin script, on the phone), called synchronously by the core.
 *
 * The shared core already remembers a crop whose look has not changed, so this class does not add a
 * second OCR cache. It only removes the largest avoidable allocation: one bitmap is kept for the
 * lifetime of the reader instead of allocating a new full-frame bitmap for every call. The bytes are
 * wrapped, not copied, so the pixel path keeps the same amount of copying as before.
 * The recognizer is created once by [app.vitranslator.phone.App] and is used by the core's single
 * reading thread.
 */
class MlKitRecognizer : Recognizer {
    private val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /** Reused between calls; [recognize] is synchronized because a Bitmap cannot be read while it is overwritten. */
    private var bitmap: Bitmap? = null

    override fun recognize(bgra: ByteArray, width: Int, height: Int): List<Word> {
        if (width <= 0 || height <= 0 || bgra.size < width * height * 4) return emptyList()
        synchronized(this) {
            val bmp = bitmapFor(width, height)
            // (grey: the channel order doesn't matter)
            bmp.copyPixelsFromBuffer(ByteBuffer.wrap(bgra, 0, width * height * 4))
            return try {
                // (the first call loads the model: it may take a few seconds)
                wordsOf(Tasks.await(client.process(InputImage.fromBitmap(bmp, 0)), 20, TimeUnit.SECONDS))
            } catch (e: Exception) {
                Log.w("MlKitRecognizer", "text recognition failed: $e")
                emptyList()
            }
        }
    }

    /** The bitmap for this crop, reused when its size is unchanged. */
    private fun bitmapFor(width: Int, height: Int): Bitmap {
        val old = bitmap
        if (old != null && old.width == width && old.height == height && !old.isRecycled) return old
        old?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap = it }
    }

    fun close() {
        synchronized(this) {
            bitmap?.recycle()
            bitmap = null
            client.close()
        }
    }

    companion object {
        /** ML Kit's answer as words, each with the line it is in (top to bottom over the blocks). */
        fun wordsOf(text: Text): List<Word> {
            val out = ArrayList<Word>()
            var line = 0
            for (block in text.textBlocks) {
                for (l in block.lines) {
                    for (e in l.elements) {
                        val b = e.boundingBox ?: continue
                        out.add(Word(e.text, b.left, b.top, b.right, b.bottom, line))
                    }
                    line++
                }
            }
            return out
        }
    }
}
