package uz.faktura.didox

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Qog'oz fakturadan qo'lda yozilgan miqdorlarni topadi.
 * G'oya: shablondagi narxlar (36 000, 32 500 ...) bosma bo'lgani uchun aniq o'qiladi.
 * Har bir narx topilgan qatorda, narxdan chapdagi eng yaqin son — miqdor.
 */
object Ocr {

    class Result(val qty: Map<Int, String>, val uncertain: Set<Int>, val number: String?, val found: Int)

    class El(val text: String, val r: Rect)

    fun run(ctx: Context, uri: Uri, prices: List<String>, cb: (Result?, String?) -> Unit) {
        val img = try {
            InputImage.fromFilePath(ctx, uri)
        } catch (e: Exception) {
            cb(null, e.message); return
        }
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(img)
            .addOnSuccessListener { t ->
                val lines = t.textBlocks.flatMap { it.lines }.map { l ->
                    l.elements.mapNotNull { e -> e.boundingBox?.let { El(e.text, it) } }
                }
                cb(parse(lines, prices), null)
            }
            .addOnFailureListener { cb(null, it.message) }
    }

    private fun digits(s: String) = s.filter { it.isDigit() }

    private fun vOverlap(a: Rect, b: Rect): Boolean {
        val o = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return o > 0.4 * minOf(a.height(), b.height())
    }

    private val reInt = Regex("^\\d+$")
    private val reIntSep = Regex("^\\d+[.,]$")
    private val reSepInt = Regex("^[.,]\\d+$")

    /** "60" "," "8" → "60,8" — qo'lyozmada vergul alohida bo'lak bo'lib qolishi mumkin. */
    private fun merge(els: List<El>): List<El> {
        val out = mutableListOf<El>()
        for (e in els) {
            val last = out.lastOrNull()
            val close = last != null && e.r.left - last.r.right < last.r.height()
            val joinable = last != null && (
                (reIntSep.matches(last.text) && reInt.matches(e.text)) ||
                    (reInt.matches(last.text) && (reSepInt.matches(e.text) || e.text == "," || e.text == "."))
                )
            if (last != null && close && joinable) {
                out[out.lastIndex] = El(last.text + e.text, Rect(last.r).apply { union(e.r) })
            } else out += e
        }
        return out
    }

    private class Win(val r: Rect)

    fun parse(lines: List<List<El>>, prices: List<String>): Result {
        val targets = prices.map { digits(Money.num(it)?.toBigInteger()?.toString() ?: it) }

        // 1) Narxlarni topish (1–3 ketma-ket bo'lak: "32" "500" yoki "32500")
        val wins = mutableMapOf<String, MutableList<Win>>()
        val targetSet = targets.toSet()
        for (els in lines) {
            for (i in els.indices) {
                var acc = ""
                val r = Rect(els[i].r)
                for (j in i until minOf(els.size, i + 3)) {
                    val e = els[j]
                    if (e.text.any { it.isLetter() }) break
                    acc += digits(e.text)
                    if (j > i) r.union(e.r)
                    if (acc in targetSet) wins.getOrPut(acc) { mutableListOf() }.add(Win(Rect(r)))
                }
            }
        }

        // 2) Har bir shablon qatoriga yuqoridan pastga tartibda narx joyini biriktirish
        val used = mutableListOf<Win>()
        val rowRects = arrayOfNulls<Rect>(targets.size)
        var lastY = Int.MIN_VALUE
        targets.forEachIndexed { i, p ->
            val w = wins[p].orEmpty()
                .filter { c -> used.none { it === c } && c.r.centerY() > lastY }
                .minByOrNull { it.r.centerY() } ?: return@forEachIndexed
            used += w
            lastY = w.r.centerY()
            rowRects[i] = w.r
        }

        // 3) Narxdan chapdagi eng yaqin sonni miqdor deb olish
        val tokens = lines.flatMap { merge(it) }
            .filter { t -> used.none { Rect.intersects(it.r, t.r) } }
        val numRe = Regex("^\\d{1,4}([.,]\\d{1,3})?$")
        val qty = mutableMapOf<Int, String>()
        val unc = mutableSetOf<Int>()
        rowRects.forEachIndexed { i, pr ->
            if (pr == null) return@forEachIndexed
            val c = tokens.filter {
                val tx = it.text.trim().trimEnd('.', ',')
                numRe.matches(tx) &&
                    it.r.right <= pr.left + pr.width() / 4 &&
                    pr.left - it.r.right < pr.width() * 3 &&
                    vOverlap(it.r, pr)
            }.maxByOrNull { it.r.right } ?: return@forEachIndexed
            val v = c.text.trim().trimEnd('.', ',').replace('.', ',')
            // Vergulsiz 3+ raqam: vergul o'qilmay qolgan bo'lishi mumkin (608 → 60,8)
            if (!v.contains(',') && v.length >= 3) unc += i
            qty[i] = v
        }

        // 4) Faktura raqami: "№" belgisidan o'ngdagi son
        val all = lines.flatMap { merge(it) }
        var number: String? = null
        val noEl = all.firstOrNull { it.text.contains('№') }
        if (noEl != null) {
            val inline = digits(noEl.text.substringAfter('№'))
            number = if (inline.length >= 2) inline else all.filter {
                Regex("^\\d{2,8}$").matches(it.text) && it.r.left >= noEl.r.right - 5 && vOverlap(it.r, noEl.r)
            }.minByOrNull { it.r.left }?.text
        }

        return Result(qty, unc, number, rowRects.count { it != null })
    }
}
