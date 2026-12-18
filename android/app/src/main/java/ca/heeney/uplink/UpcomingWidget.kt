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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The 2x2 home-screen card. It reads the same on-device Store as the app; no sync or network
 *  work happens here. The next task leads and one more sits at the bottom. */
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
        private val fontIo = Executors.newSingleThreadExecutor { r -> Thread(r, "widget-font") }
        private val fontFetching = AtomicBoolean(false)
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
            val ids = manager.getAppWidgetIds(ComponentName(app, UpcomingWidget::class.java))
            if (ids.isEmpty()) return
            refreshNdot(app)
            val now = System.currentTimeMillis()
            val entries = Upcoming.entries(Store.all("item"), Store.all("place"), now)
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, width)
                val size = minOf(width, height).takeIf { it > 0 } ?: 110
                manager.updateAppWidget(id, views(app, entries, now, size))
            }
            scheduleTick(app, entries, now)
        }

        internal fun views(
            ctx: Context,
            entries: List<Upcoming.Entry>,
            nowMs: Long = System.currentTimeMillis(),
            sizeDp: Int = 110,
            zone: ZoneId = ZoneId.systemDefault(),
        ): RemoteViews {
            val out = RemoteViews(ctx.packageName, R.layout.widget_upcoming)
            val compact = sizeDp < 140
            if (!compact) sizeForLauncher(out)
            val primary = ContextCompat.getColor(ctx, R.color.widget_text)
            val secondary = ContextCompat.getColor(ctx, R.color.widget_text_secondary)
            val accent = ContextCompat.getColor(ctx, R.color.widget_accent)
            out.setOnClickPendingIntent(R.id.widget_root, activityIntent(ctx, null))

            if (entries.isEmpty()) {
                out.setTextViewText(R.id.widget_day, "")
                displayTime(out, ctx, "All clear", accent, compact)
                out.setTextViewText(R.id.widget_title, "Nothing scheduled")
                out.setTextColor(R.id.widget_title, secondary)
                out.setContentDescription(R.id.widget_hero, "Nothing scheduled. Open Nullspace.")
                out.setViewVisibility(R.id.widget_next, View.GONE)
                return out
            }

            out.setTextColor(R.id.widget_title, primary)
            val first = entries.first()
            val p = Upcoming.presentation(first, nowMs, zone)
            val day = if (first.moment == null && !first.placeSet) "Place not set" else p.day
            val time = if (first.moment == null) first.place ?: "a place" else p.time
            out.setTextViewText(R.id.widget_day, day)
            displayTime(out, ctx, time, accent, compact)
            out.setTextViewText(R.id.widget_title, first.title)
            out.setContentDescription(R.id.widget_hero, "${first.title}, $day $time")
            out.setOnClickPendingIntent(R.id.widget_hero, activityIntent(ctx, first.uid))

            val next = entries.getOrNull(1)
            if (next == null) {
                out.setViewVisibility(R.id.widget_next, View.GONE)
            } else {
                val np = Upcoming.presentation(next, nowMs, zone)
                out.setViewVisibility(R.id.widget_next, View.VISIBLE)
                out.setTextViewText(R.id.widget_next_time, "${np.day} ${np.time}")
                out.setTextViewText(R.id.widget_next_title, next.title)
                out.setContentDescription(R.id.widget_next, "${next.title}, ${np.day} ${np.time}")
                out.setOnClickPendingIntent(R.id.widget_next, activityIntent(ctx, next.uid))
            }
            return out
        }

        /** RemoteViews has no public custom-font text API. Draw only the display time with the
         *  cached Ndot font when available; the regular TextView remains the fallback. */
        private fun displayTime(out: RemoteViews, ctx: Context, text: String, color: Int, compact: Boolean) {
            out.setTextViewText(R.id.widget_time, text)
            val textSize = if (text.length > 7) (if (compact) 20f else 24f) else (if (compact) 26f else 34f)
            out.setTextViewTextSize(R.id.widget_time, TypedValue.COMPLEX_UNIT_SP, textSize)
            val typeface = ndot(ctx)
            if (typeface == null) {
                out.setViewVisibility(R.id.widget_time, View.VISIBLE)
                out.setViewVisibility(R.id.widget_time_font, View.GONE)
                return
            }
            val density = ctx.resources.displayMetrics.density
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                this.color = color
                this.textSize = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, textSize, ctx.resources.displayMetrics,
                )
            }
            val maxWidth = ((if (compact) 92 else 130) * density).toInt().coerceAtLeast(1)
            val width = maxOf(1, minOf(maxWidth, Math.ceil(paint.measureText(text).toDouble()).toInt()))
            val height = ((if (compact) 32 else 42) * density).toInt().coerceAtLeast(1)
            if (paint.measureText(text) > width) paint.textScaleX = width / paint.measureText(text)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val baseline = height / 2f - (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
            Canvas(bmp).drawText(text, 0f, baseline, paint)
            out.setImageViewBitmap(R.id.widget_time_font, bmp)
            out.setViewVisibility(R.id.widget_time, View.GONE)
            out.setViewVisibility(R.id.widget_time_font, View.VISIBLE)
        }

        /** Nothing lays a 2x2 out around 158–177dp even though the provider metadata is 110dp.
         *  Spend that room on the next event instead of shrinking the same layout into dead space. */
        private fun sizeForLauncher(out: RemoteViews) {
            out.setViewPadding(R.id.widget_root, dp(out, 12), dp(out, 12), dp(out, 12), dp(out, 12))
            out.setViewLayoutHeight(R.id.widget_day, 14f, TypedValue.COMPLEX_UNIT_DIP)
            out.setViewLayoutHeight(R.id.widget_time_box, 42f, TypedValue.COMPLEX_UNIT_DIP)
            out.setViewLayoutHeight(R.id.widget_title, 45f, TypedValue.COMPLEX_UNIT_DIP)
            out.setViewLayoutHeight(R.id.widget_next_time, 14f, TypedValue.COMPLEX_UNIT_DIP)
            out.setViewLayoutHeight(R.id.widget_next_title, 19f, TypedValue.COMPLEX_UNIT_DIP)
            out.setTextViewTextSize(R.id.widget_day, TypedValue.COMPLEX_UNIT_SP, 11f)
            out.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, 17f)
            out.setInt(R.id.widget_title, "setMaxLines", 2)
            out.setTextViewTextSize(R.id.widget_next_time, TypedValue.COMPLEX_UNIT_SP, 11f)
            out.setTextViewTextSize(R.id.widget_next_title, TypedValue.COMPLEX_UNIT_SP, 14f)
        }

        private fun dp(out: RemoteViews, value: Int): Int =
            (value * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

        private fun ndotFile(ctx: Context) = File(ctx.filesDir, "fonts/ndot55.otf")

        /** The WebView used to be the only thing that populated this cache. Fetch the same font
         *  from the configured hub for a widget-only install, then redraw without blocking main. */
        internal fun refreshNdot(ctx: Context) {
            val app = ctx.applicationContext
            if (ndotFile(app).length() > 0 || HubSync.url() == null || !fontFetching.compareAndSet(false, true)) return
            fontIo.execute {
                try {
                    if (HubSync.fetchTo(app, "fonts/ndot55.otf", ndotFile(app))) main.post { updateAll(app) }
                } finally {
                    fontFetching.set(false)
                }
            }
        }

        private fun ndot(ctx: Context): Typeface? = try {
            ndotFile(ctx).takeIf { it.length() > 0 }?.let(Typeface::createFromFile)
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
