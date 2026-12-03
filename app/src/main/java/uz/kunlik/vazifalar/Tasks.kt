package uz.kunlik.vazifalar

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

data class Task(
    val id: String,
    val section: String,
    val title: String,
    val goal: Int? = null,
    val rule: (LocalDate) -> Boolean = { true }
)

object Tasks {
    private const val ERTALAB = "🌅 Ertalab"
    private const val KUNDUZ = "☀️ Kun davomida"
    private const val KECHQURUN = "🌙 Kechki payt"
    private const val OY = "🗓 Oy davomida"
    private const val PAYSHANBA = "★ Payshanbadan jumaga o'tar kechasi"
    private const val TALIM = "📚 Ta'lim, sport va intizom"

    val all = listOf(
        Task("m1", ERTALAB, "Bomdod namozini masjidda o'qish (100 ming / qazo 500 ming)"),
        Task("m2", ERTALAB, "Tongi zikrlar"),
        Task("m3", ERTALAB, "36-surani tilovat qilish"),
        Task("m4", ERTALAB, "25 minut kitob yodlash"),

        Task("d1", KUNDUZ, "Hojat namozi o'qish"),
        Task("d2", KUNDUZ, "Fiqh ilmidan dars qilish"),
        Task("d3", KUNDUZ, "«Yo Robb» 1100 marta aytish (farzand tarbiyasi)"),
        Task("d4", KUNDUZ, "2 daqiqa nutq mashqi"),
        Task("d5", KUNDUZ, "Farzandlarga qattiq tegmaslik"),
        Task("d6", KUNDUZ, "Va'daga amal qilish (BNA. FOCh. XNIF. XLUQ. XRIZ. BB. KJK. RBO. FKIK)"),

        Task("e1", KECHQURUN, "56-surani tilovat qilish"),
        Task("e2", KECHQURUN, "67-surani tilovat qilish"),
        Task("e3", KECHQURUN, "Xufton namozini masjidda o'qish"),
        Task("e4", KECHQURUN, "Tungi zikrlar va «Robbi yassir» (7 marta)"),

        Task("o1", OY, "Ro'za tutish", goal = 18),
        Task("o2", OY, "Tahajjud o'qish", goal = 18),

        Task("p1", PAYSHANBA, "«Yo G'oniy» 10 000 dona (10 hafta)") {
            it.dayOfWeek == DayOfWeek.THURSDAY
        },

        Task("t1", TALIM, "Kitob yodlash"),
        Task("t2", TALIM, "Ingliz tili so'z yodlash"),
        // Jadvaldagidek: 3 ga bo'linadigan kunlar (6, 9, 12 ... 30) va shanba kunlari
        Task("t3", TALIM, "◆ Ingliz tili 3–7 kunlik") {
            it.dayOfMonth % 3 == 0 || it.dayOfWeek == DayOfWeek.SATURDAY
        },
        Task("t4", TALIM, "Karra yodlash"),
        Task("t5", TALIM, "● Sport: otjimaniya, prisedaniya") {
            it.dayOfWeek == DayOfWeek.WEDNESDAY || it.dayOfWeek == DayOfWeek.SATURDAY
        },
        Task("t6", TALIM, "Kunlik ball hisoblash")
    )

    fun forDay(d: LocalDate): List<Task> = all.filter { it.rule(d) }

    fun goal(t: Task, ym: YearMonth): Int =
        t.goal ?: (1..ym.lengthOfMonth()).count { t.rule(ym.atDay(it)) }
}

object Store {
    private fun prefs(c: Context) = c.getSharedPreferences("kunlik", Context.MODE_PRIVATE)
    private fun key(d: LocalDate, id: String) = "$d|$id"

    fun isDone(c: Context, d: LocalDate, id: String): Boolean =
        prefs(c).getBoolean(key(d, id), false)

    fun toggle(c: Context, d: LocalDate, id: String) {
        val k = key(d, id)
        val p = prefs(c)
        val e = p.edit()
        if (p.getBoolean(k, false)) e.remove(k) else e.putBoolean(k, true)
        e.apply()
    }

    fun monthCount(c: Context, id: String, ym: YearMonth): Int =
        (1..ym.lengthOfMonth()).count { isDone(c, ym.atDay(it), id) }
}

object Fmt {
    private val OYLAR = arrayOf(
        "yanvar", "fevral", "mart", "aprel", "may", "iyun",
        "iyul", "avgust", "sentabr", "oktabr", "noyabr", "dekabr"
    )
    private val KUNLAR = arrayOf(
        "Dushanba", "Seshanba", "Chorshanba", "Payshanba", "Juma", "Shanba", "Yakshanba"
    )

    fun date(d: LocalDate): String =
        "${d.dayOfMonth}-${OYLAR[d.monthValue - 1]}, ${KUNLAR[d.dayOfWeek.value - 1]}"
}
