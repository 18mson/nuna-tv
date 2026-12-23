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
 * Once Google finishes redirecting to YouTube with a SAPISID cookie present,
 * the cookies are flushed in CookieManager so both the fast InnerTube path and
 * yt-dlp fallback reuse the authenticated session automatically.
 */
class YoutubeSignInActivity : ComponentActivity() {

    private var finished = false
    private var webView: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var harvestAttempts = 0

    companion object {
        private const val START_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"
        private const val HOME_URL = "https://www.youtube.com/"

        fun intent(context: Context): Intent =
            Intent(context, YoutubeSignInActivity::class.java)

        fun hasSessionCookie(): Boolean {
            return try {
                val cm = CookieManager.getInstance()
                val raw = cm.getCookie(HOME_URL) ?: cm.getCookie("https://m.youtube.com/") ?: ""
                raw.contains("SAPISID=") || raw.contains("__Secure-3PAPISID=")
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
            if (harvestAttempts < 20) {
                handler.postDelayed(this, 1500)
            }
        }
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
                                             if (url != null && url.startsWith(HOME_URL)) {
                                                 harvestAttempts = 0
                                                 handler.removeCallbacks(harvestTick)
                                                 handler.post(harvestTick)
                                             }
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
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(harvestTick)
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
