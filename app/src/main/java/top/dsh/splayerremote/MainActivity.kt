package top.dsh.splayerremote

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import top.dsh.splayerremote.data.ThemeMode
import top.dsh.splayerremote.data.PlayerStyle
import top.dsh.splayerremote.ui.RemoteScreen
import top.dsh.splayerremote.ui.SettingsScreen

class MainActivity : ComponentActivity() {

    private lateinit var session: SessionRepository

    /** 是否已申请过通知权限，避免每次回前台都弹 */
    private var permissionAsked = false

    /** 前台服务当前是否在跑，供设置页显示按钮状态 */
    private var serviceRunning by mutableStateOf(false)

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            permissionAsked = true
            // 无论授予与否都要起服务：服务本身能跑，只是通知不可见。
            // 之前被拒就不启动，导致"常驻控制"直接消失且没有任何提示。
            startServiceIfEnabled()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        session = applicationContext.session

        if (session.settings.current.persistentNotification) ensureNotificationPermission()

        setContent {
            val settings by session.settings.settings.collectAsState()
            val state by session.state.collectAsState()

            val darkTheme = isSystemInDarkTheme()
            val gold = settings.playerStyle == PlayerStyle.BlackGold
            val useDark = gold || when (settings.themeMode) {
                ThemeMode.System -> darkTheme
                ThemeMode.Dark -> true
                ThemeMode.Light -> false
            }
            val context = LocalContext.current
            LaunchedEffect(useDark) {
                val transparent = android.graphics.Color.TRANSPARENT
                val bar = if (useDark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, android.graphics.Color.DKGRAY)
                enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
            }
            val colorScheme = remember(context, gold, useDark, settings.oledBlack) { when {
                gold -> darkColorScheme(
                    primary = Color(0xFFEBC679), onPrimary = Color(0xFF342500),
                    primaryContainer = Color(0xFF503D18), onPrimaryContainer = Color(0xFFFFE1A5),
                    secondary = Color(0xFFD8C4A0), onSecondary = Color(0xFF382F1F),
                    secondaryContainer = Color(0xFF373022), onSecondaryContainer = Color(0xFFF6E3BD),
                    tertiaryContainer = Color(0xFF4C3226), onTertiaryContainer = Color(0xFFFFDBCB),
                    background = Color.Black, surface = Color.Black,
                    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF100F0D),
                    surfaceContainer = Color(0xFF181612), surfaceContainerHigh = Color(0xFF24211B),
                    surfaceContainerHighest = Color(0xFF302C26), surfaceVariant = Color(0xFF342E26),
                    onSurface = Color(0xFFF5EFE5), onSurfaceVariant = Color(0xFFD2C7B5),
                )
                useDark && settings.oledBlack -> darkColorScheme(
                    background = Color.Black,
                    surface = Color.Black,
                    surfaceVariant = Color(0xFF151515),
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                }
                useDark -> darkColorScheme()
                else -> lightColorScheme()
            } }

            var showSettings by rememberSaveable { mutableStateOf(false) }

            MaterialTheme(colorScheme = colorScheme) {
                Surface {
                    if (showSettings) {
                        SettingsScreen(
                            settings = settings,
                            onUpdate = { transform ->
                                val previous = session.settings.current.persistentNotification
                                session.settings.update(transform)
                                val enabled = session.settings.current.persistentNotification
                                if (enabled && !previous) {
                                    ensureNotificationPermission()
                                } else if (!enabled && previous) {
                                    RemoteService.stop(this)
                                    serviceRunning = false
                                }
                            },
                            onApplyBaseUrl = { session.setBaseUrl(it) },
                            onBack = { showSettings = false },
                            onDiscover = { session.discover() },
                            session = state,
                            onTest = session::testConnection,
                            serviceRunning = serviceRunning,
                            onStopService = {
                                RemoteService.stop(this)
                                serviceRunning = false
                                // 停掉服务等于关掉常驻通知，设置里同步反映
                                session.settings.update { it.copy(persistentNotification = false) }
                            },
                            notificationPermissionGranted = hasNotificationPermission(),
                        )
                    } else {
                        RemoteScreen(
                            state = state,
                            settings = settings,
                            onReconnect = { session.reconnect() },
                            onOpenSettings = { showSettings = true },
                            onTogglePlayPause = { session.togglePlayPause() },
                            onNext = { session.next() },
                            onPrev = { session.prev() },
                            onStop = { session.stopPlayback() },
                            onToggleLike = { session.toggleLike() },
                            onVolumeChange = { session.setVolume(it) },
                            onSeek = { session.seekTo(it) },
                            onLoadQueueIndex = { session.ensureQueueLoaded(it) },
                            onSearchQueue = { session.searchQueue(it) },
                            onRetryQueue = session::retryQueue,
                            onRetryLyrics = session::retryLyrics,
                            onToggleTranslation = { session.settings.update { it.copy(showTranslation = !it.showTranslation) } },
                            onConsumeMessage = { session.consumeMessage() },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        session.setForeground(true)
        session.acquire()
        // Activity 回到前台时把服务状态与持久化设置重新对齐；
        // 这也覆盖了服务被系统回收或设置页刚切回开启的情况。
        if (session.settings.current.persistentNotification) {
            startServiceIfEnabled()
        } else {
            serviceRunning = false
        }
    }

    override fun onStop() {
        super.onStop()
        session.setForeground(false)
        session.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 仅在用户主动退出（而非配置变更重建）时执行
        if (isFinishing && session.settings.current.stopServiceOnExit) {
            RemoteService.stop(this)
        }
    }

    // ---------------------------------------------------------------- 通知权限与服务

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    private fun ensureNotificationPermission() {
        if (hasNotificationPermission()) {
            startServiceIfEnabled()
            return
        }
        if (!permissionAsked) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startServiceIfEnabled()
        }
    }

    /** 用户开着「常驻通知」就拉起服务；关着就不拉 */
    private fun startServiceIfEnabled() {
        if (session.settings.current.persistentNotification) {
            RemoteService.start(this)
            serviceRunning = true
        }
    }
}
