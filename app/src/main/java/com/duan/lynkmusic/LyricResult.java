package com.duan.lynkmusic;

/** 歌词结果：原文 LRC + 可选翻译 LRC。对应 Meting 的 lyric() 返回结构。 */
public final class LyricResult {
    public final String lrc;
    public final String translated;
    public final String source;

    public LyricResult(String lrc, String translated, String source) {
        this.lrc = lrc == null ? "" : lrc;
        this.translated = translated == null ? "" : translated;
        this.source = source == null ? "" : source;
    }
}
