package top.dsh.splayerremote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import top.dsh.splayerremote.data.AppSettings
import top.dsh.splayerremote.data.PlaybackStatus
import top.dsh.splayerremote.data.Sample
import top.dsh.splayerremote.data.Track
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationFramesTest {
    private val prefs = MutableStateFlow(AppSettings())
    private val states = MutableStateFlow(SessionState(
        baseUrl = "http://desk:14558", connection = Connection.Connected,
        track = Track(id = "1", title = "First", cover = "art"),
        status = Sample(PlaybackStatus(state = "playing", position = 100), 0),
    ))
    private val frames = mutableListOf<MediaFrame<String>?>()

    @Test fun `a slow cover does not delay pause or restart on each sample`() = runTest {
        val gate = CompletableDeferred<String>()
        var loads = 0
        backgroundScope.launch {
            mediaFrames(states, prefs) { loads++; gate.await() }.collect { frames += it }
        }
        runCurrent()
        val playing = frames.single()!!
        assertNull(playing.cover)
        states.value = states.value.copy(status = Sample(PlaybackStatus(state = "paused", position = 200), 100))
        runCurrent()
        val paused = frames.last()!!
        assertFalse(paused.sample!!.value.isPlaying)
        assertFalse(playing.sameNotification(paused))
        assertTrue(playing.sameMetadata(paused))
        assertNull(paused.cover)
        gate.complete("image")
        runCurrent()
        assertEquals(1, loads)
        assertEquals(paused.copy(cover = "image"), frames.last())
        assertFalse(paused.sameMetadata(frames.last()!!))
        states.value = states.value.copy(queue = QueueState(total = 100), lyricsLoading = true)
        runCurrent()
        assertEquals(3, frames.size)
        prefs.value = prefs.value.copy(notificationCover = false)
        runCurrent()
        assertNull(frames.last()!!.cover)
        prefs.value = prefs.value.copy(persistentNotification = false)
        runCurrent()
        assertNull(frames.last())
    }

    @Test fun `changing host or song removes stale art and cancels obsolete downloads`() = runTest {
        var loads = 0
        var cancelled = false
        backgroundScope.launch {
            mediaFrames(states, prefs) { url ->
                if (++loads == 2) try { awaitCancellation() } finally { cancelled = true }
                "image:$url"
            }.collect { frames += it }
        }
        runCurrent()
        assertEquals("image:art", frames.last()!!.cover)
        states.value = states.value.copy(baseUrl = "http://laptop:14558")
        runCurrent()
        assertNull(frames.last()!!.cover)
        states.value = states.value.copy(track = Track(id = "2", cover = "second"))
        runCurrent()
        assertTrue(cancelled)
        assertEquals("image:second", frames.last()!!.cover)
        assertFalse(frames.filterNotNull().any { it.baseUrl.contains("laptop") && it.cover == "image:art" })
    }

    @Test fun `cover retry is delayed even during polling and stops on disconnect`() = runTest {
        var attempts = 0
        backgroundScope.launch {
            mediaFrames<String>(states, prefs) { attempts++; throw IOException("slow server") }
                .collect { frames += it }
        }
        runCurrent()
        states.value = states.value.copy(speed = 2f)
        advanceTimeBy(14_999)
        assertEquals(1, attempts)
        assertEquals(2f, frames.last()!!.speed)
        advanceTimeBy(2)
        assertEquals(2, attempts)
        states.value = states.value.copy(connection = Connection.Failed)
        advanceTimeBy(45_000)
        assertFalse(frames.last()!!.online)
        assertEquals(2, attempts)
    }

    @Test fun `progress throttling does not hide paused seeks or different tracks with same id`() {
        fun frame(position: Long, mode: String = "playing") = MediaFrame<String>(
            states.value.baseUrl, Connection.Connected, null, states.value.track,
            Sample(PlaybackStatus(state = mode, position = position), position), 1f, null,
        )
        assertTrue(frame(0).sameNotification(frame(4_999)))
        assertFalse(frame(0).sameNotification(frame(5_000)))
        assertFalse(frame(0, "paused").sameNotification(frame(200, "paused")))
        assertFalse(frame(0).sameNotification(frame(0).copy(track = Track(id = "1", title = "New"))))
    }
}
