# SPlayer 遥控

用手机控制电脑上的 [SPlayer-Next](https://github.com/SPlayer-Dev/SPlayer-Next) 的安卓应用。

Kotlin + Jetpack Compose 编写，通过 SPlayer 内置的外部 HTTP API 通信。

> **非官方项目。** 本项目与 SPlayer-Next 团队无关，仅调用其官方公开的外部 API。
> 应用图标取自 SPlayer-Next 项目，用于标识所控制的播放器，版权归原作者所有。

## 功能

**播放控制**
- 播放 / 暂停 / 上一首 / 下一首 / 停止
- 喜欢 / 取消喜欢当前曲目（卡片右侧心形按钮；需 SPlayer-Next **1.2.2+**，走 `POST /api/toggle-like`）
- 点击或拖动进度条、音量条，松手才提交，取消手势不发送指令
- 进度条有 6 种外观可选（流动波浪 / M3 / 经典 / 细线 / 分段 / 波形），设置页带实时预览

**显示**
- 专辑封面、歌名、歌手
- 音质标签（FLAC · 96kHz · 24bit）
- 播放页适配窄屏与宽屏，可选 Material You、封面氛围或 OLED 黑金
- 播放队列每页 100 首，可按歌名、歌手或专辑搜索。点结果定位，点「当前」回到正在播放的歌，长按复制曲目信息

**歌词**
- 支持 TTML / QRC / KRC / YRC 的**逐字高亮**（依赖歌词源提供字级时间）
- LRC / ASS / SRT 按行时间估算扫过进度，不代表真实逐字节奏
- 半屏或全屏显示，可开关翻译，点一句跳到对应时间
- 开启自动跟随后，手动浏览结束 4 秒后恢复跟随，也可点「回到当前」立即恢复

**通知与锁屏**
- 常驻通知提供上一首、播放或暂停、下一首三个按钮，可在设置中关闭封面或停止服务
- 通过 Android MediaSession 同步播放状态和进度，支持系统媒体控制。锁屏显示、进度拖动及蓝牙按键取决于系统和厂商策略

**设置**
- 连接：测试连接、查找局域网设备、最近连接、启动自动连接、断线自动扫描、刷新间隔（500–5000ms）
- 外观：主题（跟随系统/深色/浅色）、封面尺寸（小/中/大）、进度条样式（6 种，默认流动波浪）
- 歌词：显示翻译、字号、自动滚动
- 通知：常驻通知开关、通知封面开关
- 行为：退出时停止服务

**其他**
- Material You 动态取色（Android 12+ 跟随壁纸）
- 自绘矢量图标搭配 Material 基础图标
- 局域网自动发现服务器

## 前置条件

在 SPlayer-Next 中开启外部 API：

1. **设置 → 外部 API**：打开「启用外部 API」
2. 同一页打开「允许局域网访问」
3. 记下端口，默认 `14558`

> 外部 API 官方文档明确说明「不含任何鉴权」，所以只应在可信局域网中使用。
> 开启局域网访问后，同网段的任何人都能控制你的播放器。

## 下载

[最新发行版](https://github.com/smalleroro/splayer-remote-android/releases/latest) / [v2.0.0 APK](https://github.com/smalleroro/splayer-remote-android/releases/download/v2.0.0/splayer-remote-2.0.0.apk)

需要 Android 8.0 或更高版本。已安装本仓库 1.1.3 正式版的用户可直接覆盖升级。自行构建的调试版通常与正式版签名不同，不能直接互相覆盖。

### 更新日志

| 版本 | 内容 |
|---|---|
| v2.0.0 | 新版播放页与三种配色、全屏歌词和点行跳转、队列搜索定位、系统媒体控制、设备切换与进度拖动修复 |
| v1.1.3 | 「喜欢 / 取消喜欢」按钮，适配 SPlayer-Next 1.2.2 新增的 `POST /api/toggle-like` 与 `liked` 字段 |
| v1.1.1 | 进度条样式可自定义（6 种，默认流动波浪） |
| v1.1.0 | 单会话/单轮询架构、播放队列分页、主题与设置、通知控制 |
| v1.0.0 | 首个版本 |

## 使用

1. 手机与电脑接入同一可信局域网，确认电脑已开启外部 API 和局域网访问。
2. 首次使用时，自动扫描只找到一台设备会直接连接。找到多台时，点右上角齿轮 →「查找局域网设备」，选择自己的电脑。扫描只查默认端口。
3. 也可以手动输入电脑的内网地址或主机名，例如 `192.168.1.100:14558` 或 `desk.local:14558`。「测试连接」只验证地址，点「连接」才切换设备。

应用保留最近成功连接的 5 台设备，可手动清除。已选电脑断线时，应用不会自动换到另一台电脑。

## 构建

环境要求：

| 项 | 版本 |
|---|---|
| JDK | 17 |
| Android SDK Platform | 35 |
| Build Tools | 35.0.0 |
| Gradle | 8.10.2（wrapper 自带）|
| Kotlin | 2.0.21 |

```bash
# 配置 SDK 路径
echo "sdk.dir=/path/to/android-sdk" > local.properties

# 构建
./gradlew assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk
```

## 技术说明

**只有一个会话，只有一个轮询**

界面与前台服务共享 `SessionRepository` 的播放状态和轮询。切换设备时取消旧连接的任务，新连接独立处理播放指令与状态回读。歌词和队列单独加载，避免等待大队列时无法暂停。

生命周期用引用计数：Activity 与 Service 各 `acquire` / `release`，双方都退出才真正停轮询。

**轮询节奏随场景变化**

播放中、前台、用户设置的间隔决定节奏；暂停或退到后台自动放宽（最多 ×4），上限 5 秒。失败时先走 300–1000ms 的短重试，判定断开后改 3 秒。

**为什么不直接用轮询位置**

服务器状态每秒才回来一次，直接把 `status.position` 交给界面会有两个问题：进度条比实际慢一拍，逐字歌词每秒才跳一次。

所以做了一个本地插值时钟（`ui/SmoothPosition.kt` + `domain/PlaybackInterpolation.kt`）：把每次拿到的 `(position, 本地时刻)` 当锚点，两帧之间按帧时间乘以倍速自己往前推。轮询间隔只影响「多久校准一次」，不影响流畅度。

播放页和 MediaSession 用状态请求往返时间的中点估算采样时刻，延迟补偿最多 2 秒。进度外推上限为 6 秒，暂停时不外推。

**歌词高亮的两种路径**

| 歌词格式 | `wordTimed` | 处理 |
|---|---|---|
| TTML / QRC / KRC / YRC | `true` | 每个字/词有真实起止时间，按其进度点亮 |
| LRC / ASS / SRT | `false` | 按行估算，在行时长的 85% 处扫完，末尾留白 |

逐字时间无效或分词拆开了组合字符时，回退到按行估算。普通歌词没有结束时间时优先用下一句的起点，末行无法推断时按 4 秒计算。规则见 `domain/Lyrics.kt`。

**失败分层**

单次请求失败不会立刻标「未连接」，连续失败 2 次才判定断开。WiFi 抖动和服务端偶发卡顿会被吞掉，界面不会每秒闪一次。

指令失败分两类：HTTP 200 但 `{"ok":false}` 视为业务拒绝，只提示不改变连接状态；传输失败交给轮询状态机判定，避免一次切歌超时就把界面刷成离线。

**音量与进度不打架**

松手后，音量在 150ms 内合并请求，并在 800ms 内避免被旧采样覆盖。进度条保留目标位置直到回读，连续拖动会跳过尚未发送的过时请求。切歌或切换到队列中同一首歌的另一条记录时，旧目标会失效。

## 测试

```bash
./gradlew testDebugUnitTest
```

68 项 JVM 单测，不需要模拟器：

| 组 | 覆盖 |
|---|---|
| `PollPolicyTest` | 轮询节奏、退避、断开阈值、发现节流 |
| `LyricsTest` | 行定位、逐字时间、按行扫过、组合字符及缺失行尾 |
| `PlaybackInterpolationTest` | 外推上限、倍速、时长夹取、往返补偿 |
| `TimeFormatTest` | 时间格式化边界 |
| `HttpSPlayerApiTest` | MockWebServer 打桩：解析、未知字段、`ok:false`、HTTP 错误、请求体 |
| `SessionRepositoryTest` | 设备切换、指令顺序、进度拖动、队列与断线重试 |
| `NotificationFramesTest` | 媒体状态、封面变化、进度更新节流 |

CI（`.github/workflows/android.yml`）在推送到 `main` 和向 `main` 提交 PR 时运行单测并构建调试包。

## 已知限制

- **不能点队列切歌**。SPlayer 的外部 HTTP API 没有「跳到队列第 N 首」这个接口，只有 `next` / `prev`。
- **不能改循环 / 随机模式**。这两个能力只存在于插件 API 和 MCP，未在外部 API 暴露。
- **「喜欢」需要 SPlayer-Next 1.2.2+**。旧版没有 `/api/toggle-like`，心形按钮会提示失败；升级播放器即可。
- **音质标签是「音源标称」而非「当前播放音质」**。SPlayer 的 `track.quality` 来自元数据，切换播放音质后它不会变化；真实解码参数只在 Electron 内部 IPC（`player:getStreamInfo`）里，外部 API 未暴露。
- **歌词取决于歌词源**。格式为 LRC 的歌没有字级时间，做不了真逐字；网易云偶发 `incorrect header check` 也会导致没歌词。

## 相关

- SPlayer-Next：[SPlayer-Dev/SPlayer-Next](https://github.com/SPlayer-Dev/SPlayer-Next)（AGPL-3.0）

## 许可

[MIT](LICENSE)

应用图标来自 SPlayer-Next 项目，不在本项目的 MIT 许可范围内，版权归原作者所有。
