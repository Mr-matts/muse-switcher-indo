package org.museswitcher.android.ui

import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.museswitcher.android.R
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.ui.theme.AtelierDanger
import org.museswitcher.android.ui.theme.AtelierOnline
import org.museswitcher.android.ui.theme.AtelierPrimaryLight
import org.museswitcher.android.ui.theme.AtelierWarn

@Composable
fun MainScreen(
    drawerState: DrawerState,
    snackbarHostState: SnackbarHostState,
    accounts: List<AccountRecord>,
    activeAccountId: String?,
    pageProgress: Int,
    multiProfileSupported: Boolean,
    systemWebViewVersion: String,
    webViewContainer: FrameLayout,
    onOpenDrawer: () -> Unit,
    onSelectAccount: (AccountRecord) -> Unit,
    onAddAccount: () -> Unit,
    onEditAccount: (AccountRecord) -> Unit,
    onTogglePin: (AccountRecord) -> Unit,
    onDeleteAccount: (AccountRecord) -> Unit,
    onReload: () -> Unit,
    onOpenSettings: () -> Unit,
    darkMode: String = "dark",
    onToggleTheme: (Boolean) -> Unit = {},
    cloneLabel: String = "",
    onQuickImportBackup: () -> Unit,
    installedFromBackup: List<String> = emptyList(),
    onSendRepoCommand: (List<AccountRecord>, String) -> Unit = { _, _ -> },
    onSaveProxy: (AccountRecord, String?, Boolean) -> Unit = { _, _, _ -> },
    onTestProxy: (AccountRecord, org.museswitcher.android.data.ProxySpec, (String) -> Unit) -> Unit =
        { _, _, cb -> cb("Tes proxy tidak tersedia.") },
    onImportWireGuardText: (AccountRecord, String) -> String =
        { _, _ -> "Impor WireGuard tidak tersedia." },
    onPickWireGuardFile: (AccountRecord) -> Unit = {},
    onDeleteWireGuard: (AccountRecord) -> Unit = {},
    onOpenWireGuardApp: () -> Unit = {},
    warpEnabled: Boolean = false,
    warpStatus: String? = null,
    onToggleWarp: (Boolean) -> Unit = {},
    vpnState: org.museswitcher.android.data.VpnRouteState =
        org.museswitcher.android.data.VpnRouteState(),
    vpnStatus: String? = null,
    onToggleProfileVpn: (AccountRecord, Boolean) -> Unit = { _, _ -> },
) {
    val sortedAccounts = accounts.sortedWith(
        compareByDescending<AccountRecord> { it.pinned }.thenBy { it.createdAtMs }
    )
    val activeAccount = sortedAccounts.firstOrNull { it.id == activeAccountId }
    var showRepoMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showProxyVpnMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.background,
                modifier = Modifier.width(304.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.surfaceContainerHigh,
                                    MaterialTheme.colorScheme.background,
                                    MaterialTheme.colorScheme.surfaceContainerLow,
                                )
                            )
                        )
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .shadow(6.dp, RoundedCornerShape(12.dp))
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.primaryContainer,
                                                MaterialTheme.colorScheme.surface,
                                            )
                                        )
                                    )
                                    .border(
                                        1.dp,
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                                        RoundedCornerShape(12.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                                    contentDescription = "Logo Muse Switcher",
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer(scaleX = 1.55f, scaleY = 1.55f),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (cloneLabel.isNotBlank())
                                        "Muse Switcher · $cloneLabel" else "Muse Switcher",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${accounts.size} akun wadah terpisah",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Button(
                            onClick = onAddAccount,
                            modifier = Modifier.weight(1f).shadow(4.dp, RoundedCornerShape(12.dp)),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Tambah akun")
                        }
                        OutlinedButton(onClick = onQuickImportBackup) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Impor")
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))

                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(sortedAccounts, key = { it.id }) { acc ->
                            DrawerAccountCard(
                                account = acc,
                                isActive = acc.id == activeAccountId,
                                onSelect = { onSelectAccount(acc) },
                                onEdit = { onEditAccount(acc) },
                                onTogglePin = { onTogglePin(acc) },
                                onDelete = { onDeleteAccount(acc) },
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    val gelapAktif = when (darkMode) {
                        "dark" -> true
                        "light" -> false
                        else -> isSystemInDarkTheme()
                    }
                    // Segmented switch tema (indo.8): kiri Dark, kanan
                    // Light, yang aktif terisi aksen — bukan toggle.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(3.dp, RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                                RoundedCornerShape(12.dp),
                            )
                            .padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(true to "Dark", false to "Light").forEach { (gelap, label) ->
                            val aktif = gelapAktif == gelap
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(
                                        if (aktif) MaterialTheme.colorScheme.primary
                                        else Color.Transparent
                                    )
                                    .clickable { onToggleTheme(gelap) }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (gelap) Icons.Default.DarkMode else Icons.Default.LightMode,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (aktif) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (aktif) FontWeight.Bold else FontWeight.Medium,
                                    color = if (aktif) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { showProxyVpnMenu.value = true },
                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                        ),
                    ) {
                        Text("Proxy/VPN")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                        ),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pengaturan")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { showRepoMenu.value = true },
                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                        ),
                    ) {
                        Text("Repo")
                    }
                    if (showProxyVpnMenu.value) {
                        ProxyVpnMenuDialog(
                            accounts = sortedAccounts,
                            activeAccountId = activeAccountId,
                            onDismiss = { showProxyVpnMenu.value = false },
                            onSaveProxy = onSaveProxy,
                            onTestProxy = onTestProxy,
                            onImportWireGuardText = onImportWireGuardText,
                            onPickWireGuardFile = onPickWireGuardFile,
                            onDeleteWireGuard = onDeleteWireGuard,
                            onOpenWireGuardApp = onOpenWireGuardApp,
                            warpEnabled = warpEnabled,
                            warpStatus = warpStatus,
                            onToggleWarp = onToggleWarp,
                            vpnState = vpnState,
                            vpnStatus = vpnStatus,
                            onToggleProfileVpn = onToggleProfileVpn,
                        )
                    }
                    if (showRepoMenu.value) {
                        RepoMenuDialog(
                            accounts = sortedAccounts,
                            activeAccountId = activeAccountId,
                            installedFromBackup = installedFromBackup,
                            onDismiss = { showRepoMenu.value = false },
                            onSend = { daftarAgent, perintah ->
                                showRepoMenu.value = false
                                onSendRepoCommand(daftarAgent, perintah)
                            },
                        )
                    }
                }
            }
        },
    ) {
        Scaffold(
            modifier = Modifier.imePadding(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    tonalElevation = 3.dp,
                    shadowElevation = 6.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceContainerHigh,
                                        MaterialTheme.colorScheme.background,
                                    )
                                )
                            )
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onOpenDrawer,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Icons.Default.Menu, contentDescription = "Daftar akun")
                            }

                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                                    .clickable { onOpenDrawer() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = R.mipmap.ic_launcher_foreground),
                                    contentDescription = "Muse Switcher",
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer(scaleX = 1.55f, scaleY = 1.55f),
                                )
                            }
                            Spacer(Modifier.width(7.dp))

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onOpenDrawer() },
                            ) {
                                Text(
                                    text = "Muse Switcher",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (activeAccount != null) {
                                    val sub = buildAccountSubtitle(activeAccount)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .widthIn(max = if (sub.isNotEmpty()) 120.dp else 200.dp)
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer)
                                                .padding(horizontal = 6.dp, vertical = 1.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(5.5.dp)
                                                    .clip(CircleShape)
                                                    .background(statusDotColor(activeAccount))
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = activeAccount.alias,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (sub.isNotEmpty()) {
                                            Text(
                                                text = sub,
                                                modifier = Modifier.weight(1f, fill = false),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }

                            IconButton(onClick = onReload, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Refresh, contentDescription = "Muat ulang", modifier = Modifier.size(20.dp))
                            }
                        }

                        if (pageProgress in 1..99) {
                            LinearProgressIndicator(
                                progress = { pageProgress / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp),
                            )
                        } else {
                            HorizontalDivider(thickness = 0.5.dp)
                        }

                        if (!multiProfileSupported) {
                            Surface(
                                color = AtelierWarn.copy(alpha = 0.14f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "Versi WebView sistem lama ($systemWebViewVersion), mode isolasi snapshot cookie diaktifkan. Disarankan memperbarui “Android System WebView” ke 119+ agar tampilan web lengkap dan pindah wadah instan native.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AtelierWarn,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            },
            bottomBar = {
                if (sortedAccounts.size >= 2) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        tonalElevation = 2.dp,
                    ) {
                        Column(modifier = Modifier.navigationBarsPadding()) {
                            HorizontalDivider(thickness = 0.5.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                sortedAccounts.forEach { acc ->
                                    val selected = acc.id == activeAccountId
                                    val bg = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    }
                                    val borderCol = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    }
                                    Row(
                                        modifier = Modifier
                                            .shadow(3.dp, RoundedCornerShape(99.dp))
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(bg)
                                            .border(1.dp, borderCol, RoundedCornerShape(99.dp))
                                            .clickable { onSelectAccount(acc) }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(statusDotColor(acc))
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = acc.alias,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                        )
                                        acc.quota?.remainingPercent?.let { rem ->
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = "$rem%",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (rem <= 15) AtelierDanger else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (activeAccount == null) {
                    EmptyAccountsView(
                        onAddAccount = onAddAccount,
                        onImportBackup = onQuickImportBackup,
                    )
                } else {
                    AndroidView(
                        factory = {
                            (webViewContainer.parent as? android.view.ViewGroup)?.removeView(webViewContainer)
                            webViewContainer
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerAccountCard(
    account: AccountRecord,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    val border = if (isActive) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)
    val gradasi = if (isActive) {
        Brush.linearGradient(
            listOf(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        )
    } else {
        Brush.linearGradient(
            listOf(
                MaterialTheme.colorScheme.surfaceContainerHigh,
                MaterialTheme.colorScheme.surface,
            )
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(if (isActive) 7.dp else 4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(gradasi)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable { onSelect() }
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccountAvatar(
                alias = account.alias,
                avatarUrl = account.avatarUrl,
                colorHex = account.avatarColor,
                statusColor = statusDotColor(account),
                sizeDp = 34,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.alias,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = buildAccountSubtitle(account).ifEmpty { account.email ?: "Ketuk untuk masuk" }
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        UsageStatusBar(
            label = "Weekly",
            sisaPercent = account.quota?.remainingPercent,
            kosongText = "belum kebaca",
            warnaIsi = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(5.dp))
        UsageStatusBar(
            label = "Bonus",
            sisaPercent = account.quota?.extraRemainingPercent,
            kosongText = if (account.quota?.bonusState == "kosong")
                "tidak ada bonus" else "bonus belum kebaca",
            warnaIsi = AtelierWarn,
        )

        if (isActive) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onTogglePin, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = "Sematkan",
                        tint = if (account.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "Ubah", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Hapus",
                        tint = AtelierDanger,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * Bar status usage di kartu akun sidebar (permintaan Baginda Raja
 * 2026-12-20: bar Weekly + Bonus, bukan cuma teks sisa %).
 * Isi bar = sisa persen dari data subscription bridge; bila data belum
 * ada bar kosong + teks jujur, angka tidak dikarang.
 */
@Composable
private fun UsageStatusBar(
    label: String,
    sisaPercent: Int?,
    kosongText: String,
    warnaIsi: Color,
) {
    val sisa = sisaPercent?.coerceIn(0, 100)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (sisa != null) "Sisa $sisa%" else kosongText,
                style = MaterialTheme.typography.labelSmall,
                color = if (sisa != null && sisa <= 15) AtelierDanger
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(
                    0.5.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                    RoundedCornerShape(99.dp),
                ),
        ) {
            // Isi bar = yang TERPAKAI (koreksi Baginda Raja 2026-12-20:
            // sisa 98% bar jangan full, terisi 2% saja; makin habis
            // makin penuh). Teks tetap "Sisa X%".
            val terpakai = if (sisa != null) 100 - sisa else 0
            if (sisa != null && terpakai > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(terpakai / 100f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    if (sisa <= 15) AtelierDanger else warnaIsi,
                                    if (sisa <= 15) AtelierDanger
                                        else warnaIsi.copy(alpha = 0.65f),
                                )
                            )
                        ),
                )
            }
        }
    }
}

@Composable
private fun AccountAvatar(
    alias: String,
    avatarUrl: String? = null,
    colorHex: String,
    statusColor: Color,
    sizeDp: Int,
) {
    val bgColor = try {
        Color(android.graphics.Color.parseColor(colorHex))
    } catch (_: Exception) {
        AtelierPrimaryLight
    }
    val avatarBitmap = remember(avatarUrl) {
        avatarUrl?.takeIf { it.startsWith("data:image/") }?.let { dataUrl ->
            try {
                val base64 = dataUrl.substringAfter(",", "")
                val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(modifier = Modifier.size(sizeDp.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(9.dp))
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = alias.trim().take(1).uppercase().ifEmpty { "M" },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(9.dp)
                .align(Alignment.BottomEnd)
                .clip(CircleShape)
                .background(statusColor)
                .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
        )
    }
}

@Composable
private fun EmptyAccountsView(
    onAddAccount: () -> Unit,
    onImportBackup: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Muse Switcher for Android",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Tiap akun punya wadah WebView terpisah setingkat sistem, pindah instan tanpa tercampur. Bisa juga impor cadangan terenkripsi .musebackup dari komputer, semua akun pindah dalam 5 detik.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAddAccount, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Buat akun Muse pertama")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onImportBackup, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.CloudDownload, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Impor cadangan terenkripsi .musebackup dari desktop")
        }
    }
}

private fun statusDotColor(acc: AccountRecord): Color = when {
    acc.authState == "logged_out" -> AtelierDanger
    acc.botState == "needs_auth" -> AtelierWarn
    acc.botState == "working" -> AtelierPrimaryLight
    acc.authState == "ok" || acc.authState == "authenticated" -> AtelierOnline
    else -> Color(0xFF94A3B8)
}

private fun buildAccountSubtitle(acc: AccountRecord): String {
    val parts = mutableListOf<String>()
    if (acc.authState == "logged_out") {
        parts.add("Perlu masuk")
    } else if (acc.botState == "needs_auth") {
        parts.add("Menunggu persetujuan izin")
    } else if (acc.botState == "working") {
        parts.add("Sedang membalas…")
    }
    acc.quota?.remainingPercent?.let { sisa ->
        parts.add("Sisa $sisa%" + (acc.quota.resetText?.let { " · " + it } ?: ""))
    }
    if (acc.proxyEnabled && !acc.proxyUrl.isNullOrBlank()) {
        parts.add("Proxy nyala")
    }
    if (parts.isEmpty() && !acc.email.isNullOrBlank()) {
        parts.add(acc.email)
    }
    return parts.joinToString(" · ")
}
