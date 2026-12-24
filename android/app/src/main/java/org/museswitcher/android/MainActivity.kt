package org.museswitcher.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.AccountStore
import org.museswitcher.android.data.AppSettings
import org.museswitcher.android.data.BackupAccountDto
import org.museswitcher.android.data.BackupCrypto
import org.museswitcher.android.data.BackupPayload
import org.museswitcher.android.data.CookieParser
import org.museswitcher.android.data.CookieSpec
import org.museswitcher.android.data.DesktopBackupCollections
import org.museswitcher.android.data.PersistedAppState
import org.museswitcher.android.data.ProxySpec
import org.museswitcher.android.data.ProxyTester
import org.museswitcher.android.data.ProxyVault
import org.museswitcher.android.data.ReleaseUpdateInfo
import org.museswitcher.android.data.WireGuardParser
import org.museswitcher.android.data.WarpManager
import org.museswitcher.android.data.IpProbe
import org.museswitcher.android.data.TunnelManager
import org.museswitcher.android.data.VpnRouteEvent
import org.museswitcher.android.data.VpnRouteState
import org.museswitcher.android.data.VpnRouteStatus
import org.museswitcher.android.data.WireGuardVault
import org.museswitcher.android.data.vpnTransition
import org.museswitcher.android.data.WebDavConfig
import org.museswitcher.android.data.WebDavSync
import org.museswitcher.android.ui.AccountEditorSheet
import org.museswitcher.android.ui.MainScreen
import org.museswitcher.android.ui.PassphraseDialog
import org.museswitcher.android.ui.SettingsScreen
import org.museswitcher.android.ui.theme.MuseAtelierTheme
import org.museswitcher.android.webview.ProfileWebViewPool
import java.util.UUID

class MainActivity : ComponentActivity() {
    companion object {
        private val AVATAR_PALETTE = listOf(
            "#0064E0", "#0E9F6E", "#7C3AED", "#D97706", "#DC2626", "#0891B2", "#4F46E5",
        )
    }

    private lateinit var store: AccountStore
    private lateinit var webViewPool: ProfileWebViewPool

    private var appState by mutableStateOf(PersistedAppState())
    private var pageProgress by mutableIntStateOf(0)
    private var toastMessage by mutableStateOf<String?>(null)
    private var busyStatus by mutableStateOf<String?>(null)
    private var updateInfo by mutableStateOf<ReleaseUpdateInfo?>(null)
    /** State VPN dalam aplikasi ala muse-deck (fail-closed). */
    private var vpnState by mutableStateOf(VpnRouteState())

    private var showAccountEditor by mutableStateOf(false)
    private var editingAccount by mutableStateOf<AccountRecord?>(null)
    private var pendingDeleteAccount by mutableStateOf<AccountRecord?>(null)
    private var showSettings by mutableStateOf(false)
    private var pendingImportUri by mutableStateOf<Uri?>(null)
    private var pendingExportUri by mutableStateOf<Uri?>(null)

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private val webFileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val cb = pendingFileCallback
        pendingFileCallback = null
        if (cb == null) return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
        cb.onReceiveValue(uris)
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingImportUri = uri
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) pendingExportUri = uri
    }

    private var pendingWireGuardAccountId: String? = null
    private val importWireGuardLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val accountId = pendingWireGuardAccountId
        pendingWireGuardAccountId = null
        if (uri != null && accountId != null) {
            importWireGuardFromUri(accountId, uri)
        }
    }

    private var pendingVpnConnect: (() -> Unit)? = null
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val aksi = pendingVpnConnect
        pendingVpnConnect = null
        if (aksi != null) {
            if (res.resultCode == RESULT_OK) {
                aksi()
            } else {
                vpnState = vpnTransition(
                    vpnState,
                    VpnRouteEvent.ConnectFail("Izin VPN Android tidak diberikan."),
                )
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = false,
                        vpnMode = "off",
                        vpnStatus = "gagal: izin VPN Android tidak diberikan",
                    )
                )
                showMessage("Izin VPN tidak diberikan, VPN tetap mati")
            }
        }
    }

    private fun mintaIzinLalu(aksi: () -> Unit) {
        val intentIzin = TunnelManager.prepareIntent(this)
        if (intentIzin != null) {
            pendingVpnConnect = aksi
            vpnPermissionLauncher.launch(intentIzin)
        } else {
            aksi()
        }
    }

    private fun toggleWarp(nyala: Boolean) {
        if (!nyala) {
            matikanVpn()
            return
        }
        mintaIzinLalu { sambungkanVpn("warp", "WARP 1.1.1.1") }
    }

    private fun toggleProfileVpn(account: AccountRecord, nyala: Boolean) {
        if (!nyala) {
            matikanVpn()
            return
        }
        val nama = account.wireGuardName ?: account.alias
        mintaIzinLalu { sambungkanVpn(account.id, nama) }
    }

    /**
     * Sambungkan VPN dalam aplikasi ala muse-deck: catat IP lama,
     * blokir muatan selama menyambung (fail-closed), nyalakan tunnel
     * tunggal (WARP/profil saling menggantikan), buktikan IP berubah
     * lewat probe, baru CONNECTED. Gagal = tetap terblokir sampai
     * pengguna coba lagi atau mematikan VPN.
     */
    private fun sambungkanVpn(profileId: String, profileName: String) {
        val ipLamaAwal = if (vpnState.status == VpnRouteStatus.DIRECT) null else vpnState.ipBefore
        lifecycleScope.launch {
            val ipBefore = ipLamaAwal ?: withContext(Dispatchers.IO) { IpProbe.fetchPublicIp() }
            vpnState = vpnTransition(
                vpnState,
                VpnRouteEvent.ConnectStart(profileId, profileName, ipBefore),
            )
            val generasi = vpnState.generation
            updateSettings(
                appState.settings.copy(
                    vpnMode = if (profileId == "warp") "warp" else "profile",
                    vpnProfileAccountId = if (profileId == "warp") {
                        appState.settings.vpnProfileAccountId
                    } else {
                        profileId
                    },
                    vpnStatus = "menyalakan $profileName…",
                    warpStatus = if (profileId == "warp") "menyalakan WARP…" else appState.settings.warpStatus,
                )
            )
            try {
                var confWarpBaru: String? = null
                withContext(Dispatchers.IO) {
                    if (profileId == "warp") {
                        val (terenkripsi, _) = WarpManager.nyalakan(
                            this@MainActivity,
                            appState.settings.warpConfEncrypted,
                        )
                        confWarpBaru = terenkripsi
                    } else {
                        val acc = appState.accounts.firstOrNull { it.id == profileId }
                            ?: throw IllegalStateException("Akun pemilik profil tidak ketemu.")
                        val conf = acc.wireGuardConfEncrypted?.let { WireGuardVault.decrypt(it) }
                            ?: throw IllegalStateException(
                                "Profil .conf tidak terbaca dari penyimpanan terenkripsi. Impor ulang file-nya."
                            )
                        TunnelManager.start(this@MainActivity, conf)
                    }
                }
                if (vpnState.generation != generasi) return@launch
                var ipNow: String? = null
                for (percobaan in 1..6) {
                    delay(2000)
                    if (vpnState.generation != generasi) return@launch
                    ipNow = withContext(Dispatchers.IO) { IpProbe.fetchPublicIp() }
                    if (ipNow != null && ipNow != ipBefore) break
                }
                if (ipNow == null || (ipBefore != null && ipNow == ipBefore)) {
                    vpnState = vpnTransition(
                        vpnState,
                        VpnRouteEvent.ConnectFail(
                            "Tunnel nyala tapi IP keluar belum terbukti berubah " +
                                "(IP terlihat: ${ipNow ?: "tidak terbaca"}). Muatan tetap " +
                                "diblokir supaya IP asli tidak bocor — coba lagi atau matikan VPN."
                        ),
                    )
                    updateSettings(
                        appState.settings.copy(
                            warpEnabled = false,
                            vpnStatus = vpnState.message,
                            warpConfEncrypted = confWarpBaru ?: appState.settings.warpConfEncrypted,
                        )
                    )
                    showMessage("VPN belum terbukti: IP belum berubah")
                    return@launch
                }
                vpnState = vpnTransition(vpnState, VpnRouteEvent.ConnectOk(ipNow))
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = profileId == "warp",
                        warpStatus = if (profileId == "warp") {
                            "WARP nyala · IP $ipBefore → $ipNow"
                        } else {
                            appState.settings.warpStatus
                        },
                        warpConfEncrypted = confWarpBaru ?: appState.settings.warpConfEncrypted,
                        vpnStatus = "$profileName terhubung · IP $ipBefore → $ipNow",
                    )
                )
                showMessage("$profileName terhubung · IP $ipNow")
                webViewPool.reloadActive()
            } catch (e: Exception) {
                if (vpnState.generation != generasi) return@launch
                vpnState = vpnTransition(
                    vpnState,
                    VpnRouteEvent.ConnectFail("Gagal: ${e.message}"),
                )
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = false,
                        vpnStatus = "gagal: ${e.message}",
                    )
                )
                showMessage("VPN gagal: ${e.message}")
            }
        }
    }

    private fun matikanVpn() {
        TunnelManager.stop(this)
        lifecycleScope.launch {
            val ipNow = withContext(Dispatchers.IO) { IpProbe.fetchPublicIp() }
            vpnState = vpnTransition(vpnState, VpnRouteEvent.GoDirect(ipNow))
            updateSettings(
                appState.settings.copy(
                    warpEnabled = false,
                    warpStatus = "WARP mati",
                    vpnMode = "off",
                    vpnStatus = "VPN mati — memakai IP asli" +
                        (ipNow?.let { " ($it)" } ?: "") + ".",
                )
            )
            showMessage("VPN mati — IP asli")
            webViewPool.reloadActive()
        }
    }

    private fun cobaLagiVpn() {
        val id = vpnState.profileId ?: return
        val nama = vpnState.profileName ?: id
        mintaIzinLalu { sambungkanVpn(id, nama) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        store = AccountStore(applicationContext)
        appState = migrateLegacyProxySecrets(store.load())
        TunnelManager.onTunnelStateChanged = { keadaan ->
            if (keadaan == com.wireguard.android.backend.Tunnel.State.DOWN &&
                vpnState.status == VpnRouteStatus.CONNECTED
            ) {
                // Fail-closed ala muse-deck: putus = terblokir, bukan bocor.
                vpnState = vpnTransition(
                    vpnState,
                    VpnRouteEvent.ConnectFail(
                        "VPN putus. Muatan diblokir supaya IP asli tidak bocor — " +
                            "coba lagi atau matikan VPN."
                    ),
                )
                updateSettings(
                    appState.settings.copy(warpEnabled = false, vpnStatus = vpnState.message)
                )
            }
        }

        webViewPool = ProfileWebViewPool(
            context = this,
            getLatestAccount = { id -> appState.accounts.firstOrNull { it.id == id } },
            onFileChooserRequest = { callback, params ->
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = callback
                try {
                    webFileChooserLauncher.launch(params.createIntent())
                } catch (_: Exception) {
                    pendingFileCallback = null
                    callback.onReceiveValue(null)
                    showMessage("Tidak bisa membuka pemilih file sistem")
                }
            },
            onStatusUpdate = { accId, authState, botState ->
                mutateAccount(accId) { it.copy(authState = authState, botState = botState) }
            },
            onQuotaUpdate = { accId, quota ->
                // Gabung, jangan timpa utuh: laporan pasif tanpa bonus/
                // reset/plan tidak boleh menghapus yang sudah terbaca.
                mutateAccount(accId) { acc ->
                    val lama = acc.quota
                    acc.copy(quota = quota.copy(
                        remainingPercent = quota.remainingPercent ?: lama?.remainingPercent,
                        resetText = quota.resetText ?: lama?.resetText,
                        planName = quota.planName ?: lama?.planName,
                        extraRemainingPercent = quota.extraRemainingPercent
                            ?: lama?.extraRemainingPercent,
                        bonusState = when {
                            quota.extraRemainingPercent != null -> "ada"
                            lama?.extraRemainingPercent != null -> "ada"
                            else -> quota.bonusState ?: lama?.bonusState
                        },
                    ))
                }
            },
            onAutoApproved = { _, label ->
                showMessage("Disetujui otomatis: $label")
            },
            onIdentityUpdate = { accId, avatar, email ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                if (current != null &&
                    ((avatar != null && avatar != current.avatarUrl) ||
                        (email != null && email != current.email))
                ) {
                    mutateAccount(accId) {
                        it.copy(
                            avatarUrl = avatar ?: it.avatarUrl,
                            email = email ?: it.email,
                        )
                    }
                }
            },
            onInstalledUpdate = { accId, items ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                if (current != null && items.isNotEmpty() && items != current.installedItems) {
                    mutateAccount(accId) {
                        it.copy(
                            installedItems = items,
                            installedStatus = "berhasil: ${items.size} repo/skill terbaca dari halaman akun ini",
                            installedStatusAtMs = System.currentTimeMillis(),
                        )
                    }
                }
            },
            onInstalledStatus = { accId, state, reason ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                val teks = if (reason.isBlank()) state else "$state: $reason"
                val sekarang = System.currentTimeMillis()
                if (current != null &&
                    (teks != current.installedStatus || sekarang - current.installedStatusAtMs > 60000)
                ) {
                    mutateAccount(accId) {
                        it.copy(installedStatus = teks, installedStatusAtMs = sekarang)
                    }
                }
            },
            onIdentityStatus = { accId, state, reason ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                val teks = if (reason.isBlank()) state else "$state: $reason"
                val sekarang = System.currentTimeMillis()
                if (current != null &&
                    (teks != current.avatarStatus || sekarang - current.avatarStatusAtMs > 60000)
                ) {
                    mutateAccount(accId) {
                        it.copy(avatarStatus = teks, avatarStatusAtMs = sekarang)
                    }
                }
            },
            onProxyStatus = { accId, status ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                if (current != null && status != current.proxyStatus) {
                    mutateAccount(accId) {
                        it.copy(
                            proxyStatus = status,
                            proxyStatusAtMs = System.currentTimeMillis(),
                        )
                    }
                }
            },
            onUsageStatus = { accId, state, reason ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                val teks = if (reason.isBlank()) state else "$state: $reason"
                val sekarang = System.currentTimeMillis()
                if (current != null &&
                    (teks != current.usageStatus || sekarang - current.usageStatusAtMs > 60000)
                ) {
                    mutateAccount(accId) {
                        it.copy(usageStatus = teks, usageStatusAtMs = sekarang)
                    }
                }
            },
            onPageProgress = { accId, progress ->
                if (accId == appState.activeAccountId) {
                    pageProgress = progress
                }
            },
            onToast = { showMessage(it) },
        )
        webViewPool.updateSettings(appState.settings)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1901)
        }
        // Android 8/9: izin storage supaya unduhan masuk folder Download publik.
        if (android.os.Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                ),
                1902,
            )
        }
        runCheckUpdate(manual = false)

        // Restore active account immediately on launch
        val initialAccount = appState.accounts.firstOrNull { it.id == appState.activeAccountId }
            ?: appState.accounts.firstOrNull()
        if (initialAccount != null) {
            selectAccount(initialAccount)
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (showSettings) {
                        showSettings = false
                        return
                    }
                    if (webViewPool.goBackActive()) return
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            },
        )

        setContent {
            MuseAtelierTheme(darkModePref = appState.settings.darkMode) {
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()

                LaunchedEffect(toastMessage) {
                    val msg = toastMessage ?: return@LaunchedEffect
                    toastMessage = null
                    snackbarHostState.showSnackbar(msg)
                }

                if (showSettings) {
                    SettingsScreen(
                        snackbarHostState = snackbarHostState,
                        settings = appState.settings,
                        multiProfileSupported = webViewPool.isMultiProfileSupported,
                        systemWebViewVersion = webViewPool.systemWebViewVersion,
                        busyText = busyStatus,
                        updateInfo = updateInfo,
                        onBack = { showSettings = false },
                        onUpdateSettings = { next ->
                            updateSettings(next)
                        },
                        onTestWebDav = { dav -> runTestWebDav(dav) },
                        onPullWebDav = { dav, pass -> runPullWebDav(dav, pass) },
                        onPushWebDav = { dav, pass -> runPushWebDav(dav, pass) },
                        onPickImportBackup = { importBackupLauncher.launch(arrayOf("*/*")) },
                        onPickExportBackup = {
                            exportBackupLauncher.launch("muse-switcher-android-${System.currentTimeMillis() / 1000}.musebackup")
                        },
                        profilStatusText = run {
                            val aktif = appState.accounts.firstOrNull {
                                it.id == appState.activeAccountId
                            } ?: appState.accounts.firstOrNull()
                            when {
                                aktif == null -> "Belum ada akun."
                                aktif.avatarUrl != null && aktif.avatarStatus == null ->
                                    "Foto profil ${aktif.alias} sudah tersimpan."
                                aktif.avatarStatus != null ->
                                    "Akun ${aktif.alias}: ${aktif.avatarStatus}"
                                else -> "Akun ${aktif.alias}: foto profil belum pernah " +
                                    "berhasil diambil. Buka halaman Muse akun ini, " +
                                    "lalu tap Ambil ulang profil."
                            }
                        },
                        onAmbilProfil = {
                            if (webViewPool.ambilProfilPaksa()) {
                                showMessage("Mengambil ulang profil akun aktif…")
                            } else {
                                showMessage("Buka dulu akunnya, lalu coba lagi")
                            }
                        },
                        usageStatusText = run {
                            val aktif = appState.accounts.firstOrNull {
                                it.id == appState.activeAccountId
                            } ?: appState.accounts.firstOrNull()
                            when {
                                aktif == null -> "Belum ada akun."
                                aktif.quota?.remainingPercent != null ->
                                    "Usage mingguan ${aktif.alias}: sisa " +
                                        "${aktif.quota.remainingPercent}%" +
                                        (aktif.quota.resetText?.let { ", " + it.lowercase() } ?: "") +
                                        ". " + (aktif.quota.extraRemainingPercent?.let {
                                            "Bonus sisa $it%."
                                        } ?: if (aktif.quota.bonusState == "kosong")
                                            "Akun ini tidak ada bonus topup di data subscription."
                                        else "Bonus belum kebaca dari data subscription akun ini.") +
                                        (aktif.usageStatus?.let { " ($it)" } ?: "")
                                aktif.usageStatus != null ->
                                    "Akun ${aktif.alias}: ${aktif.usageStatus}"
                                else -> "Akun ${aktif.alias}: usage mingguan belum pernah " +
                                    "berhasil diambil. Buka halaman Muse akun ini, " +
                                    "lalu tap Ambil ulang usage."
                            }
                        },
                        onAmbilUsage = {
                            if (webViewPool.ambilUsagePaksa()) {
                                showMessage("Mengambil ulang usage akun aktif…")
                            } else {
                                showMessage("Buka dulu akunnya, lalu coba lagi")
                            }
                        },
                        onCheckUpdate = { runCheckUpdate() },
                        onOpenUrl = { url -> openExternalTrustedUrl(url) },
                    )
                } else {
                    MainScreen(
                        drawerState = drawerState,
                        snackbarHostState = snackbarHostState,
                        accounts = appState.accounts,
                        activeAccountId = appState.activeAccountId,
                        pageProgress = pageProgress,
                        multiProfileSupported = webViewPool.isMultiProfileSupported,
                        systemWebViewVersion = webViewPool.systemWebViewVersion,
                        webViewContainer = webViewPool.containerView(),
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onSelectAccount = { acc ->
                            selectAccount(acc)
                            scope.launch { drawerState.close() }
                        },
                        onAddAccount = {
                            editingAccount = null
                            showAccountEditor = true
                            scope.launch { drawerState.close() }
                        },
                        onEditAccount = { acc ->
                            editingAccount = acc
                            showAccountEditor = true
                            scope.launch { drawerState.close() }
                        },
                        onTogglePin = { acc ->
                            mutateAccount(acc.id) { it.copy(pinned = !it.pinned) }
                        },
                        onDeleteAccount = { acc ->
                            pendingDeleteAccount = acc
                        },
                        onReload = { webViewPool.reloadActive() },
                        warpEnabled = vpnState.profileId == "warp" && vpnState.desired,
                        warpStatus = appState.settings.warpStatus,
                        onToggleWarp = { nyala -> toggleWarp(nyala) },
                        vpnState = vpnState,
                        vpnStatus = appState.settings.vpnStatus,
                        onToggleProfileVpn = { acc, nyala -> toggleProfileVpn(acc, nyala) },
                        cloneLabel = appState.settings.cloneLabel ?: BuildConfig.CLONE_LABEL,
                        darkMode = appState.settings.darkMode,
                        onToggleTheme = { gelap ->
                            updateSettings(
                                appState.settings.copy(darkMode = if (gelap) "dark" else "light")
                            )
                        },
                        onOpenSettings = {
                            showSettings = true
                            scope.launch { drawerState.close() }
                        },
                        installedFromBackup = backupInstalledNames(),
                        onSendRepoCommand = { daftarAgent, perintah ->
                            scope.launch { drawerState.close() }
                            if (daftarAgent.isNotEmpty()) {
                                showMessage(
                                    "Mengirim perintah ke ${daftarAgent.size} agent: " +
                                        daftarAgent.joinToString(", ") { it.alias } + "…"
                                )
                                val akunSemula = appState.accounts.firstOrNull {
                                    it.id == appState.activeAccountId
                                }
                                fun kirimBerikutnya(indeks: Int) {
                                    if (indeks >= daftarAgent.size) {
                                        if (akunSemula != null) selectAccount(akunSemula)
                                        showMessage("Kirim perintah repo selesai ke ${daftarAgent.size} agent")
                                        return
                                    }
                                    val acc = daftarAgent[indeks]
                                    selectAccount(acc)
                                    webViewPool.sendChatText(acc.id, perintah) { hasil ->
                                        showMessage(
                                            when (hasil) {
                                                "terkirim" -> "Perintah terkirim ke ${acc.alias}"
                                                "terisi" -> "Perintah terisi di kolom chat ${acc.alias}, tinggal tap kirim"
                                                else -> "Kolom chat ${acc.alias} tidak ketemu, coba lagi sesudah halaman termuat"
                                            }
                                        )
                                        android.os.Handler(android.os.Looper.getMainLooper())
                                            .postDelayed({ kirimBerikutnya(indeks + 1) }, 1500)
                                    }
                                }
                                kirimBerikutnya(0)
                            }
                        },
                        onQuickImportBackup = {
                            scope.launch { drawerState.close() }
                            importBackupLauncher.launch(arrayOf("*/*"))
                        },
                        onSaveProxy = { acc, url, nyala -> saveProxy(acc, url, nyala) },
                        onTestProxy = { acc, spec, cb -> testProxy(acc, spec, cb) },
                        onImportWireGuardText = { acc, teks ->
                            saveWireGuardProfile(acc, teks, "")
                        },
                        onPickWireGuardFile = { acc ->
                            pendingWireGuardAccountId = acc.id
                            importWireGuardLauncher.launch(arrayOf("*/*"))
                        },
                        onDeleteWireGuard = { acc ->
                            if (vpnState.profileId == acc.id && vpnState.desired) matikanVpn()
                            mutateAccount(acc.id) {
                                it.copy(
                                    wireGuardName = null,
                                    wireGuardEndpoint = null,
                                    wireGuardAddress = null,
                                    wireGuardAllowedIps = null,
                                    wireGuardDns = null,
                                    wireGuardConfEncrypted = null,
                                )
                            }
                        },
                        onOpenWireGuardApp = { openWireGuardApp() },
                    )
                }

                if (vpnState.blocked) {
                    AlertDialog(
                        onDismissRequest = { /* fail-closed: tidak bisa ditutup */ },
                        title = { Text("VPN ${vpnState.profileName ?: ""}") },
                        text = {
                            Text(
                                vpnState.message +
                                    (vpnState.ipBefore?.let { "\nIP sebelum VPN: $it" } ?: "")
                            )
                        },
                        confirmButton = {
                            if (vpnState.status == VpnRouteStatus.FAILED) {
                                TextButton(onClick = { cobaLagiVpn() }) { Text("Coba lagi") }
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { matikanVpn() }) {
                                Text("Matikan VPN (IP asli)")
                            }
                        },
                    )
                }

                if (showAccountEditor) {
                    AccountEditorSheet(
                        editing = editingAccount,
                        defaultAlias = "Akun Muse ${appState.accounts.size + 1}",
                        onDismiss = { showAccountEditor = false },
                        onSave = { alias, note, tz, cookieText ->
                            if (saveAccount(editingAccount, alias, note, tz, cookieText)) {
                                showAccountEditor = false
                            }
                        },
                    )
                }

                val toDelete = pendingDeleteAccount
                if (toDelete != null) {
                    AlertDialog(
                        onDismissRequest = { pendingDeleteAccount = null },
                        title = { Text("Hapus wadah akun") },
                        text = { Text("Hapus “${toDelete.alias}” beserta data login WebView-nya? Tindakan ini tidak bisa dibatalkan.") },
                        confirmButton = {
                            TextButton(onClick = {
                                pendingDeleteAccount = null
                                deleteAccount(toDelete)
                            }) { Text("Ya, hapus") }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingDeleteAccount = null }) { Text("Batal") }
                        },
                    )
                }

                val impUri = pendingImportUri
                if (impUri != null) {
                    PassphraseDialog(
                        title = "Dekripsi dan impor .musebackup",
                        subtitle = "Masukkan kata sandi yang dibuat saat ekspor cadangan. Semua akun dan sesi login akan ditulis otomatis ke wadah terpisah.",
                        confirmLabel = "Dekripsi & impor",
                        onDismiss = { pendingImportUri = null },
                        onConfirm = { pass ->
                            pendingImportUri = null
                            importBackupFromUri(impUri, pass)
                        },
                    )
                }

                val expUri = pendingExportUri
                if (expUri != null) {
                    PassphraseDialog(
                        title = "Ekspor terenkripsi .musebackup",
                        subtitle = "Semua akun dan cookie dibungkus terenkripsi AES-256-GCM, bisa langsung diimpor ke versi desktop macOS / Windows.",
                        confirmLabel = "Ekspor terenkripsi",
                        onDismiss = { pendingExportUri = null },
                        onConfirm = { pass ->
                            pendingExportUri = null
                            exportBackupToUri(expUri, pass)
                        },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        webViewPool.destroyAll()
        super.onDestroy()
    }

    private fun persist(next: PersistedAppState) {
        appState = next
        store.save(next)
    }

    private fun showMessage(msg: String) {
        toastMessage = msg
    }

    private fun updateSettings(next: AppSettings) {
        persist(appState.copy(settings = next))
        webViewPool.updateSettings(next)
    }

    private fun selectAccount(account: AccountRecord) {
        if (appState.activeAccountId != account.id) {
            persist(appState.copy(activeAccountId = account.id))
        }
        webViewPool.showAccount(account)
    }

    /** Nama skill/plugin dari koleksi backup desktop yang tersimpan. */
    private fun backupInstalledNames(): List<String> {
        val dc = appState.desktopCollections
        fun names(elements: List<kotlinx.serialization.json.JsonElement>, jenis: String): List<String> =
            elements.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val nama = (obj["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (obj["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (obj["slug"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: return@mapNotNull null
                val ket = (obj["description"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?.trim()?.take(80).orEmpty()
                if (ket.isNotEmpty()) "$jenis: $nama — $ket" else "$jenis: $nama"
            }
        return (names(dc.skills, "Skill") + names(dc.plugins, "Plugin")).distinct()
    }

    private fun mutateAccount(accountId: String, transform: (AccountRecord) -> AccountRecord) {
        val updated = appState.accounts.map { if (it.id == accountId) transform(it) else it }
        persist(appState.copy(accounts = updated))
    }

    private fun saveAccount(
        existing: AccountRecord?,
        alias: String,
        note: String,
        timezone: String?,
        cookieText: String,
    ): Boolean {
        val parsedCookies = if (cookieText.isNotBlank()) {
            try {
                CookieParser.parseCookieInput(cookieText)
            } catch (e: Exception) {
                showMessage(e.message ?: "Format cookie tidak valid")
                return false
            }
        } else {
            emptyList()
        }
        val emailHint = CookieParser.extractEmailHint(parsedCookies)
        val expiryMs = CookieParser.summarizeExpiryMs(parsedCookies)

        val target: AccountRecord
        if (existing == null) {
            val id = UUID.randomUUID().toString()
            val color = AVATAR_PALETTE[appState.accounts.size % AVATAR_PALETTE.size]
            target = AccountRecord(
                id = id,
                alias = alias,
                email = emailHint,
                note = note,
                timezone = timezone,
                avatarColor = color,
                cookieExpiryMs = expiryMs,
            )
            persist(
                appState.copy(
                    accounts = appState.accounts + target,
                    activeAccountId = target.id,
                )
            )
        } else {
            target = existing.copy(
                alias = alias,
                note = note,
                timezone = timezone,
                email = emailHint ?: existing.email,
                cookieExpiryMs = expiryMs ?: existing.cookieExpiryMs,
            )
            mutateAccount(existing.id) { target }
        }

        if (parsedCookies.isNotEmpty()) {
            val count = webViewPool.importCookiesToProfile(target, parsedCookies)
            showMessage("$count cookie ditulis ke “${target.alias}”")
        }
        selectAccount(target)
        return true
    }

    private fun deleteAccount(account: AccountRecord) {
        webViewPool.deleteAccountProfile(account)
        val remaining = appState.accounts.filterNot { it.id == account.id }
        val nextActive = if (appState.activeAccountId == account.id) {
            remaining.firstOrNull()?.id
        } else {
            appState.activeAccountId
        }
        persist(appState.copy(accounts = remaining, activeAccountId = nextActive))
        remaining.firstOrNull { it.id == nextActive }?.let { webViewPool.showAccount(it) }
        showMessage("Akun “${account.alias}” dan wadahnya sudah dihapus")
    }

    /** Migrasi proxy plaintext versi lama ke penyimpanan terenkripsi. */
    private fun migrateLegacyProxySecrets(state: PersistedAppState): PersistedAppState {
        var berubah = false
        val accounts = state.accounts.map { acc ->
            val legacy = acc.proxyUrl
            if (!legacy.isNullOrBlank() && acc.proxyUrlEncrypted.isNullOrBlank()) {
                val enc = ProxyVault.encrypt(legacy)
                if (enc != null) {
                    berubah = true
                    acc.copy(proxyUrl = null, proxyUrlEncrypted = enc)
                } else acc
            } else if (!legacy.isNullOrBlank()) {
                berubah = true
                acc.copy(proxyUrl = null)
            } else acc
        }
        val next = if (berubah) state.copy(accounts = accounts) else state
        if (berubah) store.save(next)
        return next
    }

    /** Simpan proxy per akun terenkripsi; bila akun itu aktif, terapkan + muat ulang. */
    private fun saveProxy(account: AccountRecord, url: String?, nyala: Boolean) {
        val encrypted = url?.let { ProxyVault.encrypt(it) }
        if (url != null && encrypted == null) {
            showMessage("Gagal mengenkripsi proxy di KeyStore HP ini, proxy tidak disimpan.")
            return
        }
        mutateAccount(account.id) {
            it.copy(
                proxyUrl = null,
                proxyUrlEncrypted = encrypted,
                proxyEnabled = nyala && url != null,
                proxyStatus = when {
                    url == null -> "Proxy dihapus."
                    nyala -> "Proxy disimpan, menerapkan…"
                    else -> "Proxy tersimpan, sedang mati."
                },
                proxyStatusAtMs = System.currentTimeMillis(),
            )
        }
        val fresh = appState.accounts.firstOrNull { it.id == account.id } ?: return
        if (appState.activeAccountId == account.id) {
            webViewPool.refreshProxyAndReload(fresh)
        }
    }

    /** Tes satu proxy yang dimasukkan pengguna, dari HP ini. */
    private fun testProxy(
        account: AccountRecord,
        spec: ProxySpec,
        onResult: (String) -> Unit,
    ) {
        lifecycleScope.launch {
            val hasil = withContext(Dispatchers.IO) { ProxyTester.test(spec) }
            mutateAccount(account.id) {
                it.copy(
                    proxyStatus = hasil,
                    proxyStatusAtMs = System.currentTimeMillis(),
                )
            }
            onResult(hasil)
        }
    }

    /**
     * Parse + simpan profil WireGuard untuk akun. Isi .conf lengkap
     * disimpan terenkripsi KeyStore; ringkasan tanpa private key yang
     * ditampilkan. Tunnel dinyalakan dari menu Proxy/VPN.
     */
    private fun saveWireGuardProfile(
        account: AccountRecord,
        confText: String,
        nameHint: String,
    ): String {
        val profil = try {
            WireGuardParser.parse(confText, nameHint)
        } catch (e: IllegalArgumentException) {
            return e.message ?: "Config WireGuard tidak valid."
        }
        val terenkripsi = WireGuardVault.encrypt(confText)
            ?: return "Gagal mengenkripsi config di KeyStore HP ini, profil tidak disimpan."
        mutateAccount(account.id) {
            it.copy(
                wireGuardName = profil.name,
                wireGuardEndpoint = profil.endpoint,
                wireGuardAddress = profil.address.ifBlank { null },
                wireGuardAllowedIps = profil.allowedIps.ifBlank { null },
                wireGuardDns = profil.dns.ifBlank { null },
                wireGuardConfEncrypted = terenkripsi,
            )
        }
        return "Profil WireGuard ${profil.name} tersimpan untuk ${account.alias} " +
            "(endpoint ${profil.endpoint}). Nyalakan lewat switch profil di menu " +
            "Proxy/VPN — tunnel jalan di dalam aplikasi ini."
    }

    private fun importWireGuardFromUri(accountId: String, uri: Uri) {
        val account = appState.accounts.firstOrNull { it.id == accountId } ?: return
        lifecycleScope.launch {
            try {
                val teks = withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use {
                        WebDavSync.readBoundedBytes(it)
                    } ?: throw IllegalStateException("Tidak bisa membaca file yang dipilih")
                    if (bytes.size > 64 * 1024) {
                        throw IllegalStateException("File terlalu besar untuk config WireGuard")
                    }
                    String(bytes, Charsets.UTF_8)
                }
                var nama = ""
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) nama = cursor.getString(idx) ?: ""
                }
                showMessage(saveWireGuardProfile(account, teks, nama))
            } catch (e: Exception) {
                showMessage(e.message ?: "Impor WireGuard gagal")
            }
        }
    }

    /** Buka aplikasi WireGuard resmi bila terpasang, selain itu Play Store. */
    private fun openWireGuardApp() {
        val launch = packageManager.getLaunchIntentForPackage("com.wireguard.android")
        if (launch != null) {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        showMessage("Aplikasi WireGuard resmi belum terpasang, membuka Play Store…")
        try {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=com.wireguard.android"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "https://play.google.com/store/apps/details?id=com.wireguard.android"
                    ),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun buildBackupPayload(): BackupPayload {
        val cookiesMap = LinkedHashMap<String, List<CookieSpec>>()
        for (acc in appState.accounts) {
            val list = webViewPool.exportCookiesFromProfile(acc)
            if (list.isNotEmpty()) cookiesMap[acc.id] = list
        }
        val dc = appState.desktopCollections
        return BackupPayload(
            version = 1,
            exportedAtMs = System.currentTimeMillis(),
            accounts = appState.accounts.map {
                BackupAccountDto(
                    id = it.id,
                    alias = it.alias,
                    email = it.email,
                    note = it.note,
                    tags = it.tags,
                    pinned = it.pinned,
                    timezone = it.timezone,
                    proxyUrl = it.proxySpec()?.toUrl(),
                    createdAtMs = it.createdAtMs,
                    authState = if (it.authState == "ok") "authenticated" else it.authState,
                )
            },
            accountCookies = cookiesMap,
            groupChats = dc.groupChats,
            externalAgents = dc.externalAgents,
            museCodeProviders = dc.museCodeProviders,
            skills = dc.skills,
            plugins = dc.plugins,
            siteAdapterOverrides = dc.siteAdapterOverrides,
        )
    }

    private fun mergeImportedPayload(payload: BackupPayload): String {
        val byId = appState.accounts.associateBy { it.id }.toMutableMap()
        var added = 0
        var updated = 0
        var cookieAccounts = 0

        for (dto in payload.accounts) {
            val normAuth = when (dto.authState) {
                "ok", "authenticated" -> "authenticated"
                "logged_out" -> "logged_out"
                else -> "unknown"
            }
            val existing = byId[dto.id]
            val importedProxyEncrypted = dto.proxyUrl?.let { ProxyVault.encrypt(it) }
            val merged = if (existing == null) {
                added += 1
                AccountRecord(
                    id = dto.id,
                    alias = dto.alias,
                    email = dto.email,
                    note = dto.note,
                    tags = dto.tags,
                    pinned = dto.pinned,
                    timezone = dto.timezone,
                    proxyUrl = null,
                    proxyUrlEncrypted = importedProxyEncrypted,
                    avatarColor = AVATAR_PALETTE[(byId.size) % AVATAR_PALETTE.size],
                    createdAtMs = dto.createdAtMs,
                    authState = normAuth,
                )
            } else {
                updated += 1
                existing.copy(
                    alias = dto.alias,
                    email = dto.email ?: existing.email,
                    note = dto.note.ifBlank { existing.note },
                    tags = dto.tags.ifEmpty { existing.tags },
                    pinned = dto.pinned,
                    timezone = dto.timezone ?: existing.timezone,
                    proxyUrl = null,
                    proxyUrlEncrypted = importedProxyEncrypted ?: existing.proxyUrlEncrypted,
                    authState = if (normAuth != "unknown") normAuth else existing.authState,
                )
            }
            byId[merged.id] = merged

            val cookies = payload.accountCookies[dto.id].orEmpty()
            if (cookies.isNotEmpty()) {
                val n = webViewPool.importCookiesToProfile(merged, cookies)
                if (n > 0) cookieAccounts += 1
            }
        }

        val prevDc = appState.desktopCollections
        val nextDc = DesktopBackupCollections(
            groupChats = payload.groupChats.ifEmpty { prevDc.groupChats },
            externalAgents = payload.externalAgents.ifEmpty { prevDc.externalAgents },
            museCodeProviders = payload.museCodeProviders.ifEmpty { prevDc.museCodeProviders },
            skills = payload.skills.ifEmpty { prevDc.skills },
            plugins = payload.plugins.ifEmpty { prevDc.plugins },
            siteAdapterOverrides = payload.siteAdapterOverrides.ifEmpty { prevDc.siteAdapterOverrides },
        )

        val finalList = byId.values.toList()
        val nextActiveId = appState.activeAccountId?.takeIf { id -> finalList.any { it.id == id } }
            ?: finalList.firstOrNull()?.id
        persist(
            appState.copy(
                accounts = finalList,
                activeAccountId = nextActiveId,
                desktopCollections = nextDc,
            )
        )
        finalList.firstOrNull { it.id == nextActiveId }?.let { webViewPool.showAccount(it) }
        return "Impor selesai: $added akun baru, $updated diperbarui, $cookieAccounts sesi login dipulihkan"
    }

    private fun importBackupFromUri(uri: Uri, passphrase: String) {
        lifecycleScope.launch {
            busyStatus = "Mendekripsi cadangan…"
            try {
                val raw = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { WebDavSync.readBoundedBytes(it) }
                        ?: throw IllegalStateException("Tidak bisa membaca file yang dipilih")
                }
                val payload = withContext(Dispatchers.Default) {
                    BackupCrypto.decryptEnvelopeBytes(raw, passphrase)
                }
                val summary = mergeImportedPayload(payload)
                showMessage(summary)
            } catch (e: Exception) {
                showMessage(e.message ?: "Impor gagal")
            } finally {
                busyStatus = null
            }
        }
    }

    private fun exportBackupToUri(uri: Uri, passphrase: String) {
        lifecycleScope.launch {
            busyStatus = "Mengekspor terenkripsi…"
            try {
                val payload = buildBackupPayload()
                val json = withContext(Dispatchers.Default) {
                    BackupCrypto.encryptToJson(payload, passphrase)
                }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("Tidak bisa menulis file tujuan")
                }
                showMessage("${payload.accounts.size} akun diekspor terenkripsi")
            } catch (e: Exception) {
                showMessage(e.message ?: "Ekspor gagal")
            } finally {
                busyStatus = null
            }
        }
    }

    private fun runTestWebDav(cfg: WebDavConfig) {
        lifecycleScope.launch {
            busyStatus = "Menguji koneksi WebDAV…"
            try {
                showMessage(WebDavSync.testConnection(cfg))
            } catch (e: Exception) {
                showMessage(e.message ?: "Koneksi gagal")
            } finally {
                busyStatus = null
            }
        }
    }

    private fun runPullWebDav(cfg: WebDavConfig, passphrase: String) {
        lifecycleScope.launch {
            busyStatus = "Mengambil dari WebDAV dan mendekripsi…"
            try {
                val bytes = WebDavSync.pullBackupBytes(cfg)
                val payload = withContext(Dispatchers.Default) {
                    BackupCrypto.decryptEnvelopeBytes(bytes, passphrase)
                }
                showMessage(mergeImportedPayload(payload))
            } catch (e: Exception) {
                showMessage(e.message ?: "Pengambilan gagal")
            } finally {
                busyStatus = null
            }
        }
    }

    private fun runPushWebDav(cfg: WebDavConfig, passphrase: String) {
        lifecycleScope.launch {
            busyStatus = "Mengunggah terenkripsi ke WebDAV…"
            try {
                val payload = buildBackupPayload()
                val json = withContext(Dispatchers.Default) {
                    BackupCrypto.encryptToJson(payload, passphrase)
                }
                showMessage(WebDavSync.pushBackup(cfg, json))
            } catch (e: Exception) {
                showMessage(e.message ?: "Unggahan gagal")
            } finally {
                busyStatus = null
            }
        }
    }

    private fun runCheckUpdate(manual: Boolean = true) {
        lifecycleScope.launch {
            if (manual) busyStatus = "Memeriksa versi terbaru di GitHub…"
            try {
                val info = WebDavSync.fetchLatestRelease(BuildConfig.VERSION_NAME, packageName)
                updateInfo = info
                if (info.hasUpdate) notifyUpdate(info)
                else if (manual) showMessage("Sudah versi terbaru (${info.tagName})")
            } catch (e: Exception) {
                if (manual) showMessage(e.message ?: "Pemeriksaan pembaruan gagal")
            } finally {
                if (manual) busyStatus = null
            }
        }
    }

    private fun notifyUpdate(info: ReleaseUpdateInfo) {
        try {
            val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
            val channel = android.app.NotificationChannel(
                "update",
                "Pembaruan aplikasi",
                android.app.NotificationManager.IMPORTANCE_DEFAULT,
            )
            nm.createNotificationChannel(channel)
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = android.app.PendingIntent.getActivity(
                this, 1901, intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val label = applicationInfo.loadLabel(packageManager).toString()
            val notif = android.app.Notification.Builder(this, "update")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("$label: versi baru ${info.tagName}")
                .setContentText("Buka Pengaturan untuk unduh & install pembaruan.")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(1901, notif)
        } catch (_: Exception) {
        }
    }

    /** Unduh APK clone ini dari rilis repo kita, lalu buka installer-nya. */
    private fun downloadAndInstall(url: String) {
        try {
            val dm = getSystemService(android.app.DownloadManager::class.java) ?: return
            val tujuan = java.io.File(
                getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
                "muse-switcher-indo-update.apk",
            )
            if (tujuan.exists()) tujuan.delete()
            val req = android.app.DownloadManager.Request(Uri.parse(url))
                .setTitle("Pembaruan Muse Switcher")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationUri(Uri.fromFile(tujuan))
                .setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
            val downloadId = dm.enqueue(req)
            showMessage("Mengunduh pembaruan…")
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: Intent) {
                    val id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                    if (id != downloadId) return
                    try {
                        unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    if (!tujuan.exists() || tujuan.length() == 0L) {
                        showMessage("Unduhan pembaruan gagal")
                        return
                    }
                    val apkUri = androidx.core.content.FileProvider.getUriForFile(
                        this@MainActivity,
                        "$packageName.fileprovider",
                        tujuan,
                    )
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(install)
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(
                    receiver,
                    android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    android.content.Context.RECEIVER_EXPORTED,
                )
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(
                    receiver,
                    android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                )
            }
        } catch (e: Exception) {
            showMessage("Unduhan pembaruan gagal: ${e.message}")
        }
    }

    private fun openExternalTrustedUrl(url: String) {
        if (url.endsWith(".apk", ignoreCase = true) && WebDavSync.isTrustedUrl(url)) {
            downloadAndInstall(url)
            return
        }
        if (!WebDavSync.isTrustedUrl(url)) {
            showMessage("Tautan pembaruan tidak tepercaya diblokir")
            return
        }
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
