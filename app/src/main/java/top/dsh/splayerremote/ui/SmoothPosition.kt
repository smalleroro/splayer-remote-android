package top.dsh.splayerremote.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import top.dsh.splayerremote.data.PlaybackStatus
import top.dsh.splayerremote.data.Sample
import top.dsh.splayerremote.domain.Clock
import top.dsh.splayerremote.domain.MonotonicClock
import top.dsh.splayerremote.domain.PlaybackInterpolation
import top.dsh.splayerremote.domain.PositionAnchor

/** 时间只由进度条和当前歌词订阅。暂停、拖动、失联超时均停止请求帧。 */
@Composable
fun rememberSmoothPosition(
    status: Sample<PlaybackStatus>?,
    speed: Float,
    isSeeking: Boolean,
    seekPreviewMs: Long,
    clock: Clock = MonotonicClock,
): State<Long> {
    val position = remember { mutableLongStateOf(status?.value?.position ?: 0L) }
    LaunchedEffect(status, speed, isSeeking, seekPreviewMs, clock) {
        if (isSeeking) {
            position.longValue = seekPreviewMs
            return@LaunchedEffect
        }
        val value = status?.value
        if (value == null) {
            position.longValue = 0L
            return@LaunchedEffect
        }
        // fetchedAt 是请求和响应的中点，不能把退出拖动/设置页的时间当作新样本。
        val anchor = PositionAnchor(value.position, status.fetchedAt, value.isPlaying, speed)
        while (true) {
            val now = clock.now()
            val current = PlaybackInterpolation.estimate(anchor, now, value.duration)
            position.longValue = current
            if (!anchor.playing || now - anchor.atMs >= PlaybackInterpolation.MAX_EXTRAPOLATE_MS ||
                (value.duration > 0L && current >= value.duration)) break
            withFrameNanos { }
        }
    }
    return position
}
