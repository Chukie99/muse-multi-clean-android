package com.museai.container.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class SkillGroup(val title: String, val desc: String, val asset: String)

private val SKILL_GROUPS = listOf(
    SkillGroup("Konten Facebook", "Postingan yang enak dibaca dan ngundang komentar, bukan asal jualan.", "skills/konten-facebook.txt"),
    SkillGroup("Hook & Caption", "Kalimat pembuka yang bikin orang berhenti scroll, caption pendek yang jelas.", "skills/hook-caption.txt"),
    SkillGroup("Anti-slop", "Biar hasil AI tidak generik dan kosong, tetap ada bukti dan contoh nyata.", "skills/anti-slop.txt"),
    SkillGroup("YouTube", "Judul, thumbnail, hook, dan retensi biar penonton awet sampai akhir.", "skills/youtube.txt")
)

@Composable
fun SkillPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val texts = remember {
        SKILL_GROUPS.associate { g ->
            g.asset to runCatching {
                context.assets.open(g.asset).bufferedReader().use { it.readText() }
            }.getOrElse { "Teks skill ${g.title} tidak ditemukan di aplikasi." }
        }
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text("Skill", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp), color = MuseColors.TextPrimary)
                Text("Grup skill siap pakai. Salin, lalu tempel ke chat Muse mana pun.", style = MaterialTheme.typography.bodySmall, color = MuseColors.TextSecondary)
            }
        }
        items(SKILL_GROUPS, key = { it.asset }) { group ->
            Box(Modifier.padding(horizontal = 18.dp)) {
                EditorialCard(shape = RoundedCornerShape(24.dp), containerColor = MuseColors.SurfaceWhite, borderColor = MuseColors.BorderSubtle) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(group.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = MuseColors.TextPrimary)
                        Text(group.desc, style = MaterialTheme.typography.bodySmall, color = MuseColors.TextSecondary)
                        Text(
                            texts[group.asset].orEmpty().take(220) + "…",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MuseColors.TextMuted
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Surface(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText(group.title, texts[group.asset].orEmpty()))
                                    Toast.makeText(context, "Tersalin", Toast.LENGTH_SHORT).show()
                                },
                                shape = CircleShape, color = MuseColors.Accent
                            ) {
                                Text("Salin semua", style = MaterialTheme.typography.labelLarge, color = Color.White,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
