package com.roblox.cloner

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Visible in-app browser targeting https://deltaexploits.gg/delta-executor-android.
 * Lets the user navigate & interact directly with deltaexploits.gg and its download host,
 * then intercepts any `.apk` download with live WebView cookies & saves directly to Downloads.
 */
class DeltaBrowserActivity : Activity() {
    companion object {
        const val EXTRA_URL = "url"
        const val RESULT_APK_PATH = "apk_path"
        const val RESULT_APK_NAME = "apk_name"
        const val DEFAULT_URL = "https://deltaexploits.gg/delta-executor-android"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val dlExec = Executors.newSingleThreadExecutor()

    private lateinit var webView: WebView
    private lateinit var pageProgress: ProgressBar
    private lateinit var statusBanner: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var dlProgress: ProgressBar

    @Volatile
    private var isDownloading = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF05070D.toInt())
        }

        // Top Obsidian Toolbar
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF0B101D.toInt())
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val backBtn = makeToolbarBtn("←") {
            if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else finish()
        }
        val titleTv = TextView(this).apply {
            text = "deltaexploits.gg • Download Delta APK"
            setTextColor(0xFFF1F5F9.toInt())
            textSize = 13.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = (10 * resources.displayMetrics.density).toInt()
            layoutParams = lp
        }
        val reloadBtn = makeToolbarBtn("↻") {
            if (::webView.isInitialized) webView.reload()
        }
        val closeBtn = makeToolbarBtn("✕") {
            setResult(RESULT_CANCELED)
            finish()
        }

        toolbar.addView(backBtn)
        toolbar.addView(titleTv)
        toolbar.addView(reloadBtn)
        toolbar.addView(closeBtn)
        root.addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        pageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(pageProgress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (3 * resources.displayMetrics.density).toInt()))

        // Download Progress Banner (shown once APK download triggers)
        statusBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF11182B.toInt())
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
        }
        statusText = TextView(this).apply {
            setTextColor(0xFF00F0FF.toInt())
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        dlProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        statusBanner.addView(statusText)
        statusBanner.addView(dlProgress)
        root.addView(statusBanner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val webContainer = FrameLayout(this)
        webView = WebView(this)
        webContainer.addView(webView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(webContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        setupWebView()

        val startUrl = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("http") } ?: DEFAULT_URL
        webView.loadUrl(startUrl)
    }

    private fun makeToolbarBtn(label: String, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            setTextColor(0xFF00F0FF.toInt())
            textSize = 17f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (Build.VERSION.SDK_INT >= 21) {
            cm.setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Clean Chrome mobile UA so deltaexploits.gg / download links serve Android APK cleanly
            userAgentString = "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    pageProgress.visibility = View.VISIBLE
                    pageProgress.progress = newProgress
                } else {
                    pageProgress.visibility = View.GONE
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return false
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    return false
                }
                // External app intents (discord://, tg://, etc.)
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                }
                return true
            }
        }

        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            if (isDownloading) return@DownloadListener
            val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val safeName = when {
                guessed.lowercase().endsWith(".apk") -> guessed
                url.contains(".apk", ignoreCase = true) -> {
                    Uri.parse(url).lastPathSegment?.takeIf { it.endsWith(".apk", true) } ?: "Delta-Latest.apk"
                }
                else -> "Delta-Latest.apk"
            }
            startApkDownload(url, userAgent, safeName, contentLength)
        })
    }

    private fun startApkDownload(urlStr: String, userAgent: String, fileName: String, expectedLen: Long) {
        isDownloading = true
        mainHandler.post {
            statusBanner.visibility = View.VISIBLE
            statusText.text = "Downloading $fileName..."
            dlProgress.isIndeterminate = expectedLen <= 0L
            dlProgress.progress = 0
        }

        dlExec.execute {
            val publicDl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (publicDl != null && (publicDl.exists() || publicDl.mkdirs()) && publicDl.canWrite()) {
                publicDl
            } else {
                File(filesDir, "delta_downloads").apply { mkdirs() }
            }
            val tmpFile = File(targetDir, "$fileName.part")
            val finalFile = File(targetDir, fileName)

            try {
                var curUrl = urlStr
                var conn: HttpURLConnection? = null
                var redirects = 0
                while (redirects < 6) {
                    val c = (URL(curUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 20_000
                        readTimeout = 45_000
                        setRequestProperty("User-Agent", userAgent)
                        CookieManager.getInstance().getCookie(curUrl)?.takeIf { it.isNotBlank() }?.let {
                            setRequestProperty("Cookie", it)
                        }
                        setRequestProperty("Referer", webViewUrlSafe())
                    }
                    val code = c.responseCode
                    if (code in 300..399) {
                        val loc = c.getHeaderField("Location")
                        c.disconnect()
                        if (loc.isNullOrBlank()) break
                        curUrl = URL(URL(curUrl), loc).toString()
                        redirects++
                        continue
                    }
                    conn = c
                    break
                }

                if (conn == null) throw IllegalStateException("No HTTP response from download server")
                val status = conn.responseCode
                if (status !in 200..299) {
                    throw IllegalStateException("Download returned HTTP $status")
                }

                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: expectedLen
                tmpFile.delete()
                conn.inputStream.use { inp ->
                    FileOutputStream(tmpFile).use { out ->
                        val buf = ByteArray(65536)
                        var downloaded = 0L
                        var lastUiMs = 0L
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            downloaded += r
                            val now = System.currentTimeMillis()
                            if (now - lastUiMs >= 200L) {
                                lastUiMs = now
                                val mbDown = downloaded / (1024 * 1024)
                                val mbTot = if (totalBytes > 0L) totalBytes / (1024 * 1024) else 0L
                                val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                                mainHandler.post {
                                    dlProgress.isIndeterminate = totalBytes <= 0L
                                    dlProgress.progress = pct
                                    statusText.text = if (mbTot > 0L) {
                                        "Downloading $fileName... $pct% ($mbDown / $mbTot MB)"
                                    } else {
                                        "Downloading $fileName... $mbDown MB"
                                    }
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                if (!tmpFile.exists() || tmpFile.length() < 5L * 1024L * 1024L) {
                    throw IllegalStateException("Downloaded file too small (${tmpFile.length()} bytes)")
                }

                // If root is present & public Downloads was skipped, try moving cleanly to /storage/emulated/0/Download
                finalFile.delete()
                val moved = tmpFile.renameTo(finalFile)
                var outFile = if (moved) finalFile else tmpFile
                if (!outFile.absolutePath.startsWith("/storage/emulated/0/") && RobloxInspector.isRootAvailable()) {
                    val dlDest = "/storage/emulated/0/Download/${outFile.name}"
                    RobloxInspector.execRoot("mkdir -p /storage/emulated/0/Download && cp '${outFile.absolutePath}' '$dlDest' && chmod 666 '$dlDest'")
                    val pubF = File(dlDest)
                    if (pubF.exists() && pubF.length() > 5L * 1024L * 1024L) {
                        outFile.delete()
                        outFile = pubF
                    }
                }

                // Cache latest downloaded version string for Auto-Update Detector
                val verMatch = Regex("""(\d+\.\d+\.\d+)""").find(outFile.name)?.groupValues?.get(1)
                if (!verMatch.isNullOrBlank()) {
                    DeltaUpdateDetector.recordSeenOnlineVersion(this@DeltaBrowserActivity, verMatch)
                }

                mainHandler.post {
                    isDownloading = false
                    setResult(
                        RESULT_OK,
                        Intent().putExtra(RESULT_APK_PATH, outFile.absolutePath).putExtra(RESULT_APK_NAME, outFile.name)
                    )
                    finish()
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                mainHandler.post {
                    isDownloading = false
                    dlProgress.isIndeterminate = false
                    statusText.text = "Download failed: ${t.message}"
                }
            }
        }
    }

    private fun webViewUrlSafe(): String {
        var cur = DEFAULT_URL
        val latch = java.util.concurrent.CountDownLatch(1)
        mainHandler.post {
            runCatching { cur = webView.url ?: DEFAULT_URL }
            latch.countDown()
        }
        runCatching { latch.await(400, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return cur
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
