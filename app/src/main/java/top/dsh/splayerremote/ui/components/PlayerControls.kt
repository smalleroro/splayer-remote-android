package top.dsh.splayerremote.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import top.dsh.splayerremote.data.ProgressStyle
import top.dsh.splayerremote.domain.formatTime
import top.dsh.splayerremote.ui.Glyph
import top.dsh.splayerremote.ui.VectorIcon
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 进度：位置从 State 里读，避免外层缓存导致进度条不动。
 *
 * 用自绘 SeekBar 而不是 Material Slider——样式由设置决定，见 [ProgressStyle]。
 */
@Composable
fun ProgressRow(
    durationMs: Long,
    positionState: State<Long>,
    style: ProgressStyle,
    isPlaying: Boolean,
    seed: Int,
    onSeekStart: () -> Unit,
    onSeekChange: (Long) -> Unit,
    onSeekCommit: () -> Unit,
    onSeekCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = durationMs.coerceAtLeast(0L)
    val position = positionState.value.coerceIn(0L, duration)
    val elapsed = remember(position / 1000) { formatTime(position) }
    val total = remember(duration) { formatTime(duration) }

    Column(modifier = modifier.fillMaxWidth()) {
        SeekBar(
            progress = position.toFloat() / duration.coerceAtLeast(1L),
            style = style,
            animate = isPlaying && duration > 0L,
            seed = seed,
            onSeekStart = onSeekStart,
            onSeekChange = { onSeekChange((it.toDouble() * duration).roundToLong()) },
            onSeekCommit = onSeekCommit,
            onSeekCancel = onSeekCancel,
            enabled = duration > 0L,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.semantics {
                contentDescription = "播放进度"
                stateDescription = if (duration > 0L) "已播放 $elapsed，共 $total" else "时长未知"
            },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = elapsed,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Text(
                text = total,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun TransportRow(
    isPlaying: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // 极窄的分屏窗口放不下五个触控目标时，允许横向滚动而不是挤掉按钮。
        val overflow = if (maxWidth < 240.dp) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        Row(
            modifier = overflow.width(maxWidth.coerceIn(240.dp, 420.dp)),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onStop, enabled = enabled, modifier = Modifier.size(48.dp)) {
                VectorIcon(Glyph.Stop, size = 24.dp, tint = LocalContentColor.current, contentDescription = "停止")
            }
            IconButton(onClick = onPrev, enabled = enabled, modifier = Modifier.size(48.dp)) {
                VectorIcon(Glyph.Prev, size = 32.dp, tint = LocalContentColor.current, contentDescription = "上一首")
            }
            FilledIconButton(
                onClick = onToggle,
                enabled = enabled,
                // 先给四个辅助键各留出 48dp，窄屏上再收窄主键；宽屏多余空间均分为间距。
                modifier = Modifier.weight(1f, fill = false).size(76.dp),
                shape = RoundedCornerShape(26.dp),
            ) {
                VectorIcon(
                    icon = if (isPlaying) Glyph.Pause else Glyph.Play,
                    size = 42.dp,
                    tint = LocalContentColor.current,
                    contentDescription = if (isPlaying) "暂停" else "播放",
                )
            }
            IconButton(onClick = onNext, enabled = enabled, modifier = Modifier.size(48.dp)) {
                VectorIcon(Glyph.Next, size = 32.dp, tint = LocalContentColor.current, contentDescription = "下一首")
            }
            // 打开本地队列不要求远端在线。
            IconButton(onClick = onQueue, modifier = Modifier.size(48.dp)) {
                QueueIcon()
            }
        }
    }
}

@Composable
private fun QueueIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(24.dp).semantics { contentDescription = "打开播放队列" }) {
        val unit = size.minDimension / 24f
        repeat(3) { index ->
            val y = (5f + index * 6f) * unit
            val end = if (index == 0) 21f else 11f
            drawLine(tint, Offset(3f * unit, y), Offset(end * unit, y), 2f * unit, StrokeCap.Round)
        }
        drawPath(Path().apply {
            moveTo(15f * unit, 10f * unit)
            lineTo(22f * unit, 15f * unit)
            lineTo(15f * unit, 20f * unit)
            close()
        }, tint)
    }
}

/** 拖动只预览，松手再发送音量；取消时直接恢复会话的最新读数。 */
@Composable
fun VolumeRow(
    volume: Float,
    enabled: Boolean,
    style: ProgressStyle,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableFloatStateOf(-1f) }
    val shown = when {
        dragging >= 0f -> dragging
        volume.isFinite() -> volume.coerceIn(0f, 1f)
        else -> 0f
    }
    val percent = "${(shown * 100).roundToInt()}%"
    // 音量轨道保持静止，密集的分段/波形柱换成细线。
    val styleForVolume = when (style) {
        ProgressStyle.Waveform, ProgressStyle.Segment -> ProgressStyle.Thin
        else -> style
    }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth()) {
        VectorIcon(
            icon = Glyph.VolumeLow,
            size = 20.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SeekBar(
            progress = shown,
            style = styleForVolume,
            animate = false,
            onSeekStart = { dragging = shown },
            onSeekChange = { dragging = it },
            onSeekCommit = {
                onChange(dragging)
                dragging = -1f
            },
            onSeekCancel = { dragging = -1f },
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp)
                .semantics {
                    contentDescription = "音量"
                    stateDescription = percent
                },
            enabled = enabled,
            activeColor = MaterialTheme.colorScheme.secondary,
            inactiveColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        VectorIcon(
            icon = Glyph.VolumeHigh,
            size = 20.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = percent,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 44.dp).clearAndSetSemantics {},
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}
