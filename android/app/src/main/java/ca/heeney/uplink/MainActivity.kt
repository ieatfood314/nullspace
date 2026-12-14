package ca.heeney.uplink

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.widget.FrameLayout
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Executors

/** The page from ../web, bundled, talking to the phone's Store through NullspaceNative. */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    private val bridgeIo = Executors.newSingleThreadExecutor { r -> Thread(r, "page-hub") }
    private var unlisten: (() -> Unit)? = null
    private var pageReady = false
    private var widgetOpened = false
    private var geoAsk: Pair<String, GeolocationPermissions.Callback>? = null
    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.any { it }
        geoAsk?.let { (origin, cb) -> cb.invoke(origin, ok, false) }
        geoAsk = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetOpened = savedInstanceState?.getBoolean("widget_opened") == true
        Store.init(this)
        val loader = WebViewAssetLoader.Builder().addPathHandler("/web/", PageFiles()).build()
        web = WebView(this)
        web.setBackgroundColor(0xFF000000.toInt())
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
        }
        web.addJavascriptInterface(Bridge(), "NullspaceNative")
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (mainPage(url)) pageReady = false
            }
            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (mainPage(url)) {
                    pageReady = true
                    openFromWidget(intent)
                }
            }
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(req.url)
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (req.url.host == "appassets.androidplatform.net") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    callback.invoke(origin, true, false)
                } else {
                    geoAsk = origin to callback
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            }
        }
        // Android 15 draws apps under the status and navigation bars. A WebView ignores its own
        // padding, so it sits in a frame that keeps it clear of the bars and of the keyboard
        // (which also makes the capture bar ride above it).
        val frame = FrameLayout(this)
        frame.setBackgroundColor(0xFF000000.toInt())
        frame.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsets.CONSUMED
        }
        setContentView(frame)
        web.loadUrl("https://appassets.androidplatform.net/web/index.html")
        unlisten = Store.changed.listen { main.removeCallbacks(poke); main.postDelayed(poke, 150) }
        handleShare(intent)
        firstRun()
    }

    private val poke = Runnable { web.evaluateJavascript("window.nullspaceChanged && nullspaceChanged()", null) }

    override fun onResume() {
        super.onResume()
        // the accent may have changed in settings
        web.evaluateJavascript("window.nullspaceAccent && nullspaceAccent(${JSONObject.quote(Prefs.accentHex())})", null)
        HubSync.soon(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        widgetOpened = false
        setIntent(intent)
        handleShare(intent)
        if (pageReady) openFromWidget(intent)
    }

    /** A widget tap waits for the bundled page, then selects Upcoming and optionally its task.
     *  The saved flag keeps a recreation from replaying a tap that already ran. */
    private fun openFromWidget(i: Intent) {
        if (widgetOpened || !i.getBooleanExtra(UpcomingWidget.OPEN_UPCOMING, false)) return
        widgetOpened = true
        i.removeExtra(UpcomingWidget.OPEN_UPCOMING)
        val uid = i.getStringExtra(UpcomingWidget.OPEN_ITEM)
        i.removeExtra(UpcomingWidget.OPEN_ITEM)
        val arg = if (uid == null) "null" else JSONObject.quote(uid)
        web.evaluateJavascript("(function(){if(!window.nullspaceOpen)return false;nullspaceOpen($arg);return true})()") { ran ->
            if (ran != "true") {
                // A renderer reload has started; onPageFinished will try the same tap again.
                pageReady = false
                widgetOpened = false
            }
        }
    }

    private fun mainPage(url: String): Boolean {
        val u = Uri.parse(url)
        return u.host == "appassets.androidplatform.net" && u.path == "/web/index.html"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("widget_opened", widgetOpened)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        unlisten?.invoke()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(function(){if(window.nullspaceBack)return nullspaceBack()?1:0;var d=document.getElementById('sheet');if(d&&d.open){d.close();return 1}return 0})()") { r ->
            if (r != "1") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    /** Settings until the basics are done: the key, the mic, the AI key. */
    private fun firstRun() {
        if (Prefs.sp().getBoolean("setup_seen", false)) return
        Prefs.sp().edit().putBoolean("setup_seen", true).apply()
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT)).joinToString("\n")
        @Suppress("DEPRECATION")
        val img = if (i.type?.startsWith("image/") == true) i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) else null
        if (text.isBlank() && img == null) return
        Capture.share(this, text, img)
        Notice.show(this, "Saved")
        i.action = null
    }

    inner class Bridge {
        @JavascriptInterface fun sync(body: String): String = Store.pageSync(this@MainActivity, body)

        /** Address search and Redo: from your hub when there is one, else done on the phone. */
        @JavascriptInterface fun hub(path: String, method: String, body: String): String {
            val url = HubSync.url() ?: return Geo.answer(this@MainActivity, path, method)
            return try {
                val p = path.trimStart('/')
                val out = HubSync.post(this@MainActivity, "$url/$p", if (method == "GET") null else body.toByteArray(), Net.metered(this@MainActivity))
                if (p.startsWith("api/reprocess")) HubSync.run(this@MainActivity)
                String(out)
            } catch (t: Throwable) {
                JSONObject().put("error", t.message ?: "Can't reach the hub").toString()
            }
        }

        /** The same, answered later through nullspaceHubDone(id, json), so the page doesn't freeze. */
        @JavascriptInterface fun hubAsync(id: String, path: String, method: String, body: String) {
            bridgeIo.execute {
                val out = hub(path, method, body)
                main.post {
                    if (isDestroyed) return@post
                    web.evaluateJavascript("nullspaceHubDone(${JSONObject.quote(id)}, ${JSONObject.quote(out)})", null)
                }
            }
        }

        /** the accent color, as #RRGGBB */
        @JavascriptInterface fun accent(): String = Prefs.accentHex()
        @JavascriptInterface fun keyHint(): String = Prefs.keyHint()

        @JavascriptInterface fun openSettings() {
            main.post { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
    }

    /** Serves the bundled page, plus screenshots (ours, or the hub's on Wi-Fi) and the Ndot font
     *  (from the hub once, then cached; it isn't open-licensed, so it isn't bundled). */
    inner class PageFiles : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            if (path.startsWith("shots/")) {
                val uid = path.removePrefix("shots/").substringBefore('.').filter { it.isLetterOrDigit() || it == '-' || it == '_' }
                val f = Capture.shotFile(this@MainActivity, uid)
                if (!f.exists()) HubSync.fetchTo(this@MainActivity, "shots/$uid.webp", f)
                return if (f.exists()) WebResourceResponse("image/webp", null, FileInputStream(f)) else null
            }
            if (path == "fonts/ndot55.otf") {
                val f = File(filesDir, "fonts/ndot55.otf")
                if (!f.exists()) HubSync.fetchTo(this@MainActivity, "fonts/ndot55.otf", f)
                return if (f.exists()) WebResourceResponse("font/otf", null, FileInputStream(f)) else null
            }
            return try {
                val type = when {
                    path.endsWith(".html") -> "text/html"
                    path.endsWith(".js") -> "application/javascript"
                    path.endsWith(".css") -> "text/css"
                    path.endsWith(".svg") -> "image/svg+xml"
                    path.endsWith(".ttf") -> "font/ttf"
                    path.endsWith(".otf") -> "font/otf"
                    else -> "application/octet-stream"
                }
                WebResourceResponse(type, "utf-8", assets.open("web/$path"))
            } catch (_: Exception) { null }
        }
    }
}
