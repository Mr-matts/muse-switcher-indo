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
import org.museswitcher.android.data.GroupMessage
import org.museswitcher.android.data.GroupRecord
import org.museswitcher.android.data.PersistedAppState
import org.museswitcher.android.data.ProxySpec
import org.museswitcher.android.data.ProxyTester
import org.museswitcher.android.data.ReleaseUpdateInfo
import org.museswitcher.android.data.WireGuardParser
import org.museswitcher.android.data.WarpManager
import org.museswitcher.android.data.WireGuardVault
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

    private var showAccountEditor by mutableStateOf(false)
    private var editingAccount by mutableStateOf<AccountRecord?>(null)
    private var pendingDeleteAccount by mutableStateOf<AccountRecord?>(null)
    private var showSettings by mutableStateOf(false)
    private var pendingImportUri by mutableStateOf<Uri?>(null)
    private var pendingExportUri by mutableStateOf<Uri?>(null)

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var groupSending by mutableStateOf(false)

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

    private var pendingWarpOn = false
    private val warpPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (pendingWarpOn) {
            pendingWarpOn = false
            if (res.resultCode == RESULT_OK) {
                nyalakanWarp()
            } else {
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = false,
                        warpStatus = "gagal: izin VPN Android tidak diberikan",
                    )
                )
                showMessage("Izin VPN tidak diberikan, WARP tetap mati")
            }
        }
    }

    private fun toggleWarp(nyala: Boolean) {
        if (!nyala) {
            WarpManager.matikan(this)
            updateSettings(
                appState.settings.copy(warpEnabled = false, warpStatus = "WARP mati")
            )
            showMessage("WARP mati")
            return
        }
        val intentIzin = WarpManager.prepareIntent(this)
        if (intentIzin != null) {
            pendingWarpOn = true
            updateSettings(
                appState.settings.copy(warpStatus = "menunggu izin VPN Android…")
            )
            warpPermissionLauncher.launch(intentIzin)
        } else {
            nyalakanWarp()
        }
    }

    private fun nyalakanWarp() {
        updateSettings(appState.settings.copy(warpStatus = "menyalakan WARP…"))
        lifecycleScope.launch {
            try {
                val (terenkripsi, pesan) = withContext(Dispatchers.IO) {
                    WarpManager.nyalakan(this@MainActivity, appState.settings.warpConfEncrypted)
                }
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = true,
                        warpStatus = pesan,
                        warpConfEncrypted = terenkripsi,
                    )
                )
                showMessage(pesan)
            } catch (e: Exception) {
                updateSettings(
                    appState.settings.copy(
                        warpEnabled = false,
                        warpStatus = "gagal: ${e.message}",
                    )
                )
                showMessage("WARP gagal: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        store = AccountStore(applicationContext)
        appState = store.load()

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
                mutateAccount(accId) { it.copy(quota = quota) }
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
                                        } ?: "Bonus belum kebaca dari data subscription akun ini.") +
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
                        warpEnabled = appState.settings.warpEnabled && WarpManager.isUp(),
                        warpStatus = appState.settings.warpStatus,
                        onToggleWarp = { nyala -> toggleWarp(nyala) },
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
                        groups = appState.groups,
                        groupSending = groupSending,
                        onCreateGroup = { nama, anggota ->
                            val grup = GroupRecord(
                                id = UUID.randomUUID().toString(),
                                name = nama,
                                memberIds = anggota,
                            )
                            persist(appState.copy(groups = appState.groups + grup))
                            showMessage("Grup $nama dibuat")
                        },
                        onDeleteGroup = { grup ->
                            persist(appState.copy(groups = appState.groups.filter { it.id != grup.id }))
                            showMessage("Grup ${grup.name} dihapus")
                        },
                        onSendGroupMessage = { grup, pesan, target, mode, ronde ->
                            sendGroupMessage(grup, pesan, target, mode, ronde)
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

    private fun appendGroupMessage(groupId: String, from: String, text: String) {
        val updated = appState.groups.map { g ->
            if (g.id == groupId) {
                g.copy(messages = (g.messages + GroupMessage(from, text)).takeLast(200))
            } else {
                g
            }
        }
        persist(appState.copy(groups = updated))
    }

    /**
     * Grup ala Diehao asli (dirapikan 2026-12-20): mode Paralel, Review,
     * A2A Relay, Commander 1-3 ronde; target Auto/@mention/Pilih sudah
     * diresolusi UI jadi daftar agent. Android: diteruskan satu-satu
     * lewat WebView tiap agent (bukan bersamaan beneran), balasan dipanen
     * masuk ruang chat grup berlabel nama agent. Selesai: kembali ke
     * akun semula.
     */
    private fun sendGroupMessage(
        grup: GroupRecord,
        pesan: String,
        targetIds: List<String>,
        mode: String,
        ronde: Int,
    ) {
        if (groupSending) return
        val anggota = appState.accounts.filter { it.id in grup.memberIds }
        val target = anggota.filter { it.id in targetIds }
            .ifEmpty { anggota }
        if (target.isEmpty()) {
            showMessage("Grup ${grup.name} tidak punya anggota yang masih ada")
            return
        }
        groupSending = true
        val labelMode = when (mode) {
            "review" -> "Review"
            "a2a_relay" -> "A2A Relay"
            "commander" -> "Commander"
            else -> "Paralel"
        }
        appendGroupMessage(grup.id, "Saya", pesan)
        appendGroupMessage(
            grup.id, "Sistem",
            "Mode $labelMode ke ${target.joinToString(", ") { it.alias }}. " +
                "Diteruskan satu-satu, balasan masuk di sini.",
        )
        val akunSemula = appState.accounts.firstOrNull { it.id == appState.activeAccountId }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())

        fun selesai() {
            groupSending = false
            if (akunSemula != null) selectAccount(akunSemula)
            showMessage("Grup ${grup.name} ($labelMode) selesai")
        }

        // Kirim satu prompt ke satu agent, panen balasan, callback teksnya.
        fun kirimKe(akun: AccountRecord, prompt: String, lanjut: (String) -> Unit) {
            selectAccount(akun)
            webViewPool.sendChatText(akun.id, prompt) { hasil ->
                when (hasil) {
                    "terkirim" -> webViewPool.harvestReply(akun.id, prompt) { balasan ->
                        appendGroupMessage(grup.id, akun.alias, balasan)
                        handler.postDelayed({ lanjut(balasan) }, 1500)
                    }
                    "terisi" -> {
                        val teks = "Pesan terisi di kolom chat tapi belum terkirim. " +
                            "Buka akun ini untuk mengirim sendiri."
                        appendGroupMessage(grup.id, akun.alias, teks)
                        lanjut("")
                    }
                    else -> {
                        val teks = "Kolom chat tidak ketemu. Akun mungkin belum login " +
                            "atau halaman berubah."
                        appendGroupMessage(grup.id, akun.alias, teks)
                        lanjut("")
                    }
                }
            }
        }

        // Jalankan daftar langkah (agent, prompt) berurutan, kumpulkan balasan.
        fun jalankan(
            langkah: List<Pair<AccountRecord, String>>,
            indeks: Int,
            hasil: MutableMap<String, String>,
            tuntas: (Map<String, String>) -> Unit,
        ) {
            if (indeks >= langkah.size) {
                tuntas(hasil)
                return
            }
            val (akun, prompt) = langkah[indeks]
            kirimKe(akun, prompt) { balasan ->
                if (balasan.isNotBlank()) hasil[akun.id] = balasan
                jalankan(langkah, indeks + 1, hasil, tuntas)
            }
        }

        fun ringkasJawaban(hasil: Map<String, String>, kecualiId: String? = null): String =
            target.filter { it.id != kecualiId && !hasil[it.id].isNullOrBlank() }
                .joinToString("\n\n") { "[${it.alias}]\n${hasil[it.id]}" }

        when (mode) {
            "review" -> {
                jalankan(target.map { it to pesan }, 0, mutableMapOf()) { tahap1 ->
                    if (target.size < 2 || tahap1.isEmpty()) {
                        selesai()
                    } else {
                        appendGroupMessage(
                            grup.id, "Sistem",
                            "Tahap review: tiap agent meninjau jawaban agent lain.",
                        )
                        val langkahReview = target.map { akun ->
                            akun to ("Di grup chat, pertanyaan awalnya: \"$pesan\"\n\n" +
                                "Jawaban agent lain:\n${ringkasJawaban(tahap1, akun.id)}\n\n" +
                                "Tinjau jawaban-jawaban itu: mana yang benar/kuat, mana yang " +
                                "lemah atau keliru, lalu beri kesimpulan terbaikmu. Singkat dan jelas.")
                        }
                        jalankan(langkahReview, 0, mutableMapOf()) { selesai() }
                    }
                }
            }
            "a2a_relay" -> {
                fun estafet(indeks: Int, jawabanSebelumnya: String, dariAlias: String) {
                    if (indeks >= target.size) {
                        selesai()
                        return
                    }
                    val akun = target[indeks]
                    val prompt = if (indeks == 0) {
                        pesan
                    } else {
                        "Di grup chat, pertanyaan awalnya: \"$pesan\"\n\n" +
                            "Agent sebelumnya ($dariAlias) menjawab:\n$jawabanSebelumnya\n\n" +
                            "Lanjutkan estafet ini: verifikasi, lengkapi yang kurang, " +
                            "koreksi kalau ada yang keliru. Singkat dan jelas."
                    }
                    kirimKe(akun, prompt) { balasan ->
                        estafet(
                            indeks + 1,
                            balasan.ifBlank { jawabanSebelumnya },
                            akun.alias,
                        )
                    }
                }
                estafet(0, "", "")
            }
            "commander" -> {
                val commander = target.first()
                val pekerja = target.drop(1)
                if (pekerja.isEmpty()) {
                    jalankan(listOf(commander to pesan), 0, mutableMapOf()) { selesai() }
                } else {
                    val totalRonde = ronde.coerceIn(1, 3)
                    fun satuRonde(nomor: Int, kesimpulanSebelumnya: String) {
                        appendGroupMessage(
                            grup.id, "Sistem",
                            "Commander ${commander.alias} membagi tugas" +
                                if (totalRonde > 1) " (ronde $nomor/$totalRonde)." else ".",
                        )
                        val promptBagi = "Kamu Commander di grup chat. Tugas dari pengguna: " +
                            "\"$pesan\"" +
                            if (kesimpulanSebelumnya.isNotBlank()) {
                                "\n\nKesimpulan ronde sebelumnya:\n$kesimpulanSebelumnya\n" +
                                    "Perdalam/perbaiki dari situ."
                            } else {
                                ""
                            } +
                            "\n\nAnggota tim: ${pekerja.joinToString(", ") { it.alias }}. " +
                            "Bagi tugas ini jadi sub-tugas jelas per anggota. " +
                            "Tulis pembagiannya singkat."
                        kirimKe(commander, promptBagi) { pembagian ->
                            val langkahKerja = pekerja.map { akun ->
                                akun to ("Di grup chat, tugas awal: \"$pesan\"\n\n" +
                                    "Pembagian tugas dari Commander ${commander.alias}:\n" +
                                    "$pembagian\n\nKerjakan bagianmu (${akun.alias}) " +
                                    "sebaik mungkin. Singkat dan jelas.")
                            }
                            jalankan(langkahKerja, 0, mutableMapOf()) { hasilKerja ->
                                appendGroupMessage(
                                    grup.id, "Sistem",
                                    "Commander ${commander.alias} menyimpulkan.",
                                )
                                val promptSimpul = "Kamu Commander di grup chat. Tugas awal: " +
                                    "\"$pesan\"\n\nHasil kerja anggota:\n" +
                                    "${ringkasJawaban(hasilKerja)}\n\n" +
                                    "Susun kesimpulan akhir terbaik dari hasil itu. " +
                                    "Singkat dan jelas."
                                kirimKe(commander, promptSimpul) { kesimpulan ->
                                    if (nomor < totalRonde) {
                                        satuRonde(nomor + 1, kesimpulan)
                                    } else {
                                        selesai()
                                    }
                                }
                            }
                        }
                    }
                    satuRonde(1, "")
                }
            }
            else -> {
                // Paralel: semua target jawab pertanyaan yang sama,
                // tanpa melihat jawaban agent lain.
                jalankan(target.map { it to pesan }, 0, mutableMapOf()) { selesai() }
            }
        }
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

    /** Simpan proxy per akun; bila akun itu aktif, terapkan + muat ulang. */
    private fun saveProxy(account: AccountRecord, url: String?, nyala: Boolean) {
        mutateAccount(account.id) {
            it.copy(
                proxyUrl = url,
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
     * ditampilkan. VPN sistem tidak diaktifkan dari sini.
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
            "(endpoint ${profil.endpoint}). VPN sistem belum aktif dari aplikasi ini; " +
            "aktifkan tunnel-nya di aplikasi WireGuard resmi."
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
                    proxyUrl = it.proxyUrl,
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
                    proxyUrl = dto.proxyUrl,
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
                    proxyUrl = dto.proxyUrl ?: existing.proxyUrl,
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
