package org.museswitcher.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord

private val COMMON_TIMEZONES = listOf(
    "" to "Ikuti zona waktu sistem (bawaan)",
    "America/Los_Angeles" to "AS Barat · Los Angeles",
    "America/New_York" to "AS Timur · New York",
    "Europe/London" to "Inggris · London",
    "Europe/Berlin" to "Jerman · Berlin",
    "Asia/Singapore" to "Singapura",
    "Asia/Tokyo" to "Jepang · Tokyo",
    "Asia/Hong_Kong" to "Hong Kong",
    "Asia/Taipei" to "Taipei",
    "Asia/Shanghai" to "Shanghai",
    "Asia/Ho_Chi_Minh" to "Vietnam · Ho Chi Minh",
    "UTC" to "UTC",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountEditorSheet(
    editing: AccountRecord?,
    defaultAlias: String,
    onDismiss: () -> Unit,
    onSave: (alias: String, note: String, timezone: String?, cookieText: String) -> Unit,
) {
    var alias by remember(editing) { mutableStateOf(editing?.alias ?: "") }
    var note by remember(editing) { mutableStateOf(editing?.note ?: "") }
    var timezone by remember(editing) { mutableStateOf(editing?.timezone ?: "") }
    var cookieText by remember(editing) { mutableStateOf("") }
    var tzExpanded by remember { mutableStateOf(false) }

    val selectedTzLabel = COMMON_TIMEZONES.firstOrNull { it.first == timezone }?.second
        ?: timezone.ifBlank { "Ikuti zona waktu sistem (bawaan)" }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (editing == null) "Tambah akun Muse" else "Ubah info akun",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            OutlinedTextField(
                value = alias,
                onValueChange = { alias = it },
                label = { Text("Nama akun") },
                placeholder = { Text(defaultAlias) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Catatan (opsional)") },
                placeholder = { Text("Mis.: Plus utama / akun cadangan") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            ExposedDropdownMenuBox(
                expanded = tzExpanded,
                onExpandedChange = { tzExpanded = it },
            ) {
                OutlinedTextField(
                    value = selectedTzLabel,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Kunci zona waktu (opsional)") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = tzExpanded) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = tzExpanded,
                    onDismissRequest = { tzExpanded = false },
                ) {
                    COMMON_TIMEZONES.forEach { (tzValue, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                timezone = tzValue
                                tzExpanded = false
                            },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = cookieText,
                onValueChange = { cookieText = it },
                label = { Text("Tempel cookie untuk impor (opsional)") },
                placeholder = { Text("Mendukung JSON / Netscape cookies.txt / Cookie Header") },
                minLines = 3,
                maxLines = 5,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("Batal") }
                Button(
                    onClick = {
                        val cleanAlias = alias.trim().ifEmpty { defaultAlias }
                        onSave(cleanAlias, note.trim(), timezone.trim().ifEmpty { null }, cookieText.trim())
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.4f),
                ) {
                    Text(if (editing == null) "Buat dan buka" else "Simpan perubahan")
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
fun PassphraseDialog(
    title: String,
    subtitle: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var pass by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Kata sandi enkripsi cadangan (min. 4 karakter)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = pass.trim().length >= 4,
                shape = RoundedCornerShape(10.dp),
                onClick = { onConfirm(pass.trim()) },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        },
    )
}
