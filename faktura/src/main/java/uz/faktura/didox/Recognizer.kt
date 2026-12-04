package uz.faktura.didox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/** Rasmdagi bitta so'z/son va uning joyi. src: 'M' — ML Kit (raqam va qo'lyozmani yaxshi o'qiydi), 'T' — Tesseract (kirill matn). */
class Tok(val text: String, val r: Rect, val src: Char)

/**
 * Ikki OCR'ni bitta rasmda (bir xil koordinatalarda) ishlatadi.
 * Faqat fon oqimida chaqiring.
 */
object Recognizer {
    private var tess: TessBaseAPI? = null
    private var tessFailed = false

    fun load(ctx: Context, uri: Uri, maxSide: Int = 2600): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val side = maxOf(info.size.width, info.size.height)
            if (side > maxSide) {
                val k = maxSide.toFloat() / side
                dec.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
            }
        }.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }

    fun run(ctx: Context, bmp: Bitmap): List<Tok> = mlkit(bmp) + tesseract(ctx, bmp)

    private fun mlkit(bmp: Bitmap): List<Tok> = try {
        val text = Tasks.await(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bmp, 0)))
        text.textBlocks.flatMap { it.lines }.flatMap { line ->
            mergeNumbers(line.elements.mapNotNull { e -> e.boundingBox?.let { Tok(e.text, it, 'M') } })
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun ensureTess(ctx: Context): TessBaseAPI? {
        if (tess != null || tessFailed) return tess
        val dir = File(ctx.filesDir, "tesseract")
        val data = File(dir, "tessdata").apply { mkdirs() }
        for (lang in listOf("rus", "eng")) {
            val f = File(data, "$lang.traineddata")
            try {
                ctx.assets.open("tessdata/$lang.traineddata").use { input ->
                    val size = input.available().toLong()
                    if (!f.exists() || (size > 0 && f.length() != size)) f.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                // til fayli yo'q — Tesseract'siz ishlaymiz
            }
        }
        val t = TessBaseAPI()
        val ok = runCatching { t.init(dir.absolutePath, "rus+eng") }.getOrDefault(false)
        if (!ok) {
            t.recycle(); tessFailed = true; return null
        }
        t.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
        tess = t
        return t
    }

    private fun tesseract(ctx: Context, bmp: Bitmap): List<Tok> {
        val t = ensureTess(ctx) ?: return emptyList()
        return try {
            t.setImage(bmp)
            t.getUTF8Text()
            val out = mutableListOf<Tok>()
            val it = t.getResultIterator() ?: return emptyList()
            it.begin()
            val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
            do {
                val w = it.getUTF8Text(level)?.trim()
                val r = it.getBoundingRect(level)
                if (!w.isNullOrEmpty() && r != null) out += Tok(w, Rect(r), 'T')
            } while (it.next(level))
            it.delete()
            t.clear()
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private val reInt = Regex("^\\d+$")
    private val reIntSep = Regex("^\\d+[.,]$")
    private val reSepInt = Regex("^[.,]\\d+$")

    /** "60" "," "8" → "60,8" — qo'lyozmada vergul alohida bo'lak bo'lib qolishi mumkin. */
    fun mergeNumbers(els: List<Tok>): List<Tok> {
        val out = mutableListOf<Tok>()
        for (e in els) {
            val last = out.lastOrNull()
            val close = last != null && e.r.left - last.r.right < last.r.height()
            val joinable = last != null && (
                (reIntSep.matches(last.text) && reInt.matches(e.text)) ||
                    (reInt.matches(last.text) && (reSepInt.matches(e.text) || e.text == "," || e.text == "."))
                )
            if (last != null && close && joinable) {
                out[out.lastIndex] = Tok(last.text + e.text, Rect(last.r).apply { union(e.r) }, last.src)
            } else out += e
        }
        return out
    }
}
