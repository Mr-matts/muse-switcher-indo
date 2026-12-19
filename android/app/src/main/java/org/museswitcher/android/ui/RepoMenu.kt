package org.museswitcher.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.museswitcher.android.data.AccountRecord

/**
 * Menu Repo (permintaan Baginda Raja 2026-12-19, dirapikan 2026-12-20):
 * 1. List repo/skill di-scrape dari halaman tiap akun agent, judul nama
 *    agent, repo di bawahnya. Tiap repo bisa dicentang (multi-select).
 * 2. Sesudah repo dipilih muncul menu kirim: checklist agent tujuan
 *    (bisa banyak sekaligus), mode Install/Clone.
 * 3. Tap Kirim -> pesan perintah install/clone repo terpilih otomatis
 *    terkirim ke tiap agent tercentang, tanpa mengetik apa pun.
 * Kolom tempel link manual tetap ada untuk repo di luar list.
 * Akun yang daftarnya belum terbaca tampil status jujur, tidak dikarang.
 */
@Composable
fun RepoMenuDialog(
    accounts: List<AccountRecord>,
    activeAccountId: String?,
    installedFromBackup: List<String>,
    onDismiss: () -> Unit,
    onSend: (List<AccountRecord>, String) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    var perintah by remember { mutableStateOf("Install") }
    // Kunci repo terpilih: "akunId|nama" (backup: "backup|nama")
    var repoTerpilih by remember { mutableStateOf<Set<String>>(emptySet()) }
    var agentTerpilih by remember {
        mutableStateOf(
            setOfNotNull(activeAccountId ?: accounts.firstOrNull()?.id)
        )
    }
    val namaRepoTerpilih = repoTerpilih
        .map { it.substringAfter("|") }
        .distinct()
    val daftarKirim = (namaRepoTerpilih + listOfNotNull(
        link.trim().takeIf { it.isNotEmpty() }
    )).distinct()
    val agentTujuan = accounts.filter { it.id in agentTerpilih }
    val siapKirim = daftarKirim.isNotEmpty() && agentTujuan.isNotEmpty()

    fun toggleRepo(kunci: String) {
        repoTerpilih = if (kunci in repoTerpilih) {
            repoTerpilih - kunci
        } else {
            repoTerpilih + kunci
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.94f)
            .fillMaxHeight(0.9f),
        title = { Text("Repo") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Centang repo dari list tiap agent, lalu centang agent tujuan dan tap Kirim. " +
                        "Pesan perintahnya terkirim otomatis.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))

                if (accounts.isEmpty()) {
                    Text(
                        text = "Belum ada akun/agent. Tambah akun dulu di sidebar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                accounts.forEach { acc ->
                    val aktif = acc.id == activeAccountId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(
                                1.dp,
                                if (aktif) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = acc.alias + if (aktif) " (aktif)" else "",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (aktif) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            if (acc.installedItems.isNotEmpty()) {
                                Text(
                                    text = "${acc.installedItems.size} repo/skill",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (acc.installedItems.isEmpty()) {
                            Text(
                                text = acc.installedStatus
                                    ?: "belum kebaca, buka akunnya dulu",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            acc.installedItems.forEach { item ->
                                val kunci = "${acc.id}|$item"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { toggleRepo(kunci) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = kunci in repoTerpilih,
                                        onCheckedChange = { toggleRepo(kunci) },
                                    )
                                    Text(
                                        text = item,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (installedFromBackup.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "Dari backup desktop",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        installedFromBackup.forEach { item ->
                            val kunci = "backup|$item"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { toggleRepo(kunci) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = kunci in repoTerpilih,
                                    onCheckedChange = { toggleRepo(kunci) },
                                )
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Atau tempel link repo manual") },
                    placeholder = { Text("Link GitHub di sini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (daftarKirim.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Kirim ${daftarKirim.size} repo ke agent",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(4.dp))
                    daftarKirim.forEach { nama ->
                        Text(
                            text = "• $nama",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Agent tujuan (boleh banyak)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    accounts.forEach { acc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    agentTerpilih = if (acc.id in agentTerpilih) {
                                        agentTerpilih - acc.id
                                    } else {
                                        agentTerpilih + acc.id
                                    }
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = acc.id in agentTerpilih,
                                onCheckedChange = { centang ->
                                    agentTerpilih = if (centang) {
                                        agentTerpilih + acc.id
                                    } else {
                                        agentTerpilih - acc.id
                                    }
                                },
                            )
                            Text(
                                text = acc.alias +
                                    if (acc.id == activeAccountId) " (aktif)" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = perintah == "Install",
                            onClick = { perintah = "Install" },
                            label = { Text("Install") },
                        )
                        FilterChip(
                            selected = perintah == "Clone",
                            onClick = { perintah = "Clone" },
                            label = { Text("Clone") },
                        )
                    }
                    if (agentTujuan.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Centang minimal 1 agent tujuan dulu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = siapKirim,
                onClick = {
                    val pesan = if (daftarKirim.size == 1) {
                        "$perintah repo ini: ${daftarKirim.first()}"
                    } else {
                        "$perintah repo-repo ini:\n" +
                            daftarKirim.joinToString("\n") { "- $it" }
                    }
                    onSend(agentTujuan, pesan)
                },
            ) {
                Text(
                    if (agentTujuan.size > 1) {
                        "Kirim ke ${agentTujuan.size} agent"
                    } else {
                        "Kirim"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
