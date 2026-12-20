package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 车机端直连在线音乐搜索。
 *
 * 不依赖任何电脑后端：直接访问 GD 音乐台聚合 API（musicdl 支持的 GDStudioMusicClient 同源），
 * 一次请求拿到「搜索结果 + 音频直链」，随后由 Downloader 直接落盘。
 *
 * 之所以选这条路：酷我/网易官方接口需要签名与 cookie，且返回 HTML 需 JS 渲染，
 * 车机端直连会被判「request is illegal」；聚合 API 在车机上实测可用。
 */
public final class OnlineSearch {

    /** 聚合接口地址。 */
    private static final String API = "https://music-api.gdstudio.xyz/api.php";
    /**
     * 可用音源。实测在车机上 netease / joox 可用，
     * 其余（tencent/kuwo/migu/kugou 等）返回 400，不再尝试。
     */
    private static final String[] ALL_SOURCES = {"netease", "joox"};

    /** 依用户设置筛出启用的音源。 */
    private String[] enabledSources() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (settings == null) return ALL_SOURCES;
        if (settings.sourceNetease()) out.add("netease");
        if (settings.sourceJoox()) out.add("joox");
        // 全部关闭时兜底用网易云，避免搜索必然为空
        if (out.isEmpty()) out.add("netease");
        return out.toArray(new String[0]);
    }

    private Settings settings;

    public void setSettings(Settings s) { this.settings = s; }

    public interface Callback {
        void onItem(OnlineTrack track);
        void onDone(int total, String error);
    }

    private volatile HttpURLConnection connection;
    private volatile boolean cancelled;

    public void cancel() {
        cancelled = true;
        HttpURLConnection c = connection;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    /**
     * 搜索并逐条解析直链。每条结果要额外一次 url 请求，所以边走边回调。
     * 全部在调用方的工作线程执行。
     */
    public void search(String keyword, Callback callback) {
        cancelled = false;
        List<OnlineTrack> found = new ArrayList<>();
        String error = "";
        try {
            for (String source : enabledSources()) {
                if (cancelled) break;
                String searchUrl = API + "?types=search&source=" + source
                        + "&name=" + URLEncoder.encode(keyword, "UTF-8")
                        + "&count=" + (settings == null ? 8 : settings.searchCount())
                        + "&pages=1";
                String body = httpGet(searchUrl);
                if (body == null || !body.trim().startsWith("[")) continue;
                JSONArray array = new JSONArray(body);
                for (int i = 0; i < array.length() && !cancelled; i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    OnlineTrack track = resolve(source, item);
                    if (track != null) {
                        found.add(track);
                        callback.onItem(track);
                    }
                }
            }
            if (found.isEmpty() && error.isEmpty()) error = "没有找到可下载的结果";
        } catch (Exception e) {
            error = describe(e);
        }
        callback.onDone(found.size(), cancelled ? "" : error);
    }

    /** 搜索结果只有元数据，直链要再问一次。拿不到直链的条目直接丢弃。 */
    private OnlineTrack resolve(String source, JSONObject item) {
        try {
            String id = item.optString("id", item.optString("url_id", ""));
            if (id.length() == 0) return null;
            String urlJson = httpGet(API + "?types=url&source=" + source + "&id="
                    + URLEncoder.encode(id, "UTF-8") + "&br=" + (settings == null || settings.losslessFirst() ? 999 : 320));
            if (urlJson == null) return null;
            JSONObject obj = new JSONObject(urlJson);
            String direct = obj.optString("url", "");
            if (!direct.startsWith("http")) return null;

            String name = item.optString("name", "");
            String artists = joinArtists(item.optJSONArray("artist"));
            String album = item.optString("album", "");
            long size = obj.optLong("size", 0L);
            String ext = guessExt(direct, obj.optInt("br", 0));
            return new OnlineTrack(id, name, artists, album, ext,
                    size > 0 ? Downloader.humanSize(size) : "",
                    "", "netease".equals(source) ? "网易云" : "JOOX",
                    direct, size);
        } catch (Exception e) {
            return null;
        }
    }

    private static String joinArtists(JSONArray artists) {
        if (artists == null || artists.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < artists.length(); i++) {
            if (i > 0) sb.append('/');
            sb.append(artists.optString(i, ""));
        }
        return sb.toString();
    }

    private static String guessExt(String url, int br) {
        String lower = url.toLowerCase(java.util.Locale.US);
        if (lower.contains(".flac")) return "flac";
        if (lower.contains(".m4a")) return "m4a";
        if (lower.contains(".aac")) return "aac";
        if (lower.contains(".wav")) return "wav";
        if (lower.contains(".ogg")) return "ogg";
        // 聚合接口 br>=999 一般是无损
        return br >= 999 ? "flac" : "mp3";
    }

    private String httpGet(String url) {
        HttpURLConnection conn = null;
        BufferedReader reader = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            connection = conn;
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(OnlineConfig.CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(OnlineConfig.SEARCH_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11)");
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while (!cancelled && (line = reader.readLine()) != null) sb.append(line);
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (reader != null) { try { reader.close(); } catch (Exception ignored) { } }
            if (conn != null) conn.disconnect();
            connection = null;
        }
    }

    static String describe(Exception e) {
        String name = e.getClass().getSimpleName();
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (name.contains("UnknownHost")) return "无法解析接口域名，检查车机是否联网";
        if (name.contains("Timeout") || name.contains("SocketTimeout")) return "网络超时，稍后重试";
        if (name.contains("Connect")) return "连不上音乐接口，检查车机网络";
        if (message.contains("cleartext")) return "系统拦截明文 HTTP";
        return "搜索失败：" + name + (message.isEmpty() ? "" : " " + message);
    }
}
