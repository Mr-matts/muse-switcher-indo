package org.museswitcher.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord

/**
 * Menu Repo (permintaan Baginda Raja 2026-12-19): daftar repo/skill/plugin
 * yang terpasang + kirim perintah Install/Clone repo ke agent terpilih.
 *
 * Daftar terpasang diambil dari data yang benar-benar terbaca: koleksi
 * skill/plugin backup desktop yang tersimpan di aplikasi, dan daftar yang
 * terbaca bridge dari halaman Muse akun terpilih. Bila keduanya kosong,
 * tampil keadaan kosong apa adanya — daftar tidak dikarang.
 */
@Composable
fun RepoMenuDialog(
    accounts: List<AccountRecord>,
    activeAccountId: String?,
    installedFromBackup: List<String>,
    onDismiss: () -> Unit,
    onSend: (AccountRecord, String) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    var perintah by remember { mutableStateOf("Install") }
    var selectedId by remember {
        mutableStateOf(activeAccountId ?: accounts.firstOrNull()?.id)
    }
    val selected = accounts.firstOrNull { it.id == selectedId } ?: accounts.firstOrNull()
    val terpasang = remember(selected?.id, selected?.installedItems, installedFromBackup) {
        ((selected?.installedItems ?: emptyList()) + installedFromBackup).distinct()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Repo") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Repo/skill terpasang",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                if (terpasang.isEmpty()) {
                    Text(
                        text = "Belum ada daftar terpasang yang terbaca dari akun ini. " +
                            "Daftar muncul bila halaman Muse menyediakan datanya atau " +
                            "backup desktop berisi skill/plugin diimpor ke aplikasi ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(terpasang) { item ->
                            Text(
                                text = "• $item",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Kirim repo ke agent",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Link repo") },
                    placeholder = { Text("Tempel link GitHub di sini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Agent tujuan",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                if (accounts.isEmpty()) {
                    Text(
                        text = "Belum ada akun/agent. Tambah akun dulu di sidebar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 132.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(accounts, key = { it.id }) { acc ->
                            FilterChip(
                                selected = acc.id == selected?.id,
                                onClick = { selectedId = acc.id },
                                label = { Text(acc.alias) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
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
            }
        },
        confirmButton = {
            Button(
                enabled = selected != null && link.trim().isNotEmpty(),
                onClick = {
                    val acc = selected ?: return@Button
                    onSend(acc, "$perintah repo ini: ${link.trim()}")
                },
            ) {
                Text("Kirim ke agent")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
