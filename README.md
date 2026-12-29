<p align="center"><img src="app/src/main/res/drawable/ic_launcher.png" width="96" alt="lynk-music"></p>

<h1 align="center">云朵音乐</h1>

<p align="center">
  <img src="https://img.shields.io/badge/version-1.0.0-35D0BA" alt="version">
  <img src="https://img.shields.io/badge/language-Java-orange?logo=openjdk" alt="language">
  <img src="https://img.shields.io/badge/platform-Android%206.0%2B-green" alt="platform">
  <img src="https://img.shields.io/badge/license-MIT--NC-blue" alt="license">
</p>

<p align="center"><strong>车机本地音乐播放器 · 纯 Java + Canvas 自绘 · 零第三方依赖</strong><br>
<sub>Android 6.0+ · 2560×1600 横屏基准（兼容 1920×1080） · 本地离线可用 · 在线音源可选</sub></p>

---

## 简介

面向 Android 6.0+ 横屏车机设计的本地音乐播放器（兼容部分 OneOS 车机），内置可整体关闭或逐源开关的在线音乐模块。

- **轻量稳定**：纯 Java + Canvas 自绘 + 原生 `MediaPlayer` / `MediaSession`，无 Kotlin 与第三方依赖。
- **离线优先**：通过 `MediaStore` 扫描本机与 U 盘歌曲，支持热插拔与断点续播。
- **实车验证**：已在部分 OneOS 车机实测，接入方向盘媒体键、原厂媒体卡片与导航音频焦点。

## 核心特性

- **曲库与分类**：本机 / U 盘自动扫描（过滤录音与短提示音），支持「最近播放 / 本地 / 喜欢 / 歌单」分类切换。
- **车机集成**：标准 `MediaSession` + OneOS `InputService` 方控适配；前台 `MediaStyle` 通知；导航播报自动压低音量（duck），来电/导航瞬时中断后恢复。
- **播放与视觉**：深曜墨蓝 + 玉石青绿界面（`UiTheme`），封面主色调动态氛围光、正在播放均衡器指示、圆角实心切歌键与队列/播放模式标签；支持「封面 + 歌词 / 仅封面 / 仅歌词」三种模式切换，进度条拖动实时预览。
- **可选在线模块**：支持网易云、酷我、QQ、酷狗、咪咕五源并发搜索、流式试听与失败自动切源；`.part` 临时下载校验与 ID3v2.3 标签重写；可在设置中整体关闭或逐源开关。
- **首次启动协议**：全屏展示「使用条款 / 隐私说明 / 开源致谢」，同意前不启动播放服务、不扫描曲库、不发起网络请求。

## 构建与安装

环境要求：**JDK 17+**、Android SDK（`platforms/android-36`、`build-tools 36.0.0`）。

```bash
# Linux / macOS
export JAVA_HOME=/path/to/jdk
./gradlew :app:assembleDebug      # 约 1.7 MB
./gradlew :app:assembleRelease    # 约 610 KB（R8 混淆）
```

```powershell
# Windows PowerShell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
```

当前版本：`1.0.0`（`versionCode 4`），包名：`com.duan.lynkmusic`。

```bash
adb install app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.duan.lynkmusic/.MainActivity
```

> **关于 `targetSdk 25`**：本项目刻意保留 `targetSdk 25`（勿随意升级），以便在缺少完整运行时权限引导的车机系统上直接授予存储权限，并绕过分区存储限制直接读取 U 盘路径。高版本 Android 首次打开时弹出「为旧版 Android 系统构建」属系统正常提示，点击「确定」即可。

## 已知限制

- 在线音乐依赖各平台公开接口，可能随时限流、失效或需要会员，不保证全部曲目可播或可下载。
- 不支持 `ape` / `wv` 等系统 `MediaPlayer` 原生不支持的音频格式。
- 界面文案当前仅支持简体中文。
- 桌面「我的应用」入口依赖车机保留 OneOS `AppstoreProvider`，后续系统 OTA 若变更可能无法自动显示。

## 许可与免责声明

本项目基于 **[MIT-NC（MIT 非商业许可）](LICENSE)** 发布，仅限非商业、个人及学习交流用途。

本项目与吉利 / 领克 / 亿咖通 / 德赛西威无任何关联，安装第三方应用存在一定风险，请自行评估并承担责任。在线模块参考的三个 MIT 开源项目（RuiC-MusicDock、Meting、CoCo Downloader）许可声明详见 [THIRD_PARTY.md](THIRD_PARTY.md)。
