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

    /** Downloads, DSKEYS va boshqa odatiy joylardan .pfx fayllarni qidiradi. */
    fun scan(): List<KeyFile> {
        val root = Environment.getExternalStorageDirectory()
        val found = linkedMapOf<String, KeyFile>()
        val dirs = listOf(
            File(root, Environment.DIRECTORY_DOWNLOADS), File(root, "DSKEYS"), File(root, "dskeys"),
            File(root, Environment.DIRECTORY_DOCUMENTS), File(root, "E-IMZO"), File(root, "Telegram"),
            File(root, "Android/media/org.telegram.messenger"), root
        )
        fun walk(d: File, depth: Int) {
            if (depth > 5 || !d.isDirectory || d.name == "data" || d.name == "obb") return
            val list = d.listFiles() ?: return
            for (f in list) {
                if (f.isDirectory) walk(f, depth + 1)
                else if (f.name.lowercase().endsWith(".pfx") || f.name.lowercase().endsWith(".p12"))
                    found.putIfAbsent(f.canonicalPath, KeyFile(f))
            }
        }
        for (d in dirs) walk(d, if (d == root) 3 else 0)
        return found.values.sortedByDescending { it.file.lastModified() }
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
