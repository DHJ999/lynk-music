package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 咪咕音乐音源：搜索 / 匿名试听地址 / 歌词。
 *
 * 搜索接口来自咪咕音乐公开 H5 搜索页使用的 MIGUM3.0 搜索接口；
 * 播放地址使用 H5 播放器同款 listen/v2.0 匿名试听接口（请求体按页面脚本做简单字节混淆，
 * 响应带 signature 头时按同样规则解出 JSON），不携带任何账号 Cookie，不破解受保护音频。
 * 思路参考 Meting / CoCo Downloader 的「统一 Provider + 匿名公开接口」设计。
 */
public final class MiguSource extends MusicSource {
    private static final String SEARCH_API =
            "https://pd.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do";
    private static final String LISTEN_API =
            "https://app.c.nf.migu.cn/strategy/pc/listen/v2.0";
    private static final String LISTEN_KEY = "Jk8qzuePiJ1qE3mDYhLQ3T73DtDoAhLP";

    @Override public String key() { return "migu"; }
    @Override public String name() { return "咪咕"; }
    @Override public boolean supportsLossless() { return true; }

    private static Map<String, String> searchHeaders() {
        return Http.headers(
                "Referer", "https://music.migu.cn/",
                "User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) "
                        + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1");
    }

    private static Map<String, String> listenHeaders() {
        return Http.headers(
                "Referer", "https://music.migu.cn/v5/",
                "Origin", "https://music.migu.cn",
                "User-Agent", Http.UA_MOBILE,
                "channel", "014X031",
                "subchannel", "014X031",
                "appId", "music",
                "platform", "H5",
                "ua", "Android_migu",
                "version", "6.8.8",
                "IMEI", "h5page",
                "IMSI", "h5page",
                "test", "00",
                "birth", "h5page",
                "logId", "cfrom=&appId=music",
                "deviceId", "abcdef0123456789abcdef0123456789");
    }

    @Override public List<OnlineTrack> search(String keyword, int limit) throws SourceException {
        String switchJson = "{\"song\":1,\"album\":0,\"singer\":0,\"tagSong\":0,\"mv\":0}";
        String url = SEARCH_API + "?text=" + Http.encode(keyword)
                + "&pageNo=1&pageSize=" + limit
                + "&searchSwitch=" + Http.encode(switchJson);
        Http.Response resp = Http.get(url, searchHeaders());
        JSONObject root = Http.jsonObject(resp);
        JSONObject resultData = root.optJSONObject("songResultData");
        JSONArray result = resultData == null ? null : resultData.optJSONArray("result");
        if (result == null) return empty();

        List<OnlineTrack> out = new ArrayList<>();
        for (int i = 0; i < result.length() && out.size() < limit; i++) {
            JSONObject item = result.optJSONObject(i);
            if (item == null) continue;
            String contentId = item.optString("contentId", "");
            if (contentId.length() == 0) continue;
            String copyrightId = item.optString("copyrightId", "");
            String title = item.optString("name", "未知曲目");
            String artists = joinSingers(item.optJSONArray("singers"));
            String album = "";
            JSONArray albums = item.optJSONArray("albums");
            if (albums != null && albums.length() > 0) {
                JSONObject al = albums.optJSONObject(0);
                if (al != null) album = al.optString("name", "");
            }
            String cover = pickCover(item.optJSONArray("imgItems"));
            String lrcUrl = item.optString("lrcUrl", "");
            String ext = hasLossless(item) ? "flac" : "mp3";
            out.add(new OnlineTrack("migu", contentId, title, artists, album, ext, "",
                    name(), cover, copyrightId, lrcUrl, ""));
        }
        return out;
    }

    @Override public ResolvedAudio resolve(OnlineTrack track, boolean preferLossless)
            throws SourceException {
        if (track == null) {
            throw new SourceException(SourceException.NO_URL, "咪咕：歌曲信息为空");
        }
        String contentId = track.trackId.length() > 0 ? track.trackId : track.token;
        String copyrightId = track.playRef;
        if (contentId.length() == 0) {
            throw new SourceException(SourceException.NO_URL, "咪咕：歌曲 ID 无效，请重新搜索");
        }
        String[] tones = preferLossless
                ? new String[]{"SQ", "HQ", "PQ"}
                : new String[]{"PQ"};
        String lastReason = "";
        for (String tone : tones) {
            JSONObject data;
            try {
                data = listen(contentId, copyrightId, tone);
            } catch (SourceException e) {
                lastReason = e.getMessage();
                continue;
            }
            if (data == null) continue;
            String url = data.optString("url", "");
            if (url.startsWith("http")) {
                String ext = Http.guessExt(url, "SQ".equals(tone) ? "flac" : "mp3");
                int bitrate = "SQ".equals(tone) ? 900 : ("HQ".equals(tone) ? 320 : 128);
                return new ResolvedAudio(url, ext, bitrate, 0L, "咪咕 · 匿名试听接口");
            }
            JSONObject dialog = data.optJSONObject("dialogInfo");
            String text = dialog == null ? "" : dialog.optString("text", "");
            if (text.length() > 0) lastReason = text;
        }
        throw new SourceException(SourceException.NO_URL,
                "咪咕音乐：" + (lastReason.length() > 0 ? lastReason
                        : "该曲目没有公开播放地址（可能需要会员或登录）"));
    }

    @Override public LyricResult lyric(OnlineTrack track) throws SourceException {
        if (track == null) return null;
        String lrcUrl = track.lyricRef;
        if (lrcUrl.length() == 0) {
            try {
                String contentId = track.trackId.length() > 0 ? track.trackId : track.token;
                JSONObject data = listen(contentId, track.playRef, "PQ");
                lrcUrl = data == null ? "" : data.optString("lrcUrl", "");
            } catch (SourceException ignored) {
                return null;
            }
        }
        if (!lrcUrl.startsWith("http")) return null;
        try {
            Http.Response resp = Http.get(lrcUrl, Http.headers("User-Agent", Http.UA_MOBILE));
            if (resp.code >= 400) return null;
            String lrc = resp.body.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n").trim();
            if (lrc.length() == 0) return null;
            return new LyricResult(lrc, "", name());
        } catch (Exception e) {
            return null;
        }
    }

    /** 调用 H5 匿名 listen/v2.0 接口，返回解密后的 data 对象。 */
    private JSONObject listen(String contentId, String copyrightId, String tone) throws SourceException {
        String url = LISTEN_API + "?contentId=" + Http.encode(contentId)
                + "&copyrightId=" + Http.encode(copyrightId == null ? "" : copyrightId)
                + "&resourceType=2&netType=01&toneFlag=" + Http.encode(tone) + "&scene=";
        Http.Response resp = Http.get(url, listenHeaders());
        if (resp.code >= 400) {
            throw new SourceException(SourceException.API, "咪咕接口返回 HTTP " + resp.code);
        }
        String body;
        String sig = resp.header("signature");
        if ("1".equals(sig) || looksEncrypted(resp.raw)) {
            body = decrypt(resp.raw);
        } else {
            body = resp.body;
        }
        if (body == null || body.length() == 0) {
            throw new SourceException(SourceException.PARSE, "咪咕接口返回空数据");
        }
        try {
            JSONObject root = new JSONObject(body);
            String code = root.optString("code", "");
            if (code.length() > 0 && !"000000".equals(code)) {
                throw new SourceException(SourceException.API,
                        "咪咕接口错误：" + root.optString("info", code));
            }
            return root.optJSONObject("data");
        } catch (SourceException e) {
            throw e;
        } catch (Exception e) {
            throw new SourceException(SourceException.PARSE, "咪咕接口返回了无法解析的数据", e);
        }
    }

    private static boolean looksEncrypted(byte[] raw) {
        return raw != null && raw.length >= 4
                && (raw[0] & 0xFF) == 0xAB && (raw[1] & 0xFF) == 0xCD && raw[2] == 1;
    }

    /** 按 Migu H5 SDK 的 dD/vD 规则解密响应：out[i] = enc[i] + rnd - key[i % len]。 */
    private static String decrypt(byte[] raw) throws SourceException {
        if (!looksEncrypted(raw)) {
            throw new SourceException(SourceException.PARSE, "咪咕接口响应格式异常");
        }
        int rnd = raw[3] & 0xFF;
        byte[] key = LISTEN_KEY.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[raw.length - 4];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (((raw[4 + i] & 0xFF) + rnd - (key[i % key.length] & 0xFF)) & 0xFF);
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    private static boolean hasLossless(JSONObject item) {
        for (String key : new String[]{"newRateFormats", "rateFormats"}) {
            JSONArray arr = item.optJSONArray(key);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject f = arr.optJSONObject(i);
                if (f == null) continue;
                String type = f.optString("formatType", "").toUpperCase(Locale.ROOT);
                String fileType = f.optString("fileType", "").toLowerCase(Locale.ROOT);
                String androidFileType = f.optString("androidFileType", "").toLowerCase(Locale.ROOT);
                if ("SQ".equals(type) || "flac".equals(fileType) || "flac".equals(androidFileType)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String joinSingers(JSONArray singers) {
        if (singers == null || singers.length() == 0) return "未知歌手";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < singers.length(); i++) {
            JSONObject singer = singers.optJSONObject(i);
            if (singer == null) continue;
            String name = singer.optString("name", "");
            if (name.length() == 0) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(name);
        }
        return sb.length() == 0 ? "未知歌手" : sb.toString();
    }

    private static String pickCover(JSONArray imgs) {
        if (imgs == null) return "";
        String fallback = "";
        for (int i = 0; i < imgs.length(); i++) {
            JSONObject img = imgs.optJSONObject(i);
            if (img == null) continue;
            String url = img.optString("img", "");
            if (url.length() == 0) continue;
            if (fallback.length() == 0) fallback = url;
            if ("03".equals(img.optString("imgSizeType", ""))) return url;
        }
        return fallback;
    }
}
