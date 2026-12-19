package org.museswitcher.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.museswitcher.android.BuildConfig
import org.museswitcher.android.data.AppSettings
import org.museswitcher.android.data.ReleaseUpdateInfo
import org.museswitcher.android.data.WebDavConfig
import org.museswitcher.android.ui.theme.AtelierOnline
import org.museswitcher.android.ui.theme.AtelierWarn

@Composable
fun SettingsScreen(
    snackbarHostState: SnackbarHostState,
    settings: AppSettings,
    multiProfileSupported: Boolean,
    systemWebViewVersion: String,
    busyText: String?,
    updateInfo: ReleaseUpdateInfo?,
    onBack: () -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onTestWebDav: (WebDavConfig) -> Unit,
    onPullWebDav: (WebDavConfig, String) -> Unit,
    onPushWebDav: (WebDavConfig, String) -> Unit,
    onPickImportBackup: () -> Unit,
    onPickExportBackup: () -> Unit,
    profilStatusText: String = "",
    onAmbilProfil: () -> Unit = {},
    usageStatusText: String = "",
    onAmbilUsage: () -> Unit = {},
    onCheckUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    var davUrl by remember(settings.webDav.url) { mutableStateOf(settings.webDav.url) }
    var davUser by remember(settings.webDav.username) { mutableStateOf(settings.webDav.username) }
    var davPass by remember(settings.webDav.password) { mutableStateOf(settings.webDav.password) }
    var davFile by remember(settings.webDav.filename) { mutableStateOf(settings.webDav.filename) }
    var syncPassphrase by remember { mutableStateOf("") }
    var labelClone by remember(settings.cloneLabel) {
        mutableStateOf(settings.cloneLabel ?: BuildConfig.CLONE_LABEL)
    }

    fun currentDav() = WebDavConfig(
        url = davUrl.trim(),
        username = davUser.trim(),
        password = davPass,
        filename = davFile.trim().ifEmpty { "muse-switcher-sync.musebackup" },
    )

    BackHandler {
        onUpdateSettings(settings.copy(webDav = currentDav()))
        onBack()
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            onUpdateSettings(settings.copy(webDav = currentDav()))
                            onBack()
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                        }
                        Text(
                            text = "Pengaturan & sinkronisasi antarperangkat",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (busyText != null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
                    } else {
                        HorizontalDivider(thickness = 0.5.dp)
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (busyText != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = busyText,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            // 1. Auto-approve Card
            SettingsSectionCard(
                icon = Icons.Default.Shield,
                title = "Persetujuan otomatis izin alat",
                subtitle = "Mengurangi ketuk “Izinkan” manual, tetap melindungi batas akun seperti keluar dan pembayaran",
            ) {
                SettingsToggleRow(
                    title = "Setujui otomatis kartu izin alat Muse",
                    subtitle = "Loloskan otomatis saat kartu permintaan izin terdeteksi",
                    checked = settings.autoApproveEnabled,
                    onCheckedChange = { onUpdateSettings(settings.copy(autoApproveEnabled = it)) },
                )
                Text(
                    text = if (settings.autoApproveEnabled) {
                        "Status: auto-approve NYALA untuk akun yang dibuka. " +
                            "Kartu izin alat di halaman Muse diklik otomatis; " +
                            "izin akun/pembayaran tidak pernah diloloskan."
                    } else {
                        "Status: auto-approve MATI. Nyalakan toggle di atas " +
                            "biar kartu izin alat diklik otomatis."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (settings.autoApproveEnabled) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), thickness = 0.5.dp)
                    SettingsToggleRow(
                        title = "Utamakan klik “Selalu izinkan”",
                        subtitle = "Kalau mati, utamakan klik “Izinkan sekali”",
                        checked = settings.autoApprovePreferAlways,
                        onCheckedChange = { onUpdateSettings(settings.copy(autoApprovePreferAlways = it)) },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), thickness = 0.5.dp)
                    SettingsToggleRow(
                        title = "Loloskan semua izin alat dan jaringan",
                        subtitle = "Mencakup izin jaringan seperti “Izinkan Muse membuka koneksi langsung”",
                        checked = settings.autoApproveAllTools,
                        onCheckedChange = { onUpdateSettings(settings.copy(autoApproveAllTools = it)) },
                    )
                }
            }

            // 2. Local .musebackup & WebDAV Sync Card
            SettingsSectionCard(
                icon = Icons.Default.Sync,
                title = "Sinkronisasi terenkripsi antarperangkat (Mac / Win)",
                subtitle = "Enkripsi ujung-ke-ujung AES-256-GCM, pindahkan semua akun dan sesi login desktop dalam 5 detik",
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ActionTileButton(
                        icon = Icons.Default.Download,
                        title = "Impor .musebackup",
                        subtitle = "Pulihkan akun dari file",
                        primary = true,
                        onClick = onPickImportBackup,
                        modifier = Modifier.weight(1f),
                    )
                    ActionTileButton(
                        icon = Icons.Default.Upload,
                        title = "Ekspor .musebackup",
                        subtitle = "Cadangkan ke file di HP ini",
                        primary = false,
                        onClick = onPickExportBackup,
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), thickness = 0.5.dp)

                Text(
                    text = "Sinkronisasi cloud WebDAV (Jianguoyun / Nextcloud / NAS)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = davUrl,
                    onValueChange = { davUrl = it },
                    label = { Text("Alamat server") },
                    placeholder = { Text("https://dav.jianguoyun.com/dav/muse/") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = davUser,
                        onValueChange = { davUser = it },
                        label = { Text("Nama pengguna") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = davPass,
                        onValueChange = { davPass = it },
                        label = { Text("Kata sandi aplikasi") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = syncPassphrase,
                    onValueChange = { syncPassphrase = it },
                    label = { Text("Kata sandi enkripsi sinkronisasi (min. 4 karakter, sama dengan di komputer)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = busyText == null && davUrl.isNotBlank(),
                        onClick = {
                            val d = currentDav()
                            onUpdateSettings(settings.copy(webDav = d))
                            onTestWebDav(d)
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("Tes koneksi") }
                    Button(
                        enabled = busyText == null && syncPassphrase.trim().length >= 4 && davUrl.isNotBlank(),
                        onClick = {
                            val d = currentDav()
                            onUpdateSettings(settings.copy(webDav = d))
                            onPullWebDav(d, syncPassphrase.trim())
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Ambil sinkronisasi")
                    }
                    OutlinedButton(
                        enabled = busyText == null && syncPassphrase.trim().length >= 4 && davUrl.isNotBlank(),
                        onClick = {
                            val d = currentDav()
                            onUpdateSettings(settings.copy(webDav = d))
                            onPushWebDav(d, syncPassphrase.trim())
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Unggah terenkripsi")
                    }
                }
            }

            // 3. Appearance & WebView Engine Card
            SettingsSectionCard(
                icon = Icons.Default.Palette,
                title = "Tampilan & mesin browser",
                subtitle = "Atur tema, jumlah jendela siaga, dan mode halaman",
            ) {
                Text("Label pembeda clone ini", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Tampil di heading sidebar: Muse Switcher · label. Contoh: Affiliate, YouTube.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = labelClone,
                        onValueChange = { labelClone = it.take(24) },
                        singleLine = true,
                        placeholder = { Text("Affiliate") },
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        onUpdateSettings(settings.copy(cloneLabel = labelClone.trim()))
                    }) { Text("Simpan") }
                }

                Spacer(Modifier.height(16.dp))
                Text("Mode tema", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                PillSelectorRow(
                    options = listOf("system" to "Ikuti sistem", "light" to "Terang putih kertas", "dark" to "Gelap ramah mata"),
                    selectedKey = settings.darkMode,
                    onSelect = { onUpdateSettings(settings.copy(darkMode = it)) },
                )

                Spacer(Modifier.height(12.dp))
                Text("Jumlah jendela siaga pindah instan", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                PillSelectorRow(
                    options = listOf("2" to "2 (hemat memori)", "4" to "4 (seimbang)", "6" to "6 (tercepat)"),
                    selectedKey = settings.maxWarmWebViews.toString(),
                    onSelect = { onUpdateSettings(settings.copy(maxWarmWebViews = it.toIntOrNull() ?: 4)) },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), thickness = 0.5.dp)

                SettingsToggleRow(
                    title = "Mode UA web desktop",
                    subtitle = "Cocok untuk tablet atau HP layar besar melihat tampilan desktop lengkap",
                    checked = settings.desktopUserAgent,
                    onCheckedChange = { onUpdateSettings(settings.copy(desktopUserAgent = it)) },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Versi mesin WebView sistem", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (multiProfileSupported) {
                                "v$systemWebViewVersion · isolasi multi-profil native aktif"
                            } else {
                                "v$systemWebViewVersion · disarankan memperbarui Android System WebView 119+"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (multiProfileSupported) AtelierOnline else AtelierWarn,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (multiProfileSupported) AtelierOnline else AtelierWarn)
                    )
                }
            }

            SettingsSectionCard(
                icon = Icons.Default.Info,
                title = "Foto profil akun aktif",
                subtitle = "Foto avatar sidebar diambil dari halaman Muse akun yang sedang dibuka",
            ) {
                Text(
                    text = profilStatusText.ifBlank { "Status profil belum ada." },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onAmbilProfil,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ambil ulang profil") }
            }

            SettingsSectionCard(
                icon = Icons.Default.Info,
                title = "Usage mingguan akun aktif",
                subtitle = "Sisa kuota mingguan diambil dari halaman Muse akun yang sedang dibuka",
            ) {
                Text(
                    text = usageStatusText.ifBlank { "Status usage belum ada." },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onAmbilUsage,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ambil ulang usage") }
            }

            // 4. About & Update Card
            SettingsSectionCard(
                icon = Icons.Default.Info,
                title = "Tentang Muse Switcher Android",
                subtitle = "Versi saat ini v${BuildConfig.VERSION_NAME} · open source, tanpa iklan",
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        enabled = busyText == null,
                        onClick = onCheckUpdate,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Periksa pembaruan GitHub") }
                    OutlinedButton(
                        onClick = { onOpenUrl("https://github.com/codevibe30-hub/muse-switcher-indo") },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Repositori GitHub") }
                }
                if (updateInfo != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = if (updateInfo.hasUpdate) "Versi baru ditemukan ${updateInfo.tagName}" else "Sudah versi terbaru (${updateInfo.tagName})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (updateInfo.releaseNotes.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(updateInfo.releaseNotes, style = MaterialTheme.typography.bodySmall)
                            }
                            if (updateInfo.hasUpdate) {
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { onOpenUrl(updateInfo.apkDownloadUrl ?: updateInfo.htmlUrl) },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(if (updateInfo.apkDownloadUrl != null) "Unduh & install versi baru" else "Ke halaman Release")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsSectionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ActionTileButton(
    icon: ImageVector,
    title: String,
    subtitle: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val borderColor = if (primary) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outline
    val fg = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = fg)
        Text(
            subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PillSelectorRow(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { (key, label) ->
            val selected = key == selectedKey
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .then(
                        if (selected) Modifier.border(
                            0.5.dp,
                            MaterialTheme.colorScheme.outline,
                            RoundedCornerShape(9.dp),
                        ) else Modifier
                    )
                    .clickable { onSelect(key) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
