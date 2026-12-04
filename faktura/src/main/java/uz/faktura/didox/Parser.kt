package uz.faktura.didox

import android.graphics.Rect
import java.math.BigDecimal
import java.time.LocalDate

/**
 * OCR natijasidan fakturani yig'adi: sotuvchi/xaridor INN va nomi, raqam, sana, shartnoma,
 * jadval qatorlari (nomi, o'lchov, miqdor, narx, summa, QQS) va "Jami" qatori.
 * Didox/Hippo bosma ESF'lari va qog'oz schyot-fakturalar (1C shakli) uchun mo'ljallangan.
 */
object Parser {

    class Row(
        val name: String,
        val unit: String,
        val qty: String?,
        val qtyUncertain: Boolean,
        val price: BigDecimal?,
        val sum: BigDecimal?,
        val rate: BigDecimal?,
        val vat: BigDecimal?,
        val total: BigDecimal?,
        val ikpu: String
    )

    class Doc {
        var no = ""
        var date = ""
        var contractNo = ""
        var contractDate = ""
        var sellerTin = ""
        var buyerTin = ""
        var sellerName = ""
        var buyerName = ""
        val rows = mutableListOf<Row>()
        var totals: List<BigDecimal> = emptyList()
        val notes = mutableListOf<String>()
    }

    private fun cy(r: Rect) = (r.top + r.bottom) / 2
    private fun cx(r: Rect) = (r.left + r.right) / 2

    fun vOverlap(a: Rect, b: Rect): Boolean {
        val o = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return o > 0.4 * minOf(a.height(), b.height())
    }

    private fun hasLetter(s: String) = s.any { it.isLetter() }
    private fun digits(s: String) = s.filter { it.isDigit() }

    private val UNITS = setOf(
        "кг", "kg", "кr", "kr", "шт", "дона", "dona", "л", "литр", "litr", "м", "метр", "тонна", "tonna",
        "т", "упак", "пачка", "кор", "коробка", "блок", "м2", "м3", "компл", "услуга", "xizmat", "г", "гр"
    )

    private fun isUnit(s: String) = s.lowercase().trim('.', ',', '|', '[', ']', '(', ')') in UNITS

    /** Bir xil joydagi ikki OCR natijasidan sonlar uchun ML Kit'nikini afzal ko'radi. */
    private fun numericTokens(toks: List<Tok>): List<Tok> {
        val m = toks.filter { it.src == 'M' && !hasLetter(it.text) && digits(it.text).isNotEmpty() }
        val t = toks.filter {
            it.src == 'T' && !hasLetter(it.text) && digits(it.text).isNotEmpty() &&
                m.none { x -> Rect.intersects(x.r, it.r) }
        }
        return m + t
    }

    /** Bir qatordagi "36" "000" kabi uch xonali guruhlarni bitta songa birlashtiradi. */
    private fun joinGroups(sorted: List<Tok>): List<Tok> {
        val out = mutableListOf<Tok>()
        for (e in sorted) {
            val last = out.lastOrNull()
            val t = e.text.trim('|', '[', ']', '(', ')')
            if (last != null && Regex("^\\d{3}([.,]\\d{1,2})?$").matches(t) &&
                Regex("^\\d{1,3}( \\d{3})*$").matches(last.text) &&
                e.r.left - last.r.right < last.r.height() * 1.2
            ) {
                out[out.lastIndex] = Tok(last.text + " " + t, Rect(last.r).apply { union(e.r) }, last.src)
            } else out += Tok(t, e.r, e.src)
        }
        return out
    }

    fun parse(toks: List<Tok>, knownTins: Set<String>): Doc {
        val d = Doc()
        if (toks.isEmpty()) return d
        val words = toks.filter { it.src == 'T' }
        val height = toks.maxOf { it.r.bottom }

        // ---- Jadval chegaralari ----
        val headTok = words.firstOrNull { Regex("(?i)наименован|товар|nomi|mahsulot").containsMatchIn(it.text) }
        val totalTok = words.filter { Regex("(?i)^(всего|итого|jami|жами)").containsMatchIn(it.text) }
            .filter { headTok == null || it.r.top > headTok.r.bottom }
            .minByOrNull { it.r.top }
        val tableTop = headTok?.r?.bottom ?: (height / 3)
        val tableBottom = totalTok?.r?.top ?: height

        // ---- Sarlavha: INN, nomlar ----
        val top = toks.filter { it.r.bottom <= tableTop }
        val sellerLbl = words.firstOrNull { Regex("(?i)поставщик|продавец|sotuvchi|yetkazib").containsMatchIn(it.text) && it.r.bottom <= tableTop }
        val buyerLbl = words.firstOrNull { Regex("(?i)покупател|xaridor|харидор|сотиб").containsMatchIn(it.text) && it.r.bottom <= tableTop }

        class TinTok(val tin: String, val r: Rect, val src: Char)
        val tinToks = mutableListOf<TinTok>()
        for (t in top.sortedBy { if (it.src == 'M') 0 else 1 }) {
            val ds = digits(t.text)
            if (ds.length != 9 && ds.length != 14) continue
            if (t.text.count { it.isDigit() } < t.text.length - 4 && hasLetter(t.text) &&
                !Regex("(?i)инн|stir|inn").containsMatchIn(t.text)
            ) continue
            if (tinToks.any { Rect.intersects(it.r, t.r) }) continue
            tinToks += TinTok(ds, t.r, t.src)
        }
        // INN yoki ПИНФЛ — "ИНН" yozuvi bor qatordagilar ustun
        val innLabels = words.filter { Regex("(?i)^(инн|stir|inn)").containsMatchIn(it.text) }
        val labeled = tinToks.filter { tt -> innLabels.any { vOverlap(it.r, tt.r) && it.r.right <= tt.r.left + 10 } }
        val pool = if (labeled.size >= 2) labeled else tinToks
        fun side(tt: TinTok): Int = when {
            sellerLbl != null && buyerLbl != null ->
                if (Math.abs(cx(tt.r) - cx(sellerLbl.r)) <= Math.abs(cx(tt.r) - cx(buyerLbl.r))) 0 else 1
            else -> -1
        }
        var seller: TinTok? = null
        var buyer: TinTok? = null
        if (sellerLbl != null && buyerLbl != null) {
            seller = pool.filter { side(it) == 0 }.minByOrNull { it.r.top }
            buyer = pool.filter { side(it) == 1 }.minByOrNull { it.r.top }
        }
        if (seller == null || buyer == null) {
            val distinct = pool.distinctBy { it.tin }.sortedBy { it.r.left }
            if (distinct.size >= 2) {
                if (seller == null) seller = distinct.first()
                if (buyer == null) buyer = distinct.last()
            } else if (distinct.size == 1 && buyer == null) buyer = distinct.first()
        }
        d.sellerTin = fixTin(seller?.tin ?: "", knownTins, d.notes, "Sotuvchi")
        d.buyerTin = fixTin(buyer?.tin ?: "", knownTins, d.notes, "Xaridor")

        fun nameAfter(lbl: Tok?): String {
            if (lbl == null) return ""
            val w = words.filter { it !== lbl && vOverlap(it.r, lbl.r) && it.r.left > lbl.r.right - 5 }
                .sortedBy { it.r.left }
            val out = mutableListOf<String>()
            for (x in w) {
                if (out.isNotEmpty() && x.r.left - (w[w.indexOf(x) - 1].r.right) > lbl.r.height() * 4) break
                if (Regex("(?i)^(покупател|поставщик|адрес|инн)").containsMatchIn(x.text)) break
                out += x.text
            }
            return out.joinToString(" ").replace(Regex("[“”«»]"), "\"").trim()
        }
        d.sellerName = nameAfter(sellerLbl)
        d.buyerName = nameAfter(buyerLbl)

        // ---- Raqam ----
        val noTok = top.filter { it.text.contains('№') }.minByOrNull { it.r.top }
        if (noTok != null) {
            val inline = digits(noTok.text.substringAfter('№'))
            d.no = if (inline.length >= 2 && !noTok.text.contains('/')) inline else {
                val right = numericTokens(top).filter {
                    vOverlap(it.r, noTok.r) && it.r.left >= noTok.r.right - 5 && it.r.left - noTok.r.right < noTok.r.height() * 12
                }.sortedBy { it.r.left }
                val m = right.filter { it.src == 'M' }
                (if (m.isNotEmpty()) m else right).take(3).joinToString("") { digits(it.text) }
            }
        }

        // ---- Shartnoma: "по договору №2024/06 от 17.06.2024" ----
        val contractLbl = words.firstOrNull { Regex("(?i)договор|shartnoma|шартнома").containsMatchIn(it.text) && it.r.bottom <= tableTop }
        if (contractLbl != null) {
            val rowToks = top.filter { vOverlap(it.r, contractLbl.r) && it.r.left > contractLbl.r.left }.sortedBy { it.r.left }
            val text = rowToks.filter { it.src == 'T' }.joinToString(" ") { it.text }
            Regex("№\\s*([\\w/\\-.]+)").find(text)?.let { d.contractNo = it.groupValues[1].trimEnd('.') }
            Regex("(\\d{2})[./](\\d{2})[./](\\d{4})").find(text)?.let { m ->
                d.contractDate = isoDate(m.groupValues[3], m.groupValues[2], m.groupValues[1])
            }
        }

        // ---- Sana: dd.mm.yyyy yoki qo'lyozma "03" "12" "2026" ----
        val dateRe = Regex("(\\d{2})[./](\\d{2})[./](\\d{4})")
        val dateTok = top.filter { t -> contractLbl == null || !vOverlap(t.r, contractLbl.r) }
            .firstOrNull { dateRe.containsMatchIn(it.text) }
        if (dateTok != null) {
            val m = dateRe.find(dateTok.text)!!
            d.date = isoDate(m.groupValues[3], m.groupValues[2], m.groupValues[1])
        } else {
            val years = numericTokens(top).filter { Regex("^\"?20\\d{2}").containsMatchIn(it.text) }
                .filter { contractLbl == null || !vOverlap(it.r, contractLbl.r) }
            for (y in years) {
                val left = numericTokens(top).filter {
                    vOverlap(it.r, y.r) && it.r.right <= y.r.left + 5 && digits(it.text).length in 1..2
                }.sortedBy { it.r.left }.takeLast(2)
                if (left.size == 2) {
                    d.date = isoDate(digits(y.text).take(4), digits(left[1].text), digits(left[0].text))
                    if (d.date.isNotEmpty()) break
                }
            }
        }

        // ---- Jadval qatorlari ----
        val body = toks.filter { cy(it.r) > tableTop && cy(it.r) < tableBottom }
        // Qatorlarga ajratish: token qatorning o'rtacha balandligiga yaqin bo'lsa — o'sha qator (zanjir bo'lib qo'shilib ketmasligi uchun)
        val rows = mutableListOf<MutableList<Tok>>()
        for (t in body.sortedBy { cy(it.r) }) {
            val row = rows.lastOrNull()
            if (row != null) {
                val mean = row.sumOf { cy(it.r) } / row.size
                val h = row.sumOf { it.r.height() } / row.size
                if (Math.abs(cy(t.r) - mean) < maxOf(h, t.r.height()) * 0.55) { row += t; continue }
            }
            rows += mutableListOf(t)
        }
        // Nom ustunining o'ng chegarasi: o'lchov birligi ustunining o'rtacha joyi
        val unitXs = rows.mapNotNull { r -> r.firstOrNull { it.src == 'T' && isUnit(it.text) }?.r?.left }.sorted()
        val unitX = if (unitXs.size >= 2) unitXs[unitXs.size / 2] else null
        val loose = mutableListOf<List<BigDecimal>>()
        for (r in rows) {
            val pr = parseRow(r, unitX)
            if (pr != null) d.rows += pr
            else {
                // Nomsiz, lekin katta sonlar bor qator — "Jami" bo'lishi mumkin (qo'lda yozilgan jami)
                val big = joinGroups(numericTokens(r).sortedBy { it.r.left }).mapNotNull { Money.amount(it.text) }
                    .filter { it >= BigDecimal(1000) }
                if (big.isNotEmpty() && d.rows.isNotEmpty()) loose += big
            }
        }

        // ---- Jami qatori ----
        if (loose.isNotEmpty()) d.totals = loose.last()
        if (d.totals.isEmpty() && totalTok != null) {
            val trow = toks.filter { Math.abs(cy(it.r) - cy(totalTok.r)) < totalTok.r.height() * 1.2 }
            d.totals = joinGroups(numericTokens(trow).sortedBy { it.r.left })
                .mapNotNull { Money.amount(it.text) }
                .filter { it >= BigDecimal(100) }
        }
        return d
    }

    private fun isoDate(y: String, m: String, d: String): String = try {
        LocalDate.of(y.toInt(), m.toInt(), d.toInt()).toString()
    } catch (e: Exception) {
        ""
    }

    /** OCR bitta raqamni xato o'qigan bo'lsa (314322614 → 311322614), ma'lum INN'ga tuzatadi. */
    private fun fixTin(tin: String, known: Set<String>, notes: MutableList<String>, who: String): String {
        if (tin.isEmpty() || tin in known) return tin
        val near = known.filter { it.length == tin.length && it.zip(tin).count { (a, b) -> a != b } == 1 }
        if (near.size == 1) {
            notes += "$who INN rasmda $tin deb o'qildi, ma'lum INN ${near[0]} ga tuzatildi — tekshiring."
            return near[0]
        }
        return tin
    }

    private fun parseRow(row: List<Tok>, unitX: Int?): Row? {
        val words = row.filter { it.src == 'T' && hasLetter(it.text) }.sortedBy { it.r.left }
        var nums = joinGroups(numericTokens(row).sortedBy { it.r.left })
        // IKPU (17 xona) va shtrix-kod (13 xona) — alohida
        val ikpu = nums.firstOrNull { digits(it.text).length == 17 }?.let { digits(it.text) } ?: ""
        nums = nums.filter { digits(it.text).length !in setOf(13, 14, 17) }
        val unitTok = words.firstOrNull { isUnit(it.text) }
        // Nom: o'lchov birligidan yoki birinchi pul summasidan chapdagi so'zlar
        val firstMoney = nums.firstOrNull { (Money.amount(it.text) ?: BigDecimal.ZERO) >= BigDecimal(100) }
        val nameEnd = unitTok?.r?.left ?: unitX ?: firstMoney?.r?.left ?: Int.MAX_VALUE
        val name = words.filter { it.r.right <= nameEnd + 5 && !isUnit(it.text) }
            .joinToString(" ") { it.text }
            .replace(Regex("^[^\\p{L}\\d]+"), "")
            .replace(Regex("[|\\[\\]]"), "")
            .trim()
        // Nomdan chapdagi tartib raqami (1, 2, 3 ...) hisobga olinmaydi
        val firstWordLeft = words.firstOrNull()?.r?.left ?: 0
        nums = nums.filter { it.r.left >= firstWordLeft - 5 || words.isEmpty() }
        val vals = nums.map { it to Money.amount(it.text) }.filter { it.second != null }.map { it.first to it.second!! }
        if (name.length < 2 && vals.none { it.second >= BigDecimal(100) }) return null
        if (name.length < 2) return null
        // Sarlavha raqamlari qatori (1 2 3 4 5 6 7 8) — o'tkazib yuboriladi
        if (vals.isNotEmpty() && vals.all { it.second <= BigDecimal(10) && it.second.scale() <= 0 } && words.size <= 2) return null

        var qty: Pair<Tok, BigDecimal>? = null
        var price: BigDecimal? = null
        var sum: BigDecimal? = null
        var rate: BigDecimal? = null
        var vat: BigDecimal? = null
        var total: BigDecimal? = null

        // 1) miqdor × narx = summa uchligini qidirish
        loop@ for (i in vals.indices) for (j in i + 1 until vals.size) for (k in j + 1 until vals.size) {
            val (a, b, c) = Triple(vals[i].second, vals[j].second, vals[k].second)
            val prod = a * b
            val tol = maxOf(BigDecimal.ONE, c * BigDecimal("0.002"))
            if ((prod - c).abs() <= tol) {
                qty = vals[i]; price = b; sum = c
                val rest = vals.drop(k + 1).map { it.second }
                rate = rest.firstOrNull { it <= BigDecimal(30) && it.scale() <= 0 }
                if (rate != null) {
                    val expVat = Money.r2(c * rate!! / BigDecimal(100))
                    vat = rest.firstOrNull { (it - expVat).abs() <= maxOf(BigDecimal.ONE, expVat * BigDecimal("0.01")) }
                        ?: rest.drop(rest.indexOf(rate!!) + 1).firstOrNull { it > BigDecimal(30) && it < c }
                    total = rest.firstOrNull { it > c }
                } else {
                    total = rest.firstOrNull { it > c }
                }
                break@loop
            }
        }
        // 2) summa yozilmagan (qo'lda to'ldiriladigan qog'oz): narx = birinchi katta son, miqdor — undan chapdagi son
        if (price == null) {
            val pIdx = vals.indexOfFirst { it.second >= BigDecimal(1000) }
            if (pIdx >= 0) {
                price = vals[pIdx].second
                if (pIdx > 0) qty = vals[pIdx - 1]
                val rest = vals.drop(pIdx + 1).map { it.second }
                rate = rest.firstOrNull { it <= BigDecimal(30) && it.scale() <= 0 }
                val big = rest.filter { it >= BigDecimal(100) }
                if (big.isNotEmpty()) sum = big[0]
                if (big.size >= 3) { vat = big[1]; total = big[2] }
                else if (big.size == 2) total = big[1]
            } else if (vals.isNotEmpty() && unitTok != null) {
                // narx o'qilmagan, faqat miqdor
                qty = vals.firstOrNull { it.first.r.left > unitTok.r.right - 5 }
            }
        }
        val qText = qty?.first?.text?.trim()?.trimEnd('.', ',')?.replace('.', ',')
        val unc = qText != null && !qText.contains(',') && qText.length >= 3 && qty!!.first.src == 'M' &&
            (price == null || sum == null)
        return Row(
            name, unitTok?.text?.lowercase()?.replace("kr", "кг")?.replace("кr", "кг") ?: "",
            qText, unc, price, sum, rate, vat, total, ikpu
        )
    }

    // ---------- Shablon bilan solishtirish ----------

    private val LAT2CYR = mapOf(
        'a' to 'а', 'e' to 'е', 'o' to 'о', 'p' to 'р', 'c' to 'с', 'y' to 'у', 'x' to 'х', 'k' to 'к',
        'm' to 'м', 't' to 'т', 'b' to 'в', 'h' to 'н', 'r' to 'г', 'n' to 'п', 'u' to 'и'
    )

    fun norm(s: String): String = s.lowercase()
        .replace(Regex("^(af|аf|ар|ае|аг)_"), "")
        .map { LAT2CYR[it] ?: it }
        .filter { it.isLetterOrDigit() }
        .joinToString("")

    fun similarity(a: String, b: String): Double {
        val x = norm(a); val y = norm(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        fun grams(s: String) = (0 until maxOf(1, s.length - 1)).map { s.substring(it, minOf(s.length, it + 2)) }
        val gx = grams(x).toMutableList(); val gy = grams(y)
        var hit = 0
        for (g in gy) { val i = gx.indexOf(g); if (i >= 0) { hit++; gx.removeAt(i) } }
        return 2.0 * hit / (grams(x).size + gy.size)
    }
}
