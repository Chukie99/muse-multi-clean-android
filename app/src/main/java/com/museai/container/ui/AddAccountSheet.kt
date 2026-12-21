package com.museai.container.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountSheet(
    suggestedLabel: String,
    onDismiss: () -> Unit,
    onCreateAndOpen: (label: String, accentId: String, avatarIconId: String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var label by remember(suggestedLabel) { mutableStateOf(suggestedLabel) }
    var selectedAccent by remember { mutableStateOf(AccentPreset.CYAN) }
    var selectedIcon by remember { mutableStateOf(AvatarIconPreset.INITIALS) }
    val trimmedLabel = label.trim()

    val previewAccount = MuseAccount(
        id = "preview",
        label = trimmedLabel.ifEmpty { "M" },
        accentId = selectedAccent.id,
        avatarIconId = selectedIcon.id
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite,
        contentColor = MuseColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AccountAvatar(account = previewAccount, size = 56.dp)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Tambah Akun Baru",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MuseColors.TextPrimary
                    )
                    Text(
                        text = "Sesi WebView terisolasi untuk muse.ai",
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.TextSecondary
                    )
                }
            }

            OutlinedTextField(
                value = label,
                onValueChange = { if (it.length <= 32) label = it },
                singleLine = true,
                label = { Text("Nama Akun") },
                placeholder = { Text("Contoh: Muse 1, Studio A", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MuseColors.Accent,
                    unfocusedBorderColor = MuseColors.BorderStrong,
                    focusedContainerColor = MuseColors.SurfaceSoft,
                    unfocusedContainerColor = MuseColors.SurfaceSoft,
                    focusedTextColor = MuseColors.TextPrimary,
                    unfocusedTextColor = MuseColors.TextPrimary,
                    focusedLabelColor = MuseColors.AccentText,
                    unfocusedLabelColor = MuseColors.TextSecondary,
                    cursorColor = MuseColors.Accent
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Avatar Profil",
                    style = MaterialTheme.typography.labelLarge,
                    color = MuseColors.TextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AvatarIconPreset.entries.forEach { preset ->
                        val isSelected = preset == selectedIcon
                        val vec = avatarPresetVector(preset)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) selectedAccent.color.copy(alpha = 0.16f) else MuseColors.SurfaceSoft)
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) selectedAccent.color else MuseColors.BorderSubtle,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable(role = Role.RadioButton) {
                                    selectedIcon = preset
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (vec != null) {
                                Icon(
                                    imageVector = vec,
                                    contentDescription = preset.label,
                                    tint = if (isSelected) selectedAccent.color else MuseColors.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Text(
                                    text = previewAccount.initials,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) selectedAccent.color else MuseColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Tema Gradien Kartu",
                    style = MaterialTheme.typography.labelLarge,
                    color = MuseColors.TextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AccentPreset.entries.forEach { preset ->
                        val isSelected = preset == selectedAccent
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(preset.color.copy(alpha = if (isSelected) 0.22f else 0.12f))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) preset.color else MuseColors.BorderSubtle,
                                    shape = CircleShape
                                )
                                .clickable(role = Role.RadioButton) {
                                    selectedAccent = preset
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = preset.label,
                                    tint = preset.color,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(preset.color)
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { onCreateAndOpen(trimmedLabel, selectedAccent.id, selectedIcon.id) },
                enabled = trimmedLabel.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MuseColors.Accent,
                    contentColor = Color.White,
                    disabledContainerColor = MuseColors.SurfaceMuted,
                    disabledContentColor = MuseColors.TextMuted
                )
            ) {
                Text(
                    text = "Buat & Buka Muse AI",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}
