package org.museswitcher.android.webview

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.ProxySpec
import org.museswitcher.android.data.AppSettings
import org.museswitcher.android.data.CookieParser
import org.museswitcher.android.data.CookieSpec
import org.museswitcher.android.data.QuotaInfo

/**
 * Manages isolated multi-account WebViews backed by AndroidX WebKit `ProfileStore`,
 * with an LRU hot-swap pool so switching between active accounts is instantaneous.
 */
class ProfileWebViewPool(
    private val context: Context,
    private val getLatestAccount: (String) -> AccountRecord? = { null },
    private val onFileChooserRequest: (
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ) -> Unit,
    private val onStatusUpdate: (accountId: String, authState: String, botState: String) -> Unit,
    private val onQuotaUpdate: (accountId: String, quota: QuotaInfo) -> Unit,
    private val onAutoApproved: (accountId: String, label: String) -> Unit,
    private val onPageProgress: (accountId: String, progress: Int) -> Unit,
    private val onToast: (String) -> Unit,
    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },
    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },
    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
    private val onUsageStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
    private val onInstalledStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },
    private val onProxyStatus: (accountId: String, status: String) -> Unit = { _, _ -> },
) {
    companion object {
        const val MUSE_HOME_URL = "https://muse.ai/"
        private const val BLOCK_WEBRTC_JS =
            "(function(){try{window.RTCPeerConnection=undefined;" +
                "window.webkitRTCPeerConnection=undefined;window.RTCDataChannel=undefined;" +
                "if(navigator.mediaDevices){navigator.mediaDevices.getUserMedia=" +
                "function(){return Promise.reject(new Error('WebRTC diblokir'));};}}catch(e){}})();"
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }

    val isMultiProfileSupported: Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    val systemWebViewVersion: String =
        WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "Tidak diketahui"

    // Fallback cookie vault when system WebView < 119 lacks native MULTI_PROFILE
    private val fallbackCookiesByAccount = HashMap<String, List<CookieSpec>>()
    private val activePopupDialogs = LinkedHashSet<Dialog>()
    private var switchGeneration = 0L

    private val hostContainer = FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    // LinkedHashMap in access-order gives clean LRU eviction
    private val warmViews = LinkedHashMap<String, WebView>(8, 0.75f, true)
    private var activeAccountId: String? = null
    private var currentSettings: AppSettings = AppSettings()
    private val bridgeScript: String by lazy {
        context.assets.open("muse_bridge.js").bufferedReader().use { it.readText() }
    }

    fun containerView(): FrameLayout = hostContainer

    fun updateSettings(settings: AppSettings) {
        val uaChanged = currentSettings.desktopUserAgent != settings.desktopUserAgent
        currentSettings = settings
        for ((_, wv) in warmViews) {
            pushAutoApproveFlags(wv)
            if (uaChanged) {
                applyUserAgent(wv, settings.desktopUserAgent)
                wv.reload()
            }
        }
        evictExcessWarmViews()
    }

    /**
     * Terapkan proxy akun yang sedang aktif ke WebView, fail-closed.
     *
     * Android hanya mengizinkan SATU proxy override per aplikasi
     * (AndroidX ProxyController), bukan per WebView/profil. Jadi proxy
     * mengikuti akun yang sedang dibuka. [onReady] dipanggil sesudah
     * override benar-benar terpasang/terhapus: halaman akun TIDAK
     * dimuat sebelum itu, supaya tidak bocor lewat IP asli. Proxy
     * nyala tapi tidak valid / WebView terlalu lama = onReady(false),
     * akun diblokir, bukan jalan langsung.
     */
    fun applyProxyFor(account: AccountRecord, onReady: (Boolean) -> Unit = {}) {
        val executor = java.util.concurrent.Executor { it.run() }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (account.proxyEnabled) {
                onProxyStatus(
                    account.id,
                    "Proxy tidak bisa diterapkan: WebView sistem terlalu lama " +
                        "(butuh dukungan proxy override). Akun diblokir (fail-closed), " +
                        "perbarui Android System WebView.",
                )
                onReady(false)
            } else {
                onReady(true)
            }
            return
        }
        val spec = if (account.proxyEnabled) account.proxySpec() else null
        try {
            if (spec == null) {
                ProxyController.getInstance().clearProxyOverride(executor) {
                    if (account.proxyEnabled) {
                        onProxyStatus(
                            account.id,
                            "Proxy nyala tapi tidak valid/kosong. Akun diblokir " +
                                "(fail-closed) supaya tidak bocor IP asli. " +
                                "Periksa format di menu Proxy/VPN.",
                        )
                        onReady(false)
                    } else {
                        onReady(true)
                    }
                }
            } else {
                val config = ProxyConfig.Builder()
                    .addProxyRule(spec.proxyRule())
                    .addBypassRule("localhost")
                    .addBypassRule("127.0.0.1")
                    .build()
                ProxyController.getInstance().setProxyOverride(config, executor) {
                    onProxyStatus(
                        account.id,
                        "Proxy aktif untuk akun ini: ${spec.display()}",
                    )
                    onReady(true)
                }
            }
        } catch (e: Exception) {
            onProxyStatus(account.id, "Proxy gagal diterapkan: ${e.message}. Akun diblokir (fail-closed).")
            onReady(false)
        }
    }

    /** Terapkan ulang proxy akun aktif lalu muat ulang hanya bila aman. */
    fun refreshProxyAndReload(account: AccountRecord) {
        warmViews[account.id]?.stopLoading()
        applyProxyFor(account) { aman ->
            if (activeAccountId != account.id) return@applyProxyFor
            if (aman) {
                val wv = warmViews[account.id]
                if (wv != null && wv.url.isNullOrBlank()) wv.loadUrl(MUSE_HOME_URL) else wv?.reload()
            } else {
                mountBlockedView(account)
            }
        }
    }

    fun showAccount(account: AccountRecord) {
        val fresh = getLatestAccount(account.id) ?: account
        // Hentikan semua muatan dulu, pasang proxy akun tujuan, baru tampilkan.
        for ((_, wv) in warmViews) {
            wv.stopLoading()
            wv.onPause()
        }
        applyProxyFor(fresh) { aman ->
            if (!aman) {
                activeAccountId = account.id
                mountBlockedView(fresh)
                return@applyProxyFor
            }
            showAccountAfterProxy(account)
        }
    }

    private fun mountBlockedView(account: AccountRecord) {
        val target = warmViews[account.id] ?: createWebViewForAccount(account).also { wv ->
            warmViews[account.id] = wv
            hostContainer.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        target.stopLoading()
        val html = "<html><body style='font-family:sans-serif;padding:24px'>" +
            "<h2>Proxy belum aman</h2><p>Proxy akun ini nyala tapi belum bisa " +
            "diterapkan, jadi halaman tidak dimuat supaya IP asli tidak bocor " +
            "(fail-closed). Periksa menu Proxy/VPN, tes proxy sampai IP keluar " +
            "benar, lalu buka akun ini lagi.</p></body></html>"
        target.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        for ((id, wv) in warmViews) {
            wv.visibility = if (id == account.id) View.VISIBLE else View.GONE
            if (id == account.id) wv.onResume() else wv.onPause()
        }
        onToast("Proxy belum aman, akun diblokir (fail-closed)")
    }

    private fun showAccountAfterProxy(account: AccountRecord) {
        val prevId = activeAccountId
        if (!isMultiProfileSupported && prevId != account.id) {
            if (prevId != null) {
                val prevStub = AccountRecord(id = prevId, alias = "")
                fallbackCookiesByAccount[prevId] = exportCookiesFromProfile(prevStub)
                destroyWebView(prevId)
            }
            destroyWebView(account.id)
            activeAccountId = account.id
            val gen = ++switchGeneration
            val cm = CookieManager.getInstance()
            WebStorage.getInstance().deleteAllData()
            cm.removeAllCookies {
                if (gen != switchGeneration || activeAccountId != account.id) return@removeAllCookies
                val saved = fallbackCookiesByAccount[account.id].orEmpty()
                for (c in saved) {
                    val (url, header) = CookieParser.toSetCookiePair(c) ?: continue
                    cm.setCookie(url, header)
                }
                cm.flush()
                mountAndShowAccountView(account)
            }
            return
        }
        activeAccountId = account.id
        mountAndShowAccountView(account)
    }

    private fun mountAndShowAccountView(account: AccountRecord) {
        val target = warmViews[account.id] ?: createWebViewForAccount(account).also { wv ->
            warmViews[account.id] = wv
            hostContainer.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            wv.loadUrl(MUSE_HOME_URL)
        }

        if (target.url.isNullOrBlank() || target.url!!.startsWith("data:")) {
            target.loadUrl(MUSE_HOME_URL)
        }
        for ((id, wv) in warmViews) {
            if (id == account.id) {
                wv.visibility = View.VISIBLE
                wv.onResume()
            } else {
                wv.visibility = View.GONE
                wv.onPause()
            }
        }
        evictExcessWarmViews()
        pushAutoApproveFlags(target)
    }

    /**
     * Isi kolom chat halaman Muse akun [accountId] dengan [text] lalu
     * klik tombol kirimnya. Hasil: "terkirim" bila kolom kosong lagi
     * sesudah klik, "terisi" bila teks masuk tapi kirim otomatis gagal
     * (pengguna tinggal tap kirim), "tidak-ada" bila kolom chat tidak
     * ketemu sesudah beberapa percobaan.
     */
    fun sendChatText(accountId: String, text: String, onResult: (String) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val quoted = org.json.JSONObject.quote(text)
        val js = "(function(){window.__repoSendResult='';" +
            "var kolom=document.querySelector('textarea,[contenteditable=\"true\"]');" +
            "if(!kolom)return 'tidak-ada';" +
            "kolom.focus();" +
            "if(kolom.tagName==='TEXTAREA'){" +
            "var setter=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value').set;" +
            "setter.call(kolom,$quoted);" +
            "kolom.dispatchEvent(new Event('input',{bubbles:true}));}" +
            "else{document.execCommand('selectAll',false,null);" +
            "document.execCommand('insertText',false,$quoted);}" +
            "setTimeout(function(){" +
            "var tombol=null;" +
            "var kandidat=document.querySelectorAll('button,[role=\"button\"]');" +
            "for(var i=0;i<kandidat.length;i++){var b=kandidat[i];" +
            "var label=((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')).trim();" +
            "if(/^(send|kirim|submit)$/i.test(label)&&!b.disabled){tombol=b;break;}}" +
            "if(!tombol){window.__repoSendResult='terisi';return;}" +
            "tombol.click();" +
            "setTimeout(function(){" +
            "var isi=kolom.tagName==='TEXTAREA'?kolom.value:(kolom.innerText||'');" +
            "window.__repoSendResult=isi.trim()===''?'terkirim':'terisi';" +
            "},900);" +
            "},350);" +
            "return 'proses';})();"
        var percobaan = 0
        fun coba() {
            val wv = warmViews[accountId]
            if (wv == null) {
                if (++percobaan <= 4) handler.postDelayed({ coba() }, 1500)
                else onResult("tidak-ada")
                return
            }
            wv.evaluateJavascript(js) { hasil ->
                if (hasil?.contains("tidak-ada") == true) {
                    if (++percobaan <= 4) handler.postDelayed({ coba() }, 1500)
                    else onResult("tidak-ada")
                } else {
                    var sisa = 8
                    fun cek() {
                        wv.evaluateJavascript("window.__repoSendResult||''") { r ->
                            when {
                                r?.contains("terkirim") == true -> onResult("terkirim")
                                r?.contains("terisi") == true -> onResult("terisi")
                                --sisa > 0 -> handler.postDelayed({ cek() }, 500)
                                else -> onResult("terisi")
                            }
                        }
                    }
                    handler.postDelayed({ cek() }, 600)
                }
            }
        }
        handler.postDelayed({ coba() }, 800)
    }

    /**
     * Panen teks balasan terpanjang yang bukan pesan kita dari halaman
     * akun [accountId], tunggu sampai stabil (2 bacaan sama) atau
     * timeout ~90 detik. Pola GrupActivity Muse Switcher kita.
     */
    fun harvestReply(accountId: String, pesan: String, onResult: (String) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val js = "(function(){var blok=[].slice.call(document.querySelectorAll('p,div,article,section'));" +
            "var terbaik='';for(var i=0;i<blok.length;i++){var t=(blok[i].innerText||'').trim();" +
            "if(t.length>terbaik.length&&t.length<8000)terbaik=t;}return terbaik;})();"
        var percobaan = 0
        var terakhir = ""
        var stabil = 0
        fun poll() {
            val wv = warmViews[accountId]
            if (wv == null || ++percobaan > 18) {
                onResult(
                    terakhir.ifEmpty {
                        "Balasan belum terbaca. Buka akun ini untuk melihat jawabannya."
                    }
                )
                return
            }
            wv.evaluateJavascript(js) { hasil ->
                val teks = try {
                    org.json.JSONObject("{\"x\":" + (hasil ?: "null") + "}").optString("x")
                } catch (_: Exception) {
                    ""
                }.trim()
                val bersih = teks.replace(pesan, "").trim()
                if (bersih.length > 40) {
                    if (bersih == terakhir) {
                        if (++stabil >= 2) {
                            onResult(bersih.take(4000))
                            return@evaluateJavascript
                        }
                    } else {
                        terakhir = bersih
                        stabil = 0
                    }
                }
                handler.postDelayed({ poll() }, 5000)
            }
        }
        handler.postDelayed({ poll() }, 5000)
    }

    /** Paksa ambil ulang foto profil akun aktif sekarang juga. */
    fun ambilProfilPaksa(): Boolean {
        val wv = activeWebView() ?: return false
        // Suntik bridge dulu (kalau halaman belum sempat), lalu paksa probe.
        wv.evaluateJavascript(bridgeScript, null)
        wv.postDelayed({
            wv.evaluateJavascript(
                "window.__museAmbilProfilPaksa && window.__museAmbilProfilPaksa()",
                null,
            )
        }, 400)
        return true
    }

    /** Paksa ambil ulang usage mingguan akun aktif sekarang juga. */
    fun ambilUsagePaksa(): Boolean {
        val wv = activeWebView() ?: return false
        wv.evaluateJavascript(bridgeScript, null)
        wv.postDelayed({
            wv.evaluateJavascript(
                "window.__museAmbilUsagePaksa && window.__museAmbilUsagePaksa()",
                null,
            )
        }, 400)
        return true
    }

    fun reloadActive() {
        activeWebView()?.reload()
    }

    fun goHomeActive() {
        activeWebView()?.loadUrl(MUSE_HOME_URL)
    }

    fun canActiveGoBack(): Boolean = activeWebView()?.canGoBack() == true

    fun goBackActive(): Boolean {
        val wv = activeWebView() ?: return false
        if (wv.canGoBack()) {
            wv.goBack()
            return true
        }
        return false
    }

    fun activeWebView(): WebView? = activeAccountId?.let { warmViews[it] }

    fun importCookiesToProfile(account: AccountRecord, cookies: List<CookieSpec>): Int {
        if (!isMultiProfileSupported) {
            fallbackCookiesByAccount[account.id] = cookies
            if (activeAccountId != account.id) {
                return cookies.count { CookieParser.toSetCookiePair(it) != null }
            }
        }
        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        var written = 0
        for (c in cookies) {
            val (url, header) = CookieParser.toSetCookiePair(c) ?: continue
            cm.setCookie(url, header)
            written += 1
        }
        cm.flush()
        warmViews[account.id]?.reload()
        return written
    }

    fun exportCookiesFromProfile(account: AccountRecord): List<CookieSpec> {
        if (!isMultiProfileSupported && activeAccountId != account.id) {
            return fallbackCookiesByAccount[account.id].orEmpty()
        }
        val cm = cookieManagerFor(account)
        val dedup = LinkedHashMap<String, CookieSpec>()
        val seenMetaNames = HashSet<String>()
        for (url in CookieParser.EXPORT_URLS) {
            val host = Uri.parse(url).host ?: continue
            val domain = if (host.startsWith("www.")) ".${host.removePrefix("www.")}" else ".$host"
            val header = cm.getCookie(url) ?: continue
            for (spec in CookieParser.fromCookieHeaderForDomain(header, domain)) {
                if (domain == ".meta.com") {
                    seenMetaNames.add(spec.name)
                } else if (domain == ".auth.meta.com" && seenMetaNames.contains(spec.name)) {
                    continue
                }
                dedup["${spec.domain}|${spec.name}"] = spec
            }
        }
        return dedup.values.toList()
    }

    fun clearAccountSession(account: AccountRecord) {
        if (!isMultiProfileSupported) {
            fallbackCookiesByAccount.remove(account.id)
            destroyWebView(account.id)
            if (activeAccountId == account.id) {
                val cm = CookieManager.getInstance()
                WebStorage.getInstance().deleteAllData()
                cm.removeAllCookies {
                    cm.flush()
                    if (activeAccountId == account.id) {
                        mountAndShowAccountView(account)
                    }
                }
            }
            return
        }
        val profile = ProfileStore.getInstance().getOrCreateProfile(account.profileName())
        profile.webStorage.deleteAllData()
        val cm = profile.cookieManager
        cm.removeAllCookies {
            cm.flush()
            destroyWebView(account.id)
            if (activeAccountId == account.id) {
                mountAndShowAccountView(account)
            }
        }
    }

    fun deleteAccountProfile(account: AccountRecord) {
        destroyWebView(account.id)
        val wasActive = activeAccountId == account.id
        if (wasActive) activeAccountId = null
        fallbackCookiesByAccount.remove(account.id)
        if (isMultiProfileSupported) {
            try {
                ProfileStore.getInstance().deleteProfile(account.profileName())
            } catch (_: Exception) {
                // Profile may not exist yet on disk
            }
        } else if (wasActive) {
            val cm = CookieManager.getInstance()
            WebStorage.getInstance().deleteAllData()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }

    fun destroyAll() {
        for (dlg in activePopupDialogs.toList()) {
            try {
                dlg.dismiss()
            } catch (_: Exception) {
            }
        }
        activePopupDialogs.clear()
        val ids = warmViews.keys.toList()
        for (id in ids) destroyWebView(id)
        activeAccountId = null
    }

    private fun cookieManagerFor(account: AccountRecord): CookieManager {
        if (isMultiProfileSupported) {
            val profile: Profile = ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            return profile.cookieManager
        }
        return CookieManager.getInstance()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebViewForAccount(account: AccountRecord): WebView {
        val wv = WebView(context)
        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            WebViewCompat.setProfile(wv, account.profileName())
        }

        configureWebViewSettings(wv, currentSettings.desktopUserAgent)

        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        MuseJsBridge(
            accountId = account.id,
            webView = wv,
            onStatusUpdate = onStatusUpdate,
            onQuotaUpdate = onQuotaUpdate,
            onAutoApproved = onAutoApproved,
            onIdentityUpdate = onIdentityUpdate,
            onInstalledUpdate = onInstalledUpdate,
            onIdentityStatus = onIdentityStatus,
            onUsageStatus = onUsageStatus,
            onInstalledStatus = onInstalledStatus,
        ).attachTo(wv)

        // Suntik bridge sejak document-start supaya fetch subscription/usage
        // awal halaman tertangkap; suntikan onPageFinished jadi cadangan
        // (guard __museAndroidBridgeInit mencegah dobel).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                // WebRTC tidak lewat proxy WebView dan bisa membocorkan IP asli.
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    BLOCK_WEBRTC_JS,
                    setOf("https://muse.ai", "https://*.muse.ai"),
                )
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    bridgeScript,
                    setOf("https://muse.ai", "https://*.muse.ai"),
                )
            } catch (_: Exception) {
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: android.webkit.HttpAuthHandler?,
                host: String?,
                realm: String?,
            ) {
                // Jawab tantangan auth proxy dengan kredensial proxy akun ini.
                val fresh = getLatestAccount(account.id) ?: account
                val spec = if (fresh.proxyEnabled) fresh.proxySpec() else null
                if (spec != null && spec.username.isNotEmpty() &&
                    (host == null || host.equals(spec.host, ignoreCase = true))
                ) {
                    handler?.proceed(spec.username, spec.password)
                } else {
                    handler?.cancel()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") {
                    return false
                }
                // Only allow explicit user-gesture mailto: links; block arbitrary intent:// / tel: / custom schemes
                if (request.hasGesture() && scheme == "mailto") {
                    return try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val target = view ?: return
                if (url != null && url.startsWith("https://")) {
                    val host = Uri.parse(url).host?.lowercase() ?: ""
                    if (host == "muse.ai" || host.endsWith(".muse.ai")) {
                        val fresh = getLatestAccount(account.id) ?: account
                        target.evaluateJavascript(BLOCK_WEBRTC_JS, null)
                        injectTimezoneAndBridge(target, fresh)
                    }
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                onPageProgress(account.id, newProgress)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                onFileChooserRequest(filePathCallback, fileChooserParams)
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popup = createOAuthPopupWebView(account)
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            enqueueSystemDownload(account, url, userAgent, contentDisposition, mimetype)
        }

        return wv
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createOAuthPopupWebView(account: AccountRecord): WebView {
        val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
        val popup = WebView(context)
        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            WebViewCompat.setProfile(popup, account.profileName())
        }
        configureWebViewSettings(popup, currentSettings.desktopUserAgent)
        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(popup, true)

        popup.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: android.webkit.HttpAuthHandler?,
                host: String?,
                realm: String?,
            ) {
                val fresh = getLatestAccount(account.id) ?: account
                val spec = if (fresh.proxyEnabled) fresh.proxySpec() else null
                if (spec != null && spec.username.isNotEmpty() &&
                    (host == null || host.equals(spec.host, ignoreCase = true))
                ) {
                    handler?.proceed(spec.username, spec.password)
                } else {
                    handler?.cancel()
                }
            }
        }
        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                dialog.dismiss()
                popup.destroy()
            }
        }
        dialog.setContentView(popup)
        activePopupDialogs.add(dialog)
        dialog.setOnDismissListener {
            activePopupDialogs.remove(dialog)
            try {
                popup.stopLoading()
                popup.destroy()
            } catch (_: Exception) {
            }
        }
        dialog.show()
        return popup
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebViewSettings(wv: WebView, desktopUa: Boolean) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
        }
        applyUserAgent(wv, desktopUa)
    }

    private fun applyUserAgent(wv: WebView, desktopUa: Boolean) {
        if (desktopUa) {
            wv.settings.userAgentString = DESKTOP_CHROME_UA
        } else {
            val defaultUa = WebSettings.getDefaultUserAgent(context)
            // Remove `; wv` token so Meta / Google OAuth does not reject Android WebView sign-in
            wv.settings.userAgentString = defaultUa.replace("; wv)", ")").replace("Version/4.0 ", "")
        }
    }

    private fun injectTimezoneAndBridge(wv: WebView, account: AccountRecord) {
        pushAutoApproveFlags(wv)
        val tz = account.timezone?.trim().orEmpty()
        if (tz.isNotEmpty() && tz.matches(Regex("^[A-Za-z0-9_+\\-/]{1,64}$"))) {
            val tzJs = """
                (function(){
                  try {
                    const orig = Intl.DateTimeFormat.prototype.resolvedOptions;
                    Intl.DateTimeFormat.prototype.resolvedOptions = function() {
                      const r = orig.apply(this, arguments);
                      r.timeZone = "$tz";
                      return r;
                    };
                  } catch(_) {}
                })();
            """.trimIndent()
            wv.evaluateJavascript(tzJs, null)
        }
        wv.evaluateJavascript(bridgeScript, null)
    }

    private fun pushAutoApproveFlags(wv: WebView) {
        val js = """
            window.__museAutoApproveEnabled = ${currentSettings.autoApproveEnabled};
            window.__museAutoApprovePreferAlways = ${currentSettings.autoApprovePreferAlways};
            window.__museAutoApproveAllTools = ${currentSettings.autoApproveAllTools};
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun enqueueSystemDownload(
        account: AccountRecord,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimetype: String,
    ) {
        if (!url.startsWith("https://")) {
            onToast("Hanya mendukung unduhan tautan HTTPS")
            return
        }
        try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(fileName)
                .setMimeType(mimetype)
                .addRequestHeader("User-Agent", userAgent)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            // Folder Download publik di semua versi (Android 8/9 butuh izin
            // storage yang diminta saat aplikasi dibuka), terlihat file manager.
            if (Build.VERSION.SDK_INT <= 28 &&
                context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                onToast("Izinkan akses Penyimpanan dulu supaya unduhan masuk folder Download")
                return
            }
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            req.setAllowedOverMetered(true)
            req.setAllowedOverRoaming(true)
            cookieManagerFor(account).getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
            dm.enqueue(req)
            onToast("Mulai mengunduh: $fileName")
        } catch (e: Exception) {
            onToast("Unduhan gagal: ${e.message}")
        }
    }

    private fun evictExcessWarmViews() {
        val limit = currentSettings.maxWarmWebViews.coerceIn(1, 8)
        while (warmViews.size > limit) {
            val victimId = warmViews.keys.firstOrNull { it != activeAccountId } ?: break
            destroyWebView(victimId)
        }
    }

    private fun destroyWebView(accountId: String) {
        val wv = warmViews.remove(accountId) ?: return
        try {
            wv.onPause()
            wv.stopLoading()
            hostContainer.removeView(wv)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.removeWebMessageListener(wv, MuseJsBridge.WEB_MESSAGE_OBJ)
            } else {
                wv.removeJavascriptInterface(MuseJsBridge.LEGACY_JS_OBJ)
            }
            wv.destroy()
        } catch (_: Exception) {
        }
    }
}
