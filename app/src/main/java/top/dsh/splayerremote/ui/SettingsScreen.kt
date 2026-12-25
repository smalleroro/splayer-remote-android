package top.dsh.splayerremote.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.dsh.splayerremote.data.AppSettings
import top.dsh.splayerremote.Connection
import top.dsh.splayerremote.SessionState
import top.dsh.splayerremote.data.PlayerStyle
import top.dsh.splayerremote.data.SPlayerApi
import top.dsh.splayerremote.data.CoverSize
import top.dsh.splayerremote.data.LyricFontSize
import top.dsh.splayerremote.data.ProgressStyle
import top.dsh.splayerremote.ui.components.SeekBar
import top.dsh.splayerremote.data.ThemeMode
import top.dsh.splayerremote.domain.PollPolicy

/**
 * 设置页。
 *
 * 每一项改动立刻生效并写盘，没有"保存"按钮——遥控器这种工具，
 * 用户改完就想看到效果，多一步确认反而烦。
 *
 * 与上一版的关键差别：**这里出现的开关都真的接线了**。
 * 常驻通知控制前台服务去留，通知封面控制通知是否带图，
 * 退出停服务控制 Activity 结束时是否收掉服务。
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onApplyBaseUrl: (String) -> Unit,
    onBack: () -> Unit,
    onDiscover: () -> Unit,
    session: SessionState,
    onTest: suspend (String) -> String,
    serviceRunning: Boolean,
    onStopService: () -> Unit,
    notificationPermissionGranted: Boolean,
) {
    // 设置页也要响应返回键，否则只能点左上角
    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding().imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("返回") }
            Spacer(Modifier.weight(1f))
            Text(
                text = "设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(64.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            if (!notificationPermissionGranted) {
                NoticeCard(
                    text = "通知权限未授予：普通常驻通知可能不可见；媒体控制是否显示还取决于系统与厂商锁屏策略。" +
                        "可在系统设置 → 应用 → SPlayer 遥控 → 通知 中开启。",
                )
            }

            SectionTitle("连接")

            ServerField(
                current = settings.baseUrl,
                onApply = onApplyBaseUrl,
                onTest = onTest,
            )

            Text(when (session.connection) {
                Connection.Unknown -> "尚未连接"
                Connection.Connecting -> "正在连接 ${session.baseUrl}"
                Connection.Connected -> "已连接 ${session.baseUrl}" +
                    (session.latencyMs?.let { " · $it ms" } ?: " · 正在重试")
                Connection.Failed -> "${session.error ?: "未连接"} · 正在重连"
            }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

            ActionRow(
                title = "查找局域网设备",
                subtitle = if (session.discovering) "正在查找…" else session.discoveryNote ?: "仅在可信网络中使用，默认端口 14558",
                onClick = onDiscover,
                enabled = !session.discovering,
            )
            session.discovered.forEach { url ->
                ActionRow(url, if (url == session.baseUrl) "当前地址 · 重新连接" else "连接此设备", { onApplyBaseUrl(url) })
            }
            val recent = settings.recentServers - session.discovered.toSet()
            if (recent.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最近连接", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { onUpdate { it.copy(recentServers = emptyList()) } }) { Text("清除记录") }
                }
                recent.forEach { url ->
                    ActionRow(url, if (url == session.baseUrl) "当前地址 · 重新连接" else "切换到这台电脑", { onApplyBaseUrl(url) })
                }
            }

            SwitchRow(
                title = "启动时自动连接",
                subtitle = "打开应用立即尝试连接，不等手动点",
                checked = settings.autoConnect,
                onCheckedChange = { v -> onUpdate { it.copy(autoConnect = v) } },
            )

            SwitchRow(
                title = "找不到时自动扫描",
                subtitle = "仅在前台断线时查找，间隔至少 30 秒；多台设备由你选择",
                checked = settings.autoDiscover,
                onCheckedChange = { v -> onUpdate { it.copy(autoDiscover = v) } },
            )

            SliderRow(
                title = "刷新间隔",
                valueText = "${settings.pollIntervalMs} ms",
                value = settings.pollIntervalMs.toFloat(),
                range = PollPolicy.MIN_INTERVAL_MS.toFloat()..PollPolicy.MAX_INTERVAL_MS.toFloat(),
                steps = 8,
                onChange = { v ->
                    val rounded = (v / 500f).toInt() * 500L
                    onUpdate {
                        it.copy(
                            pollIntervalMs = rounded.coerceIn(
                                PollPolicy.MIN_INTERVAL_MS,
                                PollPolicy.MAX_INTERVAL_MS,
                            )
                        )
                    }
                },
            )
            Text(
                text = "暂停或退到后台时会自动放宽，省电优先。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp),
            )

            SectionTitle("外观")

            OptionRow(
                title = "播放器风格",
                options = listOf(PlayerStyle.Material to "Material You", PlayerStyle.Artwork to "封面氛围",
                    PlayerStyle.BlackGold to "OLED 黑金"),
                selected = settings.playerStyle,
                onSelect = { v -> onUpdate { it.copy(playerStyle = v) } },
            )
            if (settings.playerStyle != PlayerStyle.BlackGold) {
                OptionRow(
                    title = "主题",
                    options = listOf(
                        ThemeMode.System to "跟随系统",
                        ThemeMode.Dark to "深色",
                        ThemeMode.Light to "浅色",
                    ),
                    selected = settings.themeMode,
                    onSelect = { v -> onUpdate { it.copy(themeMode = v) } },
                )

                SwitchRow(
                    title = "OLED 纯黑",
                    subtitle = "深色主题使用纯黑背景，优先于封面氛围渐变",
                    checked = settings.oledBlack,
                    onCheckedChange = { v -> onUpdate { it.copy(oledBlack = v) } },
                )
            }

            OptionRow(
                title = "封面尺寸",
                options = listOf(
                    CoverSize.Small to "小",
                    CoverSize.Medium to "中",
                    CoverSize.Large to "大",
                ),
                selected = settings.coverSize,
                onSelect = { v -> onUpdate { it.copy(coverSize = v) } },
            )

            ProgressStyleRow(
                selected = settings.progressStyle,
                onSelect = { v -> onUpdate { it.copy(progressStyle = v) } },
            )

            SectionTitle("歌词")

            SwitchRow(
                title = "显示翻译",
                subtitle = "有中文翻译时在原文下方显示",
                checked = settings.showTranslation,
                onCheckedChange = { v -> onUpdate { it.copy(showTranslation = v) } },
            )

            OptionRow(
                title = "字号",
                options = listOf(
                    LyricFontSize.Small to "小",
                    LyricFontSize.Medium to "中",
                    LyricFontSize.Large to "大",
                ),
                selected = settings.lyricFontSize,
                onSelect = { v -> onUpdate { it.copy(lyricFontSize = v) } },
            )

            SwitchRow(
                title = "自动滚动",
                subtitle = "当前行自动滚到屏幕中间",
                checked = settings.autoScrollLyrics,
                onCheckedChange = { v -> onUpdate { it.copy(autoScrollLyrics = v) } },
            )

            SectionTitle("通知")

            SwitchRow(
                title = "常驻通知",
                subtitle = "后台保持控制，锁屏也能暂停切歌；关掉后只在应用前台时连接",
                checked = settings.persistentNotification,
                onCheckedChange = { v -> onUpdate { it.copy(persistentNotification = v) } },
            )

            SwitchRow(
                title = "通知显示封面",
                subtitle = "在通知里显示专辑封面",
                checked = settings.notificationCover,
                onCheckedChange = { v -> onUpdate { it.copy(notificationCover = v) } },
            )

            ActionRow(
                title = if (serviceRunning) "停止常驻通知" else "常驻通知未运行",
                subtitle = if (serviceRunning) {
                    "立即结束前台服务，之后只在应用内控制"
                } else {
                    "打开「常驻通知」或重新进入应用即可启动"
                },
                onClick = onStopService,
                enabled = serviceRunning,
            )

            SectionTitle("行为")

            SwitchRow(
                title = "退出时停止服务",
                subtitle = "关闭应用后不再后台轮询",
                checked = settings.stopServiceOnExit,
                onCheckedChange = { v -> onUpdate { it.copy(stopServiceOnExit = v) } },
            )

            Spacer(Modifier.height(32.dp))
        }
    }
}

/* ------------------------------------------------------------------ 组件 */

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(20.dp))
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun NoticeCard(text: String) {
    Spacer(Modifier.height(12.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f))
            .padding(12.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ServerField(current: String, onApply: (String) -> Unit, onTest: suspend (String) -> String) {
    var text by rememberSaveable(current) { mutableStateOf(current) }
    val normalized = remember(text) { SPlayerApi.parseBaseUrl(text) }
    val focus = LocalFocusManager.current
    var testing by remember(text, current) { mutableStateOf(false) }
    var result by remember(text, current) { mutableStateOf<String?>(null) }
    LaunchedEffect(text, current, testing) {
        if (testing && normalized != null) {
            result = onTest(normalized)
            testing = false
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("SPlayer 地址") },
        placeholder = { Text("192.168.1.100:14558") },
        isError = normalized == null,
        supportingText = { Text(normalized ?: "输入 IP 或主机名，可加端口；不要包含路径或账号") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { focus.clearFocus(); result = null; testing = true }, enabled = !testing && normalized != null) {
            Text(if (testing) "测试中…" else "测试连接")
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = {
            focus.clearFocus()
            testing = false
            result = null
            normalized?.let { text = it; onApply(it) }
        }, enabled = normalized != null) { Text("连接") }
    }
    result?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                },
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> OptionRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, label) ->
                val isSelected = value == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            }
                        )
                        .clickable { onSelect(value) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
        )
    }
}

/**
 * 进度条样式选择。
 *
 * 光看名字猜不出长什么样，所以上面放一条实时预览：用的就是真实组件，
 * 播放状态下的动效也能直接看到。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressStyleRow(
    selected: ProgressStyle,
    onSelect: (ProgressStyle) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "进度条样式", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(
                text = selected.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(2.dp))
        SeekBar(
            progress = 0.62f,
            style = selected,
            animate = true,
            seed = 7,
            onSeekStart = {},
            onSeekChange = {},
            onSeekCommit = {},
            enabled = false,
            activeColor = MaterialTheme.colorScheme.primary,
            inactiveColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProgressStyle.entries.forEach { style ->
                val isSelected = style == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            }
                        )
                        .clickable { onSelect(style) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = style.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

private val ProgressStyle.label: String
    get() = when (this) {
        ProgressStyle.Wavy -> "流动"
        ProgressStyle.Expressive -> "M3"
        ProgressStyle.Classic -> "经典"
        ProgressStyle.Thin -> "细线"
        ProgressStyle.Segment -> "分段"
        ProgressStyle.Waveform -> "波形"
    }
