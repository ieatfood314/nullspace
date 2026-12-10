package ca.heeney.uplink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTest {
    @Test fun readsSelectedLanguageOnDevice() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val old = Prefs.language
        try {
            Prefs.language = "es-MX"
            val image = Bitmap.createBitmap(1400, 220, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 52f
            }
            canvas.drawText("El examen es mañana a las nueve.", 35f, 130f, paint)
            val text = Ocr.read(ctx, image).lowercase()
            assertTrue(text, "examen" in text)
            assertTrue(text, "mañana" in text || "manana" in text)
            assertTrue(text, "nueve" in text)
        } finally {
            Prefs.language = old
        }
    }
}
