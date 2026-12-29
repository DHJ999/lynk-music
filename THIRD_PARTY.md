# 第三方开源借鉴记录

本项目的在线音源模块（`app/src/main/java/com/duan/lynkmusic/`）在设计与接口思路上参考了以下三个
MIT 许可的开源项目。参考仓库浅克隆保存在 `../GitHub-lynkmusic/`，克隆日期 2026-12-20。
应用内「设置 → 关于 → 开源致谢 / 查看 MIT 许可证全文」以及首次启动协议第三部分与本文件内容保持一致
（统一来源：`app/src/main/java/com/duan/lynkmusic/Policies.java`）。

---

## 1. RuiC-MusicDock

- 仓库：https://github.com/HRuiCcc/RuiC-MusicDock
- 版本 / commit：`8d96ec794bc572bf80e8efccb98e344bb28c8be0`
- 许可证：MIT License
- 版权声明：Copyright (c) 2026 HRuiCcc
- 参考来源文件：
  - `musicdock/sources/base.py`（MusicSource 抽象接口：search / resolve / lyrics）
  - `musicdock/sources/netease.py`（网易云公开搜索 / 播放地址 / 外链兜底 / 歌词）
  - `musicdock/sources/kuwo.py`（酷我公开搜索 / 移动端 convert_url 接口 / 歌词）
  - `musicdock/sources/kugou.py`（酷狗公开搜索 / 移动端 playInfo 接口）
  - `musicdock/http.py`（宽松 JSON、音频探测、大小/时长解析、容错重试思路）
- 本项目对应文件：`MusicSource.java`、`Http.java`、`NeteaseSource.java`、`KuwoSource.java`、`KugouSource.java`
- 改动说明：Python / httpx 实现已用纯 Java + `HttpURLConnection` 重写，不引入第三方库；
  未引入 MusicDock 中的第三方聚合镜像逻辑，仅使用公开官方接口与其公开解析思路。

## 2. Meting

- 仓库：https://github.com/metowolf/Meting
- 版本 / commit：`e812b0e8596e6891f5615769b969693e5f92b614`
- 许可证：MIT License
- 版权声明：Copyright (c) 2018 METO <i@i-meto.com>
- 参考来源文件：
  - `src/meting.js`（统一入口 API：search / url / lyric / pic）
  - `src/providers/base.js`（BaseProvider 抽象与数据格式化/提取思路）
  - `src/providers/index.js`（Provider 工厂）
  - `src/providers/netease.js`、`tencent.js`、`kugou.js`、`kuwo.js`（各平台接口字段与统一格式化思路）
- 本项目对应文件：`MusicSource.java`、`OnlineSearch.java`、`OnlineTrack.java`、`ResolvedAudio.java`、`LyricResult.java`
- 改动说明：未使用 EAPI/AES 加密等登录态逻辑与第三方依赖；仅借鉴 Provider 分层与
  「搜索 / 直链 / 歌词 / 封面」统一接口设计，并改写为 Java。

## 3. CoCo Downloader

- 仓库：https://github.com/markcxx/coco-downloader
- 版本 / commit：`b1139fc61f624e716ae5387c4b5d3b001bb4fdf3`
- 许可证：MIT License（仓库根目录未附独立 LICENSE 文件，README 第 204 行声明 MIT）
- 版权声明：Copyright (c) markcxx（按仓库 README 声明）
- 参考来源文件：
  - `src/lib/music-channels.ts`（平台/渠道清单与可用性说明：网易云、QQ、酷狗、酷我、咪咕）
  - `src/lib/providers/impl/jianbin.ts`、`src/lib/providers/jbsou-session.ts`（煎饼渠道会话与解析流程）
  - `src/lib/providers/impl/qq.ts`、`src/lib/lyrics/qq.ts`（QQ 搜索与歌词字段）
  - `src/lib/providers/impl/kugou.ts`、`src/lib/lyrics/kugou.ts`（酷狗搜索 / 歌词）
  - `src/lib/providers/impl/bodian.ts`、`src/lib/lyrics/kuwo.ts`（酷我天宝播放地址与歌词兜底）
  - `src/lib/api-error.ts`（错误分类与提示思路）
  - `src/lib/providers/audio-link.ts`（音频地址有效性检查思路）
- 本项目对应文件：`OnlineSearch.java`、`JbsouClient.java`、`QqSource.java`、`KugouSource.java`、`KuwoSource.java`、`Http.java`
- 改动说明：TypeScript / axios 实现已用纯 Java + `HttpURLConnection` 重写；
  未引入 Cheerio、axios 等依赖；未执行远端脚本，只做正则提取与字节级会话处理。

---

## MIT License 全文

Copyright (c) 2026 HRuiCcc
Copyright (c) 2018 METO <i@i-meto.com>
Copyright (c) markcxx

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
