package ca.heeney.uplink

import android.appwidget.AppWidgetManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Inflates the real RemoteViews at its 2x2 size, in both launcher themes. Screenshots land in
 *  Gradle's additional test output, without opening a window on anyone's desktop. */
@RunWith(AndroidJUnit4::class)
class UpcomingWidgetTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun cardRendersInDarkAndLightModes() {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val now = today.atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
        fun at(days: Long, time: LocalTime) = today.plusDays(days).atTime(time).atZone(zone).toInstant().toEpochMilli()
        val entries = listOf(
            Upcoming.Entry("dentist", "Call the dentist", Upcoming.Moment(at(0, LocalTime.of(15, 0)), 0, false), null, false, false, 0, 0),
            Upcoming.Entry("bins", "Put the bins out", Upcoming.Moment(at(1, LocalTime.of(9, 0)), 1, false), null, false, false, 0, 0),
            Upcoming.Entry("essay", "Hand in the essay", Upcoming.Moment(at(2, LocalTime.MAX), 2, true), null, false, false, 0, 0),
        )
        render("widget-dark", Configuration.UI_MODE_NIGHT_YES, entries, now) { view ->
            assertEquals("Call the dentist", view.findViewById<TextView>(R.id.widget_hero_title).text)
            assertEquals("3", view.findViewById<TextView>(R.id.widget_count).text)
            for (rowId in listOf(R.id.widget_row_2, R.id.widget_row_3)) {
                val row = view.findViewById<ViewGroup>(rowId)
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    assertTrue("${resourcesName(child.id)} is clipped", child.top + child.height <= row.height)
                    if (child is TextView) {
                        val lastLine = child.lineCount - 1
                        assertTrue("${resourcesName(child.id)} clips its text", child.layout.getLineBottom(lastLine) <= child.height)
                    }
                }
            }
        }
        render("widget-light", Configuration.UI_MODE_NIGHT_NO, entries, now)
    }

    @Test fun providerIsRegisteredAsATwoByTwoWidget() {
        val ctx = inst.targetContext
        val info = AppWidgetManager.getInstance(ctx).installedProviders.first { it.provider.packageName == ctx.packageName }
        assertEquals(2, info.targetCellWidth)
        assertEquals(2, info.targetCellHeight)
        assertEquals(R.layout.widget_upcoming, info.initialLayout)
        assertEquals(R.layout.widget_upcoming, info.previewLayout)
    }

    @Test fun emptyCardIsCompactAndClear() {
        render("widget-empty", Configuration.UI_MODE_NIGHT_YES, emptyList(), System.currentTimeMillis()) { view ->
            assertEquals("All clear", view.findViewById<TextView>(R.id.widget_hero_time).text)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_row_2).visibility)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_row_3).visibility)
        }
    }

    private fun resourcesName(id: Int): String = inst.targetContext.resources.getResourceEntryName(id)

    private fun render(
        name: String,
        night: Int,
        entries: List<Upcoming.Entry>,
        now: Long,
        inspect: (View) -> Unit = {},
    ) {
        val base = inst.targetContext
        val config = Configuration(base.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
        val ctx = base.createConfigurationContext(config)
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        inst.runOnMainSync {
            val parent = FrameLayout(ctx)
            val view = UpcomingWidget.views(ctx, entries, entries.size, now).apply(ctx, parent)
            parent.addView(view)
            val density = ctx.resources.displayMetrics.density
            val width = (180 * density).toInt()
            val height = (180 * density).toInt()
            parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, width, height)
            inspect(view)
            if (dir != null) {
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                parent.draw(Canvas(bmp))
                File(dir).mkdirs()
                File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
