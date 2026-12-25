package top.dsh.splayerremote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import top.dsh.splayerremote.data.AppSettings
import top.dsh.splayerremote.data.PlaybackStatus
import top.dsh.splayerremote.data.Sample
import top.dsh.splayerremote.data.Track

/** 系统媒体卡片只关心这些字段；歌词、队列逐页返回时不重复向系统提交位图。 */
internal data class MediaFrame<T : Any>(
    val baseUrl: String,
    val connection: Connection,
    val error: String?,
    val track: Track?,
    val sample: Sample<PlaybackStatus>?,
    val speed: Float,
    val cover: T?,
) {
    val online get() = connection == Connection.Connected
    val duration get() = sample?.value?.duration?.takeIf { it > 0 } ?: track?.duration ?: 0L

    fun sameMetadata(other: MediaFrame<T>) =
        track == other.track && duration == other.duration && cover === other.cover

    /** 系统进度锚点每次采样都更新，通知正文只在内容变化或跨 5 秒时刷新。 */
    fun sameNotification(other: MediaFrame<T>): Boolean {
        if (!sameMetadata(other) || baseUrl != other.baseUrl || connection != other.connection ||
            error != other.error || sample?.value?.state != other.sample?.value?.state) return false
        val interval = if (sample?.value?.isPlaying == true) 5_000L else 1L
        return sample?.value?.position?.div(interval) == other.sample?.value?.position?.div(interval)
    }
}

private data class CoverKey(val server: String, val url: String)

private fun SessionState.coverKey(settings: AppSettings): CoverKey? {
    if (!settings.notificationCover || !settings.persistentNotification || connection == Connection.Failed) return null
    val url = track?.cover?.takeIf { it.isNotBlank() } ?: track?.album?.cover?.takeIf { it.isNotBlank() }
    return url?.let { CoverKey(baseUrl, it) }
}

/** 下载只跟随图片地址，而不跟随每次播放采样。先发无图卡片，迟到的图片必须匹配当前设备及 URL。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T : Any> mediaFrames(
    states: StateFlow<SessionState>,
    settings: StateFlow<AppSettings>,
    load: suspend (String) -> T?,
): Flow<MediaFrame<T>?> {
    val artwork = combine(states, settings) { state, prefs -> state.coverKey(prefs) }
        .distinctUntilChanged()
        .transformLatest<CoverKey?, Pair<CoverKey, T>?> { key ->
            emit(null)
            if (key == null) return@transformLatest
            while (true) {
                val image = try {
                    load(key.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (image != null) {
                    emit(key to image)
                    return@transformLatest
                }
                delay(15_000L)
            }
        }
    return combine(states, settings, artwork) { state, prefs, result ->
        if (!prefs.persistentNotification) return@combine null
        val image = result?.takeIf { it.first == state.coverKey(prefs) }?.second
        MediaFrame(state.baseUrl, state.connection, state.error, state.track, state.status, state.speed, image)
    }.distinctUntilChanged()
}
