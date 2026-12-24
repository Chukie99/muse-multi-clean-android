package com.museai.container.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Satu pesan di Grup Tim lokal. accountId null = pesan user (bos). */
data class TeamMessage(
    val id: Long,
    val accountId: String?,
    val senderLabel: String,
    val role: String,
    val text: String,
    val isError: Boolean = false
)

val TEAM_ROLE_PRESETS = listOf(
    "Sutradara", "Penulis naskah", "Editor", "Produser", "Kameramen",
    "Riset", "Penulis script", "Thumbnail", "Audit", "Korektor"
)

/**
 * Grup Tim lokal: semua akun Muse jadi tim dengan peran masing-masing.
 * Jalan sepenuhnya di HP ini, tanpa server luar (Space lama tetap mati).
 */
@Composable
fun TeamRoomPage(
    accounts: List<MuseAccount>,
    messages: List<TeamMessage>,
    selectedIds: Set<String>,
    running: Boolean,
    statusText: String,
    onToggleParticipant: (MuseAccount) -> Unit,
    onRoleChange: (MuseAccount, String) -> Unit,
    onSendTask: (String) -> Unit,
    onStop: () -> Unit,
    onClearMessages: () -> Unit
) {
    var taskText by remember { mutableStateOf("") }
    var roleEditAccount by remember { mutableStateOf<MuseAccount?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MuseColors.CanvasBg)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(10.dp))
        Text("Grup Tim", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = MuseColors.TextPrimary)
        Text(
            "Semua Muse jadi tim dengan peran masing-masing. Jalan lokal di HP ini, tanpa server luar.",
            fontSize = 13.sp, color = MuseColors.TextSecondary
        )
        Spacer(Modifier.height(12.dp))

        // Daftar peserta + peran
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MuseColors.SurfaceWhite)
                .border(1.dp, MuseColors.BorderSubtle, RoundedCornerShape(16.dp))
                .heightIn(max = 190.dp)
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            Text("Peserta tim", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MuseColors.TextPrimary)
            Spacer(Modifier.height(8.dp))
            accounts.forEachIndexed { index, account ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                ) {
                    Checkbox(
                        checked = account.id in selectedIds,
                        onCheckedChange = { onToggleParticipant(account) }
                    )
                    PixelAvatar(
                        index = if (account.pixelAvatarIndex >= 0) account.pixelAvatarIndex else index,
                        size = 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(account.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MuseColors.TextPrimary)
                        Text(
                            account.teamRole.ifBlank { "Belum ada peran" },
                            fontSize = 12.sp,
                            color = if (account.teamRole.isBlank()) MuseColors.AccentText else MuseColors.TextSecondary
                        )
                    }
                    OutlinedButton(onClick = { roleEditAccount = account }) {
                        Text("Peran", fontSize = 13.sp)
                    }
                }
            }
            if (accounts.isEmpty()) {
                Text("Belum ada akun. Tambah akun dulu di tab Akun.", fontSize = 13.sp, color = MuseColors.TextSecondary)
            }
        }

        Spacer(Modifier.height(12.dp))

        // Riwayat obrolan tim
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MuseColors.SurfaceSoft)
                .border(1.dp, MuseColors.BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            if (messages.isEmpty()) {
                Text(
                    "Belum ada tugas. Kasih peran ke tiap akun, centang pesertanya, lalu kirim tugas di bawah. Mereka jawab bergantian sesuai peran.",
                    fontSize = 13.sp, color = MuseColors.TextSecondary,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(messages, key = { it.id }) { msg ->
                        TeamMessageBubble(msg, accounts)
                    }
                }
            }
        }

        if (statusText.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(statusText, fontSize = 13.sp, color = MuseColors.AccentText)
        }

        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = taskText,
            onValueChange = { taskText = it },
            placeholder = { Text("Tugas buat tim, contoh: bikin film horor 1 menit soal kos angker") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 4,
            enabled = !running
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (running) {
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                    modifier = Modifier.weight(1f).height(50.dp)
                ) { Text("Stop", fontSize = 16.sp) }
            } else {
                Button(
                    onClick = {
                        val task = taskText.trim()
                        if (task.isNotEmpty()) {
                            onSendTask(task)
                            taskText = ""
                        }
                    },
                    enabled = taskText.isNotBlank() && selectedIds.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = MuseColors.Accent),
                    modifier = Modifier.weight(1f).height(50.dp)
                ) { Text("Kirim ke tim", fontSize = 16.sp) }
            }
            OutlinedButton(
                onClick = onClearMessages,
                enabled = !running && messages.isNotEmpty(),
                modifier = Modifier.height(50.dp)
            ) { Text("Bersihkan") }
        }
        Spacer(Modifier.height(86.dp))
    }

    roleEditAccount?.let { account ->
        RoleEditDialog(
            account = account,
            onDismiss = { roleEditAccount = null },
            onSave = { role ->
                onRoleChange(account, role)
                roleEditAccount = null
            }
        )
    }
}

@Composable
private fun TeamMessageBubble(msg: TeamMessage, accounts: List<MuseAccount>) {
    val isUser = msg.accountId == null
    val accountIndex = accounts.indexOfFirst { it.id == msg.accountId }
    val account = accounts.getOrNull(accountIndex)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser && account != null) {
            PixelAvatar(
                index = if (account.pixelAvatarIndex >= 0) account.pixelAvatarIndex else accountIndex,
                size = 36.dp
            )
            Spacer(Modifier.width(8.dp))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth(if (isUser) 0.85f else 0.88f)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    when {
                        msg.isError -> Color(0xFFFCE8E6)
                        isUser -> MuseColors.AccentSoft
                        else -> MuseColors.SurfaceWhite
                    }
                )
                .border(1.dp, MuseColors.BorderSubtle, RoundedCornerShape(14.dp))
                .padding(12.dp)
        ) {
            Text(
                if (isUser) "Bos (tugas)" else "${msg.senderLabel} · ${msg.role.ifBlank { "tanpa peran" }}",
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = if (isUser) MuseColors.AccentText else MuseColors.TextSecondary
            )
            Spacer(Modifier.height(4.dp))
            Text(msg.text, fontSize = 14.sp, color = MuseColors.TextPrimary)
        }
    }
}

@Composable
private fun RoleEditDialog(
    account: MuseAccount,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var roleText by remember(account.id) { mutableStateOf(account.teamRole) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Peran ${account.label}") },
        text = {
            Column {
                Text(
                    "Pilih peran atau tulis sendiri. Peran ini yang jadi jobdesk-nya di tim.",
                    fontSize = 13.sp, color = MuseColors.TextSecondary
                )
                Spacer(Modifier.height(10.dp))
                TEAM_ROLE_PRESETS.chunked(3).forEach { rowRoles ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowRoles.forEach { preset ->
                            val selected = roleText == preset
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) MuseColors.Accent else MuseColors.SurfaceSoft)
                                    .border(1.dp, MuseColors.BorderSubtle, RoundedCornerShape(999.dp))
                                    .clickable { roleText = preset }
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    preset, fontSize = 13.sp,
                                    color = if (selected) Color.White else MuseColors.TextPrimary
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = roleText,
                    onValueChange = { roleText = it },
                    placeholder = { Text("Peran bebas, contoh: Pencari produk affiliate") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(roleText.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = MuseColors.Accent)
            ) { Text("Simpan peran") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}
