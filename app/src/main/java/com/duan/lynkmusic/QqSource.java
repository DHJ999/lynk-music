package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * QQ 音乐音源。
 *
 * 搜索与解析渠道参考 CoCo Downloader 的 QQ 渠道
 * （src/lib/providers/impl/qq.ts、src/lib/providers/impl/jianbin.ts，MIT License）与
 * Meting 的 tencent provider（Copyright (c) 2018 METO, MIT License）：
 *   - 主路径：煎饼渠道（jbsou.cn）搜索并返回带签名的临时解析地址；
 *   - 兜底：QQ 官方 smartbox 搜索接口（仅元数据），解析时再用歌名回查煎饼渠道；
 *   - 歌词：煎饼渠道优先，官方歌词接口兜底。
 */
public final class QqSource extends MusicSource {
    private static final String SMARTBOX =
            "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg";
    private static final String QQ_LYRIC =
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg";

    private final JbsouClient jbsou = new JbsouClient();

    @Override public String key() { return "qq"; }
    @Override public String name() { return "QQ音乐"; }
    @Override public boolean supportsLossless() { return false; }

    @Override public List<OnlineTrack> search(String keyword, int limit) throws SourceException {
        SourceException firstError = null;
        try {
            JSONArray data = jbsou.search("qq", keyword);
            List<OnlineTrack> out = new ArrayList<>();
            for (int i = 0; i < data.length() && out.size() < limit; i++) {
                JSONObject item = data.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("songid", "");
                if (id.length() == 0) continue;
                String title = item.optString("name", "未知曲目");
                String artist = item.optString("artist", "未知歌手");
                String playRef = item.optString("url", "");
                String lyricRef = item.optString("lrc", "");
                String coverRef = item.optString("cover", "");
                out.add(new OnlineTrack("qq", id, title, artist, "", "mp3", "",
                        name(), "", playRef, lyricRef, coverRef));
            }
            if (!out.isEmpty()) return out;
        } catch (SourceException e) {
            firstError = e;
        }

        // 兜底：QQ 官方 smartbox 搜索（不需要登录）
        String url = SMARTBOX + "?key=" + Http.encode(keyword)
                + "&format=json&inCharset=utf8&outCharset=utf-8";
        Http.Response resp = Http.get(url, Http.headers(
                "Referer", "https://y.qq.com/",
                "User-Agent", Http.UA_PC));
        if (resp.code >= 400) {
            if (firstError != null) throw firstError;
            throw new SourceException(SourceException.API, "QQ音乐搜索失败（HTTP " + resp.code + "）");
        }
        JSONObject root;
        try {
            root = new JSONObject(resp.body);
        } catch (Exception e) {
            if (firstError != null) throw firstError;
            throw new SourceException(SourceException.PARSE, "QQ音乐返回了无法解析的数据", e);
        }
        JSONObject data = root.optJSONObject("data");
        JSONObject song = data == null ? null : data.optJSONObject("song");
        JSONArray list = song == null ? null : song.optJSONArray("itemlist");
        List<OnlineTrack> out = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length() && out.size() < limit; i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                String mid = item.optString("mid", "");
                if (mid.length() == 0) continue;
                String title = item.optString("name", "未知曲目");
                String artist = item.optString("singer", "未知歌手");
                out.add(new OnlineTrack("qq", mid, title, artist, "", "mp3", "",
                        name(), "", "", "", ""));
            }
        }
        return out;
    }

    @Override public ResolvedAudio resolve(OnlineTrack track, boolean preferLossless)
            throws SourceException {
        String direct = "";
        if (track != null && track.playRef.length() > 0) {
            try {
                direct = jbsou.resolveUrl(track.playRef);
            } catch (SourceException ignored) {
                jbsou.reset();
            }
        }
        if (!direct.startsWith("http") && track != null) {
            // 单源内回退：用歌名重新走煎饼搜索，找到同一首的临时解析地址
            String query = track.songName + " " + track.singers;
            try {
                JSONArray data = jbsou.search("qq", query);
                JSONObject match = pickMatch(data, track);
                if (match != null) {
                    String ref = match.optString("url", "");
                    if (ref.length() > 0) direct = jbsou.resolveUrl(ref);
                }
            } catch (SourceException ignored) {
            }
        }
        if (!direct.startsWith("http")) {
            throw new SourceException(SourceException.NO_URL,
                    "QQ音乐：未取到可用播放地址（该曲目可能受版权或登录限制）");
        }
        String ext = Http.guessExt(direct, "mp3");
        return new ResolvedAudio(direct, ext, 320, 0L, "QQ音乐 · 煎饼渠道");
    }

    @Override public LyricResult lyric(OnlineTrack track) throws SourceException {
        if (track == null) return null;
        if (track.lyricRef.length() > 0) {
            try {
                Http.Response resp = jbsou.fetchRef(track.lyricRef);
                String text = resp.body == null ? "" : resp.body.trim();
                if (text.contains("[") && text.length() > 5) {
                    return new LyricResult(cleanLrc(text), "", name());
                }
            } catch (SourceException ignored) {
                jbsou.reset();
            }
        }
        // 官方歌词接口兜底
        String id = track.trackId;
        if (id.length() == 0) return null;
        String url = QQ_LYRIC + "?songmid=" + Http.encode(id)
                + "&format=json&nobase64=1&g_tk=5381";
        Http.Response resp = Http.get(url, Http.headers(
                "Referer", "https://y.qq.com/",
                "User-Agent", Http.UA_PC));
        if (resp.code >= 400) return null;
        try {
            JSONObject root = new JSONObject(resp.body);
            String lrc = Http.cleanHtml(root.optString("lyric", "")).replace("\r", "");
            String trans = Http.cleanHtml(root.optString("trans", "")).replace("\r", "");
            if (lrc.length() == 0) return null;
            return new LyricResult(cleanLrc(lrc), trans, name());
        } catch (Exception e) {
            return null;
        }
    }

    @Override public String coverUrl(OnlineTrack track) throws SourceException {
        if (track == null) return "";
        if (track.coverUrl.length() > 0) return track.coverUrl;
        if (track.coverRef.length() > 0) {
            try {
                String url = jbsou.resolveUrl(track.coverRef);
                if (url.startsWith("http")) return url;
            } catch (SourceException ignored) {
            }
        }
        return "";
    }

    private static JSONObject pickMatch(JSONArray data, OnlineTrack wanted) {
        if (data == null || wanted == null) return null;
        String wantedId = wanted.trackId == null ? "" : wanted.trackId;
        String wantTitle = normalize(wanted.songName);
        String wantArtist = normalize(wanted.singers);
        JSONObject titleMatch = null;
        for (int i = 0; i < data.length(); i++) {
            JSONObject item = data.optJSONObject(i);
            if (item == null) continue;
            if (wantedId.length() > 0 && wantedId.equals(item.optString("songid", ""))) {
                return item;
            }
            String title = normalize(item.optString("name", ""));
            boolean titleOk = wantTitle.length() > 0 && title.length() > 0
                    && (title.equals(wantTitle) || title.contains(wantTitle) || wantTitle.contains(title));
            if (!titleOk) continue;
            if (titleMatch == null) titleMatch = item;
            String artist = normalize(item.optString("artist", ""));
            if (wantArtist.length() > 0 && artist.length() > 0
                    && (artist.contains(wantArtist) || wantArtist.contains(artist))) {
                return item;
            }
        }
        return titleMatch;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return value.replaceAll("\\([^)]*\\)", "")
                .replaceAll("（[^）]*）", "")
                .replaceAll("\\s+", "")
                .trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String cleanLrc(String raw) {
        return raw.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n").trim();
    }
}
