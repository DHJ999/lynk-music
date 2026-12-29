package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 网易云音乐音源：公开搜索 / 播放地址 / 歌词接口。
 *
 * 接口思路与回退顺序参考 RuiC-MusicDock 的 musicdock/sources/netease.py
 * （Copyright (c) 2026 HRuiCcc, MIT License）：
 *   1) 官方公开搜索接口（无需登录）
 *   2) 官方播放地址接口（未登录一般 320K，登录曲目可能无直链）
 *   3) 官方外链播放地址兜底（128K）
 * 同时参考 Meting 的 provider 拆分：搜索 / 直链 / 歌词 / 封面各自独立。
 */
public final class NeteaseSource extends MusicSource {
    private static final String SEARCH_API = "https://music.163.com/api/cloudsearch/pc";
    private static final String PLAYER_API = "https://music.163.com/api/song/enhance/player/url/v1";
    private static final String LYRIC_API = "https://music.163.com/api/song/lyric";
    private static final String OUTER_API = "https://music.163.com/song/media/outer/url?id=";

    @Override public String key() { return "netease"; }
    @Override public String name() { return "网易云"; }
    @Override public boolean supportsLossless() { return true; }

    private static Map<String, String> headers() {
        return Http.headers(
                "Referer", "https://music.163.com/",
                "User-Agent", Http.UA_MOBILE);
    }

    @Override public List<OnlineTrack> search(String keyword, int limit)
            throws SourceException {
        String form = Http.form("s", keyword, "type", "1", "limit", String.valueOf(limit), "offset", "0");
        Http.Response resp = Http.postForm(SEARCH_API, headers(), form);
        JSONObject root = Http.jsonObject(resp);
        JSONObject result = root.optJSONObject("result");
        JSONArray songs = result == null ? null : result.optJSONArray("songs");
        if (songs == null) return empty();

        List<OnlineTrack> out = new ArrayList<>();
        for (int i = 0; i < songs.length() && out.size() < limit; i++) {
            JSONObject song = songs.optJSONObject(i);
            if (song == null) continue;
            String id = song.optString("id", "");
            if (id.length() == 0) continue;
            String title = song.optString("name", "未知曲目");
            String artists = joinArtists(song.optJSONArray("ar"));
            JSONObject albumObj = song.optJSONObject("al");
            String album = albumObj == null ? "" : albumObj.optString("name", "");
            String cover = albumObj == null ? "" : albumObj.optString("picUrl", "");
            if (cover.length() > 0 && !cover.contains("?")) cover += "?param=240y240";
            long dt = song.optLong("dt", 0L);
            int maxbr = 0;
            JSONObject privilege = song.optJSONObject("privilege");
            if (privilege != null) maxbr = privilege.optInt("maxbr", 0);
            boolean lossless = maxbr >= 999000 || song.optJSONObject("sq") != null || song.optJSONObject("hr") != null;
            String ext = lossless ? "flac" : "mp3";
            out.add(new OnlineTrack("netease", id, title, artists, album, ext,
                    Http.durationText(dt), name(), cover, "", "", ""));
        }
        return out;
    }

    @Override public ResolvedAudio resolve(OnlineTrack track, boolean preferLossless)
            throws SourceException {
        String id = idOf(track);
        if (id.length() == 0) {
            throw new SourceException(SourceException.NO_URL, "网易云：歌曲 ID 无效，请重新搜索");
        }
        String[] levels = preferLossless
                ? new String[]{"lossless", "exhigh", "standard"}
                : new String[]{"exhigh", "standard"};
        for (String level : levels) {
            String idsParam = Http.encode("[" + id + "]");
            String query = "?ids=" + idsParam + "&level=" + level + "&encodeType=mp3";
            String form = "ids=" + idsParam + "&level=" + level + "&encodeType=mp3";
            Http.Response resp = Http.postForm(PLAYER_API + query, headers(), form);
            if (resp.code >= 400) continue;
            JSONObject root;
            try {
                root = new JSONObject(resp.body);
            } catch (Exception e) {
                continue;
            }
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) continue;
            JSONObject item = data.optJSONObject(0);
            if (item == null) continue;
            String url = item.optString("url", "");
            if (!url.startsWith("http")) continue;
            int br = item.optInt("br", 0) / 1000;
            long size = item.optLong("size", 0L);
            String ext = Http.guessExt(url, br >= 900 || "lossless".equals(level) ? "flac" : "mp3");
            return new ResolvedAudio(url, ext, br, size, "网易云 · 官方接口");
        }

        // 官方外链兜底（公开可访问，通常 128K mp3）
        String outer = OUTER_API + id + ".mp3";
        Http.Probe probe = Http.probeAudio(outer, headers());
        if (probe.ok) {
            return new ResolvedAudio(outer, probe.ext.length() == 0 ? "mp3" : probe.ext,
                    128, probe.size, "网易云 · 外链地址");
        }
        throw new SourceException(SourceException.NO_URL,
                "网易云：该曲目没有公开播放地址（可能需要会员）");
    }

    @Override public LyricResult lyric(OnlineTrack track) throws SourceException {
        String id = idOf(track);
        if (id.length() == 0) return null;
        String url = LYRIC_API + "?id=" + Http.encode(id) + "&lv=1&kv=1&tv=-1";
        Http.Response resp = Http.get(url, headers());
        if (resp.code >= 400) return null;
        try {
            JSONObject root = new JSONObject(resp.body);
            JSONObject lrcObj = root.optJSONObject("lrc");
            JSONObject tObj = root.optJSONObject("tlyric");
            String lrc = lrcObj == null ? "" : lrcObj.optString("lyric", "");
            String trans = tObj == null ? "" : tObj.optString("lyric", "");
            lrc = lrc.replace("\r", "").trim();
            if (lrc.length() == 0) return null;
            return new LyricResult(lrc, trans.replace("\r", "").trim(), name());
        } catch (Exception e) {
            throw new SourceException(SourceException.PARSE, "网易云歌词解析失败", e);
        }
    }

    private static String idOf(OnlineTrack track) {
        if (track == null) return "";
        if (track.trackId != null && track.trackId.length() > 0) return track.trackId;
        return track.token == null ? "" : track.token;
    }

    private static String joinArtists(JSONArray artists) {
        if (artists == null || artists.length() == 0) return "未知歌手";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < artists.length(); i++) {
            JSONObject a = artists.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name", "");
            if (name.length() == 0) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(name);
        }
        return sb.length() == 0 ? "未知歌手" : sb.toString();
    }
}
