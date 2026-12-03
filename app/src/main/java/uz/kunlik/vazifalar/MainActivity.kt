package uz.kunlik.vazifalar

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.YearMonth

class MainActivity : Activity() {

    private var day: LocalDate = LocalDate.now()
    private lateinit var list: LinearLayout
    private lateinit var title: TextView
    private lateinit var progress: TextView

    private val sea = 0xFF0B4F4A.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val gold = 0xFFE3B651.toInt()

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(sea)
            setPadding(px(8), px(14), px(8), px(14))
        }
        val prev = navButton("‹") { day = day.minusDays(1); render() }
        val next = navButton("›") { day = day.plusDays(1); render() }
        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        title = TextView(this).apply {
            textSize = 20f
            setTextColor(white)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        progress = TextView(this).apply {
            textSize = 14f
            setTextColor(gold)
            gravity = Gravity.CENTER
            setOnClickListener { day = LocalDate.now(); render() }
        }
        mid.addView(title)
        mid.addView(progress)
        header.addView(prev)
        header.addView(mid, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(next)

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(4), px(16), px(24))
        }
        val pin = Button(this).apply {
            text = "Ekranga vidjet qo'shish"
            setOnClickListener { pinWidget() }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(list)
            addView(pin, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(px(16), 0, px(16), px(24))
            })
        }
        val scroll = ScrollView(this).apply { addView(body) }

        root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun navButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 32f
        setTextColor(white)
        gravity = Gravity.CENTER
        minWidth = px(56)
        minHeight = px(56)
        setOnClickListener { onClick() }
    }

    private fun render() {
        val tasks = Tasks.forDay(day)
        val done = tasks.count { Store.isDone(this, day, it.id) }
        val ym = YearMonth.from(day)
        val isToday = day == LocalDate.now()
        title.text = Fmt.date(day)
        progress.text = "$done / ${tasks.size} bajarildi" + if (isToday) "  •  Bugun" else "  •  Bugunga qaytish"

        list.removeAllViews()
        var section = ""
        for (t in tasks) {
            if (t.section != section) {
                section = t.section
                list.addView(TextView(this).apply {
                    text = section
                    textSize = 14f
                    alpha = 0.7f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(px(4), px(18), px(4), px(6))
                })
            }
            list.addView(CheckBox(this).apply {
                text = "${t.title}   (${Store.monthCount(context, t.id, ym)}/${Tasks.goal(t, ym)})"
                textSize = 16f
                minHeight = px(52)
                isChecked = Store.isDone(context, day, t.id)
                setOnClickListener {
                    Store.toggle(context, day, t.id)
                    TaskWidget.refreshAll(context)
                    render()
                }
            })
        }
    }

    private fun pinWidget() {
        val mgr = getSystemService(AppWidgetManager::class.java)
        if (mgr != null && mgr.isRequestPinAppWidgetSupported) {
            mgr.requestPinAppWidget(ComponentName(this, TaskWidget::class.java), null, null)
        } else {
            Toast.makeText(
                this,
                "Bosh ekranni bosib turing → Vidjetlar → Kunlik vazifalar",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
