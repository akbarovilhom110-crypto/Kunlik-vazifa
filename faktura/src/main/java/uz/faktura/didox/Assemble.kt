package uz.faktura.didox

import android.net.Uri
import java.math.BigDecimal
import java.time.LocalDate

/** O'qilgan hujjatni shablon bilan birlashtirib, tahrirlanadigan fakturaga aylantiradi. */
object Assemble {

    /** Xaridor INN bo'yicha shablonni topadi; bir nechta bo'lsa — mahsulotlari eng ko'p mos kelganini. */
    fun pickTemplate(doc: Parser.Doc, templates: List<Template>): Template? {
        val byTin = templates.filter { doc.buyerTin.isNotEmpty() && it.buyerTin == doc.buyerTin }
        val pool = byTin.ifEmpty { if (doc.buyerTin.isEmpty()) templates else emptyList() }
        if (pool.isEmpty()) return null
        return pool.maxByOrNull { t -> score(doc.rows, t.products) }?.takeIf { byTin.isNotEmpty() || score(doc.rows, it.products) >= 2.0 }
    }

    private fun score(rows: List<Parser.Row>, products: List<Product>): Double =
        rows.sumOf { r -> products.maxOfOrNull { match(r, it) } ?: 0.0 }

    private fun match(r: Parser.Row, p: Product): Double {
        var s = Parser.similarity(r.name, p.name) * 2
        val pp = Money.num(p.price)
        if (r.price != null && pp != null && r.price.compareTo(pp) == 0) s += 1.0
        if (r.ikpu.isNotEmpty() && r.ikpu == p.ikpu) s += 2.0
        return s
    }

    fun build(doc: Parser.Doc, t: Template?, photo: Uri?, defaultVat: String): Invoice {
        val lines = mutableListOf<Line>()
        val used = mutableSetOf<Int>()
        if (t != null) {
            // Har bir shablon mahsulotiga eng mos o'qilgan qatorni biriktirish (tartib saqlanadi)
            val pairs = mutableListOf<Triple<Int, Int, Double>>()
            t.products.forEachIndexed { pi, p -> doc.rows.forEachIndexed { ri, r -> pairs += Triple(pi, ri, match(r, p)) } }
            val assign = mutableMapOf<Int, Int>()
            for ((pi, ri, s) in pairs.sortedByDescending { it.third }) {
                if (s < 1.0 || pi in assign || ri in used) continue
                assign[pi] = ri; used += ri
            }
            t.products.forEachIndexed { pi, p ->
                val r = assign[pi]?.let { doc.rows[it] }
                val prod = p.copy()
                val l = Line(prod, templatePrice = p.price)
                if (r != null) {
                    if (r.price != null) prod.price = r.price.stripTrailingZeros().toPlainString()
                    if (r.rate != null) prod.vatRate = r.rate.stripTrailingZeros().toPlainString()
                    if (r.ikpu.isNotEmpty() && prod.ikpu.isEmpty()) prod.ikpu = r.ikpu
                    fill(l, r)
                }
                lines += l
            }
        }
        // Shablonda yo'q qatorlar (yoki shablon umuman yo'q bo'lsa — hammasi)
        doc.rows.forEachIndexed { ri, r ->
            if (ri in used) return@forEachIndexed
            val prod = Product(
                name = r.name,
                price = r.price?.stripTrailingZeros()?.toPlainString() ?: "",
                unit = r.unit.ifBlank { "кг" },
                vatRate = r.rate?.stripTrailingZeros()?.toPlainString() ?: defaultVat,
                ikpu = r.ikpu
            )
            val l = Line(prod, isNew = t != null)
            fill(l, r)
            lines += l
        }
        val inv = Invoice(
            t?.id,
            doc.no.ifBlank { "" },
            doc.date.ifBlank { LocalDate.now().toString() },
            doc.contractNo.ifBlank { t?.contractNo ?: "" },
            doc.contractDate.ifBlank { t?.contractDate ?: "" },
            doc.buyerTin.ifBlank { t?.buyerTin ?: "" },
            t?.origin ?: 1,
            lines, photo
        )
        inv.buyerName = doc.buyerName.ifBlank { t?.buyerName ?: "" }
        inv.sellerTinRead = doc.sellerTin
        inv.sellerName = doc.sellerName
        inv.readTotals = doc.totals
        inv.notes += doc.notes
        if (doc.date.isBlank()) inv.notes += "Sana rasmdan o'qilmadi — bugungi sana qo'yildi."
        return inv
    }

    private fun fill(l: Line, r: Parser.Row) {
        if (!r.qty.isNullOrBlank()) {
            l.qty = r.qty
            l.fromOcr = true
            l.uncertain = r.qtyUncertain
        }
        l.readSum = r.sum
        l.readVat = r.vat
        l.readTotal = r.total
    }

    /** Shablondan bo'sh faktura (qo'lda to'ldirish uchun). */
    fun empty(t: Template): Invoice = Invoice(
        t.id, "", LocalDate.now().toString(), t.contractNo, t.contractDate, t.buyerTin, t.origin,
        t.products.map { Line(it.copy(), templatePrice = it.price) }.toMutableList(), null
    ).also { it.buyerName = t.buyerName }

    fun zero() = BigDecimal.ZERO
}
