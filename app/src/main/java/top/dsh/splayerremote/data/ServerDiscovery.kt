package top.dsh.splayerremote.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * 局域网内自动发现 SPlayer 外部 API。
 *
 * 用户装好 App 后不该被"服务器地址"卡住——让他去电脑上查 IP 再手输，
 * 这是最烦的一步。这里直接扫本机所在 /24 网段，
 * 谁在 14558 上回了 SPlayer 的 /api/info，就是它。
 *
 * 调用方（SessionRepository）负责节流：扫码一次不便宜，不能每轮失败都扫。
 */
object ServerDiscovery {

    private const val CONCURRENCY = 64
    private const val CONNECT_TIMEOUT_MS = 250

    /** 读响应时的上限，防止对面是别的服务时读进大量数据 */
    private const val MAX_RESPONSE_BYTES = 4 * 1024

    /** 返回所有匹配的播放器，不用响应先后替用户决定要控制哪台。 */
    suspend fun discover(): List<String> = withContext(Dispatchers.IO) {
        val port = SPlayerApi.DEFAULT_PORT
        val localIp = findLocalIpv4() ?: return@withContext emptyList()
        val prefix = localIp.substringBeforeLast('.')
        val candidates = (1..254).map { "$prefix.$it" }

        coroutineScope {
            candidates.chunked(CONCURRENCY).flatMap { batch ->
                batch
                    .map { host ->
                        async(Dispatchers.IO) { if (probe(host, port)) "http://$host:$port" else null }
                    }
                    .awaitAll()
                    .filterNotNull()
            }
        }
    }

    /** TCP 通了还要确认对面真是 SPlayer，避免误判成别的服务 */
    private fun probe(host: String, port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = CONNECT_TIMEOUT_MS
                val request = "GET /api/info HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(request.toByteArray())
                socket.getOutputStream().flush()

                // 读前 4KB 就够判断，不把整段响应读进来
                val buffer = ByteArray(MAX_RESPONSE_BYTES)
                val input = socket.getInputStream()
                var used = 0
                while (used < buffer.size) {
                    val read = input.read(buffer, used, buffer.size - used)
                    if (read <= 0) break
                    used += read
                }
                val text = String(buffer, 0, used, Charsets.UTF_8)
                val body = text.substringAfter("\r\n\r\n", "")
                val json = body.substringAfter('{', "").substringBeforeLast('}', "")
                text.substringBefore("\r\n").contains(" 200 ") && json.isNotBlank() &&
                    infoJson.decodeFromString(ServerInfo.serializer(), "{$json}").isSPlayer()
            }
        } catch (e: Exception) {
            false
        }
    }

    private val infoJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    /** 取当前 WLAN 的 IPv4 地址，排除回环与虚拟网卡 */
    private fun findLocalIpv4(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces()
                ?.toList()
                .orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .filter { name ->
                    val n = name.name.lowercase()
                    n.startsWith("wlan") || n.startsWith("eth")
                }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { addr ->
                    val host = addr.hostAddress ?: return@firstOrNull false
                    !host.startsWith("127.") && !host.startsWith("169.254.")
                }
                ?.hostAddress
        } catch (e: Exception) {
            null
        }
    }
}
