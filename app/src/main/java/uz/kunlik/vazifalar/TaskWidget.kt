package uz.kunlik.vazifalar

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId

class TaskWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { update(ctx, mgr, it) }
        scheduleMidnight(ctx)
    }

    override fun onEnabled(ctx: Context) {
        scheduleMidnight(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        when (intent.action) {
            ACTION_TOGGLE -> {
                val id = intent.getStringExtra(EXTRA_ID) ?: return
                val date = intent.getStringExtra(EXTRA_DATE)?.let { LocalDate.parse(it) }
                    ?: LocalDate.now()
                // Kecha ochiq qolgan vidjetdagi bosish bugunga yozilmasligi uchun sana bilan saqlanadi
                Store.toggle(ctx, date, id)
                refreshAll(ctx)
            }
            ACTION_REFRESH -> {
                refreshAll(ctx)
                scheduleMidnight(ctx)
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "uz.kunlik.vazifalar.TOGGLE"
        const val ACTION_REFRESH = "uz.kunlik.vazifalar.REFRESH"
        const val EXTRA_ID = "id"
        const val EXTRA_DATE = "date"

        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val FADED = 0x99FFFFFF.toInt()
        private const val GOLD = 0xFFE3B651.toInt()

        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, TaskWidget::class.java))
            ids.forEach { update(ctx, mgr, it) }
        }

        fun update(ctx: Context, mgr: AppWidgetManager, widgetId: Int) {
            val today = LocalDate.now()
            val tasks = Tasks.forDay(today)
            val done = tasks.count { Store.isDone(ctx, today, it.id) }

            val rv = RemoteViews(ctx.packageName, R.layout.widget)
            rv.setTextViewText(R.id.title, Fmt.date(today))
            rv.setTextViewText(R.id.count, "$done / ${tasks.size}")
            rv.setProgressBar(R.id.progress, tasks.size, done, false)

            val items = RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(true)
                .setViewTypeCount(2)
            var section = ""
            var n = 0L
            for (t in tasks) {
                if (t.section != section) {
                    section = t.section
                    val h = RemoteViews(ctx.packageName, R.layout.widget_header)
                    h.setTextViewText(R.id.header, section)
                    items.addItem(n++, h)
                }
                val isDone = Store.isDone(ctx, today, t.id)
                val row = RemoteViews(ctx.packageName, R.layout.widget_item)
                row.setTextViewText(R.id.box, if (isDone) "☑" else "☐")
                row.setTextColor(R.id.box, if (isDone) GOLD else WHITE)
                row.setTextViewText(R.id.text, t.title)
                row.setTextColor(R.id.text, if (isDone) FADED else WHITE)
                row.setOnClickFillInIntent(
                    R.id.row,
                    Intent()
                        .putExtra(EXTRA_ID, t.id)
                        .putExtra(EXTRA_DATE, today.toString())
                )
                items.addItem(n++, row)
            }
            rv.setRemoteAdapter(R.id.list, items.build())

            val template = Intent(ctx, TaskWidget::class.java).setAction(ACTION_TOGGLE)
            rv.setPendingIntentTemplate(
                R.id.list,
                PendingIntent.getBroadcast(
                    ctx, 0, template,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
            )

            val open = PendingIntent.getActivity(
                ctx, 1, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            rv.setOnClickPendingIntent(R.id.headerBar, open)

            mgr.updateAppWidget(widgetId, rv)
        }

        // Yarim tunda vidjet yangi kunga o'tadi va belgilar tozalanadi
        fun scheduleMidnight(ctx: Context) {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val at = LocalDate.now().plusDays(1)
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant().toEpochMilli() + 5_000
            val pi = PendingIntent.getBroadcast(
                ctx, 2,
                Intent(ctx, TaskWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}
