package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.TextUnit
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size

/** A profile's round picture, over its first letter on a color picked from its name (shown until, or without, one). */
@Composable
fun ProfileAvatar(name: String, thumb: String?, modifier: Modifier, letterSize: TextUnit, px: Int = 300) {
    val ctx = LocalContext.current
    Box(modifier.clip(CircleShape).background(avatarColor(name)), contentAlignment = Alignment.Center) {
        Text(name.take(1).uppercase(), style = Type.H1.copy(fontSize = letterSize, color = Color.White))
        if (thumb != null) AsyncImage(
            model = ImageRequest.Builder(ctx).data(thumb).size(Size(px, px)).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

private val AvatarColors = listOf(0xFF3B82F6, 0xFFE5484D, 0xFF22A06B, 0xFF8B5CF6, 0xFFF28C28, 0xFF0EA5A4, 0xFFDB2777)
private fun avatarColor(name: String) = Color(AvatarColors[Math.floorMod(name.hashCode(), AvatarColors.size)])
