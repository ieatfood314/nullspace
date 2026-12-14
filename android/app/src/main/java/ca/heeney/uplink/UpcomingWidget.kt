package ca.heeney.uplink

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The 2x2 home-screen card. It reads the same on-device Store as the app; no sync or network
 *  work happens here. Three upcoming tasks fit at its default size, with taps opening the sheet. */
class UpcomingWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = updateAll(ctx)

    override fun onAppWidgetOptionsChanged(ctx: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle?) =
        updateAll(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action in CLOCK_ACTIONS) updateAll(ctx)
    }

    override fun onDisabled(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(tickIntent(ctx))
    }

    companion object {
        const val OPEN_ITEM = "ca.heeney.uplink.OPEN_ITEM"
        const val OPEN_UPCOMING = "ca.heeney.uplink.OPEN_UPCOMING"
        private const val TICK = "ca.heeney.uplink.WIDGET_TICK"
        private val CLOCK_ACTIONS = setOf(TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_LOCALE_CHANGED)
        private val main = Handler(Looper.getMainLooper())
        private var pending: Runnable? = null

        /** Coalesce a hub sync's many record merges into one launcher update. */
        fun soon(ctx: Context) {
            val app = ctx.applicationContext
            main.post {
                pending?.let { main.removeCallbacks(it) }
                val run = Runnable {
                    pending = null
                    updateAll(app)
                }
                pending = run
                main.postDelayed(run, 200)
            }
        }

        fun updateAll(ctx: Context) {
            val app = ctx.applicationContext
            Store.init(app)
            val manager = AppWidgetManager.getInstance(app)
            val component = ComponentName(app, UpcomingWidget::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis()
            val entries = Upcoming.entries(Store.all("item"), Store.all("place"), now)
            val views = views(app, entries, entries.size, now)
            for (id in ids) manager.updateAppWidget(id, views)
            scheduleTick(app, entries, now)
        }

        internal fun views(
            ctx: Context,
            entries: List<Upcoming.Entry>,
            total: Int,
            nowMs: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault(),
        ): RemoteViews {
            val out = RemoteViews(ctx.packageName, R.layout.widget_upcoming)
            val primary = ContextCompat.getColor(ctx, R.color.widget_text)
            val secondary = ContextCompat.getColor(ctx, R.color.widget_text_secondary)
            val accent = ContextCompat.getColor(ctx, R.color.widget_accent)
            out.setOnClickPendingIntent(R.id.widget_root, activityIntent(ctx, null))
            out.setTextColor(R.id.widget_hero_time, accent)

            if (entries.isEmpty()) {
                out.setTextViewText(R.id.widget_count, "")
                out.setContentDescription(R.id.widget_count, "")
                out.setTextViewText(R.id.widget_hero_day, "")
                heroTime(out, ctx, "All clear", accent)
                out.setTextViewText(R.id.widget_hero_title, "Nothing scheduled")
                out.setTextColor(R.id.widget_hero_title, secondary)
                out.setContentDescription(R.id.widget_hero, "Nothing scheduled. Open Nullspace.")
                out.setViewVisibility(R.id.widget_row_2, View.GONE)
                out.setViewVisibility(R.id.widget_row_3, View.GONE)
                return out
            }

            out.setTextViewText(R.id.widget_count, total.toString())
            out.setContentDescription(R.id.widget_count, "$total scheduled ${if (total == 1) "task" else "tasks"}")
            out.setTextColor(R.id.widget_hero_title, primary)
            bind(out, R.id.widget_hero, R.id.widget_hero_day, R.id.widget_hero_title,
                entries.first(), secondary, accent, nowMs, zone, ctx)
            bindRow(out, 2, entries.getOrNull(1), secondary, nowMs, zone, ctx)
            bindRow(out, 3, entries.getOrNull(2), secondary, nowMs, zone, ctx)
            return out
        }

        private fun bindRow(
            out: RemoteViews,
            number: Int,
            entry: Upcoming.Entry?,
            secondary: Int,
            nowMs: Long,
            zone: ZoneId,
            ctx: Context,
        ) {
            val row = rowId(number, "row")
            val time = rowId(number, "time")
            val title = rowId(number, "title")
            if (entry == null) {
                out.setViewVisibility(row, View.GONE)
                return
            }
            out.setViewVisibility(row, View.VISIBLE)
            val p = Upcoming.presentation(entry, nowMs, zone)
            out.setTextViewText(time, "${p.day}\n${p.time}")
            out.setTextColor(time, secondary)
            out.setTextViewText(title, entry.title)
            out.setContentDescription(row, "${entry.title}, ${p.day} ${p.time}")
            out.setOnClickPendingIntent(row, activityIntent(ctx, entry.uid))
        }

        private fun bind(
            out: RemoteViews,
            row: Int,
            dayId: Int,
            titleId: Int,
            entry: Upcoming.Entry,
            secondary: Int,
            accent: Int,
            nowMs: Long,
            zone: ZoneId,
            ctx: Context,
        ) {
            val p = Upcoming.presentation(entry, nowMs, zone)
            out.setTextViewText(dayId, p.day)
            out.setTextColor(dayId, secondary)
            heroTime(out, ctx, p.time, accent)
            out.setTextViewText(titleId, entry.title)
            out.setContentDescription(row, "${entry.title}, ${p.day} ${p.time}")
            out.setOnClickPendingIntent(row, activityIntent(ctx, entry.uid))
        }

        /** RemoteViews has no public custom-font text API. Draw only the display time with the
         *  cached Ndot font when available; the regular TextView remains the fallback. */
        private fun heroTime(out: RemoteViews, ctx: Context, text: String, color: Int) {
            out.setTextViewText(R.id.widget_hero_time, text)
            val typeface = ndot(ctx)
            if (typeface == null) {
                out.setViewVisibility(R.id.widget_hero_time, View.VISIBLE)
                out.setViewVisibility(R.id.widget_hero_time_font, View.GONE)
                return
            }
            val density = ctx.resources.displayMetrics.density
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                this.color = color
                this.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 28f, ctx.resources.displayMetrics)
            }
            val maxWidth = (152 * density).toInt().coerceAtLeast(1)
            val width = maxOf(1, minOf(maxWidth, Math.ceil(paint.measureText(text).toDouble()).toInt()))
            val height = (30 * density).toInt().coerceAtLeast(1)
            if (paint.measureText(text) > width) paint.textScaleX = width / paint.measureText(text)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val baseline = height / 2f - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
            Canvas(bmp).drawText(text, 0f, baseline, paint)
            out.setImageViewBitmap(R.id.widget_hero_time_font, bmp)
            out.setViewVisibility(R.id.widget_hero_time, View.GONE)
            out.setViewVisibility(R.id.widget_hero_time_font, View.VISIBLE)
        }

        private fun rowId(number: Int, part: String): Int = when ("${part}_$number") {
            "row_2" -> R.id.widget_row_2
            "row_3" -> R.id.widget_row_3
            "time_2" -> R.id.widget_time_2
            "time_3" -> R.id.widget_time_3
            "title_2" -> R.id.widget_title_2
            "title_3" -> R.id.widget_title_3
            else -> error("Unknown widget row")
        }

        private fun ndot(ctx: Context): Typeface? = try {
            File(ctx.filesDir, "fonts/ndot55.otf").takeIf { it.length() > 0 }?.let(Typeface::createFromFile)
        } catch (_: Exception) {
            null
        }

        private fun activityIntent(ctx: Context, uid: String?): PendingIntent {
            val intent = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.parse(if (uid == null) "nullspace://upcoming" else "nullspace://task/$uid"))
                .putExtra(OPEN_UPCOMING, true)
            if (uid != null) intent.putExtra(OPEN_ITEM, uid)
            return PendingIntent.getActivity(ctx, uid?.hashCode() ?: 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun tickIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, UpcomingWidget::class.java).setAction(TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        /** Absolute times need no per-minute redraw. Refresh when an item becomes due and when
         *  day words change at midnight, without waking the screen or using exact alarms. */
        private fun scheduleTick(ctx: Context, entries: List<Upcoming.Entry>, nowMs: Long) {
            val zone = ZoneId.systemDefault()
            val midnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val nextItem = entries.mapNotNull { it.moment?.at }.filter { it > nowMs }.minOrNull() ?: Long.MAX_VALUE
            val at = minOf(midnight, nextItem).coerceAtLeast(nowMs + 1000)
            ctx.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC, at, tickIntent(ctx))
        }
    }
}
