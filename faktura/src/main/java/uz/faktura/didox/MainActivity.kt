package uz.faktura.didox

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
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
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var store: Store
    private val bg = Executors.newSingleThreadExecutor()
    private val net = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    /** Navbatdagi rasm/faktura */
    class Item(val uri: Uri) {
        var status = "Navbatda"
        var inv: Invoice? = null
        var error: String? = null
        var draftId: String? = null
        var signed = false
    }

    private val queue = mutableListOf<Item>()
    private var current: Item? = null
    private var editing: Template? = null
    private var screen = "home"
    private var processing = false

    private var pendingPhoto: Uri? = null

    private val blue = 0xFF1F3A8A.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val red = 0xFFDC2626.toInt()
    private val amber = 0xFFD97706.toInt()
    private val green = 0xFF15803D.toInt()
    private val ocrYellow = 0x55FACC15
    private val ocrOrange = 0x77F97316

    companion object {
        private const val REQ_CAMERA = 11
        private const val REQ_GALLERY = 12
        private const val REQ_KEYFILE = 13
        private val ORIGINS = listOf(
            1 to "O'zi ishlab chiqargan",
            2 to "Sotib olib sotish",
            3 to "Xizmat ko'rsatish",
            4 to "Ishtirok etmaydi"
        )
        private const val HIPPO_URL = "https://edi.hippo.uz/"
        private const val DIDOX_URL = "https://didox.uz/"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        store.seedIfEmpty()
        pendingPhoto = savedInstanceState?.getString("photo")?.let { Uri.parse(it) }
        showHome()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        pendingPhoto?.let { out.putString("photo", it.toString()) }
    }

    override fun onResume() {
        super.onResume()
        if (screen == "keys") showKeys()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            "home" -> super.onBackPressed()
            "invoice" -> if (queue.size > 1) showQueue() else showHome()
            "hippo" -> if (current?.inv != null) showInvoice() else showHome()
            "template" -> confirm("Saqlanmagan o'zgarishlar yo'qoladi. Chiqasizmi?") { showHome() }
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

    private fun card(color: Int = 0x14808080, build: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(14).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        build()
    }

    private fun hrow(vararg views: Pair<View, Float>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, (v, w) ->
            if (i > 0) addView(View(this@MainActivity), LinearLayout.LayoutParams(dp(8), 1))
            addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, w))
        }
    }

    private fun bar(title: String, back: Boolean): LinearLayout {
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
        return bar
    }

    private fun page(title: String, back: Boolean, build: LinearLayout.() -> Unit) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(40))
        }
        content.build()
        root.addView(bar(title, back), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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

    /** Tarmoq so'rovini fon oqimida bajarib, natijani asosiy oqimga qaytaradi. */
    private fun <T> work(msg: String, task: () -> T, done: (T) -> Unit) {
        val d = busy(msg)
        net.execute {
            val r = runCatching(task)
            ui.post {
                d.dismiss()
                r.onSuccess(done).onFailure { alert("Xatolik", it.message ?: it.toString()) }
            }
        }
    }

    private fun copy(label: String, value: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, "Nusxalandi: $value", Toast.LENGTH_SHORT).show()
    }

    // ================= Bosh sahifa =================

    private fun showHome() {
        screen = "home"
        page("Faktura → Didox / Hippo", false) {
            addView(text("Fakturani rasmga oling yoki bir nechta rasmni tanlang. Ilova xaridorni, mahsulotlarni, narx va miqdorlarni o'zi to'ldiradi, summalar balansini tekshiradi va Didox'da qoralama yaratadi.", 15f, alpha = 0.8f))

            Keys.daysLeft(store.keyJson)?.let { left ->
                if (left < 30) addView(card(if (left < 0) 0x33DC2626 else 0x33D97706) {
                    addView(text(if (left < 0) "E-IMZO kalit muddati tugagan" else "E-IMZO kalit muddati $left kunda tugaydi", 16f, true))
                    addView(text("Yangi kalitni soliq organidan oling va telefonga ko'chiring.", 14f))
                })
            }
            if (!store.didoxReady())
                addView(card {
                    addView(text("Didox ulanmagan", 16f, true))
                    addView(text("Qoralama yuborish uchun Sozlamalarda partner-token, INN va parolni kiriting. Ungacha fakturani tayyorlab, Hippo orqali yoki matn sifatida yuborishingiz mumkin.", 14f))
                    addView(btn("Sozlamalarni ochish") { showSettings() })
                })

            addView(btn("Rasmga olish", true) { takePhoto() })
            addView(btn("Rasmlarni tanlash (bir nechta)") { pickGallery() })
            addView(btn("Shablondan qo'lda to'ldirish") { chooseTemplate { openManual(it) } })
            if (queue.isNotEmpty()) addView(btn("Navbat: ${queue.size} ta faktura (${queue.count { it.status == "Tayyor" }} tayyor)") { showQueue() })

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
                    val signed = o.optBoolean("signed")
                    addView(card(if (signed) 0x2215803D else 0x14808080) {
                        addView(text("№ ${o.optString("no")} · ${o.optString("date")}" + if (signed) "  ✓ imzolangan" else "  · imzolanmagan", 16f, true))
                        addView(text("${o.optString("buyer")}\nJami: ${o.optString("total")} so'm", 14f, alpha = 0.75f))
                        if (!signed && o.optString("id").isNotBlank()) setOnClickListener { signHistory(o.optString("id"), o.optString("no")) }
                    })
                }
            }
            addView(section("Sozlamalar"))
            addView(btn("Didox sozlamalari") { showSettings() })
            addView(btn("E-IMZO kalitlari (PFX)") { showKeys() })
            addView(btn("Hippo'ni ochish (E-IMZO bilan kirish)") { current = null; showBrowser(HIPPO_URL) })
            addView(btn("Didox saytini ochish (E-IMZO bilan kirish)") { current = null; showBrowser(DIDOX_URL) })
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

    private fun openManual(t: Template) {
        val item = Item(Uri.EMPTY).apply { inv = Assemble.empty(t); status = "Tayyor" }
        queue += item
        current = item
        showInvoice()
    }

    // ================= Rasmlar va navbat =================

    private fun takePhoto() {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "faktura_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Faktura")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) { toast("Rasm uchun joy ochib bo'lmadi"); return }
        pendingPhoto = uri
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            startActivityForResult(i, REQ_CAMERA)
        } catch (e: Exception) {
            toast("Kamera ochilmadi: ${e.message}")
        }
    }

    private fun pickGallery() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(Intent.createChooser(i, "Faktura rasmlari"), REQ_GALLERY)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_CAMERA -> {
                val uri = pendingPhoto ?: return
                pendingPhoto = null
                if (resultCode != RESULT_OK) { runCatching { contentResolver.delete(uri, null, null) }; return }
                enqueue(listOf(uri))
                AlertDialog.Builder(this).setMessage("Rasm navbatga qo'shildi. Yana faktura rasmga olasizmi?")
                    .setPositiveButton("Yana rasm") { _, _ -> takePhoto() }
                    .setNegativeButton("Tayyor") { _, _ -> showQueue() }
                    .setCancelable(false).show()
            }
            REQ_GALLERY -> {
                if (resultCode != RESULT_OK || data == null) return
                val uris = mutableListOf<Uri>()
                data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
                if (uris.isEmpty()) data.data?.let { uris += it }
                if (uris.isNotEmpty()) { enqueue(uris); showQueue() }
            }
            REQ_KEYFILE -> {
                if (resultCode != RESULT_OK || data == null) return
                val uris = mutableListOf<Uri>()
                data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
                if (uris.isEmpty()) data.data?.let { uris += it }
                val ok = uris.mapNotNull { u -> runCatching { Keys.importUri(this, u) }.getOrNull() }
                if (ok.isEmpty()) { toast("Faylni o'qib bo'lmadi"); return }
                toast("${ok.size} ta kalit ilovaga qo'shildi")
                if (screen == "keys") showKeys()
                if (ok.size == 1) openKey(Keys.KeyFile(ok[0]))
            }
        }
    }

    private fun enqueue(uris: List<Uri>) {
        uris.forEach { queue += Item(it) }
        processQueue()
    }

    private fun processQueue() {
        if (processing) return
        val next = queue.firstOrNull { it.status == "Navbatda" } ?: return
        processing = true
        next.status = "O'qilmoqda…"
        refreshQueue()
        val templates = store.templates()
        val known = store.knownTins()
        val defVat = store.defaultVat
        bg.execute {
            val res = runCatching {
                val bmp = Recognizer.load(this, next.uri)
                val toks = Recognizer.run(this, bmp)
                val doc = Parser.parse(toks, known)
                val t = Assemble.pickTemplate(doc, templates)
                val inv = Assemble.build(doc, t, next.uri, defVat)
                Autofix.run(inv)
                if (toks.isEmpty()) inv.notes += "Rasmda matn topilmadi — rasmni yorug'roq joyda, tekis qilib qayta oling."
                if (doc.rows.isEmpty()) inv.notes += "Jadval qatorlari o'qilmadi — mahsulotlarni qo'lda kiriting yoki shablonni tanlang."
                if (t == null && doc.buyerTin.isNotEmpty()) inv.notes += "INN ${doc.buyerTin} uchun shablon yo'q — fakturani tekshirib, «Shablon sifatida saqlash»ni bosing."
                // Xaridorni Didox'dan aniqlash
                if (store.didoxReady() && Regex("^\\d{9}$").matches(inv.buyerTin)) {
                    runCatching { Didox(store).lookup(inv.buyerTin) }.onSuccess { (n, st) ->
                        if (n.isNotBlank()) inv.buyerName = n
                        inv.buyerVatStatus = st
                    }
                }
                inv
            }
            ui.post {
                res.onSuccess { next.inv = it; next.status = "Tayyor" }
                    .onFailure { next.status = "Xato"; next.error = it.message ?: it.toString() }
                processing = false
                refreshQueue()
                processQueue()
            }
        }
    }

    private fun refreshQueue() {
        if (screen == "queue") showQueue()
    }

    private fun showQueue() {
        screen = "queue"
        page("Navbat (${queue.size})", true) {
            if (queue.isEmpty()) addView(text("Navbat bo'sh.", 16f, alpha = 0.7f))
            queue.forEachIndexed { idx, it ->
                val inv = it.inv
                val issues = inv?.let { i -> Checks.run(i, store) } ?: emptyList()
                val errs = issues.count { x -> x.level == Checks.Level.ERROR }
                val warns = issues.count { x -> x.level == Checks.Level.WARN }
                val color = when {
                    it.status == "Yuborildi" -> 0x2215803D
                    it.status == "Xato" || errs > 0 -> 0x22DC2626
                    warns > 0 -> 0x22D97706
                    else -> 0x14808080
                }
                addView(card(color) {
                    addView(text("${idx + 1}. ${it.status}" + (if (inv != null) " · № ${inv.no.ifBlank { "?" }}" else ""), 16f, true))
                    if (inv != null) {
                        val t = Money.totals(inv.lines)
                        addView(text("${inv.buyerName.ifBlank { "INN " + inv.buyerTin.ifBlank { "?" } }}\n${t.rows} qator · jami ${Money.f(t.total)} so'm", 14f, alpha = 0.8f))
                        if (errs + warns > 0) addView(text("Xatolar: $errs · Ogohlantirishlar: $warns", 14f, true).apply { setTextColor(if (errs > 0) red else amber) })
                    }
                    it.error?.let { e -> addView(text(e, 14f).apply { setTextColor(red) }) }
                    it.draftId?.let { d -> addView(text("Didox ID: $d", 13f, alpha = 0.7f)) }
                    setOnClickListener { _ -> if (inv != null) { current = it; showInvoice() } }
                })
            }
            if (processing || queue.any { it.status == "Navbatda" }) addView(text("Rasmlar o'qilmoqda… har biri 5–15 soniya.", 14f, alpha = 0.7f))
            val ready = queue.filter { it.status == "Tayyor" && it.inv != null }
            if (ready.isNotEmpty()) addView(btn("Hammasidan Didox'da EHF yaratish (${ready.size})", true) { sendAll(ready) })
            val unsigned = queue.filter { it.draftId != null && !it.signed }
            if (unsigned.isNotEmpty()) addView(btn("Hammasini imzolash va yuborish (${unsigned.size})", true) { signItems(unsigned) })
            addView(btn("Yana rasm olish") { takePhoto() })
            addView(btn("Yana rasm tanlash") { pickGallery() })
            if (queue.isNotEmpty()) addView(btn("Navbatni tozalash") {
                confirm("Navbat tozalansinmi? Yuborilmagan fakturalar o'chadi.") { queue.clear(); showHome() }
            })
        }
    }

    // ================= Faktura =================

    private fun showInvoice() {
        val item = current ?: return showHome()
        val inv = item.inv ?: return showHome()
        screen = "invoice"
        val t = store.find(inv.templateId)
        page("Faktura", true) {
            if (item.uri != Uri.EMPTY) addView(photoView(item.uri))

            if (inv.fixes.isNotEmpty()) addView(card(0x2215803D) {
                addView(text("Avtomatik tuzatildi (${inv.fixes.size})", 15f, true).apply { setTextColor(green) })
                for (fx in inv.fixes.toList()) {
                    addView(text("✔ " + fx.text, 14f))
                    fx.undo?.let { u ->
                        addView(text("Qaytarish", 13f, true, 0.7f).apply {
                            setPadding(dp(18), 0, 0, dp(6))
                            setOnClickListener { u(); inv.fixes.remove(fx); showInvoice() }
                        })
                    }
                }
            })
            val issuesBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(issuesBox)
            fun renderIssues() {
                issuesBox.removeAllViews()
                val list = Checks.run(inv, store)
                if (list.isEmpty()) {
                    issuesBox.addView(card(0x2215803D) { addView(text("Tekshiruv: xato topilmadi ✓", 15f, true).apply { setTextColor(green) }) })
                    return
                }
                issuesBox.addView(card(if (Checks.hasErrors(list)) 0x22DC2626 else 0x22D97706) {
                    addView(text("Tekshiruv natijasi", 15f, true))
                    for (x in list) addView(text(
                        (when (x.level) { Checks.Level.ERROR -> "✖ "; Checks.Level.WARN -> "⚠ "; else -> "ℹ " }) + x.text, 14f
                    ).apply { if (x.level == Checks.Level.ERROR) setTextColor(red) })
                })
            }

            addView(card {
                addView(text("Xaridor", 13f, alpha = 0.65f))
                addView(text(inv.buyerName.ifBlank { "nomi aniqlanmadi" }, 17f, true))
                addView(text(if (t != null) "Shablon: ${t.name}" else "Shablon tanlanmagan", 14f, alpha = 0.7f).apply {
                    setOnClickListener { chooseTemplate { nt -> applyTemplate(inv, nt); showInvoice() } }
                })
            })
            addView(labeled("Xaridor INN", input("9 xonali INN", inv.buyerTin, true) { inv.buyerTin = it; renderIssues() }))
            addView(btn("Xaridorni Didox'dan aniqlash") {
                work("Tekshirilmoqda…", { Didox(store).lookup(inv.buyerTin) }) { (n, st) ->
                    inv.buyerName = n; inv.buyerVatStatus = st
                    store.templates().firstOrNull { it.buyerTin == inv.buyerTin }?.let { nt -> if (inv.templateId == null) applyTemplate(inv, nt) }
                    showInvoice()
                }
            })
            addView(hrow(
                labeled("Faktura №", input("2421", inv.no) { inv.no = it; renderIssues() }) to 1f,
                dateField("Sana", inv.date) { inv.date = it; renderIssues() } to 1f
            ))
            addView(hrow(
                labeled("Shartnoma №", input("", inv.contractNo) { inv.contractNo = it; renderIssues() }) to 1f,
                dateField("Shartnoma sanasi", inv.contractDate) { inv.contractDate = it; renderIssues() } to 1f
            ))

            addView(section("Mahsulotlar"))
            val totals = text("", 17f, true)
            fun recalc() {
                val tt = Money.totals(inv.lines)
                var s = "Qatorlar: ${tt.rows}\nQQSsiz: ${Money.f(tt.sum)} so'm\nQQS: ${Money.f(tt.vat)} so'm\nJami: ${Money.f(tt.total)} so'm"
                if (inv.readTotals.isNotEmpty()) s += "\nFakturada: " + inv.readTotals.joinToString(" / ") { Money.f(it) }
                totals.text = s
            }
            inv.lines.forEachIndexed { idx, l ->
                addView(card(if (l.isNew) 0x221F3A8A else 0x14808080) {
                    addView(labeled("${idx + 1}. Mahsulot nomi", input("", l.product.name) { l.product.name = it }))
                    val sumView = text("", 15f, alpha = 0.8f)
                    fun upd() {
                        val r = Money.row(l)
                        sumView.text = if (r == null) "—" else
                            "${Money.f(r.sum)} + QQS ${Money.f(r.rate)}% ${Money.f(r.vat)} = ${Money.f(r.total)}" +
                                (l.readSum?.let { "\nFakturada: ${Money.f(it)}" } ?: "")
                        recalc()
                        renderIssues()
                    }
                    val q = input(l.product.unit, l.qty, true) { l.qty = it; l.uncertain = false; upd() }
                    if (l.fromOcr) q.setBackgroundColor(if (l.uncertain) ocrOrange else ocrYellow)
                    addView(hrow(
                        labeled("Miqdor (${l.product.unit})", q) to 1.1f,
                        labeled("Narx", input("", l.product.price, true) { l.product.price = it; upd() }) to 1.2f,
                        labeled("QQS %", input("", l.product.vatRate, true) { l.product.vatRate = it; upd() }) to 0.7f
                    ))
                    addView(sumView)
                    addView(text("Qatorni o'chirish", 13f, alpha = 0.6f).apply {
                        setOnClickListener { confirm("${idx + 1}-qator o'chirilsinmi?") { inv.lines.removeAt(idx); showInvoice() } }
                    })
                    upd()
                })
            }
            addView(btn("+ Qator qo'shish") { inv.lines += Line(Product("", "", vatRate = store.defaultVat), isNew = true); showInvoice() })
            addView(card { addView(totals) })
            recalc()
            renderIssues()

            if (item.draftId != null && !item.signed)
                addView(btn("Imzolash va xaridorga yuborish (E-IMZO)", true) { signItems(listOf(item)) })
            if (item.signed) addView(text("Imzolangan va yuborilgan ✓", 16f, true).apply { setTextColor(green) })
            if (item.draftId == null)
                addView(btn(if (store.autoSign) "Didox'da yaratish va imzolash" else "Didox'ga qoralama yuborish", true) { sendToDidox(item) })
            addView(btn("Hippo'da yaratish (E-IMZO bilan)") { showBrowser(HIPPO_URL) })
            addView(btn("Shablonga saqlash") { saveToTemplate(inv) })
            addView(btn("Matn sifatida ulashish") { share(inv) })
        }
    }

    private fun applyTemplate(inv: Invoice, t: Template) {
        inv.templateId = t.id
        if (inv.buyerTin.isBlank()) inv.buyerTin = t.buyerTin
        if (inv.contractNo.isBlank()) { inv.contractNo = t.contractNo; inv.contractDate = t.contractDate }
        if (inv.buyerName.isBlank()) inv.buyerName = t.buyerName
        inv.origin = t.origin
        // Mavjud qatorlarni shablon mahsulotlariga moslash (IKPU, qadoq, narx)
        for (l in inv.lines) {
            val p = t.products.maxByOrNull { Parser.similarity(it.name, l.product.name) } ?: continue
            if (Parser.similarity(p.name, l.product.name) < 0.6) continue
            if (l.product.ikpu.isBlank()) { l.product.ikpu = p.ikpu; l.product.ikpuName = p.ikpuName }
            if (l.product.packageCode.isBlank()) { l.product.packageCode = p.packageCode; l.product.packageName = p.packageName }
            l.templatePrice = p.price
            l.isNew = false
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
        net.execute {
            val bmp: Bitmap? = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { dec, info, _ ->
                    dec.setTargetSampleSize(maxOf(1, info.size.width / 1600))
                }
            }.getOrNull()
            ui.post { if (bmp != null) iv.setImageBitmap(bmp) }
        }
        return iv
    }

    private fun needDidox(): Boolean {
        if (store.didoxReady()) return true
        AlertDialog.Builder(this).setMessage("Avval Sozlamalarda Didox ma'lumotlarini kiriting.")
            .setPositiveButton("Sozlamalar") { _, _ -> showSettings() }.setNegativeButton("Bekor", null).show()
        return false
    }

    private fun sendToDidox(item: Item) {
        val inv = item.inv ?: return
        if (!needDidox()) return
        val issues = Checks.run(inv, store, forSend = true)
        val errs = issues.filter { it.level == Checks.Level.ERROR }
        val t = Money.totals(inv.lines)
        val msg = buildString {
            append("№ ${inv.no} · ${inv.date}\n${inv.buyerName.ifBlank { "INN " + inv.buyerTin }}\n${t.rows} ta qator · jami ${Money.f(t.total)} so'm (QQS ${Money.f(t.vat)})")
            if (errs.isNotEmpty()) append("\n\nXATOLAR (${errs.size}):\n" + errs.joinToString("\n") { "• " + it.text })
            val w = issues.filter { it.level == Checks.Level.WARN }
            if (w.isNotEmpty()) append("\n\nOgohlantirishlar:\n" + w.joinToString("\n") { "• " + it.text })
        }
        AlertDialog.Builder(this)
            .setTitle(if (errs.isEmpty()) "Didox'da qoralama yaratilsinmi?" else "Fakturada xatolar bor")
            .setMessage(msg)
            .setPositiveButton(if (errs.isEmpty()) "Yaratish" else "Baribir yaratish") { _, _ ->
                work("Didox'ga yuborilmoqda…", { Didox(store).createInvoiceDraft(inv) }) { (id, body) ->
                    afterSent(item, id, body)
                    if (store.autoSign && id.isNotEmpty()) { signItems(listOf(item)); return@work }
                    AlertDialog.Builder(this)
                        .setTitle("Qoralama yaratildi")
                        .setMessage("Didox'da «Qoralamalar» bo'limida turibdi" + (if (id.isNotEmpty()) " (ID: $id)" else "") +
                            ".\n\nHozir E-IMZO kalitingiz bilan imzolab, xaridorga yuborasizmi?")
                        .setPositiveButton("Imzolash") { _, _ -> signItems(listOf(item)) }
                        .setNegativeButton("Yopish") { _, _ -> if (queue.size > 1) showQueue() else showHome() }
                        .show()
                }
            }
            .setNegativeButton("Bekor", null).show()
    }

    private fun afterSent(item: Item, id: String, body: JSONObject) {
        val inv = item.inv ?: return
        item.status = "Yuborildi"
        item.draftId = id
        store.addHistory(
            JSONObject().put("id", id).put("no", inv.no).put("date", inv.date).put("buyerTin", inv.buyerTin)
                .put("buyer", body.optJSONObject("Buyer")?.optString("Name") ?: inv.buyerTin)
                .put("total", Money.f(Money.totals(inv.lines).total))
        )
        store.find(inv.templateId)?.let { t -> t.lastNo = inv.no; store.upsert(t) }
    }

    private fun sendAll(items: List<Item>) {
        if (!needDidox()) return
        val withErr = items.filter { Checks.hasErrors(Checks.run(it.inv!!, store, true)) }
        val ok = items - withErr.toSet()
        val msg = "Xatosiz: ${ok.size} ta — yuboriladi." +
            (if (withErr.isNotEmpty()) "\nXatoli: ${withErr.size} ta — avval tuzating (yuborilmaydi)." else "")
        if (ok.isEmpty()) { alert("Yuborish", msg); return }
        AlertDialog.Builder(this).setTitle("Didox'ga yuborish").setMessage(msg)
            .setPositiveButton("Yuborish") { _, _ ->
                val d = busy("Yuborilmoqda… 0/${ok.size}")
                net.execute {
                    var n = 0
                    for (it in ok) {
                        val r = runCatching { Didox(store).createInvoiceDraft(it.inv!!) }
                        n++
                        ui.post {
                            d.setMessage("Yuborilmoqda… $n/${ok.size}")
                            r.onSuccess { (id, body) -> afterSent(it, id, body) }
                                .onFailure { e -> it.status = "Xato"; it.error = e.message }
                        }
                    }
                    ui.post {
                        d.dismiss()
                        val sentItems = ok.filter { it.status == "Yuborildi" }
                        showQueue()
                        if (sentItems.isEmpty()) alert("Natija", "Hech biri yuborilmadi — xatolarni ko'ring.")
                        else AlertDialog.Builder(this@MainActivity).setTitle("Qoralamalar yaratildi: ${sentItems.size} / ${ok.size}")
                            .setMessage("Endi hammasini E-IMZO kalit bilan imzolab, xaridorlarga yuborasizmi? Har bir imzoni E-IMZO ilovasida tasdiqlaysiz.")
                            .setPositiveButton("Hammasini imzolash") { _, _ -> signItems(sentItems) }
                            .setNegativeButton("Keyinroq", null).show()
                    }
                }
            }.setNegativeButton("Bekor", null).show()
    }

    private fun openDidox() {
        val app = packageManager.getLaunchIntentForPackage("uz.didox.mobile")
            ?: packageManager.getLaunchIntentForPackage("uz.venkon.didox")
        runCatching { startActivity(app ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://didox.uz/"))) }
    }

    private fun saveToTemplate(inv: Invoice) {
        val t = store.find(inv.templateId)
        fun apply(target: Template) {
            target.buyerTin = inv.buyerTin
            if (inv.buyerName.isNotBlank()) target.buyerName = inv.buyerName
            target.contractNo = inv.contractNo
            target.contractDate = inv.contractDate
            target.origin = inv.origin
            target.lastNo = inv.no
            target.products.clear()
            inv.lines.forEach { target.products.add(it.product.copy()) }
            store.upsert(target)
            inv.templateId = target.id
            inv.lines.forEach { it.templatePrice = it.product.price; it.isNew = false }
        }
        val opts = mutableListOf<String>()
        if (t != null) opts += "«${t.name}» shablonini yangilash"
        opts += "Yangi shablon sifatida saqlash"
        AlertDialog.Builder(this).setTitle("Shablonga saqlash")
            .setItems(opts.toTypedArray()) { _, i ->
                if (t != null && i == 0) { apply(t); toast("Shablon yangilandi"); showInvoice() }
                else {
                    val e = EditText(this).apply { hint = "Shablon nomi"; setText(inv.buyerName.ifBlank { t?.name ?: "" }) }
                    AlertDialog.Builder(this).setTitle("Yangi shablon nomi").setView(e)
                        .setPositiveButton("Saqlash") { _, _ ->
                            apply(Template(name = e.text.toString().ifBlank { "Yangi shablon" }))
                            toast("Yangi shablon saqlandi"); showInvoice()
                        }.setNegativeButton("Bekor", null).show()
                }
            }.show()
    }

    private fun share(inv: Invoice) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, summary(inv)), "Ulashish"))
    }

    private fun summary(inv: Invoice): String {
        val sb = StringBuilder("Faktura № ${inv.no} · ${inv.date}\nXaridor: ${inv.buyerName} (INN ${inv.buyerTin})\n")
        if (inv.contractNo.isNotBlank()) sb.append("Shartnoma № ${inv.contractNo} · ${inv.contractDate}\n")
        sb.append("\n")
        var n = 0
        inv.lines.forEach { l ->
            val r = Money.row(l) ?: return@forEach
            n++
            sb.append("$n. ${l.product.name}\n   ${Money.f(r.qty)} ${l.product.unit} × ${Money.f(r.price)} = ${Money.f(r.sum)}; QQS ${Money.f(r.rate)}% ${Money.f(r.vat)}; jami ${Money.f(r.total)}\n")
        }
        val t = Money.totals(inv.lines)
        sb.append("\nQQSsiz: ${Money.f(t.sum)}\nQQS: ${Money.f(t.vat)}\nJami: ${Money.f(t.total)} so'm")
        return sb.toString()
    }

    // ================= Imzolash =================

    private fun needKey(): Boolean {
        if (store.eimzoSerial.isNotBlank()) return true
        AlertDialog.Builder(this).setMessage("Imzolash uchun Sozlamalarda E-IMZO ilovasidagi kalitni tanlang.")
            .setPositiveButton("Sozlamalar") { _, _ -> showSettings() }.setNegativeButton("Bekor", null).show()
        return false
    }

    /** Didox'dagi qoralamalarni E-IMZO kalit bilan birma-bir imzolaydi. */
    private fun signItems(items: List<Item>) {
        if (!needDidox() || !needKey()) return
        val list = items.filter { it.draftId != null && !it.signed }
        if (list.isEmpty()) return
        val d = busy("Imzolanmoqda… 0/${list.size}\nE-IMZO ilovasida so'rovni tasdiqlang.")
        net.execute {
            val results = mutableListOf<String>()
            for ((i, it) in list.withIndex()) {
                ui.post { d.setMessage("Imzolanmoqda… ${i + 1}/${list.size}\nE-IMZO ilovasida so'rovni tasdiqlang.") }
                val r = runCatching { Didox(store).signDocument(it.draftId!!) }
                ui.post {
                    r.onSuccess { msg ->
                        it.signed = true; it.status = "Imzolandi"
                        store.markSigned(it.draftId!!)
                        results += "№ ${it.inv?.no}: $msg"
                    }.onFailure { e ->
                        it.error = e.message
                        results += "№ ${it.inv?.no}: XATO — ${e.message}"
                    }
                }
                // E-IMZO xato bersa (ulanmasa) — qolganlarini sinamaymiz
                if (r.exceptionOrNull() is EImzoError) break
            }
            ui.post {
                d.dismiss()
                alert("Imzolash natijasi", results.joinToString("\n\n"))
                if (screen == "invoice") showInvoice() else if (screen == "queue") showQueue() else showHome()
            }
        }
    }

    /** Tarixdagi (oldin yaratilgan) qoralamani imzolash. */
    private fun signHistory(id: String, no: String) {
        if (!needDidox() || !needKey()) return
        confirm("№ $no qoralamasini E-IMZO bilan imzolab, xaridorga yuborasizmi?") {
            work("Imzolanmoqda… E-IMZO ilovasida tasdiqlang.", { Didox(store).signDocument(id) }) { msg ->
                store.markSigned(id); alert("Natija", msg); showHome()
            }
        }
    }

    // ================= Ichki brauzer (Hippo, Didox) E-IMZO bilan =================

    @Volatile private var browserHost: String = ""

    /** Sayt sahifasidagi E-IMZO so'rovlarini (wss://127.0.0.1:64443) telefondagi E-IMZO ilovasiga uzatadi. */
    inner class EImzoBridge(private val web: WebView) {
        private val socks = java.util.concurrent.ConcurrentHashMap<Int, okhttp3.WebSocket>()
        private val seq = java.util.concurrent.atomic.AtomicInteger()

        private fun allowed(): Boolean = listOf("hippo.uz", "didox.uz", "e-imzo.uz", "soliq.uz", "my.soliq.uz")
            .any { browserHost == it || browserHost.endsWith(".$it") }

        private fun emit(id: Int, type: String, data: String?) {
            ui.post {
                web.evaluateJavascript("window.__eimzoEvt && window.__eimzoEvt($id,'$type',${JSONObject.quote(data ?: "")})", null)
            }
        }

        @android.webkit.JavascriptInterface
        fun open(url: String, origin: String): Int {
            val id = seq.incrementAndGet()
            if (!allowed() || !Regex("^wss?://(127\\.0\\.0\\.1|localhost)(:\\d+)?/.*").matches(url)) {
                emit(id, "error", null); emit(id, "close", null); return id
            }
            val req = okhttp3.Request.Builder().url(url).header("Origin", origin).build()
            socks[id] = EImzo.client.newWebSocket(req, object : okhttp3.WebSocketListener() {
                override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) = emit(id, "open", null)
                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) = emit(id, "message", text)
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                    socks.remove(id); emit(id, "error", null); emit(id, "close", null)
                }
                override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
                    socks.remove(id); emit(id, "close", null)
                }
            })
            return id
        }

        @android.webkit.JavascriptInterface
        fun send(id: Int, data: String) { socks[id]?.send(data) }

        @android.webkit.JavascriptInterface
        fun close(id: Int) { socks.remove(id)?.close(1000, null) }
    }

    private val SHIM = """
        (function(){ if(window.__eimzoShim||!window.EImzoBridge) return; window.__eimzoShim=1;
          var Native=window.WebSocket, socks={};
          var re=/^wss?:\/\/(127\.0\.0\.1|localhost)(:\d+)?\//;
          function F(url,proto){ if(!re.test(url)) return proto===undefined? new Native(url): new Native(url,proto);
            this.url=url; this.readyState=0; this.protocol=''; this.extensions=''; this.bufferedAmount=0; this.binaryType='blob';
            this.onopen=this.onmessage=this.onclose=this.onerror=null; this._l={};
            this.id=EImzoBridge.open(url, location.origin); socks[this.id]=this; }
          F.prototype.send=function(d){ EImzoBridge.send(this.id, String(d)); };
          F.prototype.close=function(){ this.readyState=2; EImzoBridge.close(this.id); };
          F.prototype.addEventListener=function(t,f){ (this._l[t]=this._l[t]||[]).push(f); };
          F.prototype.removeEventListener=function(t,f){ var a=this._l[t]||[], i=a.indexOf(f); if(i>=0)a.splice(i,1); };
          F.prototype._emit=function(t,e){ var h=this['on'+t]; try{ if(h) h.call(this,e); }catch(x){ console.error(x); }
            (this._l[t]||[]).slice().forEach(function(f){ try{ f.call(this,e); }catch(x){ console.error(x); } },this); };
          F.CONNECTING=F.prototype.CONNECTING=0; F.OPEN=F.prototype.OPEN=1; F.CLOSING=F.prototype.CLOSING=2; F.CLOSED=F.prototype.CLOSED=3;
          window.__eimzoEvt=function(id,type,data){ var s=socks[id]; if(!s) return;
            if(type==='open'){ s.readyState=1; s._emit('open',{type:'open',target:s}); }
            else if(type==='message'){ s._emit('message',{type:'message',data:data,target:s}); }
            else if(type==='error'){ s._emit('error',{type:'error',target:s}); }
            else if(type==='close'){ if(s.readyState===3) return; s.readyState=3; s._emit('close',{type:'close',code:1000,reason:'',wasClean:true,target:s}); delete socks[id]; } };
          window.WebSocket=F; })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun showBrowser(url: String) {
        screen = "hippo"
        val inv = current?.inv
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val title = if (url.contains("hippo")) "Hippo EDO" else "Didox"
        root.addView(bar(title, true), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)
        }
        web.addJavascriptInterface(EImzoBridge(web), "EImzoBridge")
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                web, SHIM, setOf("https://*.hippo.uz", "https://hippo.uz", "https://*.didox.uz", "https://didox.uz", "https://*.e-imzo.uz", "https://*.soliq.uz")
            )
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                browserHost = runCatching { Uri.parse(u).host ?: "" }.getOrDefault("")
                view.evaluateJavascript(SHIM, null)
            }
            override fun onPageFinished(view: WebView, u: String?) {
                browserHost = runCatching { Uri.parse(u).host ?: "" }.getOrDefault("")
                view.evaluateJavascript(SHIM, null)
            }
        }
        web.webChromeClient = WebChromeClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, if (inv != null) 0.62f else 1f))

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        tools.addView(btn("Chrome'da ochish") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.url ?: url))) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tools.addView(btn("Yangilash") { web.reload() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        root.addView(tools)

        if (inv != null) {
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(6), dp(12), dp(12))
            }
            panel.addView(text("Bosing — nusxalanadi, keyin sayt maydoniga bosib turib «Qo'yish»ni tanlang:", 13f, alpha = 0.7f))
            fun chip(label: String, value: String) {
                if (value.isBlank()) return
                panel.addView(text("$label: $value", 15f).apply {
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply { setColor(0x221F3A8A); cornerRadius = dp(10).toFloat() }
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
                    setOnClickListener { copy(label, value) }
                })
            }
            chip("Faktura №", inv.no)
            chip("Sana", inv.date.split("-").reversed().joinToString("."))
            chip("Shartnoma №", inv.contractNo)
            chip("Shartnoma sanasi", inv.contractDate.split("-").reversed().joinToString("."))
            chip("Xaridor INN", inv.buyerTin)
            inv.lines.filter { Money.row(it) != null }.forEachIndexed { i, l ->
                val r = Money.row(l)!!
                panel.addView(text("${i + 1}. ${l.product.name}", 14f, true).apply { setPadding(0, dp(10), 0, 0) })
                chip("Nomi", l.product.name)
                if (l.product.ikpu.isNotBlank()) chip("IKPU", l.product.ikpu)
                chip("Miqdor", r.qty.stripTrailingZeros().toPlainString())
                chip("Narx", r.price.stripTrailingZeros().toPlainString())
                chip("QQS %", r.rate.stripTrailingZeros().toPlainString())
            }
            panel.addView(btn("Hammasini matn qilib nusxalash") { copy("Faktura", summary(inv)) })
            root.addView(ScrollView(this).apply {
                addView(panel)
                setBackgroundColor(0x10808080)
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 0.38f))
        }
        setContentView(root)
        web.loadUrl(url)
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
                work("Tekshirilmoqda…", { Didox(store).lookup(t.buyerTin) }) { (n, _) ->
                    if (n.isBlank()) alert("Topilmadi", "Bu INN bo'yicha korxona topilmadi.")
                    else { t.buyerName = n; buyerName.text = n }
                }
            })
            addView(hrow(
                labeled("Shartnoma №", input("", t.contractNo) { t.contractNo = it }) to 1f,
                dateField("Shartnoma sanasi", t.contractDate) { t.contractDate = it } to 1f
            ))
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
                    addView(labeled("${idx + 1}. Nomi", input("", p.name) { p.name = it }))
                    addView(hrow(
                        labeled("Narx", input("", p.price, true) { p.price = it }) to 1.4f,
                        labeled("O'lchov", input("кг", p.unit) { p.unit = it }) to 1f,
                        labeled("QQS %", input("", p.vatRate, true) { p.vatRate = it }) to 1f
                    ))
                    addView(text(
                        if (p.ikpu.isBlank()) "IKPU tanlanmagan" else "IKPU ${p.ikpu} · ${p.ikpuName}\nQadoq: ${p.packageCode.ifBlank { "—" }} ${p.packageName}",
                        14f, alpha = 0.75f
                    ))
                    addView(btn("IKPU va qadoqni Didox'dan tanlash") { pickIkpu(p) })
                    addView(hrow(
                        labeled("IKPU kodi", input("17 xonali", p.ikpu, true) { p.ikpu = it }) to 1.4f,
                        labeled("Qadoq kodi", input("", p.packageCode, true) { p.packageCode = it }) to 1f
                    ))
                    addView(hrow(
                        btn("↑") { if (idx > 0) { t.products.add(idx - 1, t.products.removeAt(idx)); showTemplate() } } to 1f,
                        btn("↓") { if (idx < t.products.size - 1) { t.products.add(idx + 1, t.products.removeAt(idx)); showTemplate() } } to 1f,
                        btn("O'chirish") { t.products.removeAt(idx); showTemplate() } to 2f
                    ))
                })
            }
            addView(btn("+ Mahsulot qo'shish") { t.products.add(Product("", "", vatRate = store.defaultVat)); showTemplate() })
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

    // ================= E-IMZO kalitlari =================

    private fun showKeys() {
        screen = "keys"
        page("E-IMZO kalitlari", true) {
            addView(text("Ilova telefondagi .pfx kalitlarni (Yuklab olishlar, DSKEYS va boshqa papkalar) o'zi topadi va sertifikat ma'lumotini ko'rsatadi: egasi, INN, amal qilish muddati. Kalit telefonda qoladi, hech qayerga yuborilmaydi.", 14f, alpha = 0.8f))
            addView(card(0x22D97706) {
                addView(text("Imzolash haqida", 15f, true))
                addView(text("Imzoni telefondagi E-IMZO ilovasi qo'yadi (O'z DSt 1092 algoritmi faqat unda bor). Bu ilova unga so'rov yuboradi, siz har bir imzoni E-IMZO oynasida tasdiqlaysiz. Quyidagi .pfx fayllar ro'yxati faqat ma'lumot uchun.", 14f))
            })
            addView(section("E-IMZO ilovasidagi kalit"))
            addView(card(if (store.eimzoSerial.isNotBlank()) 0x2215803D else 0x14808080) {
                addView(text(store.eimzoName.ifBlank { "Tanlanmagan" }, 16f, true))
                if (store.eimzoSerial.isNotBlank()) addView(text("Amal qiladi: ${store.eimzoValidTo}", 13f, alpha = 0.7f))
                addView(text("Shu kalit bilan Didox'ga kirasiz va fakturalarni imzolaysiz. Kalit va parol E-IMZO ilovasida qoladi.", 13f, alpha = 0.7f))
                addView(btn("E-IMZO ilovasidan tanlash", true) { chooseEImzoKey { showKeys() } })
            })
            store.keyJson.takeIf { it.isNotBlank() }?.let { js ->
                val o = JSONObject(js)
                addView(section("Asosiy kalit"))
                addView(card(0x2215803D) {
                    addView(text(o.optString("cn"), 16f, true))
                    addView(text("${o.optString("org")}\nINN: ${o.optString("tin").ifBlank { "—" }} · JShShIR: ${o.optString("pinfl").ifBlank { "—" }}\nAmal qiladi: ${Keys.fmt(java.util.Date(o.optLong("validTo")))} gacha", 14f))
                })
            }
            addView(section("Telefondagi kalitlar (.pfx)"))
            if (!Keys.canScanAll()) {
                addView(card(0x22D97706) {
                    addView(text("Yuklab olishlar papkasini ko'rish uchun ruxsat kerak", 15f, true))
                    addView(text("«Ruxsat berish»ni bosing → ochilgan oynada «Faktura Didox» uchun «Barcha fayllarga kirishga ruxsat»ni yoqing → orqaga qayting. Kalitlar o'zi chiqadi.", 14f))
                    addView(btn("Ruxsat berish", true) { requestAllFiles() })
                })
            }
            val keys = runCatching { Keys.scan(this@MainActivity) }.getOrDefault(emptyList())
            if (keys.isEmpty()) addView(text(if (Keys.canScanAll()) "Telefonda .pfx fayl topilmadi. Pastdagi «Yuklab olishlardan tanlash» tugmasi bilan faylni ko'rsating." else "Ruxsat berilgach, kalitlar shu yerda ko'rinadi.", 14f, alpha = 0.7f))
            for (k in keys) addView(card {
                addView(text(k.name, 15f, true))
                addView(text("INN (fayl nomidan): ${k.tin.ifBlank { "—" }}\n${k.file.parent}", 13f, alpha = 0.7f))
                setOnClickListener { openKey(k) }
            })
            addView(btn("Yuklab olishlardan tanlash") { pickKeyFile() })
            addView(btn("Tekshiruv: nima ko'rinyapti?") { diagnose() })
        }
    }

    private fun requestAllFiles() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }.onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
    }

    /** Fayl tanlash oynasini to'g'ridan-to'g'ri Yuklab olishlar papkasida ochadi. */
    private fun pickKeyFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"))
        runCatching { startActivityForResult(i, REQ_KEYFILE) }.onFailure { toast("Fayl tanlash oynasi ochilmadi") }
    }

    /** Kalitlar va E-IMZO ulanishi bo'yicha to'liq hisobot. */
    private fun diagnose() {
        val d = busy("Tekshirilmoqda…")
        net.execute {
            val local = runCatching { Keys.report(this) }.getOrElse { "Fayllarni tekshirib bo'lmadi: ${it.message}\n" }
            val ez = runCatching { EImzo.certificates() }.fold(
                { l -> "E-IMZO ilovasi: ulandi, kalitlar: ${l.size}\n" + l.joinToString("") { "  • ${it.title()} (INN ${it.loginTin}, ${it.validTo.take(10)} gacha)\n" } },
                { e -> "E-IMZO ilovasi: ULANMADI\n  ${e.message}\n" }
            )
            ui.post {
                d.dismiss()
                val text = local + "\n" + ez
                AlertDialog.Builder(this).setTitle("Tekshiruv natijasi").setMessage(text)
                    .setPositiveButton("Nusxalash") { _, _ -> copy("Tekshiruv", text) }
                    .setNegativeButton("Yopish", null).show()
            }
        }
    }

    private fun chooseEImzoKey(done: () -> Unit) {
        val d = busy("E-IMZO ilovasiga ulanmoqda…\nE-IMZO so'rasa, ruxsat bering.")
        net.execute {
            val r = runCatching { EImzo.certificates() }
            ui.post { d.dismiss(); onEImzoCerts(r, done) }
        }
    }

    private fun onEImzoCerts(r: Result<List<EImzo.Cert>>, done: () -> Unit) {
            val list = r.getOrNull()
            if (list.isNullOrEmpty()) {
                val why = r.exceptionOrNull()?.message ?: "E-IMZO ilovasi bu ilovaga kalit ko'rsatmadi (bo'sh ro'yxat)."
                val local = runCatching { Keys.scan(this) }.getOrDefault(emptyList())
                AlertDialog.Builder(this).setTitle("E-IMZO'dan kalit olinmadi")
                    .setMessage(why + "\n\n" +
                        (if (local.isNotEmpty()) "Telefonda ${local.size} ta .pfx kalit bor (${local.first().name}). Imzolash uchun u E-IMZO ilovasiga qo'shilgan va E-IMZO «localhost»ga ruxsat bergan bo'lishi kerak."
                        else "Telefonda .pfx kalit ham topilmadi — «Kalitlar» bo'limida ruxsat bering yoki faylni tanlang.") +
                        "\n\nE-IMZO ilovasida «Brauzer bilan ishlash» yoqilgan bo'lsin; «localhost» ruxsat so'rasa — ruxsat bering.")
                    .setPositiveButton("Kalitlar bo'limi") { _, _ -> showKeys() }
                    .setNeutralButton("Qayta urinish") { _, _ -> chooseEImzoKey(done) }
                    .setNegativeButton("Yopish", null).show()
                return
            }
            AlertDialog.Builder(this).setTitle("Kalitni tanlang")
                .setItems(list.map { "${it.title()}\n${it.org.uppercase()}\nINN ${it.loginTin} · ${it.validTo.take(10)} gacha" }.toTypedArray()) { _, i ->
                    val c = list[i]
                    store.eimzoSerial = c.serial
                    store.eimzoName = c.title() + (if (c.org.isNotBlank()) " — " + c.org.uppercase() else "")
                    store.eimzoValidTo = c.validTo
                    if (c.loginTin.isNotBlank()) store.tin = c.loginTin
                    store.keyJson = JSONObject().put("cn", c.title()).put("org", c.org.uppercase()).put("tin", c.tin).put("pinfl", c.pinfl)
                        .put("validTo", parseEImzoDate(c.validTo)).toString()
                    store.loginByKey = true
                    store.saveToken(null)
                    toast("Kalit tanlandi: ${c.title()}")
                    done()
                }.show()
    }

    private fun parseEImzoDate(s: String): Long = runCatching {
        java.text.SimpleDateFormat("yyyy.MM.dd HH:mm:ss", java.util.Locale.US).parse(s.trim())?.time ?: 0L
    }.getOrDefault(0L)

    private fun openKey(k: Keys.KeyFile) {
        val e = EditText(this).apply {
            hint = "Kalit paroli"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this).setTitle(k.name)
            .setMessage("Sertifikat ma'lumotini ko'rish uchun kalit parolini kiriting. Parol saqlanmaydi.")
            .setView(e)
            .setPositiveButton("O'qish") { _, _ ->
                work("Kalit o'qilmoqda…", { Keys.read(k.file, e.text.toString()) }) { info -> showKeyInfo(k, info) }
            }
            .setNeutralButton("Faqat INN'ni olish") { _, _ ->
                if (k.tin.isBlank()) toast("Fayl nomida INN yo'q")
                else confirm("Sotuvchi INN sifatida ${k.tin} qo'yilsinmi?") { store.tin = k.tin; toast("INN saqlandi") }
            }
            .setNegativeButton("Bekor", null).show()
    }

    private fun showKeyInfo(k: Keys.KeyFile, info: Keys.Info) {
        val left = info.validTo?.let { (it.time - System.currentTimeMillis()) / 86_400_000L }
        val msg = buildString {
            append("Egasi: ${info.cn}\n")
            if (info.org.isNotBlank()) append("Tashkilot: ${info.org}\n")
            if (info.title.isNotBlank()) append("Lavozim: ${info.title}\n")
            append("INN: ${info.tin.ifBlank { "—" }}\nJShShIR: ${info.pinfl.ifBlank { "—" }}\n")
            append("Amal qiladi: ${Keys.fmt(info.validFrom)} — ${Keys.fmt(info.validTo)}")
            if (left != null) append(if (left < 0) "\n\nMUDDATI TUGAGAN!" else "\n\nQolgan: $left kun")
            val tin = info.tin.ifBlank { k.tin }
            if (tin.isNotBlank() && tin != store.tin) append("\n\nDiqqat: kalit INN'i ($tin) sozlamalardagi INN'dan (${store.tin}) farq qiladi.")
        }
        AlertDialog.Builder(this).setTitle("Sertifikat").setMessage(msg)
            .setPositiveButton("Asosiy kalit qilish") { _, _ ->
                store.keyJson = info.toJson(k.file.absolutePath).toString()
                val tin = info.tin.ifBlank { k.tin }
                if (tin.isNotBlank()) store.tin = tin
                toast("Asosiy kalit saqlandi"); showKeys()
            }
            .setNegativeButton("Yopish", null).show()
    }

    // ================= Sozlamalar =================

    private fun showSettings() {
        screen = "settings"
        page("Didox sozlamalari", true) {
            addView(text("Ilova Didox'da EHF yaratadi va telefondagi E-IMZO ilovasi orqali imzolab, xaridorga yuboradi.", 14f, alpha = 0.8f))
            addView(labeled("Partner-token", input("Didox akkaunt-menejeridan olinadi", store.partnerToken) { store.partnerToken = it }))
            addView(text("Token Didox akkaunt-menejeri orqali beriladi: Telegram t.me/Didox_account", 13f, alpha = 0.65f))
            addView(labeled("Korxona INN (sotuvchi)", input("9 xonali INN", store.tin, true) { store.tin = it }))

            addView(section("E-IMZO kalit (telefondagi E-IMZO ilovasi)"))
            addView(card(if (store.eimzoSerial.isNotBlank()) 0x2215803D else 0x14808080) {
                addView(text(store.eimzoName.ifBlank { "Kalit tanlanmagan" }, 16f, true))
                if (store.eimzoSerial.isNotBlank()) addView(text("Seriya: ${store.eimzoSerial}\nAmal qiladi: ${store.eimzoValidTo}", 13f, alpha = 0.7f))
                addView(btn("E-IMZO ilovasidan kalitni tanlash") { chooseEImzoKey { showSettings() } })
            })
            addView(text("Telefondagi E-IMZO ilovasida «Brauzer bilan ishlash» yoqilgan bo'lishi kerak. Birinchi ulanishda E-IMZO «localhost» uchun ruxsat so'raydi — ruxsat bering.", 13f, alpha = 0.65f))
            addView(labeled("Didox'ga kirish usuli", text(if (store.loginByKey) "E-IMZO kalit bilan (parolsiz)" else "Parol bilan", 17f).apply {
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setItems(arrayOf("E-IMZO kalit bilan (parolsiz)", "Parol bilan")) { _, i ->
                            store.loginByKey = i == 0; store.saveToken(null); showSettings()
                        }.show()
                }
            }))
            addView(labeled("Yaratilgandan keyin darhol imzolash", text(if (store.autoSign) "Ha — yaratish bilan birga imzolanadi" else "Yo'q — avval qoralama, keyin imzolash", 17f).apply {
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { store.autoSign = !store.autoSign; showSettings() }
            }))
            addView(section("Parol bilan kirish (ixtiyoriy)"))
            addView(labeled("Didox akkaunt paroli", input("didox.uz → Profil → Akkaunt", store.password) { store.password = it }.apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }))
            addView(text("Parol didox.uz saytida Profil → Akkaunt bo'limida o'rnatiladi. U faqat shu telefonda saqlanadi.", 13f, alpha = 0.65f))
            addView(labeled("Yangi mahsulotlar uchun QQS %", input("12", store.defaultVat, true) { store.defaultVat = it }))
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
            addView(section("Hippo"))
            addView(text("Hippo (edi.hippo.uz) ilova ichidagi brauzerda ochiladi va telefondagi E-IMZO ilovasini ko'radi — kalit bilan kirasiz va imzolaysiz. Faktura ma'lumotlari pastdagi panelda bir bosishda nusxalanadi.", 13f, alpha = 0.7f))
            addView(btn("Hippo'ni ochish") { current = null; showBrowser(HIPPO_URL) })
        }
    }
}
