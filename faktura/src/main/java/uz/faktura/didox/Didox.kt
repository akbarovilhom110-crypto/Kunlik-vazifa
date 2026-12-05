package uz.faktura.didox

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class DidoxError(message: String) : Exception(message)

/** Didox hamkorlar API (api-partners.didox.uz). Imzolash bu yerda yo'q — u Didox'ning o'zida qoladi. */
class Didox(private val store: Store) {

    private val base: String
        get() = if (store.testServer) "https://testapi3.didox.uz" else "https://api-partners.didox.uz"

    private fun call(method: String, path: String, body: String? = null, userKey: String? = null): Any? {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20_000
            c.readTimeout = 45_000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Accept-Language", "ru")
            if (store.partnerToken.isNotBlank()) c.setRequestProperty("Partner-Authorization", store.partnerToken)
            if (userKey != null) c.setRequestProperty("user-key", userKey)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val parsed = parse(txt)
            if (code !in 200..299) throw DidoxError("HTTP $code: ${errorText(parsed, txt)}")
            return parsed
        } catch (e: java.io.IOException) {
            throw DidoxError("Internet bilan bog'lanib bo'lmadi: ${e.message}")
        } finally {
            c.disconnect()
        }
    }

    private fun parse(txt: String): Any? {
        val t = txt.trim()
        return try {
            when {
                t.startsWith("{") -> JSONObject(t)
                t.startsWith("[") -> JSONArray(t)
                else -> t
            }
        } catch (e: Exception) {
            t
        }
    }

    private fun errorText(parsed: Any?, raw: String): String {
        if (parsed is JSONObject) {
            val parts = mutableListOf<String>()
            for (k in listOf("message", "error", "errorMessage", "errors", "errorDetails", "warningDetails")) {
                if (parsed.has(k) && !parsed.isNull(k)) parts += parsed.get(k).toString()
            }
            if (parts.isNotEmpty()) return parts.joinToString("\n").take(1500)
        }
        return raw.take(1500).ifBlank { "javob bo'sh" }
    }

    // ---------- Kirish ----------

    private fun login(): String = if (store.loginByKey) loginByKey() else loginByPassword()

    private fun loginByPassword(): String {
        if (store.tin.isBlank() || store.password.isBlank())
            throw DidoxError("Sozlamalarda INN va Didox parolini kiriting (yoki E-IMZO kalit bilan kirishni tanlang)")
        val r = call(
            "POST", "/v1/auth/${store.tin}/password/ru",
            JSONObject().put("password", store.password).toString()
        )
        val t = pick(r, "token", "user_key", "userKey")
        if (t.isEmpty()) throw DidoxError("Didox token qaytarmadi: ${r.toString().take(300)}")
        store.saveToken(t)
        return t
    }

    /** E-IMZO kalit bilan kirish: INN imzolanadi → vaqt tamg'asi → token. Parol kerak emas. */
    private fun loginByKey(): String {
        val cert = EImzo.find(store.eimzoSerial)
        val tin = store.tin.ifBlank { cert.loginTin }
        val data = android.util.Base64.encodeToString(tin.toByteArray(), android.util.Base64.NO_WRAP)
        val signature = stamp(EImzo.sign(cert, data), null)
        val r = call("POST", "/v1/auth/$tin/token/ru", JSONObject().put("signature", signature).toString())
        val t = pick(r, "token", "user_key", "userKey")
        if (t.isEmpty()) throw DidoxError("Didox kalit bilan kirishga token qaytarmadi: ${r.toString().take(300)}")
        store.saveToken(t)
        return t
    }

    /** PKCS7 imzoga Didox orqali vaqt tamg'asi qo'shadi (soliq tizimi talab qiladi). */
    private fun stamp(signed: Pair<String, String>, userKey: String?): String {
        val r = call(
            "POST", "/v1/dsvs/timestamp",
            JSONObject().put("pkcs7", signed.first).put("signatureHex", signed.second).toString(), userKey
        )
        val t = pick(r, "timeStampTokenB64")
        if (t.isEmpty()) throw DidoxError("Vaqt tamg'asi qo'yilmadi: ${r.toString().take(300)}")
        return t
    }

    /** Didox'dagi chiquvchi qoralamani E-IMZO kalit bilan imzolab, xaridorga yuboradi. */
    fun signDocument(id: String): String {
        if (id.isBlank()) throw DidoxError("Hujjat ID'si yo'q")
        val doc = authed("/v1/documents/$id?owner=1")
        val data = (doc as? JSONObject)?.optJSONObject("data")
        val json = data?.opt("json") ?: throw DidoxError(
            "Bu hujjatda imzolanadigan ma'lumot yo'q — u allaqachon imzolangan yoki qoralama emas."
        )
        val text = (if (json is String) json else json.toString()).replace("\\/", "/")
        val b64 = android.util.Base64.encodeToString(text.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val cert = EImzo.find(store.eimzoSerial)
        val signature = stamp(EImzo.sign(cert, b64), token())
        val r = try {
            authed("/v1/documents/$id/sign", "POST", JSONObject().put("signature", signature).toString())
        } catch (e: DidoxError) {
            if (e.message?.contains("Оферта", true) == true)
                throw DidoxError("Didox ofertasi imzolanmagan. didox.uz saytiga bir marta kirib, ofertani imzolang, keyin qayta urinib ko'ring.")
            throw e
        }
        val warn = pick(r, "warningDetails")
        return if (warn.isNotEmpty()) "Imzolandi. Soliq ogohlantirishi: $warn" else "Imzolandi va xaridorga yuborildi."
    }

    private fun token(): String = store.cachedToken() ?: login()

    private fun authed(path: String, method: String = "GET", body: String? = null): Any? = try {
        call(method, path, body, token())
    } catch (e: DidoxError) {
        if (e.message?.startsWith("HTTP 401") == true) {
            store.saveToken(null)
            call(method, path, body, login())
        } else throw e
    }

    // ---------- So'rovlar ----------

    fun profile(): Any? = authed("/v1/profile?isSeller=true")

    fun companyInfo(tin: String): Any? = authed("/v1/utils/info/${tin.trim()}")

    private fun vatStatus(tin: String, seller: Boolean): Any? = try {
        val r = authed("/v1/profile/vatRegStatus/${tin.trim()}" + if (seller) "?isSeller=true" else "")
        if (r is JSONObject && r.optString("status") == "failed") null else r
    } catch (e: Exception) {
        null
    }

    fun productCodes(search: String): Any? = authed(
        "/v1/profile/productClassCodes" +
            if (search.isBlank()) "" else "?search=" + URLEncoder.encode(search, "UTF-8")
    )

    fun packages(code: String): Any? = authed("/v1/profile/${store.tin}/productClasses/check/${code.trim()}/ru")

    /** Xaridor nomi va QQS holati (20 — faol). */
    fun lookup(tin: String): Pair<String, Int?> {
        val info = companyInfo(tin)
        val name = pick(info, "name", "shortName", "fullName", "fullname", "shortname")
        val st = pick(vatStatus(tin, false), "vatRegStatus", "VATRegStatus").ifEmpty { pick(info, "VATRegStatus", "vatRegStatus") }
        return name to st.toIntOrNull()
    }

    /** Login + profil: sozlamalarni tekshirish uchun. */
    fun check(): String {
        store.saveToken(null)
        val p = profile()
        val name = pick(p, "name", "shortName", "fullName", "companyName")
        return "$name (INN ${pick(p, "tin").ifEmpty { store.tin }})"
    }

    /** Hisob-faktura (002) qoralamasini yaratadi va uning ID'sini qaytaradi. */
    fun createInvoiceDraft(inv: Invoice): Pair<String, JSONObject> {
        val sellerTin = store.tin
        val seller = party(profile(), vatStatus(sellerTin, true))
        val buyer = party(companyInfo(inv.buyerTin), vatStatus(inv.buyerTin, false))
        if (buyer.optString("Name").isBlank())
            throw DidoxError("Xaridor INN ${inv.buyerTin} bo'yicha Didox'da korxona topilmadi")

        val products = JSONArray()
        var hasVat = false
        var n = 0
        for (l in inv.lines) {
            val r = Money.row(l) ?: continue
            if (r.vat.signum() > 0) hasVat = true
        }
        for (l in inv.lines) {
            val r = Money.row(l) ?: continue
            n++
            val p = l.product
            val o = JSONObject()
                .put("OrdNo", n)
                .put("Name", p.name)
                .put("CatalogCode", p.ikpu)
                .put("CatalogName", p.ikpuName)
                .put("PackageCode", p.packageCode)
                .put("PackageName", p.packageName)
                .put("Count", r.qty.toDouble())
                .put("Summa", r.price.toDouble())
                .put("DeliverySum", r.sum.toDouble())
                .put("VatRate", r.rate.toDouble())
                .put("VatSum", r.vat.toDouble())
                .put("DeliverySumWithVat", r.total.toDouble())
                .put("Origin", inv.origin)
            if (hasVat) o.put("WithoutVat", r.rate.signum() == 0)
            products.put(o)
        }
        if (n == 0) throw DidoxError("Hech bir qatorda miqdor kiritilmagan")

        val body = JSONObject()
            .put("Version", 1)
            .put("FacturaType", 0)
            .put("FacturaDoc", JSONObject().put("FacturaNo", inv.no.trim()).put("FacturaDate", inv.date))
            .put("SellerTin", sellerTin)
            .put("BuyerTin", inv.buyerTin.trim())
            .put("Seller", seller)
            .put("Buyer", buyer)
            .put(
                "ProductList", JSONObject()
                    .put("Tin", sellerTin)
                    .put("HasVat", hasVat)
                    .put("HasExcise", false)
                    .put("HasCommittent", false)
                    .put("HasLgota", false)
                    .put("Products", products)
            )
        if (inv.contractNo.isNotBlank())
            body.put("ContractDoc", JSONObject().put("ContractNo", inv.contractNo.trim()).put("ContractDate", inv.contractDate))

        val r = authed("/v1/documents/002/create/ru", "POST", body.toString())
        var id = pick(r, "_id", "id", "documentId")
        if (id.isEmpty() && r is JSONObject) id = pick(r.optJSONObject("data"), "_id", "id")
        return id to body
    }

    private fun party(info: Any?, vat: Any?): JSONObject {
        val name = pick(info, "name", "shortName", "fullName", "fullname", "shortname", "companyName")
        val vatCode = pick(vat, "vatRegCode", "VATRegCode", "vat_reg_code")
            .ifEmpty { pick(info, "vatRegCode", "VATRegCode", "regCode", "vatCode") }
        val status = pick(vat, "vatRegStatus", "VATRegStatus")
            .ifEmpty { pick(info, "VATRegStatus", "vatRegStatus") }.toIntOrNull()
        val o = JSONObject()
            .put("Name", name)
            .put("Account", pick(info, "account", "bankAccount"))
            .put("BankId", pick(info, "bankId", "mfo", "bankCode"))
            .put("Address", pick(info, "address"))
            .put("Director", pick(info, "director", "directorName"))
            .put("Accountant", pick(info, "accountant", "accountantName"))
            .put("VatRegCode", vatCode)
            .put("BranchCode", "")
            .put("BranchName", "")
        if (status != null && status > 0) o.put("VatRegStatus", status)
        return o
    }

    companion object {
        /** JSON ichidan birinchi topilgan maydon (yuqori darajada yoki "data" ichida). */
        fun pick(any: Any?, vararg keys: String): String {
            val o = any as? JSONObject ?: return ""
            for (src in listOf(o, o.optJSONObject("data"))) {
                if (src == null) continue
                for (k in keys) {
                    if (src.has(k) && !src.isNull(k)) {
                        val v = src.get(k).toString().trim()
                        if (v.isNotEmpty() && v != "null") return v
                    }
                }
            }
            return ""
        }

        /** Javobdan ro'yxatni topadi: massivning o'zi yoki data/items/... ichidagi birinchi massiv. */
        fun list(any: Any?): List<JSONObject> {
            val arr: JSONArray? = when (any) {
                is JSONArray -> any
                is JSONObject -> {
                    var found: JSONArray? = null
                    for (k in listOf("data", "items", "result", "list", "packages", "rows")) {
                        val v = any.opt(k)
                        if (v is JSONArray) { found = v; break }
                        if (v is JSONObject) { val inner = list(v); if (inner.isNotEmpty()) return inner }
                    }
                    if (found == null) {
                        val it = any.keys()
                        while (it.hasNext()) { val v = any.opt(it.next()); if (v is JSONArray) { found = v; break } }
                    }
                    found
                }
                else -> null
            }
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
    }
}
