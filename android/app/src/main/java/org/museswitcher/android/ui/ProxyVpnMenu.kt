package org.museswitcher.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.ProxySpec
import org.museswitcher.android.data.VpnRouteState
import org.museswitcher.android.data.VpnRouteStatus

/**
 * Menu Proxy/VPN (permintaan Baginda Raja 2026-12-19: "repo kita").
 *
 * Proxy per akun benar-benar diterapkan ke WebView saat akun itu aktif
 * (Android hanya mengizinkan satu proxy override per aplikasi, jadi
 * proxy mengikuti akun yang sedang dibuka).
 *
 * WireGuard (indo.9, adaptasi moccalatte/muse-deck MIT): .conf
 * diimpor, disimpan terenkripsi, dan tunnel-nya DINYALAKAN dari
 * dalam aplikasi ini (VpnService + GoBackend, satu tunnel global,
 * IncludedApplications package ini saja, fail-closed + probe IP).
 * WARP dan profil saling menggantikan.
 */
@Composable
fun ProxyVpnMenuDialog(
    accounts: List<AccountRecord>,
    activeAccountId: String?,
    onDismiss: () -> Unit,
    onSaveProxy: (AccountRecord, String?, Boolean) -> Unit,
    onTestProxy: (AccountRecord, ProxySpec, (String) -> Unit) -> Unit,
    onImportWireGuardText: (AccountRecord, String) -> String,
    onPickWireGuardFile: (AccountRecord) -> Unit,
    onDeleteWireGuard: (AccountRecord) -> Unit,
    onOpenWireGuardApp: () -> Unit,
    warpEnabled: Boolean = false,
    warpStatus: String? = null,
    onToggleWarp: (Boolean) -> Unit = {},
    vpnState: VpnRouteState = VpnRouteState(),
    vpnStatus: String? = null,
    onToggleProfileVpn: (AccountRecord, Boolean) -> Unit = { _, _ -> },
) {
    var selectedId by remember {
        mutableStateOf(activeAccountId ?: accounts.firstOrNull()?.id)
    }
    val selected = accounts.firstOrNull { it.id == selectedId } ?: accounts.firstOrNull()
    val specAwal = remember(selected?.id, selected?.proxyUrlEncrypted, selected?.proxyUrl) {
        selected?.proxySpec()
    }
    var jenis by remember(selected?.id) { mutableStateOf(specAwal?.scheme ?: "http") }
    var host by remember(selected?.id) { mutableStateOf(specAwal?.host ?: "") }
    var port by remember(selected?.id) {
        mutableStateOf(specAwal?.port?.toString() ?: "")
    }
    var username by remember(selected?.id) { mutableStateOf(specAwal?.username ?: "") }
    var password by remember(selected?.id) { mutableStateOf(specAwal?.password ?: "") }
    var nyala by remember(selected?.id, selected?.proxyEnabled) {
        mutableStateOf(selected?.proxyEnabled == true)
    }
    var confTempel by remember(selected?.id) { mutableStateOf("") }
    var pesan by remember(selected?.id) { mutableStateOf<String?>(null) }
    var sedangTes by remember(selected?.id) { mutableStateOf(false) }

    fun specDariForm(): ProxySpec? {
        val p = port.trim().toIntOrNull() ?: return null
        if (host.trim().isEmpty() || p !in 1..65535) return null
        return ProxySpec(jenis, host.trim(), p, username.trim(), password)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Proxy/VPN") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (accounts.isEmpty() || selected == null) {
                    Text(
                        text = "Belum ada akun. Tambah akun dulu di sidebar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }

                Text(
                    text = "Mode WARP 1.1.1.1",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "VPN dalam aplikasi (ala Muse Deck): satu tunnel untuk " +
                        "semua akun, hanya trafik aplikasi ini yang masuk tunnel, " +
                        "IP aplikasi lain tidak berubah. WARP dan profil WireGuard " +
                        "saling menggantikan — satu VPN aktif.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Status VPN: " + when (vpnState.status) {
                        VpnRouteStatus.DIRECT -> "mati — IP asli" +
                            (vpnState.ipNow?.let { " ($it)" } ?: "")
                        VpnRouteStatus.CONNECTING ->
                            "menyambung ${vpnState.profileName ?: ""}… muatan diblokir"
                        VpnRouteStatus.CONNECTED ->
                            "${vpnState.profileName ?: "VPN"} terhubung · IP " +
                                "${vpnState.ipBefore ?: "?"} → ${vpnState.ipNow ?: "?"}"
                        VpnRouteStatus.FAILED -> "gagal/putus — muatan diblokir (fail-closed)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                vpnStatus?.let { status ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "VPN Cloudflare WARP gratis tanpa daftar akun: kunci dibuat " +
                        "di HP ini, perangkat didaftarkan anonim. Izin VPN Android " +
                        "diminta sekali. Ingat: Android hanya mengizinkan satu VPN " +
                        "aktif, jadi semua akun keluar lewat IP WARP yang sama.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(if (warpEnabled) "WARP nyala" else "WARP mati")
                    Switch(checked = warpEnabled, onCheckedChange = onToggleWarp)
                }
                warpStatus?.let { status ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Status: $status",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Akun",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    accounts.forEach { acc ->
                        FilterChip(
                            selected = acc.id == selected.id,
                            onClick = { selectedId = acc.id },
                            label = {
                                Text(
                                    acc.alias + when {
                                        acc.proxyEnabled && acc.hasProxy() ->
                                            " · proxy nyala"
                                        !acc.wireGuardEndpoint.isNullOrBlank() ->
                                            " · WireGuard tersimpan"
                                        else -> ""
                                    }
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Proxy akun ini",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Proxy residential per akun, tersimpan terenkripsi di HP ini. " +
                        "Proxy dipakai WebView saat akun ini yang sedang dibuka. " +
                        "Pindah akun, proxy ikut ganti sesuai akun tujuan (aturan Android: " +
                        "satu proxy per aplikasi). Fail-closed: proxy nyala tapi tidak valid/mati, " +
                        "akun tidak dimuat lewat IP asli. Akun tanpa proxy berjalan langsung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = jenis == "http",
                        onClick = { jenis = "http" },
                        label = { Text("HTTP") },
                    )
                    FilterChip(
                        selected = jenis == "socks5",
                        onClick = { jenis = "socks5" },
                        label = { Text("SOCKS5") },
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host proxy") },
                    placeholder = { Text("contoh: proxy.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = { Text("Port") },
                    placeholder = { Text("contoh: 8080 / 1080") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username (bila ada)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (bila ada)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Proxy nyala untuk akun ini")
                    Switch(checked = nyala, onCheckedChange = { nyala = it })
                }
                selected.proxyStatus?.let { status ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Status: $status",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val spec = specDariForm()
                            if (host.isBlank() && port.isBlank()) {
                                onSaveProxy(selected, null, false)
                                pesan = "Proxy akun ${selected.alias} dihapus."
                            } else if (spec == null) {
                                pesan = "Host/port belum valid. Port harus angka 1-65535."
                            } else {
                                onSaveProxy(selected, spec.toUrl(), nyala)
                                pesan = if (nyala) {
                                    "Proxy disimpan dan dinyalakan untuk ${selected.alias}: " +
                                        spec.display()
                                } else {
                                    "Proxy disimpan (mati) untuk ${selected.alias}."
                                }
                            }
                        },
                    ) {
                        Text("Simpan proxy")
                    }
                    OutlinedButton(
                        enabled = !sedangTes,
                        onClick = {
                            val spec = specDariForm()
                            if (spec == null) {
                                pesan = "Isi host dan port yang valid dulu sebelum tes."
                            } else {
                                sedangTes = true
                                pesan = "Menguji proxy ${spec.display()}…"
                                onTestProxy(selected, spec) { hasil ->
                                    sedangTes = false
                                    pesan = hasil
                                }
                            }
                        },
                    ) {
                        Text(if (sedangTes) "Menguji…" else "Tes proxy")
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "WireGuard (.conf)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                if (!selected.wireGuardEndpoint.isNullOrBlank()) {
                    Text(
                        text = "Profil tersimpan: ${selected.wireGuardName ?: "-"} · " +
                            "endpoint ${selected.wireGuardEndpoint}" +
                            (selected.wireGuardAddress?.takeIf { it.isNotBlank() }
                                ?.let { " · alamat $it" } ?: "") +
                            (selected.wireGuardDns?.takeIf { it.isNotBlank() }
                                ?.let { " · DNS $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    val profilIniAktif = vpnState.profileId == selected.id && vpnState.desired
                    Text(
                        text = if (profilIniAktif) {
                            "Status: profil ini " + when (vpnState.status) {
                                VpnRouteStatus.CONNECTED ->
                                    "TERHUBUNG di dalam aplikasi · IP " +
                                        "${vpnState.ipBefore ?: "?"} → ${vpnState.ipNow ?: "?"}"
                                VpnRouteStatus.CONNECTING -> "sedang menyambung…"
                                VpnRouteStatus.FAILED -> "gagal/putus — muatan diblokir"
                                VpnRouteStatus.DIRECT -> "mati"
                            }
                        } else {
                            "Status: profil tersimpan terenkripsi, belum nyala. " +
                                "Nyalakan switch di bawah — tunnel jalan di dalam " +
                                "aplikasi ini (izin VPN Android diminta sekali), " +
                                "semua akun keluar lewat IP profil ini."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (profilIniAktif) "Profil ini nyala" else "Nyalakan profil ini"
                        )
                        Switch(
                            checked = profilIniAktif,
                            onCheckedChange = { nyala ->
                                onToggleProfileVpn(selected, nyala)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenWireGuardApp) {
                            Text("Buka aplikasi WireGuard")
                        }
                        TextButton(
                            onClick = {
                                onDeleteWireGuard(selected)
                                pesan = "Profil WireGuard akun ${selected.alias} dihapus."
                            },
                        ) {
                            Text("Hapus profil")
                        }
                    }
                } else {
                    Text(
                        text = "Belum ada profil WireGuard untuk akun ini. Impor file .conf " +
                            "atau tempel isinya; profil diparse, disimpan terenkripsi, " +
                            "lalu bisa dinyalakan dari aplikasi ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onPickWireGuardFile(selected) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Impor file .conf")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confTempel,
                    onValueChange = { confTempel = it },
                    label = { Text("Atau tempel isi .conf di sini") },
                    placeholder = { Text("[Interface]\nPrivateKey = …") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 90.dp, max = 160.dp),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    enabled = confTempel.isNotBlank(),
                    onClick = {
                        pesan = onImportWireGuardText(selected, confTempel)
                        if (pesan?.startsWith("Profil WireGuard") == true) confTempel = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Simpan profil dari tempelan")
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Dapat config gratis resmi dari mana?",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "1. Proton VPN gratis: buat akun gratis di protonvpn.com, masuk " +
                        "Downloads → WireGuard, unduh file .conf, lalu impor di sini dan " +
                        "nyalakan switch profilnya.\n" +
                        "2. Cloudflare WARP: aplikasi 1.1.1.1 resmi gratis tinggal nyalakan " +
                        "(VPN sistem, tanpa file .conf).\n" +
                        "3. Proxy: pakai proxy milikmu sendiri (server/VPS/langgananmu), " +
                        "isi host/port di atas lalu Tes proxy.\n" +
                        "Hindari config/proxy gratisan dari situs acak: lalu lintas akunmu " +
                        "lewat server orang itu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                pesan?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
