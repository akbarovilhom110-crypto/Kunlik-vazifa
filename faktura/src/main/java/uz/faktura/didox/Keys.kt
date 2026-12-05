package uz.faktura.didox

import android.os.Environment
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.pkcs.PKCS12PfxPdu
import org.bouncycastle.pkcs.PKCS12SafeBagFactory
import org.bouncycastle.pkcs.jcajce.JcePKCSPBEInputDecryptorProviderBuilder
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * E-IMZO PFX kalitlarini telefondan topadi va sertifikat ma'lumotlarini o'qiydi.
 * Imzolash bu yerda yo'q: E-IMZO kalitlari O'z DSt 1092 algoritmida, uni faqat E-IMZO dasturlari bajaradi.
 */
object Keys {

    class KeyFile(val file: File) {
        val name: String get() = file.name
        /** Fayl nomidagi INN: DS311322614... → 311322614 */
        val tin: String get() = Regex("DS(\\d{9})").find(file.name)?.groupValues?.get(1)
            ?: Regex("(\\d{9})").find(file.name)?.groupValues?.get(1) ?: ""
        val owner: String get() = file.nameWithoutExtension.substringAfter('_', "").replace('_', ' ').trim()
    }

    class Info(
        val cn: String, val org: String, val title: String,
        val tin: String, val pinfl: String,
        val validFrom: Date?, val validTo: Date?, val serial: String
    ) {
        fun toJson(file: String): JSONObject = JSONObject()
            .put("file", file).put("cn", cn).put("org", org).put("title", title)
            .put("tin", tin).put("pinfl", pinfl).put("serial", serial)
            .put("validTo", validTo?.time ?: 0L).put("validFrom", validFrom?.time ?: 0L)
    }

    fun canScanAll(): Boolean = Environment.isExternalStorageManager()

    /** Ilova ichiga nusxalangan kalitlar papkasi */
    fun localDir(ctx: android.content.Context) = File(ctx.filesDir, "keys").apply { mkdirs() }

    /** Yuklab olishlar (Download), DSKEYS va boshqa odatiy joylardan .pfx fayllarni qidiradi. */
    fun scan(ctx: android.content.Context): List<KeyFile> {
        val found = linkedMapOf<String, KeyFile>()
        fun add(f: File) {
            val n = f.name.lowercase()
            if (f.isFile && (n.endsWith(".pfx") || n.endsWith(".p12")))
                found.putIfAbsent(runCatching { f.canonicalPath }.getOrDefault(f.absolutePath), KeyFile(f))
        }
        fun walk(d: File, depth: Int) {
            if (depth > 6 || !d.isDirectory || d.name == "data" || d.name == "obb") return
            val list = d.listFiles() ?: return
            for (f in list) if (f.isDirectory) walk(f, depth + 1) else add(f)
        }
        // 1) Ilova ichidagi nusxalar (ruxsatsiz ham ishlaydi)
        walk(localDir(ctx), 0)
        // 2) Telefon xotirasi (fayllarga kirish ruxsati bilan)
        if (canScanAll()) {
            val roots = mutableListOf(Environment.getExternalStorageDirectory())
            ctx.getExternalFilesDirs(null).forEach { d ->
                // SD-karta ildizi: /storage/XXXX-XXXX/Android/data/... → /storage/XXXX-XXXX
                d?.absolutePath?.substringBefore("/Android/")?.let { r -> File(r).takeIf { it.isDirectory && it !in roots }?.let { roots += it } }
            }
            for (root in roots) {
                listOf("Download", "Downloads", "download", "DSKEYS", "dskeys", "Documents", "E-IMZO", "Telegram",
                    "Android/media/org.telegram.messenger", "Bluetooth").forEach { walk(File(root, it), 0) }
                walk(root, 4) // ildizning o'zi va 2 qavat ichi
            }
        }
        // 3) MediaStore orqali (ba'zi telefonlarda Download fayllari shu yerda ko'rinadi)
        runCatching {
            val uri = android.provider.MediaStore.Files.getContentUri("external")
            ctx.contentResolver.query(
                uri, arrayOf(android.provider.MediaStore.MediaColumns.DATA),
                "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? OR ${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf("%.pfx", "%.p12"), null
            )?.use { c -> while (c.moveToNext()) c.getString(0)?.let { add(File(it)) } }
        }
        return found.values.sortedByDescending { it.file.lastModified() }
    }

    /** Diagnostika: nima ko'rinyapti, nima yo'q. */
    fun report(ctx: android.content.Context): String {
        val sb = StringBuilder()
        sb.append("Fayllarga kirish ruxsati: ").append(if (canScanAll()) "BOR" else "YO'Q").append("\n")
        val dl = File(Environment.getExternalStorageDirectory(), "Download")
        sb.append("Yuklab olishlar papkasi: ${dl.absolutePath}\n")
        val names = runCatching { dl.listFiles()?.map { it.name } }.getOrNull()
        if (names == null) sb.append("  — papka ichini o'qib bo'lmadi (ruxsat yo'q)\n")
        else {
            val pfx = names.filter { it.lowercase().endsWith(".pfx") || it.lowercase().endsWith(".p12") }
            sb.append("  — ichida ${names.size} ta fayl, shundan .pfx: ${pfx.size}\n")
            pfx.forEach { sb.append("    • $it\n") }
        }
        val all = scan(ctx)
        sb.append("Ilova topgan kalitlar: ${all.size}\n")
        all.forEach { sb.append("  • ${it.name}\n    ${it.file.parent}\n") }
        return sb.toString()
    }

    /** Tanlangan faylni ilova ichiga nusxalaydi — keyin har doim ko'rinadi. */
    fun importUri(ctx: android.content.Context, uri: android.net.Uri): File {
        var name = "kalit.pfx"
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        if (!name.lowercase().endsWith(".pfx") && !name.lowercase().endsWith(".p12")) name += ".pfx"
        val f = File(localDir(ctx), name)
        ctx.contentResolver.openInputStream(uri)?.use { inp -> f.outputStream().use { inp.copyTo(it) } }
            ?: throw IllegalStateException("Faylni ochib bo'lmadi")
        return f
    }

    private val OID_TIN = ASN1ObjectIdentifier("1.2.860.3.16.1.1")
    private val OID_PINFL = ASN1ObjectIdentifier("1.2.860.3.16.1.2")
    private val OID_UID = ASN1ObjectIdentifier("0.9.2342.19200300.100.1.1")
    private val OID_CN = ASN1ObjectIdentifier("2.5.4.3")
    private val OID_O = ASN1ObjectIdentifier("2.5.4.10")
    private val OID_T = ASN1ObjectIdentifier("2.5.4.12")

    private fun rdn(n: X500Name, oid: ASN1ObjectIdentifier): String =
        n.getRDNs(oid).firstOrNull()?.first?.value?.toString() ?: ""

    /** Sertifikatni o'qiydi. Parol faqat shifrlangan bo'limni ochish uchun ishlatiladi va saqlanmaydi. */
    fun read(file: File, password: String): Info {
        val pfx = PKCS12PfxPdu(file.readBytes())
        val bc = BouncyCastleProvider()
        val certs = mutableListOf<X509CertificateHolder>()
        var lastErr: Exception? = null
        for (ci in pfx.contentInfos) {
            try {
                val f = if (ci.contentType == PKCSObjectIdentifiers.encryptedData)
                    PKCS12SafeBagFactory(ci, JcePKCSPBEInputDecryptorProviderBuilder().setProvider(bc).build(password.toCharArray()))
                else PKCS12SafeBagFactory(ci)
                for (bag in f.safeBags) (bag.bagValue as? X509CertificateHolder)?.let { certs += it }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (certs.isEmpty()) throw IllegalStateException(
            "Sertifikat o'qilmadi" + (lastErr?.message?.let { ": $it" } ?: "") + ". Parol to'g'rimi?"
        )
        // Shaxsiy sertifikat — boshqalarni imzolamagan (CA bo'lmagan) birinchisi
        val c = certs.firstOrNull { cert -> certs.none { it !== cert && it.issuer == cert.subject } } ?: certs.first()
        val s = c.subject
        return Info(
            rdn(s, OID_CN), rdn(s, OID_O), rdn(s, OID_T),
            rdn(s, OID_TIN).ifEmpty { rdn(s, OID_UID).takeIf { it.length == 9 } ?: "" },
            rdn(s, OID_PINFL),
            c.notBefore, c.notAfter, c.serialNumber.toString(16)
        )
    }

    private val df = SimpleDateFormat("dd.MM.yyyy", Locale.US)
    fun fmt(d: Date?): String = d?.let { df.format(it) } ?: "—"

    /** Saqlangan kalitning muddati: qolgan kunlar (manfiy — tugagan). */
    fun daysLeft(json: String): Long? {
        if (json.isBlank()) return null
        val to = runCatching { JSONObject(json).optLong("validTo") }.getOrNull() ?: return null
        if (to <= 0) return null
        return (to - System.currentTimeMillis()) / 86_400_000L
    }
}
