package uz.faktura.didox

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class EImzoError(message: String) : Exception(message)

/**
 * Telefondagi E-IMZO ilovasining "Brauzer bilan ishlash" serveri (127.0.0.1:64443) bilan ishlaydi —
 * kompyuterdagi E-IMZO bilan bir xil protokol (CAPIWS). Kalit va parol E-IMZO ilovasida qoladi:
 * har bir imzoni foydalanuvchi E-IMZO oynasida tasdiqlaydi.
 */
object EImzo {

    private const val ORIGIN = "http://localhost"

    // E-IMZO'ning rasmiy hujjatlaridagi ochiq "localhost" API-kalitlari (dasturchilar uchun)
    private val API_KEYS = listOf(
        "localhost",
        "96D0C1491615C82B9A54D9989779DF825B690748224C2B04F500F370D51827CE" +
            "2644D8D4A82C18184D73AB8530BB8ED537269603F61DB0D03D2104ABF789970B",
        "127.0.0.1",
        "A7BCFA5D490B351BE0754130DF03A068F855DB4333D43921125B9CF2670EF6A4" +
            "0370C646B90401955E1F7BC9CDBF59CE0B2C5467D820BE189C845D0B79CFC96F"
    )

    private val ENDPOINTS = listOf(
        "wss://127.0.0.1:64443/service/cryptapi",
        "ws://127.0.0.1:64646/service/cryptapi"
    )

    @Volatile private var working: String? = null

    /** Faqat 127.0.0.1/localhost uchun: E-IMZO ilovasining o'z-o'zidan imzolangan sertifikatiga ishonadi. */
    val client: OkHttpClient by lazy {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trust), SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            .hostnameVerifier { host, _ -> host == "127.0.0.1" || host == "localhost" }
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun once(url: String, payload: String, timeoutSec: Long): JSONObject {
        val latch = CountDownLatch(1)
        var result: String? = null
        var err: Throwable? = null
        val req = Request.Builder().url(url).header("Origin", ORIGIN).build()
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(payload)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                result = text
                latch.countDown()
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                err = t
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                latch.countDown()
            }
        })
        if (!latch.await(timeoutSec, TimeUnit.SECONDS)) {
            ws.cancel()
            throw EImzoError("E-IMZO javob bermadi (vaqt tugadi). E-IMZO ilovasida so'rovni tasdiqladingizmi?")
        }
        result?.let { return JSONObject(it) }
        throw java.io.IOException(err?.message ?: "aloqa uzildi")
    }

    private fun call(payload: JSONObject, timeoutSec: Long = 180): JSONObject {
        val urls = working?.let { listOf(it) + ENDPOINTS.filter { u -> u != it } } ?: ENDPOINTS
        var last: Exception? = null
        for (u in urls) {
            try {
                val r = once(u, payload.toString(), timeoutSec)
                working = u
                if (!r.optBoolean("success", false)) {
                    val reason = r.optString("reason").ifBlank { r.toString().take(300) }
                    throw EImzoError("E-IMZO: $reason")
                }
                return r
            } catch (e: EImzoError) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw EImzoError(
            "Telefondagi E-IMZO ilovasiga ulanib bo'lmadi (127.0.0.1:64443).\n" +
                "E-IMZO ilovasini ochib, «Brauzer bilan ishlash» yoqilganini tekshiring." +
                (last?.message?.let { "\n($it)" } ?: "")
        )
    }

    private fun apikey() {
        call(JSONObject().put("name", "apikey").put("arguments", JSONArray(API_KEYS)), 120)
    }

    /** E-IMZO alias qatoridan ma'lumot: "cn=...,o=...,1.2.860.3.16.1.1=311322614,serialnumber=...,validto=..." */
    class Cert(val raw: JSONObject) {
        val alias: String = raw.optString("alias")
        private fun f(key: String): String =
            Regex("(?:^|,)" + Regex.escape(key) + "=([^,]*)").find(alias)?.groupValues?.get(1)?.trim() ?: ""

        val cn get() = f("cn")
        val org get() = f("o")
        val tin get() = f("1.2.860.3.16.1.1").ifEmpty { f("uid").takeIf { it.length == 9 } ?: "" }
        val pinfl get() = f("1.2.860.3.16.1.2")
        val serial get() = f("serialnumber")
        val validTo get() = f("validto")
        val validFrom get() = f("validfrom")

        /** Didox'ga kirish uchun INN: tashkilot INN'i, bo'lmasa JShShIR. */
        val loginTin get() = tin.ifEmpty { pinfl }

        fun title() = cn.split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
    }

    fun certificates(): List<Cert> {
        apikey()
        val arr = call(JSONObject().put("plugin", "pfx").put("name", "list_all_certificates"))
            .optJSONArray("certificates") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { Cert(it) }
    }

    fun find(serial: String): Cert {
        val list = certificates()
        if (list.isEmpty()) throw EImzoError("E-IMZO ilovasida kalit topilmadi.")
        return list.firstOrNull { it.serial.equals(serial, true) }
            ?: if (serial.isBlank() && list.size == 1) list[0]
            else throw EImzoError("Tanlangan kalit E-IMZO ilovasida topilmadi. Sozlamalarda kalitni qayta tanlang.")
    }

    /** Ma'lumotni (base64) imzolaydi. Natija: PKCS7 (base64) va imzo (hex). */
    fun sign(cert: Cert, dataB64: String): Pair<String, String> {
        apikey()
        val loaded = call(
            JSONObject().put("plugin", "pfx").put("name", "load_key").put(
                "arguments", JSONArray(
                    listOf(
                        cert.raw.optString("disk"), cert.raw.optString("path"),
                        cert.raw.optString("name"), cert.raw.optString("alias")
                    )
                )
            ), 300
        )
        val keyId = loaded.optString("keyId")
        if (keyId.isBlank()) throw EImzoError("Kalit ochilmadi (parol kiritilmadimi?)")
        val s = call(
            JSONObject().put("plugin", "pkcs7").put("name", "create_pkcs7")
                .put("arguments", JSONArray(listOf(dataB64, keyId, "no"))), 300
        )
        val p7 = s.optString("pkcs7_64")
        if (p7.isBlank()) throw EImzoError("E-IMZO imzo qaytarmadi")
        return p7 to s.optString("signature_hex")
    }
}
