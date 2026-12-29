package com.duan.lynkmusic;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.File;

/** 下载完成时记录真实歌名/歌手/专辑，供曲库扫描时纠正 MediaStore 元数据。 */
final class DownloadMetaStore {
    private static final String PREFS = "download_meta";

    private DownloadMetaStore() { }

    static void record(Context context, File file, String title, String artist, String album) {
        if (context == null || file == null) return;
        String safeTitle = title == null ? "" : title.trim();
        if (safeTitle.length() == 0) return;
        String safeArtist = artist == null ? "" : artist.trim();
        String safeAlbum = album == null ? "" : album.trim();
        if (safeAlbum.length() == 0 || "未知专辑".equals(safeAlbum)) safeAlbum = "未知专辑";
        try {
            JSONObject o = new JSONObject();
            o.put("title", safeTitle);
            o.put("artist", safeArtist);
            o.put("album", safeAlbum);
            o.put("size", file.length());
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            prefs.edit().putString(file.getAbsolutePath(), o.toString()).apply();
        } catch (Exception ignored) { }
    }

    /** 返回 {title, artist, album}；未记录或文件大小不匹配时返回 null。 */
    static String[] lookup(Context context, String path, long size) {
        if (context == null || path == null || path.length() == 0) return null;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = prefs.getString(path, "");
            if (raw == null || raw.length() == 0) return null;
            JSONObject o = new JSONObject(raw);
            long storedSize = o.optLong("size", -1L);
            if (storedSize > 0 && size > 0 && storedSize != size) return null;
            String title = o.optString("title", "");
            if (title.length() == 0) return null;
            return new String[]{title, o.optString("artist", ""), o.optString("album", "")};
        } catch (Exception e) {
            return null;
        }
    }
}
