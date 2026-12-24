package com.nunatv.app.ui.screens.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.nunatv.app.downloader.YoutubeDlManager

/**
 * WebView sign-in window modeled after ym-port's GoogleSignInActivity.
 * Once Google finishes redirecting to YouTube with the login cookies present,
 * the cookies are flushed in CookieManager so session detection, any
 * cookie-capable Innertube request, and cookie export reuse the authenticated
 * session automatically.
 */
class YoutubeSignInActivity : ComponentActivity() {

    private var finished = false
    private var webView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var harvestAttempts = 0

    companion object {
        private const val START_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"

        fun intent(context: Context): Intent =
            Intent(context, YoutubeSignInActivity::class.java)

        /**
         * `CookieManager.getCookie` mengembalikan string kosong (bukan null) di
         * WebView modern, sehingga `getCookie(www) ?: getCookie(m)` sebelumnya
         * tidak pernah memeriksa host lain. Kumpulkan dari semua host YouTube
         * yang relevan (termasuk music.youtube.com) agar sesi yang mendarat di
         * host berbeda tetap terdeteksi.
         */
        fun hasSessionCookie(): Boolean {
            return try {
                val cm = CookieManager.getInstance()
                YoutubeDlManager.collectCookieHeader(
                    { host -> runCatching { cm.getCookie(host) }.getOrNull() },
                    "www.youtube.com"
                ).let { cookie ->
                    YoutubeDlManager.hasLoginCookie(cookie)
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    private val harvestTick = object : Runnable {
        override fun run() {
            if (finished) return
            harvestAttempts++
            if (hasSessionCookie()) {
                finishSignedIn()
                return
            }
            if (harvestAttempts < 30) {
                handler.postDelayed(this, 1200)
            }
        }
    }

    private fun isYoutubeHost(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.lowercase()
            ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private val startedHarvesting = Runnable { startHarvest() }

    private fun startHarvest() {
        if (finished) return
        harvestAttempts = 0
        handler.removeCallbacks(harvestTick)
        handler.post(harvestTick)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { finishCancelled() }) {
                                Icon(Icons.Default.Close, contentDescription = "Tutup")
                            }
                            Text("Login YouTube", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Selesai login akan kembali otomatis.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                WebView(ctx).apply {
                                    cm.setAcceptThirdPartyCookies(this, true)
                                     settings.javaScriptEnabled = true
                                     settings.domStorageEnabled = true
                                     settings.databaseEnabled = true
                                     settings.loadWithOverviewMode = true
                                     settings.useWideViewPort = true
                                     settings.userAgentString = settings.userAgentString
                                         .replace("; wv", "")
                                         .replace("Version/4.0 ", "")
                                    webChromeClient = WebChromeClient()
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            if (finished) return
                                            // Login dapat berakhir di www, m, maupun
                                            // music.youtube.com (atau lewat redirect
                                            // accounts.google.com). Mulai memanen cookie
                                            // di kedua kasus, dan jangan menunggu sampai
                                            // pengguna menekan tombol back.
                                            if (isYoutubeHost(url)) {
                                                startHarvest()
                                            }
                                            // Jaring pengaman: sebagian alur Google
                                            // menyelesaikan login di iframe/redirect
                                            // tanpa onPageFinished di host YouTube.
                                            handler.removeCallbacks(startedHarvesting)
                                            handler.postDelayed(startedHarvesting, 4_000)
                                        }
                                    }
                                    loadUrl(START_URL)
                                    webView = this
                                }
                            }
                        )
                    }
                    BackHandler {
                        val wv = webView
                        if (wv != null && wv.canGoBack()) wv.goBack() else finishCancelled()
                    }
                }
            }
        }
    }

    private fun finishSignedIn() {
        if (finished) return
        finished = true
        handler.removeCallbacks(harvestTick)
        handler.removeCallbacks(startedHarvesting)
        try {
            CookieManager.getInstance().flush()
        } catch (_: Throwable) {
        }
        YoutubeDlManager.clearVisitorData(this)
        Toast.makeText(this, "Login YouTube berhasil", Toast.LENGTH_SHORT).show()
        setResult(Activity.RESULT_OK)
        finish()
    }

    private fun finishCancelled() {
        if (finished) return
        finished = true
        handler.removeCallbacks(harvestTick)
        handler.removeCallbacks(startedHarvesting)
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(harvestTick)
        handler.removeCallbacks(startedHarvesting)
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
