package ca.heeney.uplink

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Local screenshot OCR in the selected dictation language. Models are cached in the app's
 * private directory and downloaded on unmetered Wi-Fi only; pictures never leave the device. */
object Ocr {
    private const val MODEL_URL = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/%s.traineddata"
    private val CODES = setOf(
        "afr", "amh", "ara", "asm", "aze", "aze_cyrl", "bel", "ben", "bod", "bos", "bre", "bul",
        "cat", "ceb", "ces", "chi_sim", "chi_sim_vert", "chi_tra", "chi_tra_vert", "chr", "cos",
        "cym", "dan", "dan_frak", "deu", "deu_frak", "div", "dzo", "ell", "eng", "enm", "epo",
        "equ", "est", "eus", "fao", "fas", "fil", "fin", "fra", "frk", "frm", "fry", "gla", "gle",
        "glg", "grc", "guj", "hat", "heb", "hin", "hrv", "hun", "hye", "iku", "ind", "isl", "ita",
        "ita_old", "jav", "jpn", "jpn_vert", "kan", "kat", "kat_old", "kaz", "khm", "kir", "kmr",
        "kor", "kor_vert", "lao", "lat", "lav", "lit", "ltz", "mal", "mar", "mkd", "mlt", "mon",
        "mri", "msa", "mya", "nep", "nld", "nor", "oci", "ori", "osd", "pan", "pol", "por", "pus",
        "que", "ron", "rus", "san", "sin", "slk", "slk_frak", "slv", "snd", "spa", "spa_old",
        "sqi", "srp", "srp_latn", "sun", "swa", "swe", "syr", "tam", "tat", "tel", "tgk", "tgl",
        "tha", "tir", "ton", "tur", "uig", "ukr", "urd", "uzb", "uzb_cyrl", "vie", "yid", "yor",
    )
    private val LANGUAGES = mapOf(
        "af" to "afr", "am" to "amh", "ar" to "ara", "as" to "asm", "az" to "aze", "be" to "bel",
        "bg" to "bul", "bn" to "ben", "bo" to "bod", "br" to "bre", "bs" to "bos", "ca" to "cat",
        "co" to "cos", "cs" to "ces", "cy" to "cym", "da" to "dan", "de" to "deu", "dv" to "div",
        "dz" to "dzo", "el" to "ell", "en" to "eng", "eo" to "epo", "es" to "spa", "et" to "est",
        "eu" to "eus", "fa" to "fas", "fi" to "fin", "fo" to "fao", "fr" to "fra", "fy" to "fry",
        "ga" to "gle", "gd" to "gla", "gl" to "glg", "gu" to "guj", "he" to "heb", "hi" to "hin",
        "hr" to "hrv", "ht" to "hat", "hu" to "hun", "hy" to "hye", "id" to "ind", "is" to "isl",
        "it" to "ita", "iu" to "iku", "ja" to "jpn", "jv" to "jav", "ka" to "kat", "kk" to "kaz",
        "km" to "khm", "kn" to "kan", "ko" to "kor", "ky" to "kir", "la" to "lat", "lb" to "ltz",
        "lo" to "lao", "lt" to "lit", "lv" to "lav", "mi" to "mri", "mk" to "mkd", "ml" to "mal",
        "mn" to "mon", "mr" to "mar", "ms" to "msa", "mt" to "mlt", "my" to "mya", "ne" to "nep",
        "nl" to "nld", "no" to "nor", "oc" to "oci", "or" to "ori", "pa" to "pan", "pl" to "pol",
        "ps" to "pus", "pt" to "por", "qu" to "que", "ro" to "ron", "ru" to "rus", "sa" to "san",
        "sd" to "snd", "si" to "sin", "sk" to "slk", "sl" to "slv", "sq" to "sqi", "sr" to "srp",
        "su" to "sun", "sv" to "swe", "sw" to "swa", "ta" to "tam", "te" to "tel", "tg" to "tgk",
        "th" to "tha", "ti" to "tir", "tl" to "tgl", "to" to "ton", "tr" to "tur", "tt" to "tat",
        "ug" to "uig", "uk" to "ukr", "ur" to "urd", "uz" to "uzb", "vi" to "vie", "yi" to "yid",
        "yo" to "yor",
    )
    private val prepareExec = Executors.newSingleThreadExecutor { r -> Thread(r, "ocr-model") }

    /** The Tesseract model for a BCP-47 tag, or null when Tesseract doesn't have one. */
    fun model(language: String): String? {
        var tag = language.trim().replace('_', '-')
        if (tag.isEmpty() || tag.equals("auto", true)) tag = Locale.getDefault().toLanguageTag()
        val parts = tag.lowercase().split('-')
        var primary = parts[0]
        if (primary in setOf("c", "posix")) primary = "en"
        if (primary == "zh") {
            val traditional = "hant" in parts || parts.drop(1).any { it in setOf("tw", "hk", "mo") }
            return if (traditional) "chi_tra" else "chi_sim"
        }
        if (primary in setOf("nb", "nn", "no")) return "nor"
        if (primary == "sr" && "latn" in parts) return "srp_latn"
        if (primary == "az" && "cyrl" in parts) return "aze_cyrl"
        if (primary == "uz" && "cyrl" in parts) return "uzb_cyrl"
        val model = LANGUAGES[primary] ?: primary
        return model.takeIf { it in CODES }
    }

    private fun root(ctx: Context) = File(ctx.filesDir, "tesseract")
    private fun modelFile(ctx: Context, model: String) = File(File(root(ctx), "tessdata"), "$model.traineddata")

    /** Prefetch a newly selected model. read() also tries, so returning to Wi-Fi is enough. */
    fun prepare(ctx: Context) {
        val app = ctx.applicationContext
        val model = model(Prefs.language) ?: return
        prepareExec.execute { ensure(app, model) }
    }

    @Synchronized
    private fun ensure(ctx: Context, model: String): File? {
        val file = modelFile(ctx, model)
        if (file.length() >= 10_000) return file
        file.delete()
        if (Net.metered(ctx) || !Net.online(ctx)) return null
        return try {
            val bytes = HubSync.post(ctx, MODEL_URL.format(model), null, false, 60_000, who = "OCR")
            if (bytes.size < 10_000) error("OCR model was too small")
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) { tmp.delete(); error("rename failed") }
            Log.i(TAG, "OCR language installed: $model")
            file
        } catch (t: Throwable) {
            Log.w(TAG, "OCR language download: $t")
            null
        }
    }

    /** Recognize a screenshot, or return "" so the accessibility text is still used. */
    fun read(ctx: Context, bitmap: Bitmap): String {
        val model = model(Prefs.language) ?: return ""
        ensure(ctx, model) ?: return ""
        val api = TessBaseAPI()
        return try {
            if (!api.init(root(ctx).absolutePath, model)) return ""
            api.setImage(bitmap)
            api.getUTF8Text()?.trim().orEmpty()
        } catch (t: Throwable) {
            Log.w(TAG, "OCR: $t")
            ""
        } finally {
            api.recycle()
        }
    }

    /** OCR first because the filer receives the start of this text; add new accessibility lines. */
    fun combine(ocr: String, accessible: String): String {
        val picture = ocr.trim()
        val tree = accessible.trim()
        if (picture.isEmpty()) return tree.take(12_000)
        val seen = picture.lineSequence().map { key(it) }.filter { it.isNotEmpty() }.toMutableSet()
        val extra = tree.lineSequence().filter { line ->
            val k = key(line)
            k.isNotEmpty() && seen.add(k)
        }.map { it.trim() }.toList()
        return (listOf(picture) + extra).joinToString("\n").take(12_000)
    }

    private fun key(line: String) = line.trim().replace(Regex("\\s+"), " ").lowercase()
}
