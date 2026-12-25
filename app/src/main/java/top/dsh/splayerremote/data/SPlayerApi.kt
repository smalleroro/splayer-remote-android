package top.dsh.splayerremote.data

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * SPlayer 外部 API 的抽象。
 *
 * 抽出接口不是为了「面向接口编程」这句口号，是为了**能测**：
 * 之前 SPlayerApi 是 final class，ViewModel 里直接 new，
 * 于是断连容忍、失败分层、指令转发这些逻辑一行都测不了。
 */
interface SPlayerApi {

    suspend fun info(): ServerInfo
    suspend fun status(): PlaybackStatus
    suspend fun queue(offset: Int, limit: Int): PlaybackQueue
    suspend fun nowPlaying(): NowPlaying
    suspend fun lyrics(): Lyrics

    suspend fun play(): OkResponse
    suspend fun pause(): OkResponse
    suspend fun stop(): OkResponse
    suspend fun next(): OkResponse
    suspend fun prev(): OkResponse
    suspend fun seek(positionMs: Long): OkResponse
    suspend fun setVolume(volume: Float): OkResponse
    suspend fun toggleLike(): OkResponse

    /** 播放/暂停切换：查当前状态后决定发哪条指令 */
    suspend fun togglePlayPause(): OkResponse

    companion object {
        /** 默认地址：手机本机回环。连电脑时由用户改成内网 IP */
        const val DEFAULT_BASE_URL = "http://127.0.0.1:14558"

        /** 端口，供自动发现复用 */
        const val DEFAULT_PORT = 14558

        // 先检查原始输入：HttpUrl 本身会容忍反斜杠、空端口，并折叠 /./ 和 /../。
        private val baseUrlPattern = Regex(
            """(?:(https?)://)?(\[[0-9a-f:.]+\]|[a-z0-9.-]+)(?::([0-9]+))?/?""",
        )
        private val hostLabel = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")

        /** 校验手动输入的服务器地址；无效时不应保存或尝试连接。 */
        fun parseBaseUrl(raw: String): String? {
            val match = baseUrlPattern.matchEntire(raw.trim().lowercase()) ?: return null
            val (protocol, host, port) = match.destructured
            val scheme = protocol.ifEmpty { "http" }
            val portSuffix = when {
                port.isNotEmpty() -> {
                    val number = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                    ":$number"
                }
                scheme == "http" -> ":$DEFAULT_PORT"
                else -> ""
            }
            // 交给实际发请求的解析器验证 IPv6、规范化主机名；不做 DNS 查询。
            val url = "$scheme://$host$portSuffix".toHttpUrlOrNull() ?: return null
            val canonicalHost = when {
                ':' in url.host -> "[${url.host}]"
                isValidHost(url.host) -> url.host
                else -> return null
            }
            // HttpUrl.toString() 会省略显式的 :80，再次读取时就会误补 :14558。
            return "$scheme://$canonicalHost$portSuffix"
        }

        private fun isValidHost(host: String): Boolean {
            if (host.length > 253) return false
            val labels = host.split('.')
            if (host.all { it in '0'..'9' || it == '.' }) {
                // 拒绝短写、前导零以及超出范围的 IPv4，避免被解释成另一台设备。
                return labels.size == 4 && labels.all { part ->
                    val octet = part.toIntOrNull() ?: return false
                    octet in 0..255 && octet.toString() == part
                }
            }
            return labels.all(hostLabel::matches)
        }

        /** 读取旧偏好时容错；手动提交地址应使用 parseBaseUrl。 */
        fun normalizeBaseUrl(raw: String): String = parseBaseUrl(raw) ?: DEFAULT_BASE_URL
    }
}

/** 只认 /api/info 的产品名，不对整个响应做子串匹配。 */
fun ServerInfo.isSPlayer(): Boolean = when (name.trim().lowercase()) {
    "splayer", "splayer-next", "splayer next" -> true
    else -> false
}

/** HTTP 层拿到非 2xx */
class SPlayerHttpException(val code: Int, message: String) : IOException(message)

/**
 * 服务端回了 200，但业务上拒绝了。
 *
 * 与传输失败要分开处理：网络断了要改连接状态，
 * 而「这首歌唱不了」只是这一次操作失败，不该把界面刷成离线。
 */
class SPlayerBusinessException(message: String) : IOException(message)

/**
 * 真实实现：走 OkHttp 调 SPlayer 的 14 个公开端点。
 *
 * 只封装官方文档里写明的接口，不做推测性调用。
 */
class HttpSPlayerApi(
    private val baseUrl: String,
    private val client: OkHttpClient = defaultClient,
) : SPlayerApi {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private fun url(path: String): String = baseUrl.trimEnd('/') + path

    private suspend fun <T> get(path: String, deserializer: DeserializationStrategy<T>): T =
        execute(Request.Builder().url(url(path)).get().build(), deserializer)

    private suspend fun post(
        path: String,
        body: JsonObject?,
        deserializer: DeserializationStrategy<OkResponse>,
    ): OkResponse {
        val payload = (body ?: buildJsonObject { }).toString().toByteArray()
        val request = Request.Builder()
            .url(url(path))
            .post(object : RequestBody() {
                // 切歌和喜欢不可重放；即使收到 307/308 或带 Retry-After: 0 的 503 也只发一次。
                override fun isOneShot() = true
                override fun contentType() = JSON_MEDIA
                override fun contentLength() = payload.size.toLong()
                override fun writeTo(sink: BufferedSink) { sink.write(payload) }
            })
            .build()
        val result = execute(request, deserializer)
        // 200 也可能带 {"ok":false}，之前完全没检查，指令静默失败还当成功
        if (!result.ok) {
            throw SPlayerBusinessException(result.error ?: "服务端拒绝了该操作")
        }
        return result
    }

    /** 切换设备、离开页面时释放正在等待的连接。已经送达的指令不能撤回，也不重放。 */
    private suspend fun <T> execute(request: Request, deserializer: DeserializationStrategy<T>): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    // 留在 OkHttp 工作线程读取和解析，关闭响应后再恢复主线程会话。
                    val result = try {
                        response.use {
                            if (!continuation.isActive) return
                            Result.success(decode(it, deserializer))
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    private fun <T> decode(response: Response, deserializer: DeserializationStrategy<T>): T {
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val message = runCatching {
                json.parseToJsonElement(text).let { element ->
                    (element as? JsonObject)?.get("error")?.jsonPrimitive?.content
                }
            }.getOrNull()
            throw SPlayerHttpException(response.code, message ?: "HTTP ${response.code}")
        }
        return json.decodeFromString(deserializer, text)
    }

    // ---------------------------------------------------------------- 查询

    override suspend fun info(): ServerInfo = get("/api/info", ServerInfo.serializer())

    override suspend fun status(): PlaybackStatus = get("/api/status", PlaybackStatus.serializer())

    override suspend fun queue(offset: Int, limit: Int): PlaybackQueue =
        get("/api/queue?offset=$offset&limit=$limit", PlaybackQueue.serializer())

    override suspend fun nowPlaying(): NowPlaying = get("/api/now-playing", NowPlaying.serializer())

    override suspend fun lyrics(): Lyrics = get("/api/lyrics", Lyrics.serializer())

    // ---------------------------------------------------------------- 控制

    override suspend fun play(): OkResponse = post("/api/play", null, OkResponse.serializer())

    override suspend fun pause(): OkResponse = post("/api/pause", null, OkResponse.serializer())

    override suspend fun stop(): OkResponse = post("/api/stop", null, OkResponse.serializer())

    override suspend fun next(): OkResponse = post("/api/next", null, OkResponse.serializer())

    override suspend fun prev(): OkResponse = post("/api/prev", null, OkResponse.serializer())

    override suspend fun seek(positionMs: Long): OkResponse = post(
        "/api/seek",
        buildJsonObject { put("positionMs", JsonPrimitive(positionMs)) },
        OkResponse.serializer(),
    )

    override suspend fun setVolume(volume: Float): OkResponse = post(
        "/api/volume",
        buildJsonObject { put("volume", JsonPrimitive(volume.coerceIn(0f, 1f))) },
        OkResponse.serializer(),
    )

    /** 切换当前曲目的喜欢状态；返回体只有 { ok: true }，新状态要回读 now-playing.liked */
    override suspend fun toggleLike(): OkResponse =
        post("/api/toggle-like", null, OkResponse.serializer())

    override suspend fun togglePlayPause(): OkResponse {
        val current = status()
        return if (current.isPlaying) pause() else play()
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .callTimeout(8, TimeUnit.SECONDS)
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
