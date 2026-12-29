package com.pixel.player.presentation.youtube.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.pixel.player.data.preferences.ThemePreferencesRepository
import com.pixel.player.data.preferences.UserPreferencesRepository
import com.pixel.player.data.youtube.YouTubeAccountRepository
import com.pixel.player.data.youtube.YouTubeSession
import com.pixel.player.ui.theme.SavedPixelPlayerTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"

private val YOUTUBE_SESSION_ORIGINS = listOf(
    "https://music.youtube.com",
    "https://www.youtube.com",
    "https://youtube.com",
    "https://accounts.google.com",
    "https://google.com"
)

/** Reads the session ids YouTube Music keeps in its page config. */
private const val READ_CONFIG_JS = """
(function() {
  try {
    var get = function(k) {
      if (window.ytcfg && ytcfg.get) { var v = ytcfg.get(k); if (v !== undefined && v !== null) return String(v); }
      if (window.yt && yt.config_ && yt.config_[k] !== undefined && yt.config_[k] !== null) return String(yt.config_[k]);
      return null;
    };
    return {
      visitorData: get('VISITOR_DATA'),
      dataSyncId: get('DATASYNC_ID'),
      delegatedSessionId: get('DELEGATED_SESSION_ID'),
      sessionIndex: get('SESSION_INDEX')
    };
  } catch (e) { return null; }
})();
"""

private fun isYouTubeMusicOrigin(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    val host = uri.host?.lowercase() ?: return false
    val port = if (uri.port > 0) uri.port else 443
    return scheme == "https" && host == "music.youtube.com" && port == 443
}

private fun hasYouTubeAuthCookie(cookie: String?): Boolean {
    if (cookie.isNullOrBlank()) return false
    val names = cookie.split(';').mapNotNull { pair ->
        val name = pair.substringBefore('=').trim()
        val value = pair.substringAfter('=', "").trim()
        name.takeIf { it.isNotEmpty() && value.isNotEmpty() }
    }.toSet()
    return "SAPISID" in names || "__Secure-3PAPISID" in names || "__Secure-1PAPISID" in names
}

/**
 * Normalizes YouTube's DATASYNC_ID. Brand accounts send "pageId||ownerId"
 * (pageId only counts when both sides are populated); personal accounts
 * send "ownerId||". Returns dataSyncId to delegatedSessionId.
 */
private fun normalizeDataSyncId(
    explicitDelegatedSessionId: String?,
    rawDataSyncId: String?
): Pair<String?, String?> {
    val trimmed = rawDataSyncId?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        ?: return null to explicitDelegatedSessionId
    if ("||" !in trimmed) return trimmed to explicitDelegatedSessionId
    val left = trimmed.substringBefore("||").trim()
    val right = trimmed.substringAfter("||").trim()
    return when {
        left.isNotEmpty() && right.isNotEmpty() ->
            right to (explicitDelegatedSessionId ?: left)
        left.isNotEmpty() -> left to explicitDelegatedSessionId
        right.isNotEmpty() -> right to explicitDelegatedSessionId
        else -> null to explicitDelegatedSessionId
    }
}

/** Purges live Google cookies from global WebView storage once the session is saved. */
private fun clearWebSession(origins: List<String>) {
    val cookies = CookieManager.getInstance()
    val expired = "Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
    val targets = LinkedHashSet<String>()
    origins.forEach { origin ->
        targets += origin
        val host = origin.removePrefix("https://").substringBefore('/')
        val parentDomain = host.split('.').takeLast(2).joinToString(".")
        if (parentDomain.isNotEmpty()) targets += "https://$parentDomain"
    }
    targets.forEach { origin ->
        val host = origin.removePrefix("https://").substringBefore('/')
        val parentDomain = host.split('.').takeLast(2).joinToString(".")
        cookies.getCookie(origin)?.split(';')?.forEach { pair ->
            val name = pair.substringBefore('=').trim()
            if (name.isNotEmpty()) {
                cookies.setCookie(origin, "$name=; $expired; Path=/")
                cookies.setCookie(origin, "$name=; $expired; Path=/; Secure")
                cookies.setCookie(origin, "$name=; $expired; Path=/; Domain=.$parentDomain")
                cookies.setCookie(origin, "$name=; $expired; Path=/; Domain=.$parentDomain; Secure")
            }
        }
        WebStorage.getInstance().deleteOrigin(origin)
    }
    cookies.flush()
}

/**
 * Google sign-in in a WebView. Once music.youtube.com loads with an auth
 * cookie, the session is handed to [YouTubeAccountRepository] and the live
 * WebView cookies are purged. Session values are never logged.
 */
@AndroidEntryPoint
class YouTubeLoginActivity : ComponentActivity() {
    @Inject
    lateinit var themePreferencesRepository: ThemePreferencesRepository

    @Inject
    lateinit var userPreferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var youTubeAccountRepository: YouTubeAccountRepository

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.pixel.player.utils.InterfaceScale.wrapActivityContext(newBase))
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SavedPixelPlayerTheme(themePreferencesRepository, userPreferencesRepository) {
                YouTubeLoginScreen(
                    onClose = { finish() },
                    onSignIn = { session, onResult ->
                        lifecycleScope.launch {
                            val result = runCatching {
                                youTubeAccountRepository.signIn(session)
                            }.getOrElse { Result.failure(it) }
                            onResult(result)
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubeLoginScreen(
    onClose: () -> Unit,
    onSignIn: (YouTubeSession, (Result<Unit>) -> Unit) -> Unit
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun harvestSession(view: WebView, url: String) {
        if (saving || finished) return
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val cookie = cookieManager.getCookie(url) ?: return
        if (!hasYouTubeAuthCookie(cookie)) return
        saving = true
        errorMessage = null
        view.evaluateJavascript(READ_CONFIG_JS) { raw ->
            val config = runCatching { JSONObject(raw) }.getOrNull()
            fun configValue(key: String): String? =
                config?.optString(key)?.trim()?.takeIf { it.isNotBlank() && it != "null" }
            val (dataSyncId, delegatedSessionId) = normalizeDataSyncId(
                explicitDelegatedSessionId = configValue("delegatedSessionId"),
                rawDataSyncId = configValue("dataSyncId")
            )
            val session = YouTubeSession(
                cookie = cookie,
                visitorData = configValue("visitorData"),
                dataSyncId = dataSyncId,
                authUser = configValue("sessionIndex")
                    ?.takeIf { value -> value.all(Char::isDigit) } ?: "0",
                delegatedSessionId = delegatedSessionId
            )
            onSignIn(session) { result ->
                if (result.isSuccess) {
                    clearWebSession(YOUTUBE_SESSION_ORIGINS)
                    finished = true
                    saving = false
                    onClose()
                } else {
                    saving = false
                    errorMessage = "Sign-in could not be saved. Check your connection and try again."
                }
            }
        }
    }

    BackHandler {
        val view = webView
        if (view != null && view.canGoBack() && !saving) view.goBack() else onClose()
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                destroy()
            }
            webView = null
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Sign in to YouTube Music") },
                    navigationIcon = {
                        IconButton(onClick = onClose, enabled = !saving) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(android.R.string.cancel)
                            )
                        }
                    }
                )
                if (loading && !saving) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        // Google refuses sign-in from pages that announce an embedded WebView.
                        settings.userAgentString =
                            settings.userAgentString.replace("; wv", "")
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                val scheme = request.url?.scheme?.lowercase()
                                return scheme != "https" &&
                                    request.url?.toString() != "about:blank"
                            }

                            override fun onPageStarted(
                                view: WebView,
                                url: String?,
                                favicon: Bitmap?
                            ) {
                                loading = true
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                loading = false
                                if (url != null && isYouTubeMusicOrigin(url)) {
                                    harvestSession(view, url)
                                }
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError
                            ) {
                                if (request.isForMainFrame) {
                                    loading = false
                                    if (!saving && !finished) {
                                        errorMessage =
                                            "The sign-in page could not load. Check your connection and try again."
                                    }
                                }
                            }
                        }
                        loadUrl(LOGIN_URL)
                        webView = this
                    }
                }
            )

            errorMessage?.let { message ->
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = {
                            errorMessage = null
                            saving = false
                            webView?.loadUrl(LOGIN_URL)
                        }
                    ) {
                        Text("Retry")
                    }
                }
            }

            if (saving) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.6f))
                ) {
                    CircularProgressIndicator()
                }
            }
        }
    }
}
