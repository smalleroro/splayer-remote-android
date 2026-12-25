package top.dsh.splayerremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * 常驻通知服务。
 *
 * 它的职责只有两件：把会话状态渲染成通知、把通知按钮转成会话指令。
 * **它不再自己轮询**——之前 ViewModel 和本服务各建一个 SPlayerApi、
 * 各自发请求，造成重复流量、断连判定不一致、改地址后通知还连旧机器。
 */
class RemoteService : Service() {

    // 与服务生命周期和媒体按钮回调同线程。网络与位图解码只在 OkHttp 的工作线程执行。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var session: SessionRepository

    /** 绑定到系统锁屏/蓝牙控制的 framework MediaSession；不引入 Media3。 */
    private lateinit var mediaSession: MediaSession

    /** 封面下载用短超时的独立客户端，避免拖住通知更新 */
    private val imageClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    override fun onCreate() {
        super.onCreate()
        session = applicationContext.session
        createChannel()

        mediaSession = MediaSession(this, "SPlayerRemote").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = session.play()
                override fun onPause() = session.pause()
                override fun onStop() = session.stopPlayback()
                override fun onSkipToNext() = session.next()
                override fun onSkipToPrevious() = session.prev()
                override fun onSeekTo(pos: Long) = session.seekTo(pos.coerceAtLeast(0L))
            })
            setSessionActivity(openAppIntent())
            // Android 8.0 起默认处理媒体按键和传输控制。离线时不抢占其它播放器的按键。
            isActive = false
        }

        // 先把占位通知挂上去，startForeground 必须尽快调用
        startForeground(NOTIFICATION_ID, buildPlaceholder())

        // 服务存活期间保持轮询
        session.acquire()

        scope.launch {
            var previous: MediaFrame<Bitmap>? = null
            mediaFrames(session.state, session.settings.settings, ::loadCover).collect { frame ->
                if (frame == null) {
                    stopSelf()
                    return@collect
                }
                val old = previous
                updateMediaSession(frame, old == null || !frame.sameMetadata(old))
                if (old == null || !frame.sameNotification(old)) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(frame))
                }
                previous = frame
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!session.settings.current.persistentNotification) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // 换机时已经显示在系统里的旧按钮不能操作新设备。
        val target = intent?.getStringExtra(EXTRA_TARGET)
        if (target != null && target != session.state.value.baseUrl) return START_STICKY
        when (intent?.action) {
            // 播放/暂停使用显式指令，不依赖通知生成时的旧状态；
            // 这样即使通知在轮询间隔内滞后，也不会把目标状态反转。
            ACTION_PLAY -> session.play()
            ACTION_PAUSE -> session.pause()
            // 保留旧 action 兼容已经发出的 PendingIntent。
            ACTION_PLAY_PAUSE -> session.togglePlayPause()
            ACTION_NEXT -> session.next()
            ACTION_PREV -> session.prev()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
        session.release()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 通知渲染

    private fun buildNotification(state: MediaFrame<Bitmap>): Notification {
        val track = state.track
        val status = state.sample?.value
        val cover = state.cover
        val isPlaying = status?.isPlaying == true
        val connected = state.online
        val title = when (state.connection) {
            Connection.Connected -> track?.title.orEmpty().ifBlank { "SPlayer 遥控器" }
            Connection.Connecting -> "正在连接 SPlayer…"
            Connection.Failed -> "连接中断 · 正在重连"
            Connection.Unknown -> "尚未连接到 SPlayer"
        }
        val subtitle = when {
            !connected -> "点按打开遥控器"
            else -> track?.artists?.joinToString(" / ") { it.name }.orEmpty().ifBlank { "已连接" }
        }

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (!connected) return builder.build()
        if (cover != null) builder.setLargeIcon(cover)
        val duration = state.duration
        if (duration > 0L) {
            val progress = (((status?.position ?: 0L).toFloat() / duration) * 1000)
                .toInt().coerceIn(0, 1000)
            builder.setProgress(1000, progress, false)
        }

        val playPause = if (isPlaying) {
            action(state.baseUrl, ACTION_PAUSE, android.R.drawable.ic_media_pause, "暂停")
        } else {
            action(state.baseUrl, ACTION_PLAY, android.R.drawable.ic_media_play, "播放")
        }
        builder.addAction(action(state.baseUrl, ACTION_PREV, android.R.drawable.ic_media_previous, "上一首"))
        builder.addAction(playPause)
        builder.addAction(action(state.baseUrl, ACTION_NEXT, android.R.drawable.ic_media_next, "下一首"))

        builder.setCategory(Notification.CATEGORY_TRANSPORT)
        builder.setStyle(
            Notification.MediaStyle()
                .setMediaSession(mediaSession.sessionToken)
                .setShowActionsInCompactView(0, 1, 2)
        )
        return builder.build()
    }

    private fun buildPlaceholder(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SPlayer 遥控器")
            .setContentText("正在准备…")
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "遥控器",
            // 播放控制类通知用 LOW：常驻但不吵，不弹横幅
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "SPlayer 遥控器的常驻播放控制"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** 换歌、关闭封面或停止服务时同时取消真实网络请求。 */
    private suspend fun loadCover(url: String): Bitmap? = suspendCancellableCoroutine { continuation ->
        val call = imageClient.newCall(Request.Builder().url(url).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { continuation.resume(null) }
            override fun onResponse(call: Call, response: Response) {
                val image = try {
                    response.use { if (continuation.isActive) decodeCover(it) else null }
                } catch (_: Exception) {
                    null
                }
                continuation.resume(image)
            }
        })
    }

    private fun decodeCover(response: Response): Bitmap? {
        val body = response.body ?: return null
        if (!response.isSuccessful || body.contentLength() > MAX_COVER_BYTES) return null
        val output = ByteArrayOutputStream(32 * 1024)
        val buffer = ByteArray(16 * 1024)
        val input = body.byteStream()
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_COVER_BYTES) return null
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        val longest = maxOf(options.outWidth, options.outHeight)
        while (longest > MAX_COVER_DIMENSION.toLong() * options.inSampleSize) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun updateMediaSession(state: MediaFrame<Bitmap>, metadataChanged: Boolean) {
        val statusSample = state.sample
        val status = statusSample?.value
        if (mediaSession.isActive != state.online) mediaSession.isActive = state.online
        val playbackState = when {
            state.connection != Connection.Connected || status == null -> PlaybackState.STATE_NONE
            status.isPlaying -> PlaybackState.STATE_PLAYING
            status.state == "paused" -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        val position = status?.position?.coerceAtLeast(0L) ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN
        val speed = if (state.online && status?.isPlaying == true) state.speed else 0f
        // The position came from this response sample. Use its monotonic timestamp as
        // the framework anchor instead of the later notification-render timestamp.
        val updateTime = statusSample?.fetchedAt ?: SystemClock.elapsedRealtime()
        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(if (!state.online) 0L else
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO,
                )
                .setState(playbackState, position, speed, updateTime)
                .build()
        )

        if (!metadataChanged) return
        val track = state.track
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, track?.title.orEmpty().ifBlank { "SPlayer 遥控器" })
            .putString(
                MediaMetadata.METADATA_KEY_ARTIST,
                track?.artists?.joinToString(" / ") { it.name }.orEmpty(),
            )
            .putString(MediaMetadata.METADATA_KEY_ALBUM, track?.album?.name.orEmpty())
        val duration = state.duration
        if (duration > 0L) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
        state.cover?.let { metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        mediaSession.setMetadata(metadata.build())
    }

    private fun action(target: String, action: String, icon: Int, title: String): Notification.Action {
        val intent = Intent(this, RemoteService::class.java).setAction(action)
            .putExtra(EXTRA_TARGET, target)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getService(this, target.hashCode(), intent, flags)
        return Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon),
            title,
            pending,
        ).build()
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val CHANNEL_ID = "splayer_remote_controls"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY_PAUSE = "top.dsh.splayerremote.PLAY_PAUSE"
        const val ACTION_PLAY = "top.dsh.splayerremote.PLAY"
        const val ACTION_PAUSE = "top.dsh.splayerremote.PAUSE"
        const val ACTION_NEXT = "top.dsh.splayerremote.NEXT"
        const val ACTION_PREV = "top.dsh.splayerremote.PREV"

        private const val MAX_COVER_BYTES = 4 * 1024 * 1024
        private const val MAX_COVER_DIMENSION = 512
        private const val EXTRA_TARGET = "notification_target"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RemoteService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RemoteService::class.java))
        }
    }
}
