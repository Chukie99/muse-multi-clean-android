package com.museai.container.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// 90 avatar kepala pixel (v42): gaya referensi avatar-pixel-kepala-9,
// 50 pertama dari sheet avatar-pixel-50, 40 berikutnya karakter baru.
// Aset di assets/avatars/avatar_00.webp .. avatar_89.webp, kepala doang,
// palet banyak warna. Pilihan per akun disimpan sebagai pixelAvatarIndex.
val PIXEL_AVATAR_COUNT = 90

@Composable
fun PixelAvatar(index: Int, size: Dp = 72.dp, modifier: Modifier = Modifier) {
    val i = ((index % PIXEL_AVATAR_COUNT) + PIXEL_AVATAR_COUNT) % PIXEL_AVATAR_COUNT
    val context = LocalContext.current
    val bitmap = remember(i) {
        runCatching {
            context.assets.open("avatars/avatar_%02d.webp".format(i)).use {
                BitmapFactory.decodeStream(it)
            }
        }.getOrNull()
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF1E1E24))
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size)
            )
        }
    }
}
