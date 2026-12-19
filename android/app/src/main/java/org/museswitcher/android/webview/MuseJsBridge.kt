package org.museswitcher.android.webview

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.museswitcher.android.data.MuseJson
import org.museswitcher.android.data.QuotaInfo
import java.lang.ref.WeakReference

/**
 * Origin-restricted JS bridge for muse.ai pages.
 * Prefers AndroidX `WebViewCompat.addWebMessageListener` (enforcing main-frame + HTTPS muse.ai origin
 * inside Chromium before delivering messages), with a safe Uri-checked fallback for legacy WebViews.
 */
class MuseJsBridge(
    private val accountId: String,
    webView: WebView,
    private val onStatusUpdate: (accountId: String, authState: String, botState: String) -> Unit,
    private val onQuotaUpdate: (accountId: String, quota: QuotaInfo) -> Unit,
    private val onAutoApproved: (accountId: String, buttonLabel: String) -> Unit,
    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },
    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },
    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
    private val onUsageStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
    private val onInstalledStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
) {
    companion object {
        const val WEB_MESSAGE_OBJ = "MuseAndroidBridge"
        const val LEGACY_JS_OBJ = "MuseAndroid"
        private val ALLOWED_ORIGINS = setOf("https://muse.ai", "https://*.muse.ai")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViewRef = WeakReference(webView)

    fun attachTo(wv: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                wv,
                WEB_MESSAGE_OBJ,
                ALLOWED_ORIGINS,
            ) { _, message, sourceOrigin, isMainFrame, _ ->
                if (!isMainFrame) return@addWebMessageListener
                val originHost = sourceOrigin.host?.lowercase() ?: ""
                if (sourceOrigin.scheme != "https" || (originHost != "muse.ai" && !originHost.endsWith(".muse.ai"))) {
                    return@addWebMessageListener
                }
                val raw = message.data ?: return@addWebMessageListener
                if (raw.length > 262144) return@addWebMessageListener
                handleMessageJson(raw)
            }
        } else {
            wv.addJavascriptInterface(this, LEGACY_JS_OBJ)
        }
    }

    private fun handleMessageJson(raw: String) {
        try {
            val obj = MuseJson.parseToJsonElement(raw).jsonObject
            when (obj["type"]?.jsonPrimitive?.content) {
                "status" -> {
                    val auth = normalizeAuth(obj["authState"]?.jsonPrimitive?.content ?: "")
                    val bot = normalizeBot(obj["botState"]?.jsonPrimitive?.content ?: "")
                    mainHandler.post { onStatusUpdate(accountId, auth, bot) }
                }
                "quota" -> {
                    val qJson = obj["quotaJson"]?.jsonPrimitive?.content ?: return
                    if (qJson.length > 4096) return
                    val parsed = MuseJson.decodeFromString(QuotaInfo.serializer(), qJson)
                    mainHandler.post { onQuotaUpdate(accountId, parsed) }
                }
                "identity" -> {
                    val avatar = obj["avatar"]?.jsonPrimitive?.content
                        ?.takeIf { it.startsWith("data:image/") && it.length <= 200000 }
                    val email = obj["email"]?.jsonPrimitive?.content
                        ?.trim()?.lowercase()?.takeIf { it.contains("@") && it.length <= 120 }
                    if (avatar != null || email != null) {
                        mainHandler.post { onIdentityUpdate(accountId, avatar, email) }
                    }
                }
                "installed" -> {
                    val items = (obj["items"] as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        ?.map { it.trim().take(160) }
                        ?.filter { it.length >= 2 }
                        ?.distinct()?.take(100)
                        .orEmpty()
                    if (items.isNotEmpty()) {
                        mainHandler.post { onInstalledUpdate(accountId, items) }
                    }
                }
                "identityStatus" -> {
                    val state = obj["state"]?.jsonPrimitive?.content
                        ?.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
                    val reason = obj["reason"]?.jsonPrimitive?.content?.trim()?.take(160).orEmpty()
                    if (state != null) {
                        mainHandler.post { onIdentityStatus(accountId, state, reason) }
                    }
                }
                "usageStatus" -> {
                    val state = obj["state"]?.jsonPrimitive?.content
                        ?.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
                    val reason = obj["reason"]?.jsonPrimitive?.content?.trim()?.take(160).orEmpty()
                    if (state != null) {
                        mainHandler.post { onUsageStatus(accountId, state, reason) }
                    }
                }
                "installedStatus" -> {
                    val state = obj["state"]?.jsonPrimitive?.content
                        ?.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
                    val reason = obj["reason"]?.jsonPrimitive?.content?.trim()?.take(160).orEmpty()
                    if (state != null) {
                        mainHandler.post { onInstalledStatus(accountId, state, reason) }
                    }
                }
                "autoApproved" -> {
                    val clean = (obj["label"]?.jsonPrimitive?.content ?: "").trim().take(48)
                    if (clean.isNotEmpty()) {
                        mainHandler.post { onAutoApproved(accountId, clean) }
                    }
                }
            }
        } catch (_: Exception) {
            return
        }
    }

    private fun normalizeAuth(authState: String): String = when (authState) {
        "authenticated", "ok" -> "authenticated"
        "logged_out" -> "logged_out"
        else -> "unknown"
    }

    private fun normalizeBot(botState: String): String = when (botState) {
        "working", "needs_auth", "idle" -> botState
        else -> "idle"
    }

    private fun runIfMuseOrigin(block: () -> Unit) {
        mainHandler.post {
            val wv = webViewRef.get() ?: return@post
            val currentUrl = wv.url ?: return@post
            val uri = try {
                Uri.parse(currentUrl)
            } catch (_: Exception) {
                return@post
            }
            val host = uri.host?.lowercase() ?: ""
            if (uri.scheme == "https" && (host == "muse.ai" || host.endsWith(".muse.ai"))) {
                block()
            }
        }
    }

    @JavascriptInterface
    fun reportStatus(authState: String, botState: String) {
        val cleanAuth = normalizeAuth(authState)
        val cleanBot = normalizeBot(botState)
        runIfMuseOrigin { onStatusUpdate(accountId, cleanAuth, cleanBot) }
    }

    @JavascriptInterface
    fun reportQuota(rawJson: String) {
        if (rawJson.length > 4096) return
        val parsed = try {
            MuseJson.decodeFromString(QuotaInfo.serializer(), rawJson)
        } catch (_: Exception) {
            return
        }
        runIfMuseOrigin { onQuotaUpdate(accountId, parsed) }
    }

    @JavascriptInterface
    fun reportIdentity(avatarDataUrl: String, email: String) {
        val avatar = avatarDataUrl.takeIf { it.startsWith("data:image/") && it.length <= 200000 }
        val cleanEmail = email.trim().lowercase().takeIf { it.contains("@") && it.length <= 120 }
        if (avatar == null && cleanEmail == null) return
        runIfMuseOrigin { onIdentityUpdate(accountId, avatar, cleanEmail) }
    }

    @JavascriptInterface
    fun reportIdentityStatus(state: String, reason: String) {
        val cleanState = state.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
            ?: return
        val cleanReason = reason.trim().take(160)
        runIfMuseOrigin { onIdentityStatus(accountId, cleanState, cleanReason) }
    }

    @JavascriptInterface
    fun reportUsageStatus(state: String, reason: String) {
        val cleanState = state.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
            ?: return
        val cleanReason = reason.trim().take(160)
        runIfMuseOrigin { onUsageStatus(accountId, cleanState, cleanReason) }
    }

    @JavascriptInterface
    fun reportAutoApproved(label: String) {
        val clean = label.trim().take(48)
        if (clean.isEmpty()) return
        runIfMuseOrigin { onAutoApproved(accountId, clean) }
    }
}
