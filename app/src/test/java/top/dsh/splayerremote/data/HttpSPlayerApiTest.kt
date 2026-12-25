package top.dsh.splayerremote.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * 用 MockWebServer 验证真实客户端的解析与错误分层。
 *
 * 这一组测试针对的正是之前的两个静默 bug：
 *  - 200 但 `{"ok":false}` 被当成成功；
 *  - 400 的 `error` 字段没被读出来，界面只能看到裸 HTTP 码。
 */
class HttpSPlayerApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api() = HttpSPlayerApi(server.url("/").toString().trimEnd('/'))

    @Test
    fun `cancelling a pending request cancels the real HTTP call`() = runBlocking {
        val cancelled = AtomicBoolean()
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.set(true) }
        }).build()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val api = HttpSPlayerApi(server.url("/").toString(), client)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { api.lyrics() }
        try {
            assertEquals("/api/lyrics", server.takeRequest(3, TimeUnit.SECONDS)?.path)
        } finally {
            job.cancelAndJoin()
        }
        assertTrue(cancelled.get())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `parses status response`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"state":"playing","position":12000,"duration":240000,"volume":0.5,
                   "isFinished":false,"currentIndex":3}"""
            )
        )

        val status = api().status()

        assertEquals("playing", status.state)
        assertEquals(12_000L, status.position)
        assertEquals(240_000L, status.duration)
        assertEquals(0.5f, status.volume, 0.001f)
        assertEquals(3, status.currentIndex)
        assertTrue(status.isPlaying)
    }

    @Test
    fun `unknown fields do not break parsing`() = runTest {
        // 音源字段不齐是常态，多出来的字段不该让整次解析失败
        server.enqueue(
            MockResponse().setBody(
                """{"state":"paused","position":0,"duration":0,"volume":1,
                   "isFinished":false,"currentIndex":-1,"futureField":"x"}"""
            )
        )
        val status = api().status()
        assertEquals("paused", status.state)
    }

    @Test
    fun `business failure is raised when ok is false`() = runTest {
        server.enqueue(MockResponse().setBody("""{"ok":false,"error":"曲目不可播放"}"""))
        try {
            api().next()
            fail("应当抛出 SPlayerBusinessException")
        } catch (e: SPlayerBusinessException) {
            assertEquals("曲目不可播放", e.message)
        }
    }

    @Test
    fun `non-idempotent command is not replayed on retry-after zero`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))

        try {
            api().toggleLike()
            fail("不应重试切换喜欢状态")
        } catch (e: SPlayerHttpException) {
            assertEquals(503, e.code)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `redirect must not repeat next command`() = runTest {
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", "/elsewhere"))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))

        try {
            api().next()
            fail("不应重放切歌指令")
        } catch (e: SPlayerHttpException) {
            assertEquals(307, e.code)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `http error carries server message`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"error":"positionMs required"}""")
        )
        try {
            api().seek(-1)
            fail("应当抛出 SPlayerHttpException")
        } catch (e: SPlayerHttpException) {
            assertEquals(400, e.code)
            assertEquals("positionMs required", e.message)
        }
    }

    @Test
    fun `seek sends positionMs json body`() = runTest {
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        api().seek(42_000)

        val request = server.takeRequest()
        assertEquals("/api/seek", request.path)
        val body = request.body.readUtf8()
        assertTrue("请求体应包含 positionMs，实际 $body", body.contains("\"positionMs\":42000"))
    }

    @Test
    fun `volume is clamped into range`() = runTest {
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        api().setVolume(1.5f)

        val body = server.takeRequest().body.readUtf8()
        assertTrue("音量应被夹到 1.0，实际 $body", body.contains("\"volume\":1.0"))
    }

    @Test
    fun `lyrics are parsed with word timings`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"trackId":"1","lyric":[{"words":[{"word":"a","startTime":0,"endTime":100}],
                   "translatedLyric":"甲","startTime":0,"endTime":100}],
                   "source":{"source":"online","format":"ttml","platform":"netease","wordTimed":true},
                   "lyricOffsetMs":0}"""
            )
        )
        val lyrics = api().lyrics()
        assertEquals(1, lyrics.lyric.size)
        assertEquals("a", lyrics.lyric[0].text)
        assertEquals("甲", lyrics.lyric[0].translatedLyric)
        assertEquals("ttml", lyrics.source?.format)
    }

    @Test
    fun `base url normalization`() {
        assertEquals("http://1.2.3.4:14558", SPlayerApi.normalizeBaseUrl("1.2.3.4:14558"))
        assertEquals("http://1.2.3.4:14558", SPlayerApi.normalizeBaseUrl("http://1.2.3.4:14558/"))
        assertEquals(SPlayerApi.DEFAULT_BASE_URL, SPlayerApi.normalizeBaseUrl("   "))
    }

    @Test
    fun `toggle like posts to toggle-like endpoint`() = runTest {
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))

        val result = api().toggleLike()

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/toggle-like", request.path)
        assertTrue(result.ok)
    }

    @Test
    fun `now playing parses liked flag`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"track":{"id":"1","title":"t"},"position":0,"playing":false,"state":"paused",
                   "speed":1,"liked":true,"lyricAvailable":false,"lyricLineCount":0}"""
            )
        )

        assertTrue(api().nowPlaying().liked)
    }
}

/** 纯输入校验：不启动服务器，也不需要地址实际可解析。 */
class SPlayerAddressTest {
    @Test
    fun `canonical addresses keep protocol and port on repeated normalization`() {
        val cases = mapOf(
            "  192.168.1.2  " to "http://192.168.1.2:14558",
            "HTTP://Desk-Top.LOCAL/" to "http://desk-top.local:14558",
            "localhost" to "http://localhost:14558",
            "my-pc:1/" to "http://my-pc:1",
            "my-pc:80" to "http://my-pc:80",
            "http://my-pc:443" to "http://my-pc:443",
            "HTTPS://My-PC/" to "https://my-pc",
            "https://my-pc:443/" to "https://my-pc:443",
            "https://my-pc:80" to "https://my-pc:80",
            "[::1]" to "http://[::1]:14558",
            "http://[2001:0DB8::1]:65535/" to "http://[2001:db8::1]:65535",
            "https://[::1]/" to "https://[::1]",
        )
        for ((input, expected) in cases) {
            assertEquals(input, expected, SPlayerApi.parseBaseUrl(input))
            assertEquals(input, expected, SPlayerApi.normalizeBaseUrl(input))
            assertEquals(input, expected, SPlayerApi.parseBaseUrl(expected))
            assertEquals(input, expected, SPlayerApi.normalizeBaseUrl(expected))
        }
    }

    @Test
    fun `invalid user addresses are rejected but corrupt preferences fall back`() {
        val invalid = listOf(
            "", "  ", "http://", ":14558", "/", "//host", "http:///host", "http:/host",
            "ftp://host", "ws://host:14558", "https://http://host", "file:///tmp",
            "my pc", "my\npc", "a..b", ".host", "-host", "host-", "a_b", "x".repeat(64),
            "192.168.1", "0.0.0.0.0", "10.0.0.256", "01.2.3.4", "12345", "127.0.0.1.",
            "::1", "2001:db8::1:80", "[::1", "[127.0.0.1]", "[1::2::3]", "[::g]",
            "host:", "host:+80", "host:-1", "host:0", "host:65536", "host:9999999999999",
            "host:abc", "host:80:80", "[::1]:", "https://host: 443",
            "host/path", "host//", "host/.", "host/../", "host\\path", "host/%2e",
            "http://user:pass@host", "https://@host", "user@host", "host?", "host/?x=y",
            "host#", "host/#fragment", "host%2Fname", "http://%68ost",
        )
        for (input in invalid) {
            assertNull(input, SPlayerApi.parseBaseUrl(input))
            assertEquals(input, SPlayerApi.DEFAULT_BASE_URL, SPlayerApi.normalizeBaseUrl(input))
        }
    }

    @Test
    fun `only SPlayer product names identify a server`() {
        for (name in listOf("SPlayer", " SPlayer-Next ", "splayer next", "SPLAYER-NEXT")) {
            assertTrue(name, ServerInfo(name).isSPlayer())
        }
        for (name in listOf("", "Player", "NotSPlayer", "SPlayerFake", "SPlayer-Other", "My SPlayer-Next")) {
            assertFalse(name, ServerInfo(name, version = "SPlayer-Next").isSPlayer())
        }
    }
}
