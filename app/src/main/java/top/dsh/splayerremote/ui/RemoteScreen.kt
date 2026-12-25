package top.dsh.splayerremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.dsh.splayerremote.Connection
import top.dsh.splayerremote.SessionState
import top.dsh.splayerremote.data.AppSettings
import top.dsh.splayerremote.data.PlayerStyle
import top.dsh.splayerremote.ui.components.*

@Composable
fun RemoteScreen(
    state: SessionState,
    settings: AppSettings,
    onReconnect: () -> Unit,
    onOpenSettings: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onStop: () -> Unit,
    onToggleLike: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSeek: (Long) -> Unit,
    onLoadQueueIndex: (Int) -> Unit,
    onSearchQueue: (String) -> Unit,
    onRetryQueue: () -> Unit,
    onRetryLyrics: () -> Unit,
    onToggleTranslation: () -> Unit,
    onConsumeMessage: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable(state.baseUrl) { mutableStateOf(false) }
    BackHandler(expanded && !showQueue) { expanded = false }
    val connected = state.connection == Connection.Connected
    val playing = connected && state.status?.value?.isPlaying == true
    val track = state.track
    val songKey = remember(state.baseUrl, track) { Triple(state.baseUrl, track?.source, track?.id?.ifBlank { track.displayTitle }) }
    // 同一首可能在队列里出现多次；切换条目时也要丢弃尚未松手的拖动。
    val queueIndex = state.status?.value?.currentIndex
    var preview by remember(songKey, queueIndex, connected) { mutableStateOf<Long?>(null) }
    val seekTarget = preview ?: state.pendingSeekMs
    val position = rememberSmoothPosition(state.status, state.speed, seekTarget != null, seekTarget ?: 0L)
    val duration = state.status?.value?.duration?.takeIf { it > 0L } ?: track?.duration ?: 0L
    val cover = track?.cover?.ifBlank { null } ?: track?.album?.cover
    var tint by remember(cover) { mutableStateOf(Color.Unspecified) }
    val colors = MaterialTheme.colorScheme
    val ambient = settings.playerStyle == PlayerStyle.Artwork && colors.background != Color.Black
    val top by animateColorAsState(if (ambient) lerp(colors.background,
        if (tint.isSpecified) tint else colors.primary, .28f) else colors.background, label = "封面氛围")
    LaunchedEffect(state.message) {
        if (state.message != null) { delay(3000); onConsumeMessage() }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, colors.background)))
        .safeDrawingPadding().padding(horizontal = 16.dp), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 580.dp && !expanded
        val controlsFit = !expanded || maxHeight >= 440.dp
        val short = maxHeight < 555.dp || LocalDensity.current.fontScale > 1.45f && maxHeight < 680.dp
        val header: @Composable () -> Unit = {
            ConnectionBar(state, settings, onReconnect, onOpenSettings)
            if (connected || track != null) {
                NowPlayingHeader(track, settings.coverSize, state.liked, connected, onToggleLike,
                    compact = short || maxHeight < 660.dp,
                    onArtworkColor = if (ambient) ({ tint = it }) else null,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
            } else {
                ConnectionHelp(state, settings, onOpenSettings, onReconnect)
            }
        }
        val controls: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                key(songKey, queueIndex) {
                    ProgressRow(
                        durationMs = if (connected) duration else 0, positionState = position,
                        style = settings.progressStyle, isPlaying = playing, seed = songKey.hashCode(),
                        onSeekStart = { preview = position.value }, onSeekChange = { preview = it },
                        onSeekCommit = { preview?.let(onSeek); preview = null }, onSeekCancel = { preview = null },
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
                TransportRow(playing, connected, onTogglePlayPause, onPrev, onNext, onStop, onQueue = { showQueue = true })
                if (!expanded) key(state.baseUrl) {
                    VolumeRow(state.volume, connected, settings.progressStyle, onVolumeChange,
                        Modifier.padding(horizontal = 4.dp))
                }
            }
        }
        val lyrics: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (expanded) track?.title.orEmpty().ifBlank { "歌词" } else "歌词",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FilterChip(selected = settings.showTranslation, onClick = onToggleTranslation,
                        label = { Text("翻译") }, shape = CircleShape)
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "全屏") }
                }
                if (state.lyrics.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.verticalScroll(rememberScrollState())) {
                            val text = when {
                                !connected -> "连接后同步歌词"
                                track == null -> "播放歌曲后，这里会显示歌词"
                                state.lyricsLoading -> "正在同步歌词…"
                                else -> "暂时没有歌词，换歌后会自动重试"
                            }
                            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            if (connected && track != null && !state.lyricsLoading) {
                                TextButton(onClick = onRetryLyrics) { Text("重新加载") }
                            }
                        }
                    }
                } else key(songKey) {
                    LyricsPanel(state.lyrics, position, settings, Modifier.weight(1f).fillMaxWidth(),
                        expanded = expanded, wordTimed = state.wordTimed,
                        onSeek = if (connected) ({ ms -> onSeek(ms.coerceIn(0, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)) }) else null)
                }
            }
        }
        when {
            wide -> Row(Modifier.widthIn(max = 1100.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    header()
                    controls()
                }
                lyrics(Modifier.weight(1f).fillMaxHeight())
            }
            short && !expanded -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                header()
                controls()
                lyrics(Modifier.fillMaxWidth().height(270.dp))
            }
            else -> Column(Modifier.widthIn(max = 620.dp).fillMaxSize()) {
                if (!expanded) header()
                lyrics(Modifier.weight(1f).fillMaxWidth())
                if (controlsFit) controls()
            }
        }
        state.message?.let { message ->
            Snackbar(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                dismissAction = { IconButton(onClick = onConsumeMessage) { Icon(Icons.Default.Close, "关闭提示") } }) {
                Text(message, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (showQueue) {
        QueueSheet(state, onLoadQueueIndex, onSearchQueue, onRetryQueue, onReconnect) { showQueue = false }
    }
}

@Composable
private fun ConnectionBar(state: SessionState, settings: AppSettings, onReconnect: () -> Unit, onSettings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val online = state.connection == Connection.Connected
    val title = when {
        online -> listOfNotNull(state.serverInfo?.name, state.latencyMs?.let { "$it ms" }).joinToString("  ·  ")
        state.discovering -> "正在查找设备…"
        state.discovered.size > 1 -> "发现 ${state.discovered.size} 台，点此选择"
        state.connection == Connection.Unknown -> "尚未连接"
        state.connection == Connection.Failed -> "连接中断 · 正在重连"
        else -> "正在连接…"
    }
    val last = settings.recentServers.firstOrNull()
    val subtitle = if (state.connection == Connection.Failed && last != null) "上次成功：${last.removePrefix("http://")}" else
        listOfNotNull(state.baseUrl.removePrefix("http://"), state.serverInfo?.version?.takeIf { online && it.isNotBlank() }).joinToString(" · ")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(onClick = onSettings, modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp), color = Color.Transparent) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(if (online) colors.primary else colors.error, CircleShape))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                        color = colors.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        IconButton(onClick = onReconnect) { Icon(Icons.Default.Refresh, "重新连接") }
        IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "设置") }
    }
}

@Composable
private fun ConnectionHelp(state: SessionState, settings: AppSettings, onSettings: () -> Unit, onReconnect: () -> Unit) {
    val choose = state.discovered.isNotEmpty()
    val manual = state.connection == Connection.Unknown
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(when {
                choose -> "选择要控制的电脑"
                manual -> "连接 SPlayer"
                state.connection == Connection.Failed -> "暂时连不上电脑"
                else -> "正在同步播放器"
            }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(state.error ?: "请确保手机和电脑在同一局域网，再检查连接地址。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSettings) { Text(if (choose) "选择设备" else "连接设置") }
                if (manual || settings.recentServers.isNotEmpty()) {
                    TextButton(onClick = onReconnect) { Text(if (manual) "连接" else "立即重试") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(
    state: SessionState, onLoad: (Int) -> Unit, onSearch: (String) -> Unit,
    onRefresh: () -> Unit, onReconnect: () -> Unit, onClose: () -> Unit,
) {
    val queue = state.queue
    val online = state.connection == Connection.Connected
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (queue.ready) "队列 · ${queue.total} 首" else "播放队列", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = if (online) onRefresh else onReconnect) {
                    Icon(Icons.Default.Refresh, if (online) "刷新队列" else "重新连接")
                }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "关闭队列") }
            }
            val notice = if (!online) "尚未连接" else queue.error
            if (notice != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(notice, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = if (online) onRefresh else onReconnect) { Text(if (online) "重试" else "连接") }
            }
            when {
                queue.total > 0 -> key(state.baseUrl) {
                    QueueList(queue, onLoad, state.queueSearch, onSearch, Modifier.weight(1f))
                }
                notice == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (queue.ready) Text("播放队列为空") else CircularProgressIndicator()
                }
            }
        }
    }
}
