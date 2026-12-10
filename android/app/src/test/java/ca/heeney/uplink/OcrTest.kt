package ca.heeney.uplink

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTest {
    @Test fun languageModels() {
        val cases = mapOf(
            "en-CA" to "eng", "en" to "eng", "fr-CA" to "fra", "es-MX" to "spa",
            "de" to "deu", "zh-CN" to "chi_sim", "zh-Hant" to "chi_tra", "zh-HK" to "chi_tra",
            "nb" to "nor", "nn" to "nor", "sr-Latn" to "srp_latn", "az-Cyrl" to "aze_cyrl",
            "uz-Cyrl" to "uzb_cyrl", "fil" to "fil", "jpn" to "jpn",
        )
        for ((tag, model) in cases) assertEquals(tag, model, Ocr.model(tag))
        assertNull(Ocr.model("not-a-language"))
    }

    @Test fun automaticUsesLocale() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es-MX"))
            assertEquals("spa", Ocr.model("auto"))
        } finally {
            Locale.setDefault(old)
        }
    }

    @Test fun combinesPictureAndAccessibility() {
        assertEquals("Post\nExam January 12\nTeams", Ocr.combine("Post\nExam January 12", "Teams\nExam January 12"))
        assertEquals("Accessibility only", Ocr.combine("", "Accessibility only"))
        assertEquals("OCR only", Ocr.combine("OCR only", ""))
        assertEquals(12_000, Ocr.combine("x".repeat(12_000), "extra").length)
        assertTrue(Ocr.combine("OCR", "Accessibility").startsWith("OCR\n"))
    }
}
