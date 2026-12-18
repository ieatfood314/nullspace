package ca.heeney.uplink

import android.appwidget.AppWidgetManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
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
import java.net.InetAddress
import java.net.ServerSocket
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Inflates the real RemoteViews at the generic 2x2 minimum and Nothing Launcher's roughly
 *  158dp rendered 2x2 canvas. No windows are opened on anyone's desktop. */
@RunWith(AndroidJUnit4::class)
class UpcomingWidgetTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    @Test fun providerIsRegisteredAsATrueTwoByTwoWidget() {
        val ctx = inst.targetContext
        val info = AppWidgetManager.getInstance(ctx).installedProviders.first { it.provider.packageName == ctx.packageName }
        assertEquals(2, info.targetCellWidth)
        assertEquals(2, info.targetCellHeight)
        assertEquals(dp(110), info.minWidth)
        assertEquals(dp(110), info.minHeight)
        assertEquals(dp(110), info.minResizeWidth)
        assertEquals(dp(110), info.minResizeHeight)
        assertEquals(R.layout.widget_upcoming, info.initialLayout)
        assertEquals(R.layout.widget_upcoming, info.previewLayout)
    }

    @Test fun cardRendersAtBothTwoByTwoCanvasSizes() {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val now = today.atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
        fun at(days: Long, time: LocalTime) = today.plusDays(days).atTime(time).atZone(zone).toInstant().toEpochMilli()
        val entries = listOf(
            Upcoming.Entry("dentist", "Call the dentist tomorrow morning", Upcoming.Moment(at(0, LocalTime.of(15, 0)), 0, false), null, false, false, 0, 0),
            Upcoming.Entry("bins", "Put the bins out", Upcoming.Moment(at(1, LocalTime.of(9, 0)), 1, false), null, false, false, 0, 0),
            Upcoming.Entry("essay", "Hand in the essay", Upcoming.Moment(at(2, LocalTime.MAX), 2, true), null, false, false, 0, 0),
        )
        render("widget-dark-110", Configuration.UI_MODE_NIGHT_YES, 110, entries, now) { view ->
            assertEquals("Call the dentist tomorrow morning", view.findViewById<TextView>(R.id.widget_title).text)
            assertEquals(1, view.findViewById<TextView>(R.id.widget_title).lineCount)
            assertEquals("Tomorrow 09:00", view.findViewById<TextView>(R.id.widget_next_time).text)
            assertFits(view)
        }
        render("widget-dark-158", Configuration.UI_MODE_NIGHT_YES, 158, entries, now) { view ->
            assertEquals(2, view.findViewById<TextView>(R.id.widget_title).lineCount)
            assertFits(view)
        }
        render("widget-light-158", Configuration.UI_MODE_NIGHT_NO, 158, entries, now) { assertFits(it) }
    }

    @Test fun fontIsFetchedWhenItsCacheIsEmpty() {
        val ctx = inst.targetContext
        val cached = File(ctx.filesDir, "fonts/ndot55.otf")
        cached.delete()
        val font = ctx.resources.openRawResource(R.font.inter_regular).use { it.readBytes() }
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val serving = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (input.readLine()?.isNotEmpty() == true) Unit
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${font.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(font)
                    out.flush()
                }
            } catch (_: Exception) {
            } finally {
                server.close()
            }
        }
        val previousHub = Prefs.hubUrl
        try {
            Prefs.hubUrl = "http://127.0.0.1:${server.localPort}"
            UpcomingWidget.refreshNdot(ctx)
            val deadline = System.currentTimeMillis() + 5000
            while (cached.length() != font.size.toLong() && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue("the widget did not fetch its font", cached.length() == font.size.toLong())
            val entry = Upcoming.Entry("next", "Next task", Upcoming.Moment(System.currentTimeMillis() + 3600000, 0, false), null, false, false, 0, 0)
            inst.runOnMainSync {
                val parent = FrameLayout(ctx)
                val view = UpcomingWidget.views(ctx, listOf(entry), sizeDp = 158).apply(ctx, parent)
                assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_time_font).visibility)
            }
        } finally {
            Prefs.hubUrl = previousHub
            server.close()
            serving.join(1000)
            cached.delete()
        }
    }

    @Test fun emptyCardIsCompactAndClear() {
        render("widget-empty-110", Configuration.UI_MODE_NIGHT_YES, 110, emptyList(), System.currentTimeMillis()) { view ->
            assertEquals("All clear", view.findViewById<TextView>(R.id.widget_time).text)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_next).visibility)
            assertFits(view)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), inst.targetContext.resources.displayMetrics,
    ).roundToInt()

    /** Parent bounds alone miss clipped glyphs, so check each text layout's final line too. */
    private fun assertFits(view: View) {
        if (view is TextView && view.visibility == View.VISIBLE && view.text.isNotEmpty()) {
            assertTrue("${name(view)} clips its text: lineBottom=${view.layout.getLineBottom(view.lineCount - 1)}, height=${view.height}",
                view.layout.getLineBottom(view.lineCount - 1) <= view.height)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                if (child.visibility == View.GONE) continue
                assertTrue("${name(child)} is clipped by its parent", child.top + child.height <= view.height)
                assertFits(child)
            }
        }
    }

    private fun name(view: View): String = runCatching { inst.targetContext.resources.getResourceEntryName(view.id) }.getOrDefault("view")

    private fun render(
        name: String,
        night: Int,
        sizeDp: Int,
        entries: List<Upcoming.Entry>,
        now: Long,
        inspect: (View) -> Unit,
    ) {
        val base = inst.targetContext
        val config = Configuration(base.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
        val ctx = base.createConfigurationContext(config)
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        inst.runOnMainSync {
            val parent = FrameLayout(ctx)
            // Optional real Ndot for visual runs; never bundled in the public app or tests.
            File("/data/local/tmp/nullspace-ndot55.otf").takeIf { it.exists() }?.let { source ->
                val dest = File(ctx.filesDir, "fonts/ndot55.otf")
                dest.parentFile?.mkdirs()
                source.copyTo(dest, overwrite = true)
            }
            val view = UpcomingWidget.views(ctx, entries, now, sizeDp).apply(ctx, parent)
            parent.addView(view)
            val size = dp(sizeDp)
            parent.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, size, size)
            inspect(view)
            if (dir != null) {
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                parent.draw(Canvas(bmp))
                File(dir).mkdirs()
                File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
