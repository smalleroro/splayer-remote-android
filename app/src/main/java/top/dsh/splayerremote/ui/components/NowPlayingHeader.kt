package top.dsh.splayerremote.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import top.dsh.splayerremote.data.CoverSize
import top.dsh.splayerremote.data.Track
import top.dsh.splayerremote.ui.Glyph
import top.dsh.splayerremote.ui.VectorIcon

@Composable
fun NowPlayingHeader(
    track: Track?,
    coverSize: CoverSize,
    liked: Boolean,
    likeEnabled: Boolean,
    onToggleLike: () -> Unit,
    compact: Boolean,
    onArtworkColor: ((Color) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(if (compact) 20.dp else 30.dp),
        color = colors.surfaceContainer.copy(alpha = .82f),
    ) {
        BoxWithConstraints {
            val side = when {
                compact -> 48.dp
                maxWidth < 320.dp -> 72.dp
                coverSize == CoverSize.Small -> 76.dp
                coverSize == CoverSize.Large -> minOf(148.dp, maxWidth * .39f)
                else -> 104.dp
            }
            Row(
                Modifier.padding(start = if (compact) 8.dp else 12.dp, end = 4.dp,
                    top = if (compact) 6.dp else 12.dp, bottom = if (compact) 6.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(side).clip(RoundedCornerShape(if (compact) 14.dp else 22.dp))
                        .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.tertiaryContainer))),
                    contentAlignment = Alignment.Center,
                ) {
                    VectorIcon(Glyph.Music, size = side * .4f, tint = colors.onPrimaryContainer)
                    val cover = track?.cover?.takeIf { it.isNotBlank() } ?: track?.album?.cover
                    if (!cover.isNullOrBlank()) {
                        val context = LocalContext.current
                        val sample = onArtworkColor != null
                        val request = remember(context, cover, sample) {
                            ImageRequest.Builder(context).data(cover).allowHardware(!sample).build()
                        }
                        AsyncImage(
                            model = request, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                            onSuccess = { result ->
                                val bitmap = (result.result.drawable as? BitmapDrawable)?.bitmap
                                if (onArtworkColor != null && bitmap != null && !bitmap.isRecycled &&
                                    bitmap.config != Bitmap.Config.HARDWARE) {
                                    onArtworkColor(artworkTint(bitmap))
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.width(if (compact) 10.dp else 14.dp))
                Column(Modifier.weight(1f)) {
                    Text(track?.title.orEmpty().ifBlank { if (track == null) "等待播放" else "未知曲目" },
                        style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                    val artists = track?.artists.orEmpty().map { it.name }.filter { it.isNotBlank() }.joinToString(" / ")
                    val album = track?.album?.name.orEmpty()
                    val byline = if (track == null) "在电脑上选择一首歌" else
                        listOf(artists, album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                    if (byline.isNotEmpty()) Text(byline, style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!compact) track?.quality?.let { q ->
                        val detail = listOfNotNull(
                            q.codec?.takeIf { it.isNotBlank() }?.uppercase(),
                            q.sampleRate?.takeIf { it > 0 }?.let { "${(it / 1000.0).toString().removeSuffix(".0")} kHz" },
                            q.bitsPerSample?.takeIf { it > 0 }?.let { "$it bit" },
                        ).joinToString(" · ")
                        if (detail.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(detail, style = MaterialTheme.typography.labelSmall, color = colors.onSecondaryContainer,
                                modifier = Modifier.background(colors.secondaryContainer, CircleShape)
                                    .padding(horizontal = 9.dp, vertical = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (track != null) IconButton(onClick = onToggleLike, enabled = likeEnabled) {
                    VectorIcon(if (liked) Glyph.HeartFilled else Glyph.Heart,
                        tint = if (!likeEnabled) colors.outline else if (liked) colors.primary else colors.onSurfaceVariant,
                        contentDescription = if (liked) "取消喜欢" else "喜欢")
                }
            }
        }
    }
}

/** 复用 Coil 已按显示尺寸解码的封面，仅在加载成功时取 36 个点，不再发第二次请求。 */
private fun artworkTint(bitmap: Bitmap): Color {
    var r = 0f
    var g = 0f
    var b = 0f
    var total = 0f
    for (y in 1..6) for (x in 1..6) {
        val c = Color(bitmap.getPixel(bitmap.width * x / 7, bitmap.height * y / 7))
        val chroma = maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue)
        val weight = c.alpha * (.1f + chroma * chroma)
        r += c.red * weight
        g += c.green * weight
        b += c.blue * weight
        total += weight
    }
    return if (total > 0f) Color(r / total, g / total, b / total) else Color.Unspecified
}
