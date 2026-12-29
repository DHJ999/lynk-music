<p align="center"><img src="app/src/main/res/drawable/ic_launcher.png" width="96" height="96" alt="lynk-music"></p>

<h1 align="center">云朵音乐</h1>

<p align="center">
  <img src="https://img.shields.io/badge/version-0.3.0-35D0BA" alt="version">
  <img src="https://img.shields.io/badge/language-Java-orange?logo=openjdk" alt="language">
  <img src="https://img.shields.io/badge/platform-Android%206.0%2B-green" alt="platform">
  <img src="https://img.shields.io/badge/license-MIT--NC-blue" alt="license">
</p>

<p align="center"><strong>车机本地音乐播放器 · 纯 Java + Canvas 自绘 · 零第三方依赖</strong><br>
<sub>Android 6.0+ · 2560×1600 横屏基准（兼容 1920×1080） · 本地离线可用 · 在线音源为可选模块</sub></p>

---

## 这是什么

专为领克车机（OneOS）及 Android 6.0+ 横屏车机设计的**本地音乐播放器**，同时内置一个**可整体关闭或逐源开关的在线音乐模块**。

- **本地播放主链路纯离线**：扫描本机与 U 盘歌曲，以极低资源开销播放，并接入方向盘按键、原厂媒体卡片与导航音频焦点。
- **在线音乐模块按需启用**：支持多源并发搜索、在线流式试听与安全下载，不影响本地播放链路。
- **适配环境**：`minSdk 23` / `targetSdk 25`，2560×1600 横屏基准（按 `min(w/2560, h/1600)` 等比缩放，兼容 1920×1080），已在领克 CS11A4 OneOS 实车验证。

## 功能特性

### 本地曲库与 U 盘播放

- **全存储曲库索引**：通过 `MediaStore` 扫描本机与 U 盘音频，自动过滤系统录音（如 `20240505_101056`）和短提示音。
- **U 盘热插拔**：监听媒体挂载 / 卸载 / 扫描完成广播，插入或拔出 U 盘后自动刷新曲库。
- **后台常驻与断点续播**：播放服务独立于界面生命周期，退出界面不断播；记住上次曲目与播放进度；界面解绑且未在播放时，30 秒后自动停止服务释放内存。
- **本地即时筛选**：本地曲库支持按歌名 / 歌手 / 专辑三字段实时过滤。

### 车机交互与系统集成

- **方向盘控制**：
  - 标准路径通过平台 `MediaSession`（服务存活期间保持 active）+ `onMediaButtonEvent` + `dispatchKeyEvent` 兜底。
  - 领克 CS11A4 实车 SVP 方控通过 `SteeringWheelInput` 直接绑定 OneOS `com.geely.inputservice.InputService`，接收自定义键码 `200085`（播放/暂停）、`200087`（下一首）、`200088`（上一首）；仅在本应用正在播放、界面位于前台或刚由本应用接管时响应，避免抢占其他音源。
- **原厂媒体卡片与桌面入口**：使用原生包名 `com.duan.lynkmusic`，前台通知通过 `Notification.MediaStyle` 绑定 `MediaSession` token。启动时由 `MusicApp` 向 OneOS 应用商城 Provider（`content://com.geely.appstore.AppstoreProvider/appInfo`）登记自身，并切换 `LauncherSyncDummy` 触发桌面刷新，在「我的应用」第三方分区显示「云朵音乐」及自有图标。
- **音频焦点处理**：导航播报时音量自动压低（duck 到 22%）；瞬时中断（导航 / 来电）自动暂停并在恢复后续播；永久丢失不续播。

### 播放体验、队列与视觉

- **播放队列与顺序控制**：点击歌曲自动以所在列表（本地 / 喜欢 / 歌单 / 最近播放）建队；搜索页点击歌曲会先写入最近播放并以最近播放建队。支持顺序 / 列表循环 / 单曲循环 / 随机播放切换（状态持久化），右侧抽屉可滚动查看并切歌，单曲支持「下一首播放」优先插播。
- **喜欢 / 最近播放 / 歌单**：本地曲目采用「路径 + 大小 + 时长」稳定 key 持久化（兼容迁移旧版 MediaStore ID）；在线试听曲目自动记录直链快照至最近播放，也可加入喜欢与自定义歌单；长按曲目可加入歌单或从最近播放移除（不删除本地文件）。
- **封面与歌词**：优先读取本地 albumart / 内嵌封面，缺失时按歌名 + 歌手匹配在线封面，无封面时统一显示墨蓝渐变底 + 双音符占位图；复用音源拉取 LRC 歌词并自动过滤作词 / 作曲 / 编曲 / 制作人等非歌词行，支持「封面 + 歌词 / 仅封面 / 仅歌词」三种模式切换。
- **深海墨蓝车机界面**：统一色板（`UiTheme`：背景 `#0B1118`、面板 `#111A24`、分隔线 `#25394A`、冷白 `#F1F6FA`、青绿 `#35D0BA`），38/62 主界面分栏，底部控制区与收藏按钮加大触控面积；进度条支持点击 / 拖动实时预览；在线搜索页采用约 300ms Canvas 过渡动画展开，点击输入框以外区域或滑动列表自动收起键盘。

### 可选在线音乐模块与合规设计

- **五源并发搜索**：设置 → 搜索中可整体关闭或逐源开关。内置网易云、酷我、QQ、酷狗、咪咕五个音源并发搜索，单源解析失败自动按歌名 + 歌手切换其他源；保留最近 12 条去重搜索历史，空输入时以胶囊标签展示，支持点击搜索与一键清空。
- **流式试听与安全下载**：
  - 点击搜索结果整行即可流式播放（不落盘），左侧显示「下载」按钮与细进度线。
  - 下载先写入 `Download/MusicTemp` 下的 `.part` 临时文件，完整校验后转正；覆盖同名文件前先备份原文件，失败自动还原。
  - MP3 落盘前重写 ID3v2.3（`TIT2` / `TPE1` / `TALB`），并由 `DownloadMetaStore` 记录元数据，扫描旧文件标签异常时按「歌名 - 歌手」自动纠偏。
- **首次启动协议与关于页**：首次启动全屏展示「使用条款 / 隐私说明 / 开源致谢」三段式协议，同意前不启动播放服务、不扫描曲库、不发起网络请求；协议版本更新后重新确认。设置 → 关于提供协议重看、三个 MIT 项目致谢、MIT 许可证全文及赞赏支持页（微信 / 支付宝收款码内置于 APK `assets`，页面明确声明自愿支持、不解锁任何功能且不代表购买音乐版权）。

## 设计决策

车机与手机的约束完全不同，本项目的主要技术选择均围绕「轻量、稳定、兼容原厂车机」展开：

| 决策 | 原因 |
|---|---|
| **纯 Java，不用 Kotlin** | 省掉 `kotlin-stdlib`（约 1.3 MB），构建链仅依赖 AGP，体积更小、维护更简单 |
| **Canvas 自绘，不用 RecyclerView** | 不引入 AndroidX；列表仅绘制可见行，5000 首与 10 首的绘制开销一致 |
| **`MediaPlayer`，不用 ExoPlayer** | 免去 1.2–2 MB 解码库与 AndroidX 依赖，系统解码器已覆盖 mp3 / aac / m4a / flac / ogg / wav |
| **平台 `MediaSession`，不用 Compat** | 方向盘按键、原厂媒体卡片、控制中心全走平台原生路径，不拖入 AndroidX |
| **`MediaStore` 索引，不自遍历目录** | 复用系统索引，5000 首约 200ms；手动递归目录通常需要 3–8 秒 |
| **`targetSdk 25`** | 刻意选择，详见下节 |
| **零第三方依赖** | 仅使用平台 API + Java 标准库（`HttpURLConnection` + `org.json`） |

## 关于 `targetSdk 25`

本项目刻意保留 `targetSdk 25`，请勿随意升级：

- `targetSdk < 26`：`READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE` 在安装时即授予。部分车机原厂系统缺少可靠的运行时权限弹窗或引导页，授权一旦被拦截将无法读取曲库。
- `targetSdk < 29`：不受分区存储强制限制，可直接通过绝对路径读取 U 盘音频文件。

Android 8.0+ 的通知渠道、前台服务类型（`mediaPlayback`）与后台限制等行为差异，已在代码中通过 `Build.VERSION` 分支单独处理。

## 架构

```text
MusicApp                          应用入口：向 OneOS AppstoreProvider 自注册桌面入口
  └── LauncherSyncDummy           空接收器：切换启用状态触发桌面刷新

MainActivity                      界面外壳：全屏沉浸、按键分发、生命周期、协议门禁
  ├── DisclaimerView              首次启动三段式协议 / 设置→关于只读重看
  ├── SettingsView                分组设置页 / 关于 / 开源致谢 / MIT 全文入口
  ├── SupportActivity             赞赏支持页（SupportView，assets 收款码等比展示）
  ├── UiTheme / Policies          统一色板常量 / 协议与开源致谢数据源
  │ bind + start
  ▼
PlayerService                     唯一播放状态持有者（前台服务）
  ├── MediaPlayer                 单实例，prepareAsync 异步准备
  ├── MediaSession                上报 metadata / PlaybackState + onMediaButtonEvent 兜底
  ├── SteeringWheelInput          绑定 OneOS InputService 接收 SVP 方向盘媒体键
  ├── AudioManager                音频焦点管理（duck / 瞬时暂停与恢复）
  ├── Notification                前台通知 + MediaStyle 绑定 MediaSession
  └── Handler(ticker)             1 秒节拍：持久化进度 + 同步 MediaSession 位置
  ▲
  │ Listener 回调
PlayerView                        单 View + Canvas 绘制主界面（虚拟列表 + 队列抽屉）
  ├── SearchOverlay               过渡动画搜索浮层 + 历史记录胶囊
  ├── SearchResultsView           在线搜索结果列表与播放/下载状态渲染
  ├── CoverStore                  封面解码线程 + LruCache + 在线封面补全
  ├── LyricsFetcher / LyricResult LRC 拉取、解析与制作信息过滤
  ├── MusicLibrary / Library      MediaStore 索引、U 盘热插拔监听、喜欢/最近/歌单
  ├── Downloader                  .part 临时下载、覆盖备份与断点保护
  │     ├── DownloadMetaStore     下载曲目元数据存储
  │     └── Id3TagWriter          MP3 ID3v2.3 标签重写
  └── OnlineSearch                可选在线音乐模块（五源并发调度与失败切源）
        ├── MusicSource / Http    统一音源接口 / HttpURLConnection 封装
        ├── NeteaseSource         网易云
        ├── KuwoSource            酷我
        ├── QqSource / JbsouClient QQ 音乐
        ├── KugouSource           酷狗
        └── MiguSource            咪咕
```

关键设计：**播放服务不依赖界面生命周期**。`startService` 先于 `bindService`，因此界面退到后台或 `onStop` 解绑都不会中断播放。

在线音源的 `MusicSource` 抽象与接口思路参考了 RuiC-MusicDock、Meting、CoCo Downloader 三个 MIT 开源项目，完整版权与许可声明见 [THIRD_PARTY.md](THIRD_PARTY.md)。

## 构建与安装

### 构建

环境要求：**JDK 17+**、Android SDK（`platforms/android-36`、`build-tools 36.0.0`）。

```bash
# Linux / macOS
export JAVA_HOME=/path/to/jdk
./gradlew :app:assembleDebug      # 约 1.2 MB
./gradlew :app:assembleRelease    # 约 610 KB（R8 混淆，含图标与内置收款码资源）
```

```powershell
# Windows PowerShell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
```

构建产物：
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

> - 当前 `release` 使用 `debug` 签名密钥，方便装车验证；如需正式分发请补充 `signingConfigs`。
> - `local.properties` 包含本机 `sdk.dir` 路径，已加入 `.gitignore`，请勿提交到仓库。

### 安装

当前版本：`0.3.0`（`versionCode 3`），包名：`com.duan.lynkmusic`。

```bash
# 若车机仍装着早期测试包，可先卸载
adb uninstall com.kugou.android.auto

# 安装新版并首次启动一次（触发 OneOS 应用商城 Provider 自注册）
adb install app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.duan.lynkmusic/.MainActivity
```

也可以将 APK 拷贝到 U 盘插入车机安装（`targetSdk 25` 下通常无需开启「安装未知应用」授权）。

> **说明**：桌面「我的应用」入口依赖车机保留 `AppstoreProvider` 及 `com.geely.appstore.APPSTORE_PROVIDER` 权限；若后续系统 OTA 变更该 Provider 或过滤规则，入口可能无法自动显示。

## 在线音源实测记录

2026-12-20 使用本项目纯 Java 音源类（`HttpURLConnection`）直连实测搜索《晴天》：

| 音源 | 搜索耗时 | 直链解析 | 备注 |
|---|---|---|---|
| 网易云 | 3 条 / 793ms | 320K MP3，探测通过 | 官方公开接口 + 外链兜底 |
| 酷我 | 3 条 / 139ms | 320K MP3，探测通过 | 移动端公开接口 |
| QQ 音乐 | 3 条 / 321ms | 320K MP3，探测通过 | 煎饼渠道解析；smartbox 兜底搜索 |
| 酷狗 | 3 条 / 217ms | 免费曲目 128K MP3 探测通过 | 付费曲目明确提示「需要付费」并自动切源 |
| 咪咕 | 3 条 / 463ms | 免费曲目 128K MP3 探测通过 | 付费曲目明确提示需会员并自动切源 |

五源并发搜索实测 40 条结果 / 883ms；咪咕 VIP 曲解析失败后自动切到网易云解析成功 / 578ms。

## 已知限制

- **在线音乐为可选模块**：依赖各平台公开接口，可能随时限流、失效或需要会员 / 登录；界面会区分「断网 / 无结果 / 接口失效」并尝试切源，但不保证所有曲目均可播放或下载。
- **在线封面与歌词**：本地无封面时按歌名 + 歌手匹配，匹配失败或网络不可用时自动回退为占位封面 / 「暂无歌词」，不影响本地播放。
- **音频格式**：不支持 `ape` / `wv` 等系统 `MediaPlayer` 原生不支持的冷门格式。
- **语言**：当前界面文案硬编码为简体中文，暂未做多语言适配。
- **高版本 Android 提示**：`targetSdk 25` 在较新的 Android 系统上首次安装时，可能会提示「为旧版 Android 打造」或请求存储权限确认，属于系统正常提示。

## 许可与免责声明

本项目基于 **[MIT-NC（MIT 非商业许可）](LICENSE)** 发布，仅限非商业、个人及学习交流用途；未经版权人书面许可不得用于任何商业用途。

本项目与吉利 / 领克 / 亿咖通 / 德赛西威无任何关联。车机属于封闭系统，安装第三方应用存在一定风险（保修、系统稳定性等），请自行评估并承担责任。

在线音乐模块参考的第三方开源项目及其 MIT 许可证全文见 [THIRD_PARTY.md](THIRD_PARTY.md)。
