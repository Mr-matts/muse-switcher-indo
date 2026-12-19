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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.GroupRecord

/**
 * Sistem grup ala Diehao (permintaan Baginda Raja 2026-12-19), versi simpel:
 * buat grup, pilih anggota dari akun yang ada, satu pesan disiarkan ke tiap
 * anggota satu-satu, balasan tiap agent masuk transkrip berlabel nama akun.
 */
@Composable
fun GrupMenuDialog(
    accounts: List<AccountRecord>,
    groups: List<GroupRecord>,
    sending: Boolean,
    onDismiss: () -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onDeleteGroup: (GroupRecord) -> Unit,
    onSendGroupMessage: (GroupRecord, String) -> Unit,
    onOpenAccount: (AccountRecord) -> Unit,
) {
    var openGroupId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newMembers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draft by remember { mutableStateOf("") }
    val openGroup = groups.firstOrNull { it.id == openGroupId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(openGroup?.name ?: "Grup") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                when {
                    creating -> {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Nama grup") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Anggota grup",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                        ) {
                            items(accounts, key = { it.id }) { acc ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = acc.id in newMembers,
                                        onCheckedChange = { checked ->
                                            newMembers = if (checked) {
                                                newMembers + acc.id
                                            } else {
                                                newMembers - acc.id
                                            }
                                        },
                                    )
                                    Text(acc.alias, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = newName.trim().isNotEmpty() && newMembers.isNotEmpty(),
                                onClick = {
                                    onCreateGroup(newName.trim(), newMembers.toList())
                                    creating = false
                                    newName = ""
                                    newMembers = emptySet()
                                },
                            ) { Text("Buat grup") }
                            OutlinedButton(onClick = { creating = false }) { Text("Batal") }
                        }
                    }

                    openGroup != null -> {
                        val memberNames = accounts
                            .filter { it.id in openGroup.memberIds }
                            .joinToString(", ") { it.alias }
                        Text(
                            text = "Anggota: $memberNames",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (openGroup.messages.isEmpty()) {
                            Text(
                                text = "Belum ada pesan. Kirim satu pesan, disiarkan ke semua anggota.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 300.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(openGroup.messages) { msg ->
                                    Column {
                                        Text(
                                            text = msg.from,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(msg.text, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text("Pesan untuk grup") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !sending && draft.trim().isNotEmpty(),
                                onClick = {
                                    onSendGroupMessage(openGroup, draft.trim())
                                    draft = ""
                                },
                            ) { Text(if (sending) "Mengirim…" else "Kirim ke grup") }
                            OutlinedButton(onClick = { openGroupId = null }) { Text("Kembali") }
                        }
                        if (sending) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Pesan diteruskan ke tiap anggota satu-satu, balasan masuk ke sini.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        if (groups.isEmpty()) {
                            Text(
                                text = "Belum ada grup. Buat grup dari akun-agent yang ada, " +
                                    "satu pesan disiarkan ke semua anggota.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(groups, key = { it.id }) { grup ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                grup.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = "${grup.memberIds.size} anggota · ${grup.messages.size} pesan",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = { openGroupId = grup.id }) {
                                            Text("Buka")
                                        }
                                        TextButton(onClick = { onDeleteGroup(grup) }) {
                                            Text("Hapus")
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            enabled = accounts.isNotEmpty(),
                            onClick = { creating = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Buat grup baru") }
                        if (accounts.isEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Belum ada akun/agent. Tambah akun dulu di sidebar.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
