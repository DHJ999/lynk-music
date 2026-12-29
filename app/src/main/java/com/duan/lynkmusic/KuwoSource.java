package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 酷我音乐音源：公开搜索 / 移动端播放地址 / 歌词。
 *
 * 搜索与播放地址接口思路参考 RuiC-MusicDock 的 musicdock/sources/kuwo.py
 * （Copyright (c) 2026 HRuiCcc, MIT License）；
 * 歌词与天宝兜底接口参考 CoCo Downloader 的
 * src/lib/providers/impl/bodian.ts 与 src/lib/lyrics/kuwo.ts（MIT License）。
 */
public final class KuwoSource extends MusicSource {
    private static final String SEARCH_API = "http://search.kuwo.cn/r.s";
    private static final String PLAY_API = "http://mobi.kuwo.cn/mobi.s";
    private static final String LYRIC_API = "https://m.kuwo.cn/newh5/singles/songinfoandlrc";
    private static final String SOURCE_APP = "kwplayer_ar_5.1.0.0_B_jiakong_vh.apk";
    private static final String SOURCE_APP_TIANBAO = "kwplayerhd_ar_4.3.0.8_tianbao_T1A_qirui.apk";

    @Override public String key() { return "kuwo"; }
    @Override public String name() { return "酷我"; }
    @Override public boolean supportsLossless() { return true; }

    @Override public List<OnlineTrack> search(String keyword, int limit) throws SourceException {
        String url = SEARCH_API + "?all=" + Http.encode(keyword)
                + "&ft=music&itemset=web_2013&client=kt&pn=0&rn=" + limit
                + "&rformat=json&encoding=utf8";
        Http.Response resp = Http.get(url, Http.headers(
                "Referer", "http://www.kuwo.cn/",
                "User-Agent", Http.UA_MOBILE));
        JSONObject root = Http.parseLooseObject(resp.body);
        JSONArray list = root.optJSONArray("abslist");
        if (list == null) list = root.optJSONArray("musiclist");
        if (list == null) return empty();

        List<OnlineTrack> out = new ArrayList<>();
        for (int i = 0; i < list.length() && out.size() < limit; i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("DC_TARGETID", "");
            if (id.length() == 0) id = item.optString("MUSICRID", "");
            id = id.replace("MUSIC_", "").trim();
            if (id.length() == 0) continue;
            String title = Http.cleanKuwoText(firstNonEmpty(item, "SONGNAME", "NAME"));
            if (title.length() == 0) title = "未知曲目";
            String artist = Http.cleanKuwoText(firstNonEmpty(item, "ARTIST", "AARTIST"));
            if (artist.length() == 0) artist = "未知歌手";
            String album = Http.cleanKuwoText(firstNonEmpty(item, "ALBUM"));
            String formats = item.optString("FORMATS", "");
            String ext = formats.toUpperCase(Locale.ROOT).contains("FLAC") ? "flac" : "mp3";
            long duration = parseLong(item.optString("DURATION", "0"));
            String pic = firstNonEmpty(item, "web_albumpic_short", "PICPATH");
            if (pic.length() > 0 && !pic.startsWith("http")) {
                pic = "https://img1.kuwo.cn/star/albumcover/" + (pic.startsWith("/") ? pic.substring(1) : pic);
            }
            out.add(new OnlineTrack("kuwo", id, title, artist, album, ext,
                    Http.durationTextFromSeconds(duration), name(), pic, "", "", ""));
        }
        return out;
    }

    @Override public ResolvedAudio resolve(OnlineTrack track, boolean preferLossless)
            throws SourceException {
        String id = track == null ? "" : (track.trackId.length() > 0 ? track.trackId : track.token);
        if (id.length() == 0) {
            throw new SourceException(SourceException.NO_URL, "酷我：歌曲 ID 无效，请重新搜索");
        }
        String[] brs = preferLossless
                ? new String[]{"2000kflac", "320kmp3", "128kmp3"}
                : new String[]{"320kmp3", "128kmp3"};
        ResolvedAudio audio = tryConvert(id, brs, SOURCE_APP, Http.headers("User-Agent", "okhttp/3.10.0"), "酷我 · 移动端公开接口");
        if (audio != null) return audio;

        // CoCo 波点 · 天宝接口兜底
        audio = tryConvert(id, new String[]{"2000kflac", "320kmp3", "128kmp3"}, SOURCE_APP_TIANBAO,
                Http.headers("User-Agent", "Dart/2.19 (dart:io)", "plat", "ar", "channel", "aliopen"),
                "酷我 · 天宝接口");
        if (audio != null) return audio;

        throw new SourceException(SourceException.NO_URL,
                "酷我：该曲目没有公开播放地址（可能需要会员）");
    }

    private ResolvedAudio tryConvert(String id, String[] brs, String sourceApp,
                                     Map<String, String> headers, String provider) {
        for (String br : brs) {
            try {
                String params = "f=web&source=" + Http.encode(sourceApp)
                        + "&type=convert_url_with_sign&br=" + br + "&rid=" + Http.encode(id);
                String url = PLAY_API + "?" + params;
                if (provider.contains("天宝")) {
                    url = url + "&user=2333333";
                }
                Http.Response resp = Http.get(url, headers);
                if (resp.code >= 400) continue;
                JSONObject root;
                try {
                    root = new JSONObject(resp.body);
                } catch (Exception e) {
                    continue;
                }
                JSONObject data = root.optJSONObject("data");
                if (data == null) continue;
                String direct = data.optString("url", "");
                if (!direct.startsWith("http")) continue;
                if (br.contains("flac") && !direct.toLowerCase(Locale.ROOT).contains("flac")
                        && !"flac".equalsIgnoreCase(data.optString("format", ""))) {
                    continue;
                }
                String fmt = data.optString("format", "mp3").toLowerCase(Locale.ROOT);
                if (!fmt.matches("mp3|flac|m4a|aac|ogg|wav|wma")) {
                    fmt = direct.toLowerCase(Locale.ROOT).contains("flac") ? "flac" : "mp3";
                }
                int bitrate = (int) parseDouble(data.optString("bitrate", "0"));
                if (bitrate > 1000) bitrate = fmt.equals("mp3") ? 320 : 0;
                if ("flac".equals(fmt) && bitrate == 0) bitrate = 900;
                long size = parseLong(data.optString("size", "0"));
                return new ResolvedAudio(direct, fmt, bitrate, size, provider);
            } catch (SourceException ignored) {
                // 单次转换失败，继续尝试下一个码率
            }
        }
        return null;
    }

    @Override public LyricResult lyric(OnlineTrack track) throws SourceException {
        String id = track == null ? "" : (track.trackId.length() > 0 ? track.trackId : track.token);
        if (id.length() == 0) return null;
        // CoCo 使用的波点歌词接口：q 参数为 base64 的查询串，返回内容也是 base64
        String query = "type=lyric&req=2&lrcx=1&rid=" + id
                + "&songname=&artist=&corp=kuwo&fromchannel=bodian";
        String q = Http.encode(Http.base64Encode(query.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String url = "http://mlyric.kuwo.cn/mobi.s?f=bodian&q=" + q + "&uid=-1&token=";
        try {
            Http.Response resp = Http.get(url, Http.headers("User-Agent", Http.UA_MOBILE));
            if (resp.code < 400) {
                JSONObject root = new JSONObject(resp.body);
                JSONObject data = root.optJSONObject("data");
                String content = data == null ? "" : data.optString("content", "");
                if (content.length() > 0) {
                    String lrc = new String(Http.base64Decode(content), java.nio.charset.StandardCharsets.UTF_8);
                    lrc = cleanLrc(lrc);
                    if (lrc.length() > 0) return new LyricResult(lrc, "", name());
                }
            }
        } catch (Exception ignored) {
            // 走下面的新接口兜底
        }
        try {
            String fallback = LYRIC_API + "?musicId=" + Http.encode(id);
            Http.Response resp = Http.get(fallback, Http.headers(
                    "Referer", "https://m.kuwo.cn/yinyue/" + id,
                    "User-Agent", Http.UA_MOBILE));
            if (resp.code < 400) {
                JSONObject root = new JSONObject(resp.body);
                JSONObject data = root.optJSONObject("data");
                JSONArray lines = data == null ? null : data.optJSONArray("lrclist");
                if (lines != null && lines.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < lines.length(); i++) {
                        JSONObject line = lines.optJSONObject(i);
                        if (line == null) continue;
                        double sec = parseDouble(line.optString("time", "0"));
                        int min = (int) (sec / 60);
                        double rem = sec - min * 60;
                        sb.append(String.format(Locale.US, "[%02d:%05.2f]%s\n", min, rem,
                                line.optString("line", "").trim()));
                    }
                    String lrc = cleanLrc(sb.toString());
                    if (lrc.length() > 0) return new LyricResult(lrc, "", name());
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String cleanLrc(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n");
        s = s.replaceAll("<-?\\d+,-?\\d+>", "");
        s = s.replaceAll("\n{3,}", "\n\n");
        return s.trim();
    }

    private static String firstNonEmpty(JSONObject item, String... keys) {
        for (String key : keys) {
            String value = item.optString(key, "");
            if (value != null && value.length() > 0 && !"NULL".equalsIgnoreCase(value)) return value;
        }
        return "";
    }

    private static long parseLong(String value) {
        try { return (long) Double.parseDouble(value.trim()); } catch (Exception e) { return 0L; }
    }

    private static double parseDouble(String value) {
        try { return Double.parseDouble(value.trim()); } catch (Exception e) { return 0d; }
    }
}
