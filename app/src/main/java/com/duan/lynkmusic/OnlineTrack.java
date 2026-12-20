package com.duan.lynkmusic;

/** 在线搜索结果条目。带音频直链，可直接下载或试听。 */
public final class OnlineTrack {
    public final String token;
    public final String songName;
    public final String singers;
    public final String album;
    public final String ext;
    public final String fileSize;
    public final String duration;
    public final String source;
    /** 音频直链，车机可直接下载/播放。 */
    public final String directUrl;
    /** 服务器给的字节数，0 表示未知。 */
    public final long sizeBytes;

    public OnlineTrack(String token, String songName, String singers, String album,
                       String ext, String fileSize, String duration, String source) {
        this(token, songName, singers, album, ext, fileSize, duration, source, "", 0L);
    }

    public OnlineTrack(String token, String songName, String singers, String album,
                       String ext, String fileSize, String duration, String source,
                       String directUrl, long sizeBytes) {
        this.token = token == null ? "" : token;
        this.songName = clean(songName, "未知曲目");
        this.singers = clean(singers, "未知歌手");
        this.album = clean(album, "未知专辑");
        this.ext = clean(ext, "mp3").toLowerCase(java.util.Locale.US);
        this.fileSize = fileSize == null ? "" : fileSize;
        this.duration = duration == null ? "" : duration;
        this.source = source == null ? "" : source;
        this.directUrl = directUrl == null ? "" : directUrl;
        this.sizeBytes = Math.max(0L, sizeBytes);
    }

    private static String clean(String value, String fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        if (text.length() == 0 || "NULL".equalsIgnoreCase(text) || "null".equalsIgnoreCase(text)) {
            return fallback;
        }
        return text;
    }

    public boolean hasDirectUrl() {
        return directUrl.startsWith("http");
    }

    /** 落盘用的文件名，已去掉路径分隔符等非法字符。 */
    public String fileName() {
        String base = songName + " - " + singers;
        StringBuilder sb = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char ch = base.charAt(i);
            if (ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?'
                    || ch == '"' || ch == '<' || ch == '>' || ch == '|' || ch < 0x20) {
                sb.append('_');
            } else {
                sb.append(ch);
            }
        }
        String safe = sb.toString().trim();
        if (safe.length() == 0) safe = "track";
        if (safe.length() > 110) safe = safe.substring(0, 110);
        return safe + "." + ext;
    }

    public String describe() {
        return singers + "  ·  " + album;
    }
}
