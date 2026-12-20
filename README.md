<h1 align="center">lynk-music</h1>

<p align="center">
  <b>车机本地音乐播放器 · 纯 Java + Canvas 自绘 · 零第三方依赖</b><br/>
  <sub>Android 6.0+ · 1920×720 横屏 · 离线可用</sub>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/language-Java-orange?logo=openjdk" alt="language">
  <img src="https://img.shields.io/badge/APK-46%20KB-2ea44f" alt="size">
  <img src="https://img.shields.io/badge/dependencies-0-blue" alt="deps">
</p>

---

## 这是什么

给领克车机用的**本地音乐播放器**。不做在线抓取、不做音乐库管理，只解决一件事：
把 U 盘和本机里的歌，用最省资源的方式在车机上放出来，并且能被方向盘按键和原厂媒体卡片控制。

## 为什么这么写

车机和手机的约束完全不同，这里每个选择都是被约束逼出来的：

| 决策 | 原因 |
|---|---|
| **纯 Java，不用 Kotlin** | 省掉 `kotlin-stdlib` 1.3MB，构建链只有 AGP 一环，坏的概率最低 |
| **Canvas 自绘，不用 RecyclerView** | 不拖 AndroidX。列表只画可见行，5000 首与 10 首的绘制开销一样 |
| **`MediaPlayer`，不用 ExoPlayer** | ExoPlayer 要背 1.2–2MB + 整个 AndroidX。系统内置的解码器已覆盖 mp3/aac/m4a/flac/ogg/wav |
| **平台 `MediaSession`，不用 Compat** | 方向盘按键、原厂媒体卡片、下拉控制中心全走这条；Compat 是 AndroidX 的 |
| **`MediaStore` 索引，不自己爬目录** | 系统已建好索引，5000 首约 200ms；自己 walk 目录要 3–8 秒 |
| **`targetSdk 25`** | 见下节，是刻意选择 |
| **零第三方依赖** | 网络只用 `HttpURLConnection`（当前版本未启用），封面自写 `LruCache` |

## 关于 `targetSdk 25`

和 `Lynk-Manager` 同一套理由，**不要"顺手优化"回去**：

- `targetSdk < 26` ⇒ `READ_EXTERNAL_STORAGE` 安装时即授予。这台领克原厂系统没有可靠的运行时权限引导页，弹框一旦被吃掉就是死路。
- `targetSdk < 29` ⇒ 不受分区存储强制，U 盘里的歌用绝对路径直接可读。**车机用户的歌全在 U 盘里。**

代价是放弃 O 之后的通知渠道、后台限制等行为收紧；本项目都已用 `Build.VERSION` 分支单独处理。

## 功能

| 功能 | 说明 |
|---|---|
| 本地曲库 | 扫描 `MediaStore`，自动过滤系统录音（`20240505_101056` 这类）和短提示音 |
| 搜索 | 歌名 / 歌手 / 专辑三字段即时过滤，输入即筛选 |
| 播放 | 后台服务常驻，界面退出不断播；前台通知 + `MediaSession` |
| 方向盘控制 | `KEYCODE_MEDIA_PLAY_PAUSE / NEXT / PREVIOUS`，走 `MediaSession` 与 `dispatchKeyEvent` 双路 |
| 音频焦点 | 导航播报时压低音量（duck 到 22%），来电等瞬时丢失时暂停，恢复后自动续播 |
| 进度拖动 | 点击进度条任意位置跳转，拖动实时预览 |
| 随机 / 循环 | 随机播放、单曲循环、列表循环三态切换，状态持久化 |
| 断点续播 | 记住上次曲目与位置 |
| 封面 | 先取 `MediaStore` albumart，再读内嵌标签；1/8 采样 + `LruCache` 封顶 6MB |
| 空闲自停 | 界面解绑且未在播放时，30 秒后自动退出服务，不常驻占内存 |

## 架构

```
MainActivity                   界面外壳：权限、沉浸全屏、按键分发、生命周期
      │ bind + start
      ▼
PlayerService                  唯一播放状态持有者（前台服务）
      ├── MediaPlayer            单实例，prepareAsync 异步准备
      ├── MediaSession           上报 metadata + PlaybackState（每秒刷新位置）
      ├── AudioManager           焦点请求/让出，duck 与暂停策略
      ├── Notification           前台通知（上一首/播放暂停/下一首）
      └── Handler(ticker)        1 秒节拍：存进度 + 推 MediaSession 位置
      ▲
      │ Listener 回调
MainActivity ─── PlayerView    单 View + Canvas 绘制全部界面
                    ├── 虚拟滚动列表（只画可见行）
                    ├── CoverStore      封面解码线程 + LruCache
                    └── MusicLibrary    MediaStore 单线程索引
```

关键设计：**服务不依赖界面**。界面 `onStop` 解绑不会停播（`startService` 先于 `bindService`），
这是第一版踩过的坑——只 bind 的话 `unbind` 会直接销毁服务。

## 构建

```bash
# 环境：JDK 17+，Android SDK（platforms/android-36, build-tools 36.0.0）
export JAVA_HOME=/path/to/jdk
./gradlew :app:assembleDebug      # 886 KB
./gradlew :app:assembleRelease    # 46 KB（R8 混淆）
```

产物：
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

> 当前 release 用 debug key 签名（`signingConfig = signingConfigs.getByName("debug")`），
> 与 `lynk-studio` 一致，装车验证阶段够用。要正式签名就补 `signingConfigs`。
>
> `local.properties` 里的 `sdk.dir` 指向本机 SDK，**不要提交到仓库**。

## 安装

```bash
adb install -r app-release.apk
```

或拷到 U 盘插车机安装（`targetSdk 25` 下无需「安装未知应用」授权）。

## 实测记录

在 Android 16 设备（1080×2400，强制横屏 2400×1080）上验证：

| 项 | 结果 |
|---|---|
| 冷启动 | 正常，无崩溃 |
| 曲库扫描 | 19 条 → 过滤后 10 首（录音被正确剔除） |
| 播放推进 | `position` 5327 → 11351，与真实同步 |
| 按 HOME 后 | 12 秒后仍 `PLAYING`，`isForeground=true`，进程存活 |
| 前台服务类型 | `types=0x00000002`（mediaPlayback） |
| MediaSession 位置 | 每秒刷新，原厂卡片进度条正常 |
| APK 体积 | debug 886 KB / release 46 KB |
| 内存 PSS | 99.8 MB（2400×1080；车机 1920×720 约为其四成，Graphics 项直接减半） |

> 内存里 `Graphics` 占 46 MB 是 2400×1080 全屏硬件加速的帧缓冲，属于分辨率本身的开销，
> 不是代码问题。车机分辨率下这一项会显著下降。

## 已知限制

- **只支持本地文件**。在线源（musicdl 那类）当前未接入：实测三个公开抓取源
  （vkeys / gdstudio / i-meto）全部失效或返回空 `url`，接进来只会把"搜歌失败"变成常态。
  后续要做就按 `MusicSource` 接口挂成可选插件，不能进主链路。
- **不支持 ape / wv 等冷门格式**：`MediaPlayer` 不支持，需要换解码器。
- **没有歌词**。要做得自写 LRC 解析 + 时间轴绘制。
- 封面只读内嵌图与 albumart，不联网抓。
- 未做多语言，中文硬编码在 `PlayerView` 里。

## 许可

个人自用技术学习产物，与吉利 / 领克 / 亿咖通 / 德赛西威无关联。
车机是封闭系统，装第三方应用本身有风险（保修、系统稳定性），自行判断。
