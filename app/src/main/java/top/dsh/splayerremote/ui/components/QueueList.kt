package top.dsh.splayerremote.ui.components

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import top.dsh.splayerremote.QueueSearchState
import top.dsh.splayerremote.QueueState
import top.dsh.splayerremote.SessionRepository
import top.dsh.splayerremote.data.Track
import top.dsh.splayerremote.domain.formatTime

private const val PREFETCH_TRACKS = 8
private const val PAGE_SIZE = SessionRepository.QUEUE_PAGE_SIZE

/** 搜索只负责查找和定位；两个列表始终使用原队列下标，不按曲目 ID 合并重复歌曲。 */
@Composable
fun QueueList(
    queue: QueueState,
    onLoadIndex: (Int) -> Unit,
    searchState: QueueSearchState,
    onSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 空队列和首屏同步状态由外层面板展示。
    if (queue.total <= 0) return
    val current = queue.currentIndex.takeIf { it in 0 until queue.total }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = current ?: 0)
    var positioned by rememberSaveable { mutableStateOf(current != null) }
    var query by rememberSaveable { mutableStateOf("") }
    var locatedIndex by remember { mutableStateOf<Int?>(null) }
    val keyword = query.trim()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val search by rememberUpdatedState(onSearch)

    // 旋转后恢复未完成的查询；关闭面板时停止仓库里的逐页扫描。
    DisposableEffect(Unit) {
        if (keyword.isNotEmpty()) search(keyword)
        onDispose { if (query.isNotBlank()) search("") }
    }

    fun hideKeyboard() {
        keyboard?.hide()
        focus.clearFocus()
    }

    fun exitSearch() {
        query = ""
        search("")
        hideKeyboard()
    }

    fun locate(index: Int, fromSearch: Boolean) {
        if (fromSearch) exitSearch() else hideKeyboard()
        if (index !in 0 until queue.total) return
        positioned = true
        locatedIndex = if (fromSearch) index else null
        // 主列表在搜索时未挂载。让它在下一次测量时直接显示目标，不滚过无关页面。
        listState.requestScrollToItem(index)
    }

    LaunchedEffect(locatedIndex) {
        if (locatedIndex != null) {
            delay(3_500L)
            locatedIndex = null
        }
    }

    Column(modifier = modifier.fillMaxWidth().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = query,
                onValueChange = { value ->
                    val next = value.trim()
                    // 退格删到空时保留键盘，方便直接输入另一个关键词。
                    if (next != query.trim()) {
                        locatedIndex = null
                        search(next)
                    }
                    query = value
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                placeholder = {
                    Text("歌名、歌手或专辑", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "搜索队列") },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = ::exitSearch) { Icon(Icons.Filled.Close, "清空搜索") } }
                } else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { hideKeyboard() }),
            )
            if (current != null && keyword.isEmpty()) {
                TextButton(onClick = { locate(current, fromSearch = false) }) {
                    Text("当前", maxLines = 1)
                }
            }
        }

        val listModifier = Modifier.weight(1f).fillMaxWidth()
        if (keyword.isNotEmpty()) {
            // 搜索状态异步回传，输入法连续上屏时不能让旧的命中项还能被点击。
            val results = searchState.takeIf { it.query == keyword }
                ?: QueueSearchState(query = keyword, total = queue.total, loading = true)
            SearchSummary(results, onRetry = {
                hideKeyboard()
                search(keyword)
            })
            key(keyword) {
                val resultList = rememberLazyListState()
                LaunchedEffect(resultList) {
                    resultList.interactionSource.interactions.collect {
                        if (it is DragInteraction.Start) hideKeyboard()
                    }
                }
                LazyColumn(
                    state = resultList,
                    modifier = listModifier,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(results.hits.size, key = { results.hits[it].first }) { hit ->
                        val (index, track) = results.hits[hit]
                        QueueRow(
                            index = index,
                            track = track,
                            isCurrent = index == current,
                            onLocate = { locate(index, fromSearch = true) },
                        )
                    }
                }
            }
        } else {
            // 初次打开时可能还没收到当前下标。用户一旦浏览，就不再跟随轮询或切歌。
            if (!positioned) {
                LaunchedEffect(current) {
                    if (current == null) {
                        snapshotFlow { listState.isScrollInProgress }.first { it }
                    } else if (!listState.isScrollInProgress && listState.firstVisibleItemIndex == 0 &&
                        listState.firstVisibleItemScrollOffset == 0
                    ) {
                        listState.requestScrollToItem(current)
                    }
                    positioned = true
                }
            }
            PrefetchQueue(listState, queue, onLoadIndex)
            LazyColumn(
                state = listState,
                modifier = listModifier,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                items(queue.total) { index ->
                    val page = index / PAGE_SIZE
                    QueueRow(
                        index = index,
                        track = queue[index],
                        isCurrent = index == current,
                        isLocated = index == locatedIndex,
                        onRetry = if (page in queue.failedPages && page !in queue.loadingPages) {
                            { onLoadIndex(index) }
                        } else null,
                    )
                }
            }
        }
    }
}

/** 只观察主列表的可见窗口；快速拖动、向上翻页和跨页定位都要覆盖，失败页只手动重试。 */
@Composable
private fun PrefetchQueue(listState: LazyListState, queue: QueueState, onLoadIndex: (Int) -> Unit) {
    val latestQueue by rememberUpdatedState(queue)
    val load by rememberUpdatedState(onLoadIndex)
    LaunchedEffect(listState) {
        snapshotFlow {
            val state = latestQueue
            val visible = listState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@snapshotFlow emptyList<Int>()
            val start = (visible.first().index - PREFETCH_TRACKS).coerceAtLeast(0)
            val end = (visible.last().index + PREFETCH_TRACKS).coerceAtMost(state.total - 1)
            (start..end).asSequence()
                .filter { state[it] == null }
                .distinctBy { it / PAGE_SIZE }
                .filter { it / PAGE_SIZE !in state.loadingPages && it / PAGE_SIZE !in state.failedPages }
                .toList()
        }.collect { missing -> missing.forEach(load) }
    }
}

@Composable
private fun SearchSummary(state: QueueSearchState, onRetry: () -> Unit) {
    val error = state.error
    val found = "找到 ${state.hits.size} 首"
    val summary = when {
        error != null -> "搜索失败：$error"
        state.loading -> "已搜索 ${state.scanned}/${state.total.takeIf { it > 0 } ?: "…"} · $found"
        state.hits.isEmpty() -> "没有匹配的歌曲，试试其他歌名、歌手或专辑"
        else -> "$found · 点按定位，长按复制"
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.labelMedium,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (error != null) TextButton(onClick = onRetry) { Text("重试") }
    }
    if (state.loading) {
        if (state.total > 0) {
            LinearProgressIndicator(
                progress = { (state.scanned.toFloat() / state.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    index: Int,
    track: Track?,
    isCurrent: Boolean,
    isLocated: Boolean = false,
    onLocate: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val background = when {
        isCurrent -> colors.primaryContainer
        isLocated -> colors.tertiaryContainer
        else -> Color.Transparent
    }
    val foreground = when {
        isCurrent -> colors.onPrimaryContainer
        isLocated -> colors.onTertiaryContainer
        else -> colors.onSurface
    }
    val secondary = if (isCurrent || isLocated) foreground else colors.onSurfaceVariant
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val artists = track?.artists.orEmpty().map { it.name }.filter { it.isNotBlank() }.joinToString(" / ")
    val album = track?.album?.name.orEmpty()
    val title = track?.title.orEmpty().ifBlank { "未知曲目" }
    val interaction = when {
        track != null -> Modifier.combinedClickable(
            onClickLabel = if (onLocate != null) "在队列中定位" else "查看复制提示",
            onClick = onLocate ?: {
                Toast.makeText(context, "长按可复制歌曲信息", Toast.LENGTH_SHORT).show()
            },
            onLongClickLabel = "复制歌曲信息",
            onLongClick = {
                val info = buildString {
                    append(title)
                    if (artists.isNotBlank()) append(" - ").append(artists)
                    if (album.isNotBlank()) append(" · ").append(album)
                }
                clipboard.setText(AnnotatedString(info))
                // Android 13 起系统会显示复制预览，避免两个提示重叠。
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, "已复制歌曲信息", Toast.LENGTH_SHORT).show()
                }
            },
        )
        onRetry != null -> Modifier.clickable(onClickLabel = "重试加载", onClick = onRetry)
        else -> Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .then(if (isLocated) Modifier.border(2.dp, colors.tertiary, shape) else Modifier)
            .then(interaction)
            .heightIn(min = 60.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = (index + 1).toString(),
            style = MaterialTheme.typography.labelMedium,
            color = secondary,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 30.dp).padding(end = 8.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when {
                    track != null -> title
                    onRetry != null -> "加载失败，点按重试"
                    else -> "加载中…"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent || isLocated) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (track == null && onRetry != null) colors.error else foreground,
            )
            val subtitle = listOf(artists, album).filter { it.isNotBlank() }.joinToString(" · ")
            if (track != null && subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (isCurrent || isLocated) {
                val marker = when {
                    isCurrent && isLocated -> "当前 · 已定位"
                    isCurrent -> "当前"
                    else -> "已定位"
                }
                Text(
                    text = marker,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 1,
                )
            }
            if (track != null && track.duration > 0) {
                Text(
                    text = formatTime(track.duration),
                    style = MaterialTheme.typography.labelSmall,
                    color = secondary,
                    maxLines = 1,
                )
            }
        }
    }
}
