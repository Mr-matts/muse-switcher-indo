package org.museswitcher.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.GroupRecord

/**
 * Grup ala Diehao asli (dirapikan atas laporan Baginda Raja 2026-12-20):
 * ruang chat grup beneran — bubble pesan saya/agent dengan nama+avatar,
 * kolom ketik di bawah. Target: Auto (semua anggota), @mention agent
 * tertentu (@nama / @all), atau Pilih (checklist). Mode orkestrasi
 * Diehao lengkap: Paralel, Review, A2A Relay, Commander (1-3 ronde).
 * Jujur Android: pesan diteruskan ke tiap agent satu-satu lewat WebView
 * akunnya (bukan bersamaan beneran), balasan masuk ruang chat berlabel.
 */
@Composable
fun GrupMenuDialog(
    accounts: List<AccountRecord>,
    groups: List<GroupRecord>,
    sending: Boolean,
    onDismiss: () -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onDeleteGroup: (GroupRecord) -> Unit,
    onSendGroupMessage: (GroupRecord, String, List<String>, String, Int) -> Unit,
    onOpenAccount: (AccountRecord) -> Unit,
) {
    var openGroupId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newMembers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draft by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("parallel") }
    var targetMode by remember { mutableStateOf("auto") }
    var targetPilih by remember { mutableStateOf<Set<String>>(emptySet()) }
    var ronde by remember { mutableStateOf(1) }
    val openGroup = groups.firstOrNull { it.id == openGroupId }
    val anggota = openGroup?.let { g -> accounts.filter { it.id in g.memberIds } }
        ?: emptyList()

    fun targetIds(): List<String> = when (targetMode) {
        "pilih" -> anggota.filter { it.id in targetPilih }.map { it.id }
        "mention" -> {
            val teks = draft.lowercase()
            if (teks.contains("@all") || teks.contains("@semua")) {
                anggota.map { it.id }
            } else {
                anggota.filter { teks.contains("@" + it.alias.lowercase()) }
                    .map { it.id }
            }
        }
        else -> anggota.map { it.id }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.94f)
            .fillMaxHeight(0.92f),
        title = {
            Text(
                when {
                    creating -> "Buat grup baru"
                    openGroup != null -> openGroup.name
                    else -> "Grup"
                }
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxSize()) {
                when {
                    creating -> {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Nama grup") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Anggota grup (agent)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            items(accounts, key = { it.id }) { acc ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            newMembers = if (acc.id in newMembers) {
                                                newMembers - acc.id
                                            } else {
                                                newMembers + acc.id
                                            }
                                        }
                                        .padding(vertical = 2.dp),
                                ) {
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
                                    GrupAvatar(acc)
                                    Spacer(Modifier.width(8.dp))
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
                                modifier = Modifier.weight(1f),
                            ) { Text("Buat grup") }
                            OutlinedButton(onClick = { creating = false }) { Text("Batal") }
                        }
                    }

                    openGroup != null -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            anggota.forEach { acc ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline,
                                            RoundedCornerShape(99.dp),
                                        )
                                        .clickable { onOpenAccount(acc) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    GrupAvatar(acc, sizeDp = 20)
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        acc.alias,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))

                        val listState = rememberLazyListState()
                        LaunchedEffect(openGroup.messages.size) {
                            if (openGroup.messages.isNotEmpty()) {
                                listState.animateScrollToItem(openGroup.messages.size - 1)
                            }
                        }
                        if (openGroup.messages.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Belum ada pesan. Ketik di bawah, pilih mode dan target, lalu Kirim.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(openGroup.messages) { msg ->
                                    val saya = msg.from == "Saya"
                                    val pengirim = accounts.firstOrNull { it.alias == msg.from }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = if (saya) {
                                            Arrangement.End
                                        } else {
                                            Arrangement.Start
                                        },
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        if (!saya) {
                                            if (pengirim != null) {
                                                GrupAvatar(pengirim, sizeDp = 28)
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                                        ),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        msg.from.take(1).uppercase(),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Column(
                                            modifier = Modifier
                                                .widthIn(max = 280.dp)
                                                .clip(
                                                    RoundedCornerShape(
                                                        topStart = 14.dp,
                                                        topEnd = 14.dp,
                                                        bottomStart = if (saya) 14.dp else 4.dp,
                                                        bottomEnd = if (saya) 4.dp else 14.dp,
                                                    )
                                                )
                                                .background(
                                                    if (saya) {
                                                        MaterialTheme.colorScheme.primaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                                    }
                                                )
                                                .border(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.outline
                                                        .copy(alpha = 0.6f),
                                                    RoundedCornerShape(14.dp),
                                                )
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                        ) {
                                            if (!saya) {
                                                Text(
                                                    text = msg.from,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                Spacer(Modifier.height(2.dp))
                                            }
                                            Text(
                                                msg.text,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(
                                "parallel" to "Paralel",
                                "review" to "Review",
                                "a2a_relay" to "A2A Relay",
                                "commander" to "Commander",
                            ).forEach { (nilai, label) ->
                                FilterChip(
                                    selected = mode == nilai,
                                    onClick = { mode = nilai },
                                    label = { Text(label) },
                                )
                            }
                        }
                        Text(
                            text = when (mode) {
                                "review" -> "Semua jawab, lalu saling meninjau jawaban agent lain."
                                "a2a_relay" -> "Estafet: jawaban agent diteruskan ke agent berikutnya untuk dilanjutkan/diverifikasi."
                                "commander" -> "Agent pertama terpilih jadi Commander: membagi tugas, anggota mengerjakan, Commander menyimpulkan."
                                else -> "Semua agent terpilih jawab pertanyaan yang sama."
                            } + " Di Android diteruskan satu-satu lewat halaman tiap agent.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(
                                "auto" to "Auto (semua)",
                                "mention" to "@Mention",
                                "pilih" to "Pilih agent",
                            ).forEach { (nilai, label) ->
                                FilterChip(
                                    selected = targetMode == nilai,
                                    onClick = { targetMode = nilai },
                                    label = { Text(label) },
                                )
                            }
                            if (mode == "commander") {
                                Spacer(Modifier.width(6.dp))
                                listOf(1, 2, 3).forEach { r ->
                                    FilterChip(
                                        selected = ronde == r,
                                        onClick = { ronde = r },
                                        label = { Text("$r ronde") },
                                    )
                                }
                            }
                        }
                        if (targetMode == "pilih") {
                            Spacer(Modifier.height(4.dp))
                            Column {
                                anggota.forEach { acc ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                targetPilih = if (acc.id in targetPilih) {
                                                    targetPilih - acc.id
                                                } else {
                                                    targetPilih + acc.id
                                                }
                                            },
                                    ) {
                                        Checkbox(
                                            checked = acc.id in targetPilih,
                                            onCheckedChange = { checked ->
                                                targetPilih = if (checked) {
                                                    targetPilih + acc.id
                                                } else {
                                                    targetPilih - acc.id
                                                }
                                            },
                                        )
                                        GrupAvatar(acc, sizeDp = 22)
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            acc.alias,
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                        }
                        if (targetMode == "mention") {
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilterChip(
                                    selected = false,
                                    onClick = { draft = (draft.trim() + " @all ").trimStart() },
                                    label = { Text("@all") },
                                )
                                anggota.forEach { acc ->
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            draft = (draft.trim() + " @${acc.alias} ").trimStart()
                                        },
                                        label = { Text("@${acc.alias}") },
                                    )
                                }
                            }
                            if (targetIds().isEmpty()) {
                                Text(
                                    text = "Sebut @nama agent atau @all di pesan dulu.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                label = { Text("Pesan untuk grup") },
                                modifier = Modifier.weight(1f),
                                maxLines = 4,
                            )
                            Button(
                                enabled = !sending && draft.trim().isNotEmpty() &&
                                    targetIds().isNotEmpty(),
                                onClick = {
                                    onSendGroupMessage(
                                        openGroup,
                                        draft.trim(),
                                        targetIds(),
                                        mode,
                                        ronde,
                                    )
                                    draft = ""
                                },
                            ) { Text(if (sending) "Mengirim…" else "Kirim") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { openGroupId = null }) {
                                Text("← Daftar grup")
                            }
                            if (sending) {
                                Text(
                                    text = "Diteruskan ke tiap agent, balasan masuk ke sini…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    else -> {
                        if (groups.isEmpty()) {
                            Text(
                                text = "Belum ada grup. Buat grup dari akun-agent yang ada, " +
                                    "lalu chat seperti grup beneran: @mention, Paralel, Review, " +
                                    "A2A Relay, atau Commander.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(groups, key = { it.id }) { grup ->
                                    val namaAnggota = accounts
                                        .filter { it.id in grup.memberIds }
                                        .joinToString(", ") { it.alias }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(
                                                MaterialTheme.colorScheme.surfaceContainerLow
                                            )
                                            .border(
                                                1.dp,
                                                MaterialTheme.colorScheme.outline,
                                                RoundedCornerShape(12.dp),
                                            )
                                            .clickable { openGroupId = grup.id }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                grup.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Text(
                                                text = "${grup.memberIds.size} anggota · " +
                                                    "${grup.messages.size} pesan" +
                                                    if (namaAnggota.isNotEmpty()) {
                                                        " · $namaAnggota"
                                                    } else {
                                                        ""
                                                    },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                            )
                                            grup.messages.lastOrNull()?.let { terakhir ->
                                                Text(
                                                    text = "${terakhir.from}: ${terakhir.text}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        TextButton(onClick = { onDeleteGroup(grup) }) {
                                            Text("Hapus")
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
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

@Composable
private fun GrupAvatar(account: AccountRecord, sizeDp: Int = 30) {
    val bitmap = remember(account.avatarUrl) {
        account.avatarUrl?.takeIf { it.startsWith("data:image/") }?.let { dataUrl ->
            try {
                val bytes = android.util.Base64.decode(
                    dataUrl.substringAfter(",", ""),
                    android.util.Base64.DEFAULT,
                )
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }
    val bg = try {
        Color(android.graphics.Color.parseColor(account.avatarColor))
    } catch (_: Exception) {
        MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = account.alias.trim().take(1).uppercase().ifEmpty { "M" },
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
