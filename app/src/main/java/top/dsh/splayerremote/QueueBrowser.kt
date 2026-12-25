package top.dsh.splayerremote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.dsh.splayerremote.SessionRepository.Companion.QUEUE_PAGE_SIZE
import top.dsh.splayerremote.data.SPlayerApi
import top.dsh.splayerremote.data.Track
import top.dsh.splayerremote.domain.Clock

/** 绝对下标与页号分开存放，搜索/滚动都使用原队列的下标。 */
data class QueueState(
    val total: Int = 0,
    val currentIndex: Int = -1,
    val items: Map<Int, Track> = emptyMap(),
    val loadingPages: Set<Int> = emptySet(),
    val failedPages: Set<Int> = emptySet(),
    val ready: Boolean = false,
    val error: String? = null,
) {
    operator fun get(index: Int): Track? = items[index]
}

data class QueueSearchState(
    val query: String = "",
    val hits: List<Pair<Int, Track>> = emptyList(),
    val scanned: Int = 0,
    val total: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

/** 每次连接创建一份；运行于会话的单线程调度器，换机时整组取消。 */
internal class QueueBrowser(
    private val api: SPlayerApi,
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val state: MutableStateFlow<SessionState>,
) {
    private val pages = mutableMapOf<Int, Deferred<Boolean>>()
    private var metaJob: Job? = null
    private var searchJob: Job? = null
    private var nextRefreshAt = 0L

    fun refresh(force: Boolean = false) {
        val index = state.value.status?.value?.currentIndex ?: -1
        val queue = state.value.queue
        if (index in 0 until queue.total && queue.currentIndex != index) {
            state.update { it.copy(queue = it.queue.copy(currentIndex = index)) }
        }
        if (metaJob?.isActive == true || (!force && clock.now() < nextRefreshAt)) return
        nextRefreshAt = clock.now() + 5_000L
        metaJob = scope.launch {
            try {
                val meta = api.queue(offset = 0, limit = 1)
                currentCoroutineContext().ensureActive()
                val total = meta.total.coerceAtLeast(0)
                val old = state.value.queue
                val first = meta.tracks.firstOrNull()
                val now = state.value.status?.value?.currentIndex?.takeIf { it in 0 until total }
                    ?: meta.currentIndex.takeIf { it in 0 until total } ?: -1
                val playing = state.value.track
                val changed = force || old.total != total ||
                    (first != null && old[0]?.let { it.key != first.key } == true) ||
                    (playing != null && old[now]?.let { it.key != playing.key } == true)
                val query = state.value.queueSearch.query
                if (changed) {
                    searchJob?.cancel()
                    pages.values.toList().forEach { it.cancel() }
                    pages.clear()
                }
                val base = if (changed) QueueState() else old
                val items = if (first != null && total > 0 && base[0] == null) base.items + (0 to first) else base.items
                state.update { it.copy(queue = base.copy(
                    ready = true, total = total, currentIndex = now, error = null, items = items,
                )) }
                if (changed && query.isNotBlank()) search(if (total > 0) query else "")
                if (now >= 0 && now / QUEUE_PAGE_SIZE !in base.failedPages) load(now)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                state.update { it.copy(queue = it.queue.copy(error = "队列同步失败")) }
            }
        }
    }

    fun load(index: Int) {
        val queue = state.value.queue
        if (index in 0 until queue.total && queue[index] == null) page(index / QUEUE_PAGE_SIZE).start()
    }

    /** 搜索与可见区域共享同一页请求，取消某个搜索不会取消列表仍在等待的页。 */
    private fun page(number: Int): Deferred<Boolean> = pages.getOrPut(number) {
        scope.async(start = CoroutineStart.LAZY) {
            val offset = number * QUEUE_PAGE_SIZE
            val total = state.value.queue.total
            val count = (total - offset).coerceIn(0, QUEUE_PAGE_SIZE)
            state.update { it.copy(queue = it.queue.copy(
                loadingPages = it.queue.loadingPages + number, failedPages = it.queue.failedPages - number,
            )) }
            try {
                val response = api.queue(offset, QUEUE_PAGE_SIZE)
                currentCoroutineContext().ensureActive()
                // 迟到的分页响应不能覆盖最新播放下标。数据量变化交给元信息请求统一失效。
                if (response.total != total) nextRefreshAt = 0L
                check(response.total == total && response.offset == offset && count > 0 && response.tracks.size >= count)
                val entries = response.tracks.take(count).mapIndexed { i, track -> (offset + i) to track }
                state.update { it.copy(queue = it.queue.copy(items = it.queue.items + entries)) }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                state.update { it.copy(queue = it.queue.copy(failedPages = it.queue.failedPages + number)) }
                false
            } finally {
                if (scope.isActive && pages[number] === currentCoroutineContext()[Job]) {
                    pages.remove(number)
                    state.update { it.copy(queue = it.queue.copy(loadingPages = it.queue.loadingPages - number)) }
                }
            }
        }
    }

    fun search(raw: String) {
        val query = raw.trim()
        searchJob?.cancel()
        val total = state.value.queue.total
        if (query.isEmpty() || total == 0) {
            state.update { it.copy(queueSearch = QueueSearchState()) }
            return
        }
        state.update { it.copy(queueSearch = QueueSearchState(query, total = total, loading = true)) }
        searchJob = scope.launch {
            delay(220L)
            val hits = mutableListOf<Pair<Int, Track>>()
            for (offset in 0 until total step QUEUE_PAGE_SIZE) {
                val end = minOf(total, offset + QUEUE_PAGE_SIZE)
                val range = offset until end
                val cached = state.value.queue
                if (range.any { cached[it] == null } && !page(offset / QUEUE_PAGE_SIZE).await()) {
                    currentCoroutineContext().ensureActive()
                    state.update { it.copy(queueSearch = it.queueSearch.copy(loading = false, error = "部分队列未能载入")) }
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                val queue = state.value.queue
                for (i in range) {
                    val track = queue[i] ?: continue
                    if (track.displayTitle.contains(query, ignoreCase = true) ||
                        track.album?.name?.contains(query, ignoreCase = true) == true
                    ) hits += i to track
                }
                state.update { it.copy(queueSearch = it.queueSearch.copy(
                    hits = hits.toList(), scanned = end, loading = end < total,
                )) }
            }
        }
    }

    private val Track.key get() = source to id.ifBlank { displayTitle }
}
