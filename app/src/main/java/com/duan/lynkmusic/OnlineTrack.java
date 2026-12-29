package com.duan.lynkmusic;

/** 在线搜索结果条目。搜索阶段只带元数据，直链在播放/下载前按需解析。 */
public final class OnlineTrack {
    public final String token;
    public final String songName;
    public final String singers;
    public final String album;
    public final String ext;
    public final String fileSize;
    public final String duration;
    /** 音源显示名（网易云 / 酷我 / QQ音乐 / 酷狗 / 咪咕）。 */
    public final String source;
    /** 音频直链；空表示尚未解析，播放/下载前调用 OnlineSearch.resolve 获取。 */
    public final String directUrl;
    /** 服务器给的字节数，0 表示未知。 */
    public final long sizeBytes;
    /** 音源 key：netease / kuwo / qq / kugou / migu。 */
    public final String sourceKey;
    /** 音源内歌曲 ID。 */
    public final String trackId;
    /** 封面地址（可能为空）。 */
    public final String coverUrl;
    /** 音源内部解析引用（如 QQ 的播放 token、咪咕的 copyrightId）。 */
    public final String playRef;
    /** 音源内部歌词引用。 */
    public final String lyricRef;
    /** 音源内部封面引用。 */
    public final String coverRef;

    /** 兼容旧快照数据：token 已是完整 key。 */
    public OnlineTrack(String token, String songName, String singers, String album,
                       String ext, String fileSize, String duration, String source) {
        this(token, songName, singers, album, ext, fileSize, duration, source, "", 0L);
    }

    public OnlineTrack(String token, String songName, String singers, String album,
                       String ext, String fileSize, String duration, String source,
                       String directUrl, long sizeBytes) {
        this(sanitize(token), sanitize(token), parseSourceKey(token), parseTrackId(token),
                songName, singers, album, ext, fileSize, duration, source, directUrl, sizeBytes,
                "", "", "", "");
    }

    /** 新音源使用的构造器：token 自动生成为 sourceKey:trackId。 */
    public OnlineTrack(String sourceKey, String trackId, String songName, String singers,
                       String album, String ext, String duration, String source,
                       String coverUrl, String playRef, String lyricRef, String coverRef) {
        this(tokenOf(sourceKey, trackId), sanitize(trackId), sourceKey, trackId, songName, singers,
                album, ext, "", duration, source, "", 0L, coverUrl, playRef, lyricRef, coverRef);
    }

    private OnlineTrack(String token, String trackId, String sourceKey, String trackIdRaw,
                        String songName, String singers, String album, String ext,
                        String fileSize, String duration, String source, String directUrl,
                        long sizeBytes, String coverUrl, String playRef, String lyricRef,
                        String coverRef) {
        this.token = token;
        this.songName = clean(songName, "未知曲目");
        this.singers = clean(singers, "未知歌手");
        this.album = clean(album, "未知专辑");
        this.ext = clean(ext, "mp3").toLowerCase(java.util.Locale.US);
        this.fileSize = fileSize == null ? "" : fileSize;
        this.duration = duration == null ? "" : duration;
        this.source = source == null ? "" : source;
        this.directUrl = directUrl == null ? "" : directUrl;
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.sourceKey = sourceKey == null ? "" : sourceKey;
        this.trackId = trackIdRaw == null ? "" : trackIdRaw;
        this.coverUrl = coverUrl == null ? "" : coverUrl;
        this.playRef = playRef == null ? "" : playRef;
        this.lyricRef = lyricRef == null ? "" : lyricRef;
        this.coverRef = coverRef == null ? "" : coverRef;
    }

    private static String tokenOf(String sourceKey, String trackId) {
        return sanitize(sourceKey) + ":" + sanitize(trackId);
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String parseSourceKey(String token) {
        if (token == null) return "";
        int idx = token.indexOf(':');
        if (idx <= 0) return "";
        String key = token.substring(0, idx);
        if (key.equals("netease") || key.equals("kuwo") || key.equals("qq")
                || key.equals("kugou") || key.equals("migu")) {
            return key;
        }
        return "";
    }

    private static String parseTrackId(String token) {
        if (token == null) return "";
        int idx = token.indexOf(':');
        if (idx > 0 && parseSourceKey(token).length() > 0) return token.substring(idx + 1);
        return token;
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

    /** 返回带已解析直链的新条目，元数据与音源引用保持不变。 */
    public OnlineTrack withResolved(ResolvedAudio audio) {
        if (audio == null || audio.url == null || !audio.url.startsWith("http")) return this;
        return new OnlineTrack(token, trackId, sourceKey, trackId, songName, singers, album,
                audio.ext, audio.sizeBytes > 0 ? humanSize(audio.sizeBytes) : fileSize,
                duration, source, audio.url, audio.sizeBytes, coverUrl, playRef, lyricRef, coverRef);
    }

    private static String humanSize(long bytes) {
        if (bytes <= 0) return "";
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1) return String.format(java.util.Locale.US, "%.1f MB", mb);
        return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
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
