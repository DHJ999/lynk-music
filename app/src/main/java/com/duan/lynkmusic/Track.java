package com.duan.lynkmusic;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

/** 不可变曲库条目；索引线程创建后只读，可安全跨线程传递。 */
public final class Track {
    public final long id;
    public final long albumId;
    public final String title;
    public final String artist;
    public final String album;
    public final long duration;
    public final long size;
    public final String path;
    public final Uri uri;
    /** 预计算时长文本，避免在 onDraw 里反复 String.format。 */
    public final String durationLabel;
    /** 预计算展示标题，避免在 onDraw 里 new File()/字符串截取。 */
    public final String displayTitleText;
    /** 在线试听地址。非空表示这是在线条目，不走 MediaStore。 */
    public final String streamUrl;

    public Track(long id, long albumId, String title, String artist, String album,
                 long duration, long size, String path) {
        this(id, albumId, title, artist, album, duration, size, path, null);
    }

    public Track(long id, long albumId, String title, String artist, String album,
                 long duration, long size, String path, String streamUrl) {
        this.id = id;
        this.albumId = albumId;
        this.title = clean(title, "未知曲目");
        this.artist = clean(artist, "未知艺术家");
        this.album = clean(album, "未知专辑");
        this.duration = Math.max(0, duration);
        this.durationLabel = time(this.duration);
        this.size = Math.max(0, size);
        this.path = path == null ? "" : path;
        this.displayTitleText = computeDisplayTitle(this.title, this.path);
        this.streamUrl = streamUrl;
        this.uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
    }

    private static String clean(String value, String fallback) {
        if (value == null) return fallback;
        String text = value.trim();
        if (text.length() == 0 || "<unknown>".equalsIgnoreCase(text)) return fallback;
        return text;
    }

    public boolean isOnline() {
        return streamUrl != null && streamUrl.length() > 0;
    }

    public String displayTitle() {
        return displayTitleText;
    }

    private static String computeDisplayTitle(String title, String path) {
        // 部分老 MP3 没有标题标签，MediaStore 会把文件名（含扩展名）当标题。
        String name = new java.io.File(path).getName();
        if (title.equalsIgnoreCase(name) && title.lastIndexOf('.') > 0) {
            return title.substring(0, title.lastIndexOf('.'));
        }
        return title;
    }

    public static String time(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        return String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }
}
