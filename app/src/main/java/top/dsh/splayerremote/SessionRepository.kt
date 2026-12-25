package top.dsh.splayerremote

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.dsh.splayerremote.data.HttpSPlayerApi
import top.dsh.splayerremote.data.LyricLine
import top.dsh.splayerremote.data.PlaybackStatus
import top.dsh.splayerremote.data.SPlayerApi
import top.dsh.splayerremote.data.SPlayerBusinessException
import top.dsh.splayerremote.data.SPlayerHttpException
import top.dsh.splayerremote.data.Sample
import top.dsh.splayerremote.data.ServerDiscovery
import top.dsh.splayerremote.data.ServerInfo
import top.dsh.splayerremote.data.SettingsStore
import top.dsh.splayerremote.data.Track
import top.dsh.splayerremote.data.isSPlayer
import top.dsh.splayerremote.domain.Clock
import top.dsh.splayerremote.domain.MonotonicClock
import top.dsh.splayerremote.domain.PollPolicy
import top.dsh.splayerremote.domain.PlaybackInterpolation

enum class Connection { Unknown, Connecting, Connected, Failed }

/** 同一个快照供 UI、媒体会话与通知使用。 */
data class SessionState(
    val baseUrl: String = SPlayerApi.DEFAULT_BASE_URL,
    val connection: Connection = Connection.Unknown,
    val error: String? = null,
    val discovering: Boolean = false,
    val discovered: List<String> = emptyList(),
    val discoveryNote: String? = null,
    val serverInfo: ServerInfo? = null,
    val latencyMs: Long? = null,
    val track: Track? = null,
    val status: Sample<PlaybackStatus>? = null,
    /** 手指松开后保留目标位置，直至指令回读完成；不伪造系统媒体会话的真实采样。 */
    val pendingSeekMs: Long? = null,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val liked: Boolean = false,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsTrackId: String? = null,
    val lyricsLoading: Boolean = false,
    val wordTimed: Boolean? = null,
    val queue: QueueState = QueueState(),
    val queueSearch: QueueSearchState = QueueSearchState(),
    val message: String? = null,
)

/**
 * Activity、前台服务与 MediaSession 回调均在主线程调用。状态的读改写限制在同一调度器；
 * HTTP 客户端自己切换至 IO。每次连接有独立的子作用域与互斥锁，换机不必等旧请求超时。
 */
class SessionRepository(
    val settings: SettingsStore,
    private val apiFactory: (String) -> SPlayerApi = { HttpSPlayerApi(it) },
    private val discovery: suspend () -> List<String> = { ServerDiscovery.discover() },
    private val clock: Clock = MonotonicClock,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val _state = MutableStateFlow(SessionState(baseUrl = settings.current.baseUrl))
    val state: StateFlow<SessionState> = _state.asStateFlow()
    private var acquireCount = 0
    private var foreground = true
    private var pausedSearch: String? = null
    private var connectRequested = settings.current.autoConnect
    private var endpoint: Endpoint? = null
    private var lastDiscoveryAt = 0L
    private var discoveryJob: Job? = null

    fun acquire() {
        acquireCount++
        if (acquireCount == 1 && connectRequested) connect(settings.current.baseUrl)
    }

    fun release() {
        acquireCount = (acquireCount - 1).coerceAtLeast(0)
        if (acquireCount == 0) {
            disconnect()
            _state.value = SessionState(baseUrl = settings.current.baseUrl)
        }
    }

    fun setForeground(value: Boolean) {
        if (value == foreground) return
        foreground = value
        if (!value) {
            discoveryJob?.cancel()
            pausedSearch = _state.value.queueSearch.query.takeIf { it.isNotEmpty() && _state.value.queueSearch.loading }
            if (pausedSearch != null) endpoint?.queue?.search("")
            _state.update { it.copy(discovering = false) }
        } else {
            pausedSearch?.let { endpoint?.queue?.search(it) }
            pausedSearch = null
        }
    }

    private fun disconnect() {
        discoveryJob?.cancel()
        pausedSearch = null
        endpoint?.jobs?.cancel()
        endpoint = null
    }

    private fun connect(url: String) {
        disconnect()
        connectRequested = true
        _state.value = SessionState(baseUrl = url, connection = Connection.Connecting)
        if (acquireCount == 0) return
        val next = Endpoint(apiFactory(url))
        endpoint = next
        next.jobs.launch { next.poll() }
    }

    fun setBaseUrl(raw: String) {
        val url = SPlayerApi.parseBaseUrl(raw) ?: return
        settings.setBaseUrl(url)
        reconnect()
    }

    /** 只读验证，不改变当前目标、最近记录或正在执行的指令。生命周期由设置页负责。 */
    suspend fun testConnection(raw: String): String {
        val url = SPlayerApi.parseBaseUrl(raw) ?: return "地址格式不正确"
        return try {
            val test = apiFactory(url)
            val start = clock.now()
            val info = test.info()
            if (!info.isSPlayer()) return "此地址不是 SPlayer"
            test.status()
            "连接正常 · ${info.name} ${info.version} · 两次请求共 ${clock.now() - start} ms"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "测试失败：${describe(e)}"
        }
    }

    fun reconnect() {
        lastDiscoveryAt = 0L
        connect(settings.current.baseUrl)
    }

    fun discover() = findDevice(manual = true)

    private fun findDevice(manual: Boolean) {
        if (_state.value.discovering) return
        _state.update { it.copy(discovering = true, discoveryNote = null) }
        lastDiscoveryAt = clock.now()
        discoveryJob = scope.launch {
            val found = try {
                discovery().mapNotNull { SPlayerApi.parseBaseUrl(it) }.distinct()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(discovering = false) }
            if (!manual && (_state.value.connection != Connection.Failed || !settings.current.autoDiscover)) return@launch
            // 首次使用可直接接入唯一一台；已配置的电脑断线时，不用另一台偷偷替换。
            val initial = settings.current.baseUrl == SPlayerApi.DEFAULT_BASE_URL && settings.current.recentServers.isEmpty()
            if (!manual && initial && found.size == 1) {
                setBaseUrl(found.single())
            } else {
                val note = if (found.isEmpty()) "没有找到 SPlayer，请检查手机与电脑是否在同一局域网" else "找到 ${found.size} 台，点选要连接的设备"
                _state.update { it.copy(discovered = found, discoveryNote = note) }
            }
        }
    }

    fun ensureQueueLoaded(index: Int) { endpoint?.queue?.load(index) }
    fun searchQueue(query: String) {
        pausedSearch = null
        endpoint?.queue?.search(query)
    }
    fun retryQueue() { endpoint?.queue?.refresh(force = true) }
    fun retryLyrics() { endpoint?.requestLyrics(retry = true) }
    fun consumeMessage() { _state.update { it.copy(message = null) } }

    fun togglePlayPause() = command { it.togglePlayPause() }
    fun play() = command { it.play() }
    fun pause() = command { it.pause() }
    fun next() = command { it.next() }
    fun prev() = command { it.prev() }
    fun stopPlayback() = command { it.stop() }
    fun toggleLike() = command { it.toggleLike() }
    fun seekTo(positionMs: Long) { endpoint?.seek(positionMs.coerceAtLeast(0L)) }
    fun setVolume(volume: Float) { endpoint?.changeVolume(volume.coerceIn(0f, 1f)) }

    private fun command(block: suspend (SPlayerApi) -> Unit) {
        // 在接收点击的当下绑定目标，排队中的指令永远不会投到后来选择的设备。
        endpoint?.send(block)
    }

    private inner class Endpoint(private val client: SPlayerApi) {
        val jobs = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        val queue = QueueBrowser(client, jobs, clock, _state)
        private val playback = Mutex()
        private var seekSequence = 0L
        private var failures = 0
        private var infoAt: Long? = null
        private var lyricJob: Job? = null
        private var lyricAttempts = 0
        private var nextLyricAt = 0L
        private var volumeJob: Job? = null
        private var volumeLockUntil = 0L

        suspend fun poll() {
            while (jobs.isActive) {
                // 失败计数也必须在锁内更新，不能让旧轮询的错误把新指令改回离线。
                val sleep = playback.withLock {
                    if (!refresh(isPoll = true)) {
                        if (PollPolicy.isDisconnected(failures)) PollPolicy.OFFLINE_RETRY_MS
                        else PollPolicy.retryDelay(settings.current.pollIntervalMs)
                    } else {
                        PollPolicy.pollDelay(settings.current.pollIntervalMs,
                            _state.value.status?.value?.isPlaying == true, foreground)
                    }
                }
                // 休眠与发现不持有锁。自动发现只在前台运行，后台保持低频重试。
                if (foreground && PollPolicy.shouldDiscover(
                        settings.current.autoDiscover, failures, lastDiscoveryAt, clock.now(),
                    )
                ) findDevice(manual = false)
                delay(sleep)
            }
        }

        fun seek(positionMs: Long) {
            if (_state.value.connection != Connection.Connected) return
            val sequence = ++seekSequence
            _state.update { it.copy(pendingSeekMs = positionMs) }
            send({ it.seek(positionMs) }, sequence)
        }

        fun send(block: suspend (SPlayerApi) -> Unit, seekId: Long? = null) {
            jobs.launch {
                playback.withLock {
                    // 等待期间如果已经换歌、断线或出现新目标，不能把旧位置发给下一首。
                    if (seekId != null && seekId != seekSequence) return@withLock
                    try {
                        block(client)
                        currentCoroutineContext().ensureActive()
                        refresh(isPoll = false)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        // 业务拒绝只提示。传输失败由下一次轮询判定，不重复提交控制请求。
                        val text = if (e is SPlayerBusinessException) e.message else "操作失败：${describe(e)}"
                        _state.update { it.copy(message = text) }
                    } finally {
                        if (seekId == seekSequence && endpoint === this@Endpoint) {
                            _state.update { it.copy(pendingSeekMs = null) }
                        }
                    }
                }
            }
        }

        /** 仅串行采集播放核心状态。歌词与队列可能耗时，独立加载，绝不阻塞暂停键。 */
        private suspend fun refresh(isPoll: Boolean): Boolean {
            try {
                val cached = _state.value.serverInfo
                val info = if (cached == null || failures > 0 || clock.now() - (infoAt ?: 0L) >= INFO_TTL_MS) {
                    client.info().also {
                        check(it.isSPlayer()) { "此地址不是 SPlayer，请检查端口" }
                        infoAt = clock.now()
                    }
                } else cached
                val now = client.nowPlaying()
                val sentAt = clock.now()
                val status = client.status()
                currentCoroutineContext().ensureActive()
                val receivedAt = clock.now()
                val rtt = (receivedAt - sentAt).coerceAtLeast(0L)
                val old = _state.value
                val track = now.track
                val changed = track?.id != old.track?.id || track?.source != old.track?.source ||
                    (track?.id.isNullOrBlank() && track?.displayTitle != old.track?.displayTitle)
                val moved = changed || old.status?.value?.currentIndex != status.currentIndex
                if (moved) seekSequence++
                if (changed) {
                    lyricJob?.cancel()
                    lyricAttempts = 0
                    nextLyricAt = 0L
                }
                failures = 0
                _state.value = old.copy(
                    connection = Connection.Connected, error = null, serverInfo = info, latencyMs = rtt,
                    track = track, status = Sample(status, PlaybackInterpolation.sampleTime(sentAt, receivedAt)), liked = now.liked,
                    pendingSeekMs = if (moved) null else old.pendingSeekMs,
                    speed = now.speed.takeIf { it.isFinite() && it > 0f } ?: 1f,
                    volume = if (sentAt < volumeLockUntil) old.volume else status.volume.coerceIn(0f, 1f),
                    lyrics = if (changed) emptyList() else old.lyrics,
                    wordTimed = if (changed) null else old.wordTimed,
                    lyricsTrackId = track?.id, lyricsLoading = !changed && old.lyricsLoading,
                )
                if (old.connection != Connection.Connected) settings.rememberConnected(old.baseUrl)
                if (foreground) {
                    requestLyrics()
                    queue.refresh()
                }
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (isPoll) {
                    failures++
                    val offline = PollPolicy.isDisconnected(failures)
                    if (offline) seekSequence++
                    _state.update { it.copy(
                        // 已经在线时一次丢包不撤掉锁屏控制，也不打断正在拖动的进度条。
                        connection = if (offline) Connection.Failed else it.connection,
                        pendingSeekMs = if (offline) null else it.pendingSeekMs,
                        latencyMs = null, error = if (offline) describe(e) else null,
                    ) }
                }
                return false
            }
        }

        fun requestLyrics(retry: Boolean = false) {
            val state = _state.value
            val track = state.track ?: return
            if (state.connection != Connection.Connected || lyricJob?.isActive == true) return
            if (retry) {
                lyricAttempts = 0
                nextLyricAt = 0L
            }
            if (state.lyrics.isNotEmpty() || lyricAttempts >= MAX_LYRICS_ATTEMPTS || clock.now() < nextLyricAt) return
            lyricAttempts++
            nextLyricAt = clock.now() + LYRICS_RETRY_MS
            _state.update { it.copy(lyricsLoading = true) }
            lyricJob = jobs.launch {
                val result = try {
                    client.lyrics()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                // 换歌时歌词服务可能还在返回上一首，不允许据此停止重试。
                val lines = result?.takeIf { it.trackId.isBlank() || it.trackId == track.id }
                    ?.lyric.orEmpty().sortedBy { it.startTime }
                _state.update { it.copy(lyrics = lines, lyricsLoading = false,
                    wordTimed = if (lines.isEmpty()) null else result?.source?.wordTimed) }
            }
        }

        fun changeVolume(value: Float) {
            volumeLockUntil = clock.now() + VOLUME_LOCK_MS
            _state.update { it.copy(volume = value) }
            volumeJob?.cancel()
            volumeJob = jobs.launch {
                delay(VOLUME_DEBOUNCE_MS)
                try {
                    client.setVolume(value)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    _state.update { it.copy(message = "音量未同步，请重试") }
                }
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is java.net.ConnectException -> "电脑未响应，请确认播放器已启动并检查端口"
        is java.net.SocketTimeoutException -> "连接超时，请检查网络后重试"
        is java.net.UnknownHostException -> "无法解析主机名，请检查设备地址"
        is java.net.NoRouteToHostException -> "设备不可达，请确认处于同一局域网"
        is SPlayerHttpException -> "服务端返回 ${e.code}：${e.message}"
        else -> e.message ?: "无法连接"
    }

    companion object {
        const val QUEUE_PAGE_SIZE = 100
        private const val INFO_TTL_MS = 60_000L
        private const val LYRICS_RETRY_MS = 700L
        private const val MAX_LYRICS_ATTEMPTS = 20
        private const val VOLUME_DEBOUNCE_MS = 150L
        private const val VOLUME_LOCK_MS = 800L
    }
}

val Context.session: SessionRepository
    get() = (applicationContext as RemoteApp).session
