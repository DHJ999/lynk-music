package com.duan.lynkmusic;

import java.util.Collections;
import java.util.List;

/**
 * 统一的在线音源抽象。
 *
 * 设计借鉴 Meting 的 Provider 模式（BaseProvider：search / song / album / artist /
 * playlist / url / lyric / pic 统一接口，每个平台一个 provider），按车机端需要裁剪为：
 *   搜索 search() / 播放直链 resolve() / 歌词 lyric() / 封面 coverUrl()
 *
 * 版权与许可声明：
 *   Meting - Copyright (c) 2018 METO, MIT License（完整许可见 THIRD_PARTY.md）
 *   来源文件：Meting/src/providers/base.js, Meting/src/meting.js
 */
public abstract class MusicSource {
    /** 音源唯一 key，用于设置项与在线条目 token。 */
    public abstract String key();

    /** 音源显示名（如「网易云」）。 */
    public abstract String name();

    /** 是否在设置中默认开启。 */
    public boolean defaultEnabled() { return true; }

    /** 是否支持无损音质。 */
    public boolean supportsLossless() { return false; }

    /** 搜索结果（只返回元数据，直链在 resolve 时按需解析，避免一次搜索发起大量请求）。 */
    public abstract List<OnlineTrack> search(String keyword, int limit) throws SourceException;

    /** 解析可播放直链。 */
    public abstract ResolvedAudio resolve(OnlineTrack track, boolean preferLossless) throws SourceException;

    /** 歌词；没有歌词返回 null 或空结果。 */
    public LyricResult lyric(OnlineTrack track) throws SourceException {
        return null;
    }

    /** 封面地址；默认直接返回搜索结果里带的封面。 */
    public String coverUrl(OnlineTrack track) throws SourceException {
        return track == null || track.coverUrl == null ? "" : track.coverUrl;
    }

    protected static List<OnlineTrack> empty() {
        return Collections.emptyList();
    }
}
