package top.dsh.splayerremote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.dsh.splayerremote.data.*
import top.dsh.splayerremote.domain.Clock
import java.io.IOException

/** 真正运行仓库，用虚拟时间和可控的响应顺序重现通知、轮询和切换设备的竞争。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRepositoryTest {
    private class MemorySettings(initial: AppSettings) : SettingsStore {
        override val settings = MutableStateFlow(initial)
        override fun update(transform: (AppSettings) -> AppSettings) {
            settings.value = transform(current)
        }
    }

    private class Player : SPlayerApi {
        var playing = false
        var position = 0L
        var currentIndex = -1
        var track: Track? = null
        val operations = mutableListOf<String>()
        var infoCalls = 0
        var product = "SPlayer-Next"
        var statusCalls = 0
        var beforeStatus: suspend () -> Unit = {}
        var beforePlay: suspend () -> Unit = {}
        var beforeSeek: suspend () -> Unit = {}
        var fetchQueue: suspend (Int, Int) -> PlaybackQueue = { _, _ -> PlaybackQueue() }
        var fetchLyrics: suspend () -> Lyrics = { Lyrics() }
        override suspend fun info(): ServerInfo {
            infoCalls++
            return ServerInfo(product, "1.2.2")
        }
        override suspend fun status(): PlaybackStatus {
            val snapshot = playing
            statusCalls++
            beforeStatus()
            return PlaybackStatus(state = if (snapshot) "playing" else "paused", position = position, currentIndex = currentIndex)
        }
        override suspend fun nowPlaying() = NowPlaying(track = track, playing = playing)
        override suspend fun lyrics() = fetchLyrics()
        override suspend fun queue(offset: Int, limit: Int) = fetchQueue(offset, limit)
        override suspend fun play(): OkResponse {
            operations += "play"
            beforePlay()
            playing = true
            return OkResponse(true)
        }
        override suspend fun pause(): OkResponse {
            operations += "pause"
            playing = false
            return OkResponse(true)
        }
        override suspend fun setVolume(volume: Float) = OkResponse(true).also { operations += "volume:$volume" }
        override suspend fun togglePlayPause() = if (playing) pause() else play()
        override suspend fun stop() = error("unexpected stop")
        override suspend fun next() = error("unexpected next")
        override suspend fun prev() = error("unexpected prev")
        override suspend fun seek(positionMs: Long): OkResponse {
            operations += "seek:$positionMs"
            beforeSeek()
            position = positionMs
            return OkResponse(true)
        }
        override suspend fun toggleLike() = error("unexpected like")
    }

    private fun TestScope.repository(
        autoConnect: Boolean = true,
        autoDiscover: Boolean = false,
        discover: suspend () -> List<String> = { emptyList() },
        factory: (String) -> Player,
    ) = SessionRepository(
        settings = MemorySettings(AppSettings(autoConnect = autoConnect, autoDiscover = autoDiscover)),
        discovery = discover,
        apiFactory = factory,
        clock = object : Clock { override fun now() = testScheduler.currentTime },
        scope = backgroundScope,
    )

    @Test fun `poll and rapid notification commands share one ordered playback lane`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Player().apply { beforeStatus = { gate.await() } }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        repo.play()
        repo.pause()
        repo.play()
        runCurrent()
        assertEquals(1, api.statusCalls)
        assertTrue(api.operations.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("play", "pause", "play"), api.operations)
        assertEquals(4, api.statusCalls)
        assertTrue(repo.state.value.status!!.value.isPlaying)
        assertEquals(1, api.infoCalls)
    }

    @Test fun `switching addresses abandons waiting commands and debounced volume`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val old = Player().apply { beforePlay = { gate.await() } }
        val fresh = Player().apply { playing = true }
        val repo = repository { if (it == SPlayerApi.DEFAULT_BASE_URL) old else fresh }
        repo.acquire()
        runCurrent()
        repo.play()
        repo.pause()
        repo.setVolume(.2f)
        runCurrent()
        repo.setBaseUrl("second.local:14558")
        runCurrent()
        gate.complete(Unit)
        advanceTimeBy(1_200L)
        assertEquals(listOf("play"), old.operations)
        assertTrue(fresh.operations.isEmpty())
        assertTrue(repo.state.value.status!!.value.isPlaying)
        assertEquals("http://second.local:14558", repo.state.value.baseUrl)
    }

    @Test fun `manual mode waits for connect and both consumers share a poller`() = runTest {
        val api = Player()
        val repo = repository(autoConnect = false) { api }
        repo.acquire()
        repo.acquire()
        advanceTimeBy(6_000L)
        assertEquals(0, api.statusCalls)
        repo.reconnect()
        runCurrent()
        assertEquals(1, api.statusCalls)
        repo.release()
        advanceTimeBy(2_001L)
        assertEquals(2, api.statusCalls)
        repo.release()
        advanceTimeBy(10_000L)
        assertEquals(2, api.statusCalls)
        assertNull(repo.state.value.status)
    }

    @Test fun `slow lyrics do not block pause and mismatched song is retried`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Player().apply {
            playing = true
            track = Track(id = "b")
            fetchLyrics = { gate.await(); Lyrics("a", listOf(LyricLine(startTime = 1))) }
        }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        repo.pause()
        runCurrent()
        assertFalse(repo.state.value.status!!.value.isPlaying)
        assertTrue(repo.state.value.lyricsLoading)
        gate.complete(Unit)
        runCurrent()
        assertTrue(repo.state.value.lyrics.isEmpty())
        assertFalse(repo.state.value.lyricsLoading)
        api.fetchLyrics = { Lyrics("b", listOf(LyricLine(startTime = 4), LyricLine(startTime = 2)), LyricSource(wordTimed = true)) }
        repo.retryLyrics()
        runCurrent()
        assertEquals(listOf(2L, 4L), repo.state.value.lyrics.map { it.startTime })
        assertEquals(true, repo.state.value.wordTimed)
        api.track = Track(id = "c")
        advanceTimeBy(1_001L)
        assertTrue(repo.state.value.lyrics.isEmpty())
        assertNull(repo.state.value.wordTimed)
    }

    @Test fun `latest seek stays visible until its readback and supersedes queued seeks`() = runTest {
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        val api = Player().apply { beforeSeek = { if (position == 0L) first.await() else last.await() } }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        repo.seekTo(1_000)
        runCurrent()
        repo.seekTo(2_000)
        repo.seekTo(3_000)
        runCurrent()
        assertEquals(3_000L, repo.state.value.pendingSeekMs)
        assertEquals(0L, repo.state.value.status!!.value.position)
        first.complete(Unit)
        runCurrent()
        assertEquals(listOf("seek:1000", "seek:3000"), api.operations)
        assertEquals(3_000L, repo.state.value.pendingSeekMs)
        assertEquals(1_000L, repo.state.value.status!!.value.position)
        last.complete(Unit)
        runCurrent()
        assertNull(repo.state.value.pendingSeekMs)
        assertEquals(3_000L, repo.state.value.status!!.value.position)
    }

    @Test fun `track change drops queued seek and rejected seek restores sampled position`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Player().apply { track = Track(id = "a"); beforePlay = { gate.await() } }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        repo.play()
        runCurrent()
        repo.seekTo(7_000)
        api.track = Track(id = "b")
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("play"), api.operations)
        assertNull(repo.state.value.pendingSeekMs)
        api.beforeSeek = { throw SPlayerBusinessException("拒绝跳转") }
        repo.seekTo(9_000)
        runCurrent()
        assertNull(repo.state.value.pendingSeekMs)
        assertEquals(0L, repo.state.value.status!!.value.position)
        assertEquals("拒绝跳转", repo.state.value.message)
    }

    @Test fun `a repeated song at another queue index discards the earlier seek`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Player().apply { track = Track(id = "same"); currentIndex = 7 }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        api.beforeStatus = { gate.await() }
        repo.play()
        runCurrent()
        repo.seekTo(5_000)
        runCurrent()
        assertEquals(5_000L, repo.state.value.pendingSeekMs)
        api.currentIndex = 8
        gate.complete(Unit)
        runCurrent()
        assertNull(repo.state.value.pendingSeekMs)
        assertEquals(8, repo.state.value.status!!.value.currentIndex)
        assertEquals(listOf("play"), api.operations)
    }

    @Test fun `one lost poll keeps established media controls and the next failure goes offline`() = runTest {
        val api = Player().apply { playing = true }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        val last = repo.state.value.status
        api.beforeStatus = { throw IOException("transient") }
        advanceTimeBy(1_001L)
        assertEquals(Connection.Connected, repo.state.value.connection)
        assertEquals(last, repo.state.value.status)
        assertNull(repo.state.value.error)
        advanceTimeBy(500L)
        assertEquals(Connection.Failed, repo.state.value.connection)
        api.beforeStatus = {}
        advanceTimeBy(3_000L)
        assertEquals(Connection.Connected, repo.state.value.connection)
        assertNull(repo.state.value.error)
    }

    @Test fun `offline recovery clears failures and background avoids optional requests`() = runTest {
        var optional = 0
        val api = Player().apply {
            track = Track(id = "b")
            beforeStatus = { throw IOException("offline") }
            fetchQueue = { _, _ -> optional++; PlaybackQueue() }
            fetchLyrics = { optional++; Lyrics() }
        }
        val repo = repository { api }
        repo.setForeground(false)
        repo.acquire()
        runCurrent()
        assertEquals(Connection.Connecting, repo.state.value.connection)
        advanceTimeBy(501L)
        assertEquals(Connection.Failed, repo.state.value.connection)
        api.beforeStatus = {}
        advanceTimeBy(3_000L)
        assertEquals(Connection.Connected, repo.state.value.connection)
        assertEquals(0, optional)
        assertNull(repo.state.value.error)
        repo.setForeground(true)
        advanceTimeBy(4_001L)
        assertEquals(2, optional)
    }

    @Test fun `empty queue pages are retryable and search shares visible page requests`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var secondPageCalls = 0
        val api = Player().apply {
            fetchQueue = { offset, limit ->
                if (offset == 100) { secondPageCalls++; gate.await() }
                val tracks = if (offset == 100 && secondPageCalls == 1) emptyList() else
                    (offset until minOf(offset + limit, 105)).map { Track(id = "$it", title = "Song $it") }
                PlaybackQueue(tracks, total = 105, currentIndex = 1, offset = offset)
            }
        }
        val repo = repository { api }
        repo.acquire()
        runCurrent()
        repo.ensureQueueLoaded(104)
        repo.ensureQueueLoaded(102)
        repo.searchQueue("103")
        advanceTimeBy(300L)
        assertEquals(1, secondPageCalls)
        gate.complete(Unit)
        runCurrent()
        assertEquals(setOf(1), repo.state.value.queue.failedPages)
        assertTrue(repo.state.value.queue.loadingPages.isEmpty())
        assertFalse(repo.state.value.queueSearch.loading)
        repo.searchQueue("103")
        advanceTimeBy(300L)
        assertEquals(2, secondPageCalls)
        assertTrue(repo.state.value.queue.failedPages.isEmpty())
        assertEquals(103, repo.state.value.queueSearch.hits.single().first)
        assertEquals(105, repo.state.value.queueSearch.scanned)
    }

    @Test fun `probe and invalid input leave active session and successful history untouched`() = runTest {
        val real = Player()
        val wrong = Player().apply { product = "Other" }
        val repo = repository { if ("wrong" in it) wrong else real }
        repo.acquire()
        runCurrent()
        val snapshot = repo.state.value
        val saved = repo.settings.current
        repo.setBaseUrl("device:0")
        assertTrue(repo.testConnection("other.local").contains("连接正常"))
        assertTrue(repo.testConnection("wrong.local").contains("不是 SPlayer"))
        assertEquals(0, wrong.statusCalls)
        assertEquals(snapshot, repo.state.value)
        assertEquals(saved, repo.settings.current)
        assertTrue(real.operations.isEmpty())
        repo.setBaseUrl("wrong.local")
        advanceTimeBy(501L)
        assertEquals(Connection.Failed, repo.state.value.connection)
        assertEquals(saved.recentServers, repo.settings.current.recentServers)
    }

    @Test fun `manual discovery lists normalized choices and does not switch`() = runTest {
        val repo = repository(discover = { listOf("desk", "DESK:14558", "laptop", "invalid:") }) { Player() }
        repo.acquire()
        repo.discover()
        runCurrent()
        assertEquals(listOf("http://desk:14558", "http://laptop:14558"), repo.state.value.discovered)
        assertEquals(SPlayerApi.DEFAULT_BASE_URL, repo.state.value.baseUrl)
        repo.setBaseUrl(repo.state.value.discovered.last())
        runCurrent()
        assertTrue(repo.state.value.discovered.isEmpty())
        assertEquals("http://laptop:14558", repo.settings.current.recentServers.first())
    }

    @Test fun `automatic connection chooses only a unique first device and never replaces it`() = runTest {
        val offline = Player().apply { beforeStatus = { throw IOException("offline") } }
        val known = Player()
        var answers = listOf("desk", "laptop")
        val repo = repository(autoDiscover = true, discover = { answers }) {
            if ("desk" in it) known else offline
        }
        repo.acquire()
        advanceTimeBy(501)
        assertEquals(2, repo.state.value.discovered.size)
        assertEquals(SPlayerApi.DEFAULT_BASE_URL, repo.settings.current.baseUrl)
        answers = listOf("desk")
        repo.reconnect()
        advanceTimeBy(501)
        assertEquals(Connection.Connected, repo.state.value.connection)
        assertEquals("http://desk:14558", repo.settings.current.baseUrl)
        answers = listOf("laptop")
        known.beforeStatus = { throw IOException("offline") }
        repo.reconnect()
        advanceTimeBy(501)
        assertEquals(Connection.Failed, repo.state.value.connection)
        assertEquals("http://desk:14558", repo.settings.current.baseUrl)
        assertEquals(listOf("http://laptop:14558"), repo.state.value.discovered)
    }

    @Test fun `recent list is unique bounded and not rewritten on ordinary polls`() = runTest {
        val repo = repository { Player() }
        repo.acquire()
        for (i in listOf(1, 2, 3, 4, 5, 6, 3)) {
            repo.setBaseUrl("desk$i")
            runCurrent()
        }
        assertEquals(listOf(3, 6, 5, 4, 2).map { "http://desk$it:14558" }, repo.settings.current.recentServers)
        repo.settings.update { it.copy(recentServers = emptyList()) }
        advanceTimeBy(4_100)
        assertTrue(repo.settings.current.recentServers.isEmpty())
    }
}
