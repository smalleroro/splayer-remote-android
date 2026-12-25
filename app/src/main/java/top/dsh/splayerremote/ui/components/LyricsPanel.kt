package top.dsh.splayerremote.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import top.dsh.splayerremote.data.AppSettings
import top.dsh.splayerremote.data.LyricFontSize
import top.dsh.splayerremote.data.LyricLine
import top.dsh.splayerremote.domain.LyricSweep
import top.dsh.splayerremote.domain.SweepSegment
import top.dsh.splayerremote.domain.lyricIndexAt
import top.dsh.splayerremote.domain.lyricSweep
import kotlin.math.abs

@Composable
fun LyricsPanel(
    lyrics: List<LyricLine>,
    positionState: State<Long>,
    settings: AppSettings,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    wordTimed: Boolean? = null,
    onSeek: ((Long) -> Unit)? = null,
) {
    val current by remember(lyrics, positionState) {
        derivedStateOf { lyricIndexAt(lyrics, positionState.value) }
    }
    val list = rememberLazyListState()
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var browsing by remember { mutableStateOf(false) }
    var returnRequest by remember { mutableIntStateOf(0) }
    val follow = settings.autoScrollLyrics
    // 只响应实际手势，不把自动滚动或惯性误认为一次新的拖动。
    val gestures = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(browsing, follow) {
        if (browsing && follow) {
            snapshotFlow { list.isScrollInProgress }.collectLatest { moving ->
                if (!moving) {
                    delay(4_000)
                    browsing = false
                }
            }
        }
    }

    val density = LocalDensity.current
    val padding = with(density) { (viewport.height / 2).toDp() }
    val fontScale = when (settings.lyricFontSize) {
        LyricFontSize.Small -> 0.85f
        LyricFontSize.Medium -> 1f
        LyricFontSize.Large -> 1.2f
    }
    val target = current.coerceAtLeast(0)
    LaunchedEffect(
        target, follow, browsing, viewport, expanded, density, fontScale, settings.showTranslation,
    ) {
        if (follow && !browsing && viewport.height > 0 && lyrics.isNotEmpty()) {
            list.centerLine(target)
        }
    }
    // 关闭自动滚动时，“回到当前”只定位一次，绝不修改用户设置。
    LaunchedEffect(returnRequest) {
        if (returnRequest > 0 && !follow && lyrics.isNotEmpty()) list.centerLine(target)
    }
    val away by remember(list, target) {
        derivedStateOf { abs(list.centerDistance(target) ?: Float.MAX_VALUE) > 4f }
    }

    Box(modifier.fillMaxWidth().onSizeChanged { viewport = it }) {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(vertical = padding),
            modifier = Modifier.fillMaxSize().nestedScroll(gestures).fadeEdges(),
        ) {
            items(lyrics.size) { index ->
                val line = lyrics[index]
                val active = current == index
                val sweep = if (active) {
                    val next = lyrics.getOrNull(index + 1)?.startTime
                    remember(line, wordTimed, next) { lyricSweep(line, wordTimed, next) }
                } else null
                LyricRow(
                    line = line,
                    distance = index - current,
                    sweep = sweep,
                    positionState = positionState,
                    expanded = expanded,
                    fontScale = fontScale,
                    translate = settings.showTranslation,
                    onClick = if (onSeek == null) null else ({
                        onSeek(line.startTime)
                        browsing = false
                    }),
                )
            }
        }
        if (lyrics.isNotEmpty() && (browsing || (!follow && away))) {
            FilledTonalButton(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 4.dp),
                onClick = {
                    browsing = false
                    if (!follow) returnRequest++
                },
            ) { Text("回到当前") }
        }
    }
}

// LazyList 的 offset 原点在前留白之后。用真实行高（含换行和翻译）而不是固定像素。
private fun LazyListState.centerDistance(index: Int): Float? {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    return row.offset + row.size / 2f - (info.viewportStartOffset + info.viewportEndOffset) / 2f
}

private suspend fun LazyListState.centerLine(index: Int) {
    val delta = centerDistance(index)
    if (delta == null) {
        // 打开面板或跨段跳转时直接定位，不把中间几百行滚一遍。
        scrollToItem(index)
        centerDistance(index)?.let { scrollBy(it) }
    } else if (abs(delta) > 0.5f) {
        animateScrollBy(delta, tween(320))
    }
}

private fun Modifier.fadeEdges() = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val mask = Brush.verticalGradient(
        0f to Color.Transparent, 0.12f to Color.Black,
        0.88f to Color.Black, 1f to Color.Transparent,
    )
    onDrawWithContent {
        drawContent()
        drawRect(mask, blendMode = BlendMode.DstIn)
    }
}

@Composable
private fun LyricRow(
    line: LyricLine,
    distance: Int,
    sweep: LyricSweep?,
    positionState: State<Long>,
    expanded: Boolean,
    fontScale: Float,
    translate: Boolean,
    onClick: (() -> Unit)?,
) {
    val active = sweep != null
    val opacity by animateFloatAsState(
        when {
            active -> 1f
            abs(distance) == 1 -> if (distance < 0) 0.56f else 0.72f
            abs(distance) == 2 -> 0.48f
            else -> 0.38f
        }, tween(260), label = "lyricAlpha",
    )
    // 固定排版宽度，在图层上缩放，切行不重新换行或改变滚动锚点。
    val scale by animateFloatAsState(if (active) 1f else 0.84f, tween(280), label = "lyricScale")
    val colors = MaterialTheme.colorScheme
    val size = ((if (expanded) 28f else 22f) * fontScale * if (line.isBG) 0.8f else 1f).sp
    val align = if (line.isDuet) TextAlign.End else TextAlign.Start
    val right = line.isDuet != (LocalLayoutDirection.current == LayoutDirection.Rtl)
    val style = MaterialTheme.typography.titleLarge.copy(
        fontSize = size, lineHeight = size * 1.32f, fontWeight = FontWeight.Bold, textAlign = align,
    )
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .semantics(mergeDescendants = true) { selected = active }
            .then(if (onClick == null) Modifier else Modifier.clickable(
                onClickLabel = "跳转到这一句", onClick = onClick,
            ))
            .padding(horizontal = 8.dp, vertical = if (expanded) 12.dp else 8.dp)
            .graphicsLayer {
                transformOrigin = TransformOrigin(if (right) 1f else 0f, 0.5f)
                scaleX = scale
                scaleY = scale
                alpha = opacity
            },
    ) {
        if (sweep != null) {
            SweptText(sweep, positionState, style)
        } else {
            Text(remember(line) { line.text.ifBlank { "·" } }, Modifier.fillMaxWidth(),
                style = style, color = colors.onSurface)
        }
        if (translate && line.translatedLyric.isNotBlank()) {
            val translationSize = ((if (expanded) 17f else 14f) * fontScale).sp
            Text(
                text = line.translatedLyric,
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = align,
                fontSize = translationSize,
                lineHeight = translationSize * 1.4f,
                color = if (active) colors.primary else colors.onSurfaceVariant,
            )
        }
    }
}

/** 仅在排版变化时查字形边界。播放位置只在绘制中读，不按帧生成 Span 或重排文字。 */
@Composable
private fun SweptText(sweep: LyricSweep, positionState: State<Long>, style: TextStyle) {
    var layout by remember(sweep) { mutableStateOf<TextLayoutResult?>(null) }
    val played = MaterialTheme.colorScheme.primary
    Text(
        text = sweep.text,
        style = style,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
        onTextLayout = { layout = it },
        modifier = Modifier.fillMaxWidth().drawWithCache {
            val result = layout
            val boxes = result?.sweepBoxes(sweep).orEmpty()
            val mask = Path()
            onDrawWithContent {
                drawContent()
                if (result != null) {
                    val now = positionState.value
                    mask.reset()
                    for (i in boxes.indices) boxes[i].reveal(mask, now)
                    clipPath(mask) { drawText(result, color = played) }
                }
            }
        },
    )
}

private data class SweepBox(val bounds: Rect, val rtl: Boolean, val segment: SweepSegment) {
    fun reveal(mask: Path, now: Long) {
        val progress = segment.progress(now)
        if (progress <= 0f) return
        val width = bounds.width * progress
        mask.addRect(when {
            progress >= 1f -> bounds
            rtl -> bounds.copy(left = bounds.right - width)
            else -> bounds.copy(right = bounds.left + width)
        })
    }
}

/** 每个词按可见字形宽度分配时间；换到下一排时从那一排的开头继续。 */
private fun TextLayoutResult.sweepBoxes(sweep: LyricSweep): List<SweepBox> = buildList {
    for (segment in sweep.segments) {
        val glyphs = (segment.start until segment.endExclusive).mapNotNull { offset ->
            val bounds = getBoundingBox(offset)
            if (bounds.isEmpty) null else offset to bounds
        }
        val total = glyphs.sumOf { it.second.width.toDouble() }
        var width = 0.0
        for ((offset, bounds) in glyphs) {
            val start = width / total
            width += bounds.width
            val duration = segment.endMs - segment.startMs
            val timing = segment.copy(
                startMs = segment.startMs + duration * start,
                endMs = segment.startMs + duration * width / total,
            )
            add(SweepBox(bounds, getBidiRunDirection(offset) == ResolvedTextDirection.Rtl, timing))
        }
    }
}
