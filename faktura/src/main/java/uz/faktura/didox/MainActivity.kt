package uz.faktura.didox

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var store: Store
    private val bg = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private var inv: Invoice? = null
    private var editing: Template? = null
    private var screen = "home"

    private var pendingPhoto: Uri? = null
    private var pendingTemplateId: String? = null

    private val blue = 0xFF1F3A8A.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val ocrYellow = 0x55FACC15
    private val ocrOrange = 0x77F97316

    companion object {
        private const val REQ_CAMERA = 11
        private const val REQ_GALLERY = 12
        private val ORIGINS = listOf(
            1 to "O'zi ishlab chiqargan",
            2 to "Sotib olib sotish",
            3 to "Xizmat ko'rsatish",
            4 to "Ishtirok etmaydi"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        store.seedIfEmpty()
        pendingPhoto = savedInstanceState?.getString("photo")?.let { Uri.parse(it) }
        pendingTemplateId = savedInstanceState?.getString("tpl")
        showHome()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        pendingPhoto?.let { out.putString("photo", it.toString()) }
        pendingTemplateId?.let { out.putString("tpl", it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            "home" -> super.onBackPressed()
            "invoice" -> confirm("Fakturadan chiqasizmi? Kiritilgan miqdorlar saqlanmaydi.") { showHome() }
            else -> showHome()
        }
    }

    // ================= UI yordamchilari =================

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 16f, bold: Boolean = false, alpha: Float = 1f) = TextView(this).apply {
        text = s
        textSize = size
        this.alpha = alpha
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun section(s: String) = text(s, 14f, true, 0.7f).apply { setPadding(0, dp(20), 0, dp(6)) }

    private fun btn(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 16f
        minHeight = dp(52)
        if (primary) {
            background = GradientDrawable().apply { setColor(blue); cornerRadius = dp(12).toFloat() }
            setTextColor(white)
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
    }

    private fun input(hint: String, value: String, numeric: Boolean = false, onChange: (String) -> Unit) =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 16f
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
            })
        }

    private fun labeled(label: String, v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(label, 13f, false, 0.65f).apply { setPadding(0, dp(8), 0, 0) })
        addView(v)
    }

    private fun dateField(label: String, value: String, onChange: (String) -> Unit): View {
        val tv = text(value.ifBlank { "tanlang" }, 17f).apply {
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener {
                val d = runCatching { LocalDate.parse(value) }.getOrDefault(LocalDate.now())
                DatePickerDialog(this@MainActivity, { _, y, m, day ->
                    val s = LocalDate.of(y, m + 1, day).toString()
                    (it as TextView).text = s
                    onChange(s)
                }, d.year, d.monthValue - 1, d.dayOfMonth).show()
            }
        }
        return labeled(label, tv)
    }

    private fun card(build: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(0x14808080)
            cornerRadius = dp(14).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        build()
    }

    private fun page(title: String, back: Boolean, build: LinearLayout.() -> Unit) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(blue)
            setPadding(dp(6), dp(10), dp(16), dp(10))
        }
        if (back) bar.addView(TextView(this).apply {
            text = "‹"
            textSize = 30f
            setTextColor(white)
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            setOnClickListener { onBackPressed() }
        })
        bar.addView(TextView(this).apply {
            text = title
            textSize = 20f
            setTextColor(white)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(if (back) dp(4) else dp(12), 0, 0, 0)
        })
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(40))
        }
        content.build()
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun alert(title: String, msg: String) =
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()

    private fun confirm(msg: String, yes: () -> Unit) =
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Ha") { _, _ -> yes() }
            .setNegativeButton("Yo'q", null).show()

    private fun busy(msg: String): AlertDialog =
        AlertDialog.Builder(this).setMessage(msg).setCancelable(false).show()

    /** Fon oqimida ishlatib, natijani asosiy oqimga qaytaradi. */
    private fun <T> work(msg: String, task: () -> T, done: (T) -> Unit) {
        val d = busy(msg)
        bg.execute {
            val r = runCatching(task)
            ui.post {
                d.dismiss()
                r.onSuccess(done).onFailure { alert("Xatolik", it.message ?: it.toString()) }
            }
        }
    }

    // ================= Bosh sahifa =================

    private fun showHome() {
        screen = "home"
        page("Faktura → Didox", false) {
            addView(text("Qog'oz fakturani rasmga oling: miqdorlar avtomatik o'qiladi, summalar hisoblanadi va Didox'da qoralama yaratiladi. Imzolashni Didox'ning o'zida E-IMZO bilan qilasiz.", 15f, alpha = 0.8f))
            if (store.partnerToken.isBlank() || store.password.isBlank())
                addView(card {
                    addView(text("Didox ulanmagan", 16f, true))
                    addView(text("Qoralama yuborish uchun Sozlamalarda partner-token, INN va parolni kiriting. Ungacha fakturani tayyorlab, matn sifatida ulashishingiz mumkin.", 14f))
                    addView(btn("Sozlamalarni ochish") { showSettings() })
                })
            addView(btn("Rasmga olish", true) { chooseTemplate { takePhoto(it) } })
            addView(btn("Galereyadan tanlash") { chooseTemplate { pickGallery(it) } })
            addView(btn("Qo'lda to'ldirish") { chooseTemplate { openInvoice(it, null, null) } })

            addView(section("Shablonlar"))
            for (t in store.templates()) addView(card {
                addView(text(t.name.ifBlank { "Nomsiz shablon" }, 17f, true))
                addView(text("${t.products.size} ta mahsulot · xaridor INN ${t.buyerTin}", 14f, alpha = 0.7f))
                setOnClickListener { editing = t.copy(); showTemplate() }
            })
            addView(btn("+ Yangi shablon") { editing = Template(); showTemplate() })

            val h = store.history()
            if (h.length() > 0) {
                addView(section("Yaratilgan qoralamalar"))
                for (i in 0 until minOf(h.length(), 15)) {
                    val o = h.getJSONObject(i)
                    addView(card {
                        addView(text("№ ${o.optString("no")} · ${o.optString("date")}", 16f, true))
                        addView(text("${o.optString("buyer")}\nJami: ${o.optString("total")} so'm", 14f, alpha = 0.75f))
                    })
                }
            }
            addView(section("Didox"))
            addView(btn("Sozlamalar") { showSettings() })
        }
    }

    private fun chooseTemplate(cb: (Template) -> Unit) {
        val list = store.templates()
        when {
            list.isEmpty() -> toast("Avval shablon yarating")
            list.size == 1 -> cb(list[0])
            else -> AlertDialog.Builder(this).setTitle("Qaysi shablon?")
                .setItems(list.map { it.name }.toTypedArray()) { _, i -> cb(list[i]) }.show()
        }
    }

    // ================= Rasm =================

    private fun takePhoto(t: Template) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "faktura_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Faktura")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) { toast("Rasm uchun joy ochib bo'lmadi"); return }
        pendingPhoto = uri
        pendingTemplateId = t.id
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            startActivityForResult(i, REQ_CAMERA)
        } catch (e: Exception) {
            toast("Kamera ochilmadi: ${e.message}")
        }
    }

    private fun pickGallery(t: Template) {
        pendingTemplateId = t.id
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_GALLERY)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val t = store.find(pendingTemplateId) ?: return
        when (requestCode) {
            REQ_CAMERA -> {
                val uri = pendingPhoto ?: return
                if (resultCode == RESULT_OK) processPhoto(t, uri)
                else runCatching { contentResolver.delete(uri, null, null) }
            }
            REQ_GALLERY -> if (resultCode == RESULT_OK) data?.data?.let { processPhoto(t, it) }
        }
    }

    private fun processPhoto(t: Template, uri: Uri) {
        val d = busy("Rasm o'qilmoqda…")
        Ocr.run(this, uri, t.products.map { it.price }) { res, err ->
            d.dismiss()
            openInvoice(t, uri, res)
            when {
                err != null -> alert("Rasm o'qilmadi", "$err\n\nMiqdorlarni qo'lda kiriting.")
                res == null || res.found == 0 ->
                    alert("Narxlar topilmadi", "Rasmda shablondagi narxlar topilmadi. Rasmni tekisroq va yorug'roq joyda qayta oling yoki miqdorlarni qo'lda kiriting.")
                res.qty.isEmpty() -> toast("Miqdorlar o'qilmadi — qo'lda kiriting")
            }
        }
    }

    // ================= Faktura =================

    private fun openInvoice(t: Template, photo: Uri?, ocr: Ocr.Result?) {
        val lines = t.products.mapIndexed { i, p ->
            val q = ocr?.qty?.get(i)
            Line(p.copy(), q ?: "", q != null, ocr?.uncertain?.contains(i) == true)
        }
        inv = Invoice(
            t.id,
            ocr?.number ?: "",
            LocalDate.now().toString(),
            t.contractNo, t.contractDate, t.buyerTin, t.origin,
            lines, photo
        )
        showInvoice()
    }

    private fun showInvoice() {
        val inv = inv ?: return showHome()
        screen = "invoice"
        val t = store.find(inv.templateId)
        page("Faktura", true) {
            inv.photo?.let { addView(photoView(it)) }
            if (inv.lines.any { it.fromOcr })
                addView(text("Sariq kataklar rasmdan o'qildi — rasm bilan solishtirib tekshiring. To'q sariq: vergul o'qilmagan bo'lishi mumkin.", 14f, alpha = 0.8f))

            addView(text(t?.name ?: "", 18f, true).apply { setPadding(0, dp(12), 0, 0) })
            addView(labeled("Faktura №", input("masalan, 2421", inv.no) { inv.no = it }))
            addView(dateField("Faktura sanasi", inv.date) { inv.date = it })
            addView(labeled("Xaridor INN", input("9 xonali INN", inv.buyerTin, true) { inv.buyerTin = it }))
            addView(labeled("Shartnoma №", input("", inv.contractNo) { inv.contractNo = it }))
            addView(dateField("Shartnoma sanasi", inv.contractDate) { inv.contractDate = it })

            addView(section("Mahsulotlar"))
            val totals = text("", 17f, true)
            fun recalc() {
                var s = BigDecimal.ZERO
                var v = BigDecimal.ZERO
                var n = 0
                inv.lines.forEach { l -> Money.row(l)?.let { s += it.sum; v += it.vat; n++ } }
                totals.text = "Qatorlar: $n\nQQSsiz: ${Money.f(s)} so'm\nQQS: ${Money.f(v)} so'm\nJami: ${Money.f(s + v)} so'm"
            }
            for (l in inv.lines) addView(card {
                addView(text(l.product.name, 16f, true))
                val sumView = text("", 15f, alpha = 0.8f)
                fun upd() {
                    val r = Money.row(l)
                    sumView.text = if (r == null) "—" else
                        "${Money.f(r.sum)} + QQS ${Money.f(r.rate)}% ${Money.f(r.vat)} = ${Money.f(r.total)}"
                    recalc()
                }
                val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                val q = input("miqdor, ${l.product.unit}", l.qty, true) { l.qty = it; upd() }
                if (l.fromOcr) q.setBackgroundColor(if (l.uncertain) ocrOrange else ocrYellow)
                row.addView(labeled("Miqdor (${l.product.unit})", q), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(12), 1))
                row.addView(labeled("Narx", input("narx", l.product.price, true) { l.product.price = it; upd() }),
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(row)
                addView(sumView)
                upd()
            })
            addView(card { addView(totals) })
            recalc()

            addView(btn("Didox'ga qoralama yuborish", true) { sendToDidox(inv) })
            addView(btn("Shablonga saqlash") { saveToTemplate(inv) })
            addView(btn("Matn sifatida ulashish") { share(inv) })
        }
    }

    private fun photoView(uri: Uri): View {
        val iv = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(220)).apply { topMargin = dp(8) }
        }
        var big = false
        iv.setOnClickListener {
            big = !big
            iv.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, if (big) WRAP_CONTENT else dp(220)).apply { topMargin = dp(8) }
        }
        bg.execute {
            val bmp: Bitmap? = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { dec, info, _ ->
                    dec.setTargetSampleSize(maxOf(1, info.size.width / 1600))
                }
            }.getOrNull()
            ui.post { if (bmp != null) iv.setImageBitmap(bmp) }
        }
        return iv
    }

    private fun sendToDidox(inv: Invoice) {
        if (store.partnerToken.isBlank() || store.password.isBlank()) {
            AlertDialog.Builder(this).setMessage("Avval Sozlamalarda Didox ma'lumotlarini kiriting.")
                .setPositiveButton("Sozlamalar") { _, _ -> showSettings() }.setNegativeButton("Bekor", null).show()
            return
        }
        if (inv.no.isBlank()) { alert("Faktura raqami", "Faktura raqamini kiriting."); return }
        if (!Regex("^\\d{9}$|^\\d{14}$").matches(inv.buyerTin.trim())) { alert("Xaridor INN", "INN 9 yoki 14 raqamdan iborat bo'lishi kerak."); return }
        val filled = inv.lines.filter { Money.row(it) != null }
        if (filled.isEmpty()) { alert("Miqdor yo'q", "Kamida bitta mahsulotga miqdor kiriting."); return }
        val noIkpu = filled.filter { it.product.ikpu.isBlank() || it.product.packageCode.isBlank() }

        var s = BigDecimal.ZERO
        var v = BigDecimal.ZERO
        filled.forEach { Money.row(it)?.let { r -> s += r.sum; v += r.vat } }
        val msg = buildString {
            append("№ ${inv.no} · ${inv.date}\nXaridor INN: ${inv.buyerTin}\n${filled.size} ta qator\nJami: ${Money.f(s + v)} so'm (QQS ${Money.f(v)})")
            if (noIkpu.isNotEmpty()) append("\n\nDiqqat: ${noIkpu.size} ta mahsulotda IKPU yoki qadoq kodi yo'q. Didox ularni qoralamada to'ldirishni so'raydi — bir marta shablonga kiritib qo'ysangiz, keyin so'ramaydi.")
        }
        AlertDialog.Builder(this).setTitle("Didox'da qoralama yaratilsinmi?").setMessage(msg)
            .setPositiveButton("Yaratish") { _, _ ->
                work("Didox'ga yuborilmoqda…", { Didox(store).createInvoiceDraft(inv) }) { (id, body) ->
                    store.addHistory(
                        JSONObject().put("id", id).put("no", inv.no).put("date", inv.date)
                            .put("buyer", body.optJSONObject("Buyer")?.optString("Name") ?: inv.buyerTin)
                            .put("total", Money.f(s + v))
                    )
                    store.find(inv.templateId)?.let { t -> t.lastNo = inv.no; store.upsert(t) }
                    AlertDialog.Builder(this)
                        .setTitle("Qoralama yaratildi")
                        .setMessage("Didox'da «Qoralamalar» bo'limida turibdi" + (if (id.isNotEmpty()) " (ID: $id)" else "") +
                            ".\n\nTekshirib, E-IMZO bilan imzolang va yuboring.")
                        .setPositiveButton("Didox'ni ochish") { _, _ ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://didox.uz/"))) }
                        }
                        .setNegativeButton("Yopish") { _, _ -> showHome() }
                        .show()
                }
            }
            .setNegativeButton("Bekor", null).show()
    }

    private fun saveToTemplate(inv: Invoice) {
        val t = store.find(inv.templateId)
        fun apply(target: Template) {
            target.buyerTin = inv.buyerTin
            target.contractNo = inv.contractNo
            target.contractDate = inv.contractDate
            target.origin = inv.origin
            target.lastNo = inv.no
            target.products.clear()
            inv.lines.forEach { target.products.add(it.product.copy()) }
            store.upsert(target)
        }
        val opts = mutableListOf<String>()
        if (t != null) opts += "«${t.name}» shablonini yangilash"
        opts += "Yangi shablon sifatida saqlash"
        AlertDialog.Builder(this).setTitle("Shablonga saqlash")
            .setItems(opts.toTypedArray()) { _, i ->
                if (t != null && i == 0) { apply(t); toast("Shablon yangilandi") }
                else {
                    val e = EditText(this).apply { hint = "Shablon nomi"; setText(t?.name?.let { "$it (nusxa)" } ?: "") }
                    AlertDialog.Builder(this).setTitle("Yangi shablon nomi").setView(e)
                        .setPositiveButton("Saqlash") { _, _ ->
                            val nt = Template(name = e.text.toString().ifBlank { "Yangi shablon" }, buyerName = t?.buyerName ?: "")
                            apply(nt); toast("Yangi shablon saqlandi")
                        }.setNegativeButton("Bekor", null).show()
                }
            }.show()
    }

    private fun share(inv: Invoice) {
        val sb = StringBuilder("Faktura № ${inv.no} · ${inv.date}\nXaridor INN: ${inv.buyerTin}\n")
        if (inv.contractNo.isNotBlank()) sb.append("Shartnoma № ${inv.contractNo} · ${inv.contractDate}\n")
        sb.append("\n")
        var s = BigDecimal.ZERO
        var v = BigDecimal.ZERO
        var n = 0
        inv.lines.forEach { l ->
            val r = Money.row(l) ?: return@forEach
            n++
            s += r.sum; v += r.vat
            sb.append("$n. ${l.product.name}\n   ${Money.f(r.qty)} ${l.product.unit} × ${Money.f(r.price)} = ${Money.f(r.sum)}; QQS ${Money.f(r.rate)}% ${Money.f(r.vat)}; jami ${Money.f(r.total)}\n")
        }
        sb.append("\nQQSsiz: ${Money.f(s)}\nQQS: ${Money.f(v)}\nJami: ${Money.f(s + v)} so'm")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, sb.toString()), "Ulashish"))
    }

    // ================= Shablon tahriri =================

    private fun showTemplate() {
        val t = editing ?: return showHome()
        screen = "template"
        page("Shablon", true) {
            addView(labeled("Shablon nomi", input("masalan, Anglesey — Tўрткўча", t.name) { t.name = it }))
            val buyerName = text(t.buyerName.ifBlank { "—" }, 14f, alpha = 0.75f)
            addView(labeled("Xaridor INN", input("9 xonali INN", t.buyerTin, true) { t.buyerTin = it }))
            addView(buyerName)
            addView(btn("Xaridorni Didox'dan tekshirish") {
                work("Tekshirilmoqda…", { Didox(store).companyInfo(t.buyerTin) }) { r ->
                    val n = Didox.pick(r, "name", "shortName", "fullName", "fullname")
                    if (n.isBlank()) alert("Topilmadi", "Bu INN bo'yicha korxona topilmadi.")
                    else { t.buyerName = n; buyerName.text = n }
                }
            })
            addView(labeled("Shartnoma №", input("", t.contractNo) { t.contractNo = it }))
            addView(dateField("Shartnoma sanasi", t.contractDate) { t.contractDate = it })
            val originLabel = ORIGINS.firstOrNull { it.first == t.origin }?.second ?: ""
            addView(labeled("Tovar kelib chiqishi", text(originLabel, 17f).apply {
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setItems(ORIGINS.map { it.second }.toTypedArray()) { _, i ->
                        t.origin = ORIGINS[i].first; showTemplate()
                    }.show()
                }
            }))

            addView(section("Mahsulotlar (fakturadagi tartibda)"))
            t.products.forEachIndexed { idx, p ->
                addView(card {
                    addView(text("${idx + 1}.", 14f, true, 0.6f))
                    addView(labeled("Nomi", input("", p.name) { p.name = it }))
                    val r1 = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    r1.addView(labeled("Narx", input("", p.price, true) { p.price = it }), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.4f))
                    r1.addView(labeled("O'lchov", input("кг", p.unit) { p.unit = it }), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    r1.addView(labeled("QQS %", input("", p.vatRate, true) { p.vatRate = it }), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(r1)
                    val ikpuInfo = text(
                        if (p.ikpu.isBlank()) "IKPU tanlanmagan" else "IKPU ${p.ikpu} · ${p.ikpuName}\nQadoq: ${p.packageCode.ifBlank { "—" }} ${p.packageName}",
                        14f, alpha = 0.75f
                    )
                    addView(ikpuInfo)
                    addView(btn("IKPU va qadoqni Didox'dan tanlash") { pickIkpu(p) })
                    addView(labeled("IKPU kodi (qo'lda)", input("17 xonali", p.ikpu, true) { p.ikpu = it }))
                    addView(labeled("Qadoq kodi (qo'lda)", input("", p.packageCode, true) { p.packageCode = it }))
                    val r2 = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                    r2.addView(btn("↑") { if (idx > 0) { t.products.add(idx - 1, t.products.removeAt(idx)); showTemplate() } },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    r2.addView(btn("↓") { if (idx < t.products.size - 1) { t.products.add(idx + 1, t.products.removeAt(idx)); showTemplate() } },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    r2.addView(btn("O'chirish") { t.products.removeAt(idx); showTemplate() },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f))
                    addView(r2)
                })
            }
            addView(btn("+ Mahsulot qo'shish") { t.products.add(Product("", "")); showTemplate() })
            addView(btn("Shablonni saqlash", true) {
                if (t.name.isBlank()) { toast("Shablon nomini kiriting"); return@btn }
                store.upsert(t); toast("Saqlandi"); showHome()
            })
            if (store.find(t.id) != null) addView(btn("Shablonni o'chirish") {
                confirm("«${t.name}» o'chirilsinmi?") { store.delete(t.id); showHome() }
            })
        }
    }

    private fun pickIkpu(p: Product) {
        val e = EditText(this).apply { hint = "qidirish: masalan, курица (bo'sh — hammasi)" }
        AlertDialog.Builder(this).setTitle("IKPU qidirish").setView(e)
            .setPositiveButton("Qidirish") { _, _ ->
                work("Didox'dan olinmoqda…", { Didox.list(Didox(store).productCodes(e.text.toString())) }) { items ->
                    val opts = items.map { o ->
                        Didox.pick(o, "classCode", "mxikCode", "catalogCode", "mxik", "code") to
                            Didox.pick(o, "className", "name", "catalogName", "mxikName", "title", "nameRu")
                    }.filter { it.first.isNotBlank() }
                    if (opts.isEmpty()) {
                        alert("IKPU topilmadi", "Profilingizga biriktirilgan IKPU topilmadi. didox.uz → Profil → IKPU bo'limida qo'shing yoki kodni qo'lda kiriting.")
                        return@work
                    }
                    AlertDialog.Builder(this).setTitle("IKPU tanlang")
                        .setItems(opts.map { "${it.first}\n${it.second}" }.toTypedArray()) { _, i ->
                            p.ikpu = opts[i].first
                            p.ikpuName = opts[i].second
                            pickPackage(p)
                        }.show()
                }
            }.setNegativeButton("Bekor", null).show()
    }

    private fun pickPackage(p: Product) {
        work("Qadoqlar olinmoqda…", { Didox.list(Didox(store).packages(p.ikpu)) }) { items ->
            val opts = items.map { o ->
                Didox.pick(o, "code", "packageCode", "id") to Didox.pick(o, "nameRu", "name", "packageName", "nameUz", "nameLat")
            }.filter { it.first.isNotBlank() }
            if (opts.isEmpty()) {
                toast("Qadoq ro'yxati kelmadi — qadoq kodini qo'lda kiriting"); showTemplate(); return@work
            }
            AlertDialog.Builder(this).setTitle("Qadoq (o'lchov) tanlang")
                .setItems(opts.map { "${it.second} (${it.first})" }.toTypedArray()) { _, i ->
                    p.packageCode = opts[i].first
                    p.packageName = opts[i].second
                    showTemplate()
                }.show()
        }
    }

    // ================= Sozlamalar =================

    private fun showSettings() {
        screen = "settings"
        page("Didox sozlamalari", true) {
            addView(text("Ilova Didox'ga faqat qoralama yaratadi. Imzolash va yuborish Didox ilovasi yoki didox.uz'da E-IMZO bilan qilinadi.", 14f, alpha = 0.8f))
            addView(labeled("Partner-token", input("Didox akkaunt-menejeridan olinadi", store.partnerToken) { store.partnerToken = it }))
            addView(text("Token Didox akkaunt-menejeri orqali beriladi: Telegram t.me/Didox_account", 13f, alpha = 0.65f))
            addView(labeled("Korxona INN (sotuvchi)", input("9 xonali INN", store.tin, true) { store.tin = it }))
            addView(labeled("Didox akkaunt paroli", input("didox.uz → Profil → Akkaunt", store.password) { store.password = it }.apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }))
            addView(text("Parol didox.uz saytida Profil → Akkaunt bo'limida o'rnatiladi. U faqat shu telefonda saqlanadi.", 13f, alpha = 0.65f))
            addView(labeled("Server", text(if (store.testServer) "Test (testapi3.didox.uz)" else "Asosiy (api-partners.didox.uz)", 17f).apply {
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setItems(arrayOf("Asosiy (api-partners.didox.uz)", "Test (testapi3.didox.uz)")) { _, i ->
                            store.testServer = i == 1; store.saveToken(null); showSettings()
                        }.show()
                }
            }))
            addView(btn("Ulanishni tekshirish", true) {
                work("Didox'ga ulanmoqda…", { Didox(store).check() }) { alert("Ulandi", it) }
            })
        }
    }
}
