package com.duan.lynkmusic;

/** 音源解析出的可播放音频地址。对应 Meting 的 url() 返回结构。 */
public final class ResolvedAudio {
    public final String url;
    public final String ext;
    public final int bitrateKbps;
    public final long sizeBytes;
    public final String provider;

    public ResolvedAudio(String url, String ext, int bitrateKbps, long sizeBytes, String provider) {
        this.url = url == null ? "" : url;
        this.ext = (ext == null || ext.length() == 0) ? "mp3" : ext.toLowerCase(java.util.Locale.US);
        this.bitrateKbps = Math.max(0, bitrateKbps);
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.provider = provider == null ? "" : provider;
    }
}
