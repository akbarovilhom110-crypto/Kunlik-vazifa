package uz.faktura.didox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.UUID

// ---------- Shablon ----------

class Product(
    var name: String,
    var price: String,
    var unit: String = "кг",
    var vatRate: String = "6",
    var ikpu: String = "",
    var ikpuName: String = "",
    var packageCode: String = "",
    var packageName: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("price", price).put("unit", unit).put("vatRate", vatRate)
        .put("ikpu", ikpu).put("ikpuName", ikpuName)
        .put("packageCode", packageCode).put("packageName", packageName)

    fun copy(): Product = from(toJson())

    companion object {
        fun from(o: JSONObject) = Product(
            o.optString("name"), o.optString("price"), o.optString("unit", "кг"),
            o.optString("vatRate", "6"), o.optString("ikpu"), o.optString("ikpuName"),
            o.optString("packageCode"), o.optString("packageName")
        )
    }
}

class Template(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var buyerTin: String = "",
    var buyerName: String = "",
    var contractNo: String = "",
    var contractDate: String = "",
    var origin: Int = 1,
    var lastNo: String = "",
    val products: MutableList<Product> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("buyerTin", buyerTin).put("buyerName", buyerName)
        .put("contractNo", contractNo).put("contractDate", contractDate)
        .put("origin", origin).put("lastNo", lastNo)
        .put("products", JSONArray().apply { products.forEach { put(it.toJson()) } })

    fun copy(): Template = from(toJson())

    companion object {
        fun from(o: JSONObject): Template {
            val t = Template(
                o.optString("id", UUID.randomUUID().toString()), o.optString("name"),
                o.optString("buyerTin"), o.optString("buyerName"),
                o.optString("contractNo"), o.optString("contractDate"),
                o.optInt("origin", 1), o.optString("lastNo")
            )
            val a = o.optJSONArray("products") ?: JSONArray()
            for (i in 0 until a.length()) t.products.add(Product.from(a.getJSONObject(i)))
            return t
        }
    }
}

// ---------- Joriy faktura ----------

class Line(val product: Product, var qty: String = "", var fromOcr: Boolean = false, var uncertain: Boolean = false)

class Invoice(
    val templateId: String,
    var no: String,
    var date: String,
    var contractNo: String,
    var contractDate: String,
    var buyerTin: String,
    var origin: Int,
    val lines: List<Line>,
    val photo: android.net.Uri?
)

// ---------- Hisob-kitob ----------

object Money {
    fun num(s: String): BigDecimal? {
        val t = s.trim().replace(" ", "").replace(' '.toString(), "").replace(',', '.')
        if (t.isEmpty()) return null
        return t.toBigDecimalOrNull()
    }

    fun r2(x: BigDecimal): BigDecimal = x.setScale(2, RoundingMode.HALF_UP)

    class Row(val qty: BigDecimal, val price: BigDecimal, val rate: BigDecimal, val sum: BigDecimal, val vat: BigDecimal) {
        val total: BigDecimal get() = sum + vat
    }

    fun row(l: Line): Row? {
        val q = num(l.qty) ?: return null
        if (q.signum() <= 0) return null
        val p = num(l.product.price) ?: return null
        val rate = num(l.product.vatRate) ?: BigDecimal.ZERO
        val sum = r2(q * p)
        val vat = r2(sum * rate / BigDecimal(100))
        return Row(q, p, rate, sum, vat)
    }

    private val fmt = DecimalFormat("#,##0.##", DecimalFormatSymbols().apply {
        groupingSeparator = ' '; decimalSeparator = ','
    })

    fun f(x: BigDecimal): String = fmt.format(x)
}

// ---------- Saqlash ----------

class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("faktura", Context.MODE_PRIVATE)

    fun templates(): MutableList<Template> {
        val a = JSONArray(p.getString("templates", "[]"))
        return (0 until a.length()).map { Template.from(a.getJSONObject(it)) }.toMutableList()
    }

    private fun saveTemplates(list: List<Template>) {
        p.edit().putString("templates", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }

    fun find(id: String?): Template? = templates().firstOrNull { it.id == id }

    fun upsert(t: Template) {
        val l = templates()
        val i = l.indexOfFirst { it.id == t.id }
        if (i >= 0) l[i] = t else l.add(t)
        saveTemplates(l)
    }

    fun delete(id: String) = saveTemplates(templates().filter { it.id != id })

    // Didox sozlamalari
    var partnerToken: String
        get() = p.getString("partnerToken", "") ?: ""
        set(v) = p.edit().putString("partnerToken", v.trim()).apply()
    var tin: String
        get() = p.getString("tin", "311322614") ?: ""
        set(v) = p.edit().putString("tin", v.trim()).apply()
    var password: String
        get() = p.getString("password", "") ?: ""
        set(v) = p.edit().putString("password", v).apply()
    var testServer: Boolean
        get() = p.getBoolean("test", false)
        set(v) = p.edit().putBoolean("test", v).apply()

    fun cachedToken(): String? {
        val t = p.getString("token", null) ?: return null
        val at = p.getLong("tokenAt", 0)
        return if (System.currentTimeMillis() - at < 5L * 3600_000) t else null
    }

    fun saveToken(t: String?) {
        p.edit().putString("token", t).putLong("tokenAt", System.currentTimeMillis()).apply()
    }

    // Yaratilgan qoralamalar tarixi
    fun history(): JSONArray = JSONArray(p.getString("history", "[]"))

    fun addHistory(o: JSONObject) {
        val a = JSONArray().put(o)
        val old = history()
        for (i in 0 until minOf(old.length(), 49)) a.put(old.get(i))
        p.edit().putString("history", a.toString()).apply()
    }

    fun seedIfEmpty() {
        if (p.getBoolean("seeded", false)) return
        val t = Template(
            name = "ANGLESEY FOOD — Tўрткўча",
            buyerTin = "202099756",
            buyerName = "ИП ООО \"ANGLESEY FOOD\"",
            contractNo = "2024/06",
            contractDate = "2024-06-17",
            origin = 1
        )
        listOf(
            "Куры бройлер" to "36000",
            "AF_Куры Голен, вес**" to "32500",
            "AF_Куры Крыло, вес**" to "33000",
            "Куриное Крыло Без Кончика, вес" to "36000",
            "AF_Куры Бедро, вес**" to "33500",
            "AF_Куриное филе, вес**" to "40000",
            "Куриное филе Arzon, вес***" to "37000"
        ).forEach { (n, pr) -> t.products.add(Product(n, pr)) }
        upsert(t)
        p.edit().putBoolean("seeded", true).apply()
    }
}
