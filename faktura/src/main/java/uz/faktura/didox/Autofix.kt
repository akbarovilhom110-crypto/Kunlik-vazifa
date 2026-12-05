package uz.faktura.didox

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * O'qilgan fakturadagi nomuvofiqliklarni avtomatik tuzatadi va har bir tuzatishni xabar qiladi.
 * Faqat aniq isbotlanadigan holatlar tuzatiladi (masalan, fakturadagi summa miqdorni tasdiqlasa).
 * Har bir tuzatishni foydalanuvchi bir bosishda qaytarishi mumkin.
 */
object Autofix {

    private fun tol(x: BigDecimal) = maxOf(BigDecimal.ONE, x.abs() * BigDecimal("0.001"))
    private fun near(a: BigDecimal, b: BigDecimal) = (a - b).abs() <= tol(b)
    private fun plain(x: BigDecimal) = x.stripTrailingZeros().toPlainString().replace('.', ',')
    private fun f(x: BigDecimal) = Money.f(x)

    /** a ni b ga bo'lib, ko'pi bilan `scale` xonali "toza" son chiqsa — qaytaradi. */
    private fun cleanDiv(a: BigDecimal, b: BigDecimal, scale: Int): BigDecimal? {
        if (b.signum() == 0) return null
        val q = a.divide(b, 6, RoundingMode.HALF_UP)
        val r = q.setScale(scale, RoundingMode.HALF_UP)
        return if ((q - r).abs() < BigDecimal("0.0005") && near(r * b, a)) r.stripTrailingZeros() else null
    }

    /** Ikki satr orasidagi farq qiluvchi belgilar soni (taxminiy o'xshashlik). */
    private fun diffChars(a: String, b: String): Int {
        val x = a.filter { it.isDigit() }; val y = b.filter { it.isDigit() }
        if (x.length != y.length) return maxOf(x.length, y.length)
        return x.zip(y).count { (p, q) -> p != q }
    }

    /** "608" → ["60,8", "6,08"] */
    private fun commaOptions(q: String): List<String> {
        val d = q.filter { it.isDigit() }
        if (d.length < 2) return emptyList()
        return (1..minOf(3, d.length - 1)).map { k -> d.dropLast(k) + "," + d.takeLast(k) }
    }

    fun run(inv: Invoice) {
        // 0) OCR paytidagi INN tuzatishlari va boshqa eslatmalarni tuzatish ro'yxatiga ko'chirish
        val moved = inv.notes.filter { it.contains("tuzatildi") }
        moved.forEach { inv.fixes += Fix(it, null) }
        inv.notes.removeAll(moved)

        inv.lines.forEachIndexed { i, l ->
            val n = i + 1
            val label = "$n-qator (${l.product.name.take(28)})"
            val price = Money.num(l.product.price)
            val qty = Money.num(l.qty)

            // 1) Vergulsiz o'qilgan miqdor: fakturadagi summa yoki narx bo'yicha vergul joyini aniqlash
            if (l.uncertain && price != null) {
                val sum = l.readSum
                val opt = commaOptions(l.qty).firstOrNull { o -> sum != null && near(Money.r2(Money.num(o)!! * price), sum) }
                if (opt != null) {
                    val old = l.qty
                    l.qty = opt; l.uncertain = false
                    inv.fixes += Fix("$label: miqdor «$old» → «$opt» (vergul o'qilmagan edi; fakturadagi summa ${f(sum!!)} buni tasdiqlaydi).") {
                        l.qty = old; l.uncertain = true
                    }
                }
            }

            // 2) Miqdor × narx fakturadagi summaga to'g'ri kelmasa — qaysi biri xato o'qilganini aniqlash
            val q2 = Money.num(l.qty)
            val sum = l.readSum
            if (price != null && q2 != null && sum != null && !near(Money.r2(q2 * price), sum)) {
                val newQty = cleanDiv(sum, price, 3)
                val newPrice = cleanDiv(sum, q2, 2)
                val tp = l.templatePrice?.let { Money.num(it) }
                when {
                    // narx shablondagiga teng bo'lib chiqsa — narx xato o'qilgan
                    newPrice != null && tp != null && newPrice.compareTo(tp) == 0 -> {
                        val old = l.product.price
                        l.product.price = plain(newPrice)
                        inv.fixes += Fix("$label: narx ${f(price)} → ${f(newPrice)} (shablon narxi va fakturadagi summa ${f(sum)} bilan mos).") { l.product.price = old }
                    }
                    newQty != null && (newPrice == null || diffChars(l.qty, plain(newQty)) <= diffChars(l.product.price, plain(newPrice))) -> {
                        val old = l.qty
                        l.qty = plain(newQty)
                        inv.fixes += Fix("$label: miqdor «$old» → «${plain(newQty)}» (fakturadagi summa ${f(sum)} ÷ narx ${f(price)}).") { l.qty = old }
                    }
                    newPrice != null -> {
                        val old = l.product.price
                        l.product.price = plain(newPrice)
                        inv.fixes += Fix("$label: narx ${f(price)} → ${f(newPrice)} (fakturadagi summa ${f(sum)} ÷ miqdor ${plain(q2)}).") { l.product.price = old }
                    }
                }
            }

            // 3) QQS stavkasi: fakturadagi QQS summasi boshqa stavkani ko'rsatsa
            val r = Money.row(l)
            val vat = l.readVat
            if (r != null && vat != null && r.sum.signum() > 0 && !near(r.vat, vat)) {
                val rate = vat.multiply(BigDecimal(100)).divide(r.sum, 2, RoundingMode.HALF_UP)
                val std = listOf(0, 12, 15, 20, 10, 6).map { BigDecimal(it) }
                    .firstOrNull { (it - rate).abs() <= BigDecimal("0.05") }
                if (std != null) {
                    val old = l.product.vatRate
                    l.product.vatRate = std.toPlainString()
                    inv.fixes += Fix("$label: QQS stavkasi $old% → ${std.toPlainString()}% (fakturadagi QQS ${f(vat)}).") { l.product.vatRate = old }
                }
            }

            // 4) Narx shablondagidan bitta raqamga farq qilsa — OCR xatosi (33600 → 33500)
            val p3 = Money.num(l.product.price)
            val tp = l.templatePrice?.let { Money.num(it) }
            if (p3 != null && tp != null && p3.compareTo(tp) != 0 && l.readSum == null &&
                diffChars(plain(p3), plain(tp)) == 1
            ) {
                val old = l.product.price
                l.product.price = l.templatePrice!!
                inv.fixes += Fix("$label: narx ${f(p3)} → ${f(tp)} (rasmda bitta raqam xato o'qilgan, shablon narxi olindi).") { l.product.price = old }
            }

            // 5) O'lchov birligi
            if (l.product.unit.lowercase() in setOf("kr", "кr", "kг", "kg")) {
                val old = l.product.unit
                l.product.unit = "кг"
                if (old != "кг") inv.fixes += Fix("$label: o'lchov «$old» → «кг».") { l.product.unit = old }
            }
        }

        // 6) Jami summa mos kelmasa — vergulsiz o'qilgan miqdorlar kombinatsiyasini sinab ko'rish
        val totals = inv.readTotals
        if (totals.isNotEmpty()) {
            val t0 = Money.totals(inv.lines)
            val ok0 = totals.any { near(t0.sum, it) || near(t0.total, it) }
            val unc = inv.lines.filter { it.uncertain }.take(3)
            if (!ok0 && unc.isNotEmpty()) {
                val originals = unc.map { it.qty }
                val options = unc.map { listOf(it.qty) + commaOptions(it.qty) }
                var found: List<String>? = null
                fun search(k: Int, cur: MutableList<String>) {
                    if (found != null) return
                    if (k == unc.size) {
                        unc.forEachIndexed { j, l -> l.qty = cur[j] }
                        val t = Money.totals(inv.lines)
                        if (totals.any { near(t.sum, it) || near(t.total, it) }) found = cur.toList()
                        return
                    }
                    for (o in options[k]) { cur += o; search(k + 1, cur); cur.removeAt(cur.lastIndex) }
                }
                search(0, mutableListOf())
                val sol = found
                if (sol != null) {
                    unc.forEachIndexed { j, l ->
                        l.qty = sol[j]
                        if (sol[j] != originals[j]) {
                            l.uncertain = false
                            val old = originals[j]
                            val idx = inv.lines.indexOf(l) + 1
                            inv.fixes += Fix("$idx-qator: miqdor «$old» → «${sol[j]}» (fakturadagi jami summaga moslab).") { l.qty = old; l.uncertain = true }
                        }
                    }
                } else unc.forEachIndexed { j, l -> l.qty = originals[j] }
            }
        }

        // 7) Takroriy qatorlar (bir mahsulot ikki marta o'qilgan, miqdor ham bir xil) — birini olib tashlash
        val seen = mutableMapOf<String, Line>()
        val dup = mutableListOf<Line>()
        for (l in inv.lines) {
            if (l.qty.isBlank()) continue
            val key = Parser.norm(l.product.name) + "|" + l.qty + "|" + l.product.price
            if (seen.containsKey(key)) dup += l else seen[key] = l
        }
        for (d in dup) {
            val idx = inv.lines.indexOf(d)
            inv.lines.remove(d)
            inv.fixes += Fix("${idx + 1}-qator «${d.product.name.take(28)}» ikki marta o'qilgan edi — takrori olib tashlandi.") {
                inv.lines.add(minOf(idx, inv.lines.size), d)
            }
        }
    }
}
