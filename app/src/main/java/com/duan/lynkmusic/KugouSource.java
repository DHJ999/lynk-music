package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 酷狗音乐音源：公开搜索 / 移动端播放地址 / 歌词。
 *
 * 接口思路参考 RuiC-MusicDock 的 musicdock/sources/kugou.py
 * （Copyright (c) 2026 HRuiCcc, MIT License）与 CoCo Downloader 的
 * src/lib/providers/impl/kugou.ts、src/lib/lyrics/kugou.ts（MIT License）。
 */
public final class KugouSource extends MusicSource {
    private static final String SEARCH_API = "https://songsearch.kugou.com/song_search_v2";
    private static final String PLAY_API = "http://m.kugou.com/app/i/getSongInfo.php";
    private static final String LYRIC_SEARCH = "http://lyrics.kugou.com/search";
    private static final String LYRIC_DOWNLOAD = "http://lyrics.kugou.com/download";

    @Override public String key() { return "kugou"; }
    @Override public String name() { return "酷狗"; }
    @Override public boolean supportsLossless() { return true; }

    @Override public List<OnlineTrack> search(String keyword, int limit) throws SourceException {
        String url = SEARCH_API + "?keyword=" + Http.encode(keyword)
                + "&page=1&pagesize=" + limit
                + "&platform=WebFilter&userid=-1&clientver=2000&iscorrection=1"
                + "&privilege_filter=0&filter=10&token=&appid=1014&signature=";
        Http.Response resp = Http.get(url, Http.headers(
                "User-Agent", Http.UA_PC));
        JSONObject root = Http.jsonObject(resp);
        JSONObject data = root.optJSONObject("data");
        JSONArray lists = data == null ? null : data.optJSONArray("lists");
        if (lists == null) return empty();

        List<OnlineTrack> out = new ArrayList<>();
        for (int i = 0; i < lists.length() && out.size() < limit; i++) {
            JSONObject item = lists.optJSONObject(i);
            if (item == null) continue;
            String hash = item.optString("FileHash", "");
            if (hash.length() == 0) hash = item.optString("EMixSongID", "");
            if (hash.length() == 0) continue;
            String title = item.optString("SongName", "未知曲目");
            String artist = item.optString("SingerName", "未知歌手");
            String album = item.optString("AlbumName", "");
            String image = item.optString("Image", "");
            if (image.startsWith("//")) image = "https:" + image;
            if (image.length() > 0) image = image.replace("{size}", "400");
            long duration = item.optLong("Duration", 0L);
            String sqHash = item.optString("SQFileHash", "");
            String hqHash = item.optString("HQFileHash", "");
            if ("0".equals(sqHash)) sqHash = "";
            if ("0".equals(hqHash)) hqHash = "";
            String ext = sqHash.length() > 0 ? "flac" : "mp3";
            String playRef = hash + "|" + sqHash + "|" + hqHash;
            out.add(new OnlineTrack("kugou", hash, title, artist, album, ext,
                    Http.durationTextFromSeconds(duration), name(), image, playRef, "", ""));
        }
        return out;
    }

    @Override public ResolvedAudio resolve(OnlineTrack track, boolean preferLossless)
            throws SourceException {
        if (track == null) {
            throw new SourceException(SourceException.NO_URL, "酷狗：歌曲信息为空");
        }
        String id = track.trackId.length() > 0 ? track.trackId : track.playRef;
        if (id.length() == 0) {
            throw new SourceException(SourceException.NO_URL, "酷狗：歌曲 ID 无效，请重新搜索");
        }
        List<String> candidates = new ArrayList<>();
        String[] parts = track.playRef.split("\\|", -1);
        if (preferLossless && parts.length > 1 && parts[1].length() > 0 && !parts[1].equals(id)) {
            candidates.add(parts[1]);
        }
        candidates.add(id);
        if (preferLossless && parts.length > 2 && parts[2].length() > 0 && !parts[2].equals(id)
                && !candidates.contains(parts[2])) {
            candidates.add(parts[2]);
        }

        String lastReason = "";
        for (String hash : candidates) {
            String url = PLAY_API + "?cmd=playInfo&hash=" + Http.encode(hash);
            Http.Response resp = Http.get(url, Http.headers(
                    "Referer", "https://m.kugou.com/",
                    "User-Agent", Http.UA_MOBILE));
            if (resp.code >= 400) {
                lastReason = "接口 HTTP " + resp.code;
                continue;
            }
            try {
                JSONObject root = new JSONObject(resp.body);
                String direct = root.optString("url", "");
                if (!direct.startsWith("http")) {
                    String err = root.optString("error", "");
                    if (err.length() > 0) lastReason = err;
                    continue;
                }
                String ext = root.optString("extName", "mp3").toLowerCase(Locale.ROOT);
                if (!ext.matches("mp3|flac|m4a|aac|ogg|wav")) {
                    ext = Http.guessExt(direct, "mp3");
                }
                int bitrate = root.optInt("bitRate", 0);
                if (bitrate <= 0) bitrate = "flac".equals(ext) ? 900 : 128;
                long size = root.optLong("fileSize", 0L);
                return new ResolvedAudio(direct, ext, bitrate, size, "酷狗 · 移动端公开接口");
            } catch (Exception e) {
                lastReason = "返回数据无法解析";
            }
        }
        throw new SourceException(SourceException.NO_URL,
                "酷狗音乐：" + (lastReason.length() > 0 ? lastReason : "该曲目没有公开播放地址（可能需要会员）"));
    }

    @Override public LyricResult lyric(OnlineTrack track) throws SourceException {
        if (track == null) return null;
        String hash = track.trackId.length() > 0 ? track.trackId : track.playRef;
        if (hash.length() == 0) return null;
        long duration = parseDurationSeconds(track.duration);
        try {
            String searchUrl = LYRIC_SEARCH + "?keyword=" + Http.encode(track.songName)
                    + "&duration=" + (duration > 0 ? duration : -1)
                    + "&hash=" + Http.encode(hash);
            Http.Response sr = Http.get(searchUrl, Http.headers("User-Agent", Http.UA_PC));
            if (sr.code >= 400) return null;
            JSONObject sroot = new JSONObject(sr.body);
            JSONArray candidates = sroot.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) return null;
            JSONObject candidate = candidates.optJSONObject(0);
            if (candidate == null) return null;
            String id = candidate.optString("id", "");
            String accesskey = candidate.optString("accesskey", "");
            if (id.length() == 0 || accesskey.length() == 0) return null;
            String dlUrl = LYRIC_DOWNLOAD + "?ver=1&client=pc&id=" + Http.encode(id)
                    + "&accesskey=" + Http.encode(accesskey) + "&fmt=lrc&charset=utf8";
            Http.Response dr = Http.get(dlUrl, Http.headers("User-Agent", Http.UA_PC));
            if (dr.code >= 400) return null;
            JSONObject droot = new JSONObject(dr.body);
            String encoded = droot.optString("content", "");
            if (encoded.length() == 0) return null;
            String lrc = new String(Http.base64Decode(encoded), StandardCharsets.UTF_8);
            lrc = lrc.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n").trim();
            if (lrc.length() == 0) return null;
            return new LyricResult(lrc, "", name());
        } catch (Exception e) {
            return null;
        }
    }

    private static long parseDurationSeconds(String value) {
        if (value == null || value.length() == 0) return -1;
        try {
            String[] parts = value.split(":");
            if (parts.length == 2) {
                return Long.parseLong(parts[0].trim()) * 60 + Long.parseLong(parts[1].trim());
            }
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return -1;
        }
    }
}
