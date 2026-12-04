package uz.faktura.didox

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** Fakturani yuborishdan oldin tekshiradi: balans, rekvizitlar, sanalar, dublikatlar va boshqalar. */
object Checks {

    enum class Level { ERROR, WARN, INFO }

    class Issue(val level: Level, val text: String)

    private fun tol(x: BigDecimal) = maxOf(BigDecimal.ONE, x.abs() * BigDecimal("0.001"))
    private fun near(a: BigDecimal, b: BigDecimal) = (a - b).abs() <= tol(b)

    fun run(inv: Invoice, store: Store, forSend: Boolean = false): List<Issue> {
        val out = mutableListOf<Issue>()
        fun err(s: String) { out += Issue(Level.ERROR, s) }
        fun warn(s: String) { out += Issue(Level.WARN, s) }
        fun info(s: String) { out += Issue(Level.INFO, s) }

        inv.notes.forEach { warn(it) }

        // ---- Rekvizitlar ----
        if (inv.no.isBlank()) err("Faktura raqami kiritilmagan.")
        val tin = inv.buyerTin.trim()
        if (tin.isEmpty()) err("Xaridor INN kiritilmagan.")
        else if (!Regex("^\\d{9}$|^\\d{14}$").matches(tin)) err("Xaridor INN 9 (yoki JShShIR 14) raqamdan iborat bo'lishi kerak: «$tin».")
        if (tin.isNotEmpty() && tin == store.tin) err("Xaridor INN sotuvchi INN bilan bir xil ($tin).")
        if (inv.sellerTinRead.isNotEmpty() && inv.sellerTinRead != store.tin)
            warn("Fakturada sotuvchi INN ${inv.sellerTinRead}, sozlamalardagi INN esa ${store.tin}. Faktura sizning korxonangizdan yozilganmi?")
        if (inv.buyerVatStatus != null && inv.buyerVatStatus != 20 && Money.totals(inv.lines).vat.signum() > 0)
            warn("Xaridor QQS to'lovchisi sifatida faol emas (holat ${inv.buyerVatStatus}). QQS bilan faktura qabul qilinmasligi mumkin.")

        // ---- Sanalar ----
        val date = runCatching { LocalDate.parse(inv.date) }.getOrNull()
        if (date == null) err("Faktura sanasi noto'g'ri: «${inv.date}».")
        else {
            if (date.isAfter(LocalDate.now())) warn("Faktura sanasi kelajakda: ${inv.date}.")
            if (date.isBefore(LocalDate.now().minusDays(30))) warn("Faktura sanasi 30 kundan eski: ${inv.date}.")
        }
        val cdate = runCatching { LocalDate.parse(inv.contractDate) }.getOrNull()
        if (inv.contractNo.isNotBlank() && cdate == null) warn("Shartnoma sanasi kiritilmagan.")
        if (date != null && cdate != null && cdate.isAfter(date)) warn("Shartnoma sanasi (${inv.contractDate}) faktura sanasidan keyin.")

        // ---- Dublikat ----
        val h = store.history()
        for (i in 0 until h.length()) {
            val o = h.getJSONObject(i)
            if (o.optString("no") == inv.no.trim() && inv.no.isNotBlank() && o.optString("buyerTin", tin) == tin) {
                warn("№ ${inv.no} raqamli faktura ${o.optString("date")} sanasida allaqachon yuborilgan.")
                break
            }
        }

        // ---- Qatorlar ----
        val filled = inv.lines.filter { Money.row(it) != null }
        if (filled.isEmpty()) err("Hech bir mahsulotga miqdor kiritilmagan.")
        val names = mutableMapOf<String, Int>()
        inv.lines.forEachIndexed { i, l ->
            val n = i + 1
            val r = Money.row(l)
            val label = "$n-qator (${l.product.name.take(30)})"
            if (l.qty.isNotBlank() && Money.num(l.qty) == null) err("$label: miqdor son emas: «${l.qty}».")
            if (l.qty.isNotBlank() && Money.num(l.product.price) == null) err("$label: narx kiritilmagan.")
            if (r == null) return@forEachIndexed
            if (r.qty.scale() > 3 && r.qty.stripTrailingZeros().scale() > 3) warn("$label: miqdorda 3 xonadan ko'p kasr.")
            if (l.uncertain) warn("$label: miqdor «${l.qty}» vergulsiz o'qildi — «${l.qty.dropLast(1)},${l.qty.last()}» emasmi?")
            l.readSum?.let { if (!near(r.sum, it)) err("$label: ${Money.f(r.qty)} × ${Money.f(r.price)} = ${Money.f(r.sum)}, fakturada esa ${Money.f(it)} (farq ${Money.f(it - r.sum)}).") }
            l.readVat?.let { if (!near(r.vat, it)) err("$label: QQS ${Money.f(r.rate)}% = ${Money.f(r.vat)}, fakturada esa ${Money.f(it)}.") }
            l.readTotal?.let { if (!near(r.total, it)) err("$label: QQS bilan jami ${Money.f(r.total)}, fakturada esa ${Money.f(it)}.") }
            l.templatePrice?.let { tp ->
                val p = Money.num(tp)
                if (p != null && p.compareTo(r.price) != 0) warn("$label: narx ${Money.f(r.price)}, shablonda ${Money.f(p)}.")
            }
            if (l.isNew) info("$label: shablonda yo'q, rasmdan qo'shildi.")
            if (r.rate.compareTo(BigDecimal.ZERO) != 0 && r.rate.compareTo(BigDecimal(12)) != 0)
                info("$label: QQS stavkasi ${Money.f(r.rate)}% (odatdagi stavka 12%).")
            if (forSend && (l.product.ikpu.isBlank() || l.product.packageCode.isBlank()))
                warn("$label: IKPU yoki qadoq kodi yo'q — Didox'da to'ldirish kerak bo'ladi.")
            val key = Parser.norm(l.product.name)
            names[key] = (names[key] ?: 0) + 1
            if (names[key] == 2) warn("$label: bu mahsulot fakturada ikki marta uchraydi.")
        }

        // ---- Jami summa (fakturada yozilgan) ----
        val t = Money.totals(inv.lines)
        if (inv.readTotals.isNotEmpty() && filled.isNotEmpty()) {
            val expected = listOf(t.sum, t.total, t.vat)
            val bad = inv.readTotals.filter { rt -> expected.none { near(it, rt) } }
            for (rt in bad) {
                val ref = if ((rt - t.total).abs() < (rt - t.sum).abs()) t.total else t.sum
                val what = if (ref == t.total) "QQS bilan" else "QQSsiz"
                val diff = rt - ref
                err("Jami mos emas: fakturada ${Money.f(rt)}, qatorlar bo'yicha $what ${Money.f(ref)} (farq ${Money.f(diff)}).")
                // Fakturadagi jamilar o'zaro mosmi? (masalan 7 101 250 × 1,06 = 7 527 325)
                if (inv.readTotals.size >= 2 && ref == t.sum) {
                    val rates = filled.mapNotNull { Money.row(it)?.rate }.distinct()
                    if (rates.size == 1) {
                        val k = BigDecimal.ONE + rates[0] / BigDecimal(100)
                        if (inv.readTotals.any { near(Money.r2(rt * k), it) })
                            info("Fakturadagi jamilar o'zaro to'g'ri (${Money.f(rt)} + ${Money.f(rates[0])}% QQS), demak qatorlardan birida miqdor yoki narx boshqacha.")
                    }
                }
                // Qaysi qator farqni tushuntiradi?
                if (ref == t.sum) for ((i, l) in inv.lines.withIndex()) {
                    val p = Money.num(l.product.price) ?: continue
                    if (p.signum() == 0) continue
                    val dq = diff.divide(p, 6, RoundingMode.HALF_UP)
                    val dq10 = dq * BigDecimal.TEN
                    if ((dq10 - dq10.setScale(0, RoundingMode.HALF_UP)).abs() < BigDecimal("0.001") && dq.abs() > BigDecimal("0.05")) {
                        val cur = Money.num(l.qty) ?: BigDecimal.ZERO
                        info("Ehtimol ${i + 1}-qatorda (${l.product.name.take(25)}) miqdor ${Money.f(cur)} emas, ${Money.f(cur + dq)} bo'lishi kerak.")
                    }
                }
            }
        }
        return out
    }

    fun hasErrors(list: List<Issue>) = list.any { it.level == Level.ERROR }
}
