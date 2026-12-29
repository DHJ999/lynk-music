package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 煎饼（jbsou.cn）渠道客户端。
 *
 * 思路参考 CoCo Downloader 的 src/lib/providers/jbsou-session.ts 与
 * src/lib/providers/impl/jianbin.ts（MIT License）：
 *   1) 先 GET 首页，从 document.cookie 或 Set-Cookie 里拿到 mk_visit 访问会话；
 *   2) POST 搜索接口（type=qq / kugou / ...）拿到带签名的临时解析地址；
 *   3) GET 解析地址，302 Location 就是音频直链 / 封面 / 歌词。
 * 不执行任何远端脚本，只做正则提取。
 */
final class JbsouClient {
    private static final String BASE = "https://www.jbsou.cn/";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36";
    private static final Pattern VISIT_COOKIE =
            Pattern.compile("document\\.cookie\\s*=\\s*[\"'](mk_visit=[^;\"']+)");

    private String cookie = "";

    synchronized void reset() {
        cookie = "";
    }

    private synchronized String ensureCookie() throws SourceException {
        if (cookie != null && cookie.length() > 0) return cookie;
        Map<String, String> jar = new LinkedHashMap<>();
        for (int attempt = 0; attempt < 3; attempt++) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", UA);
            headers.put("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
            if (!jar.isEmpty()) headers.put("Cookie", join(jar));
            Http.Response resp = Http.get(BASE, headers);
            collectCookies(resp, jar);
            Matcher m = VISIT_COOKIE.matcher(resp.body);
            if (m.find()) {
                String pair = m.group(1);
                int eq = pair.indexOf('=');
                if (eq > 0) jar.put(pair.substring(0, eq), pair.substring(eq + 1));
                cookie = join(jar);
                return cookie;
            }
            if (resp.body.contains("j-input") && !jar.isEmpty()) {
                cookie = join(jar);
                return cookie;
            }
        }
        if (!jar.isEmpty()) {
            cookie = join(jar);
            return cookie;
        }
        throw new SourceException(SourceException.API, "煎饼渠道访问会话初始化失败");
    }

    private static void collectCookies(Http.Response resp, Map<String, String> jar) {
        if (resp.headers == null) return;
        for (Map.Entry<String, List<String>> e : resp.headers.entrySet()) {
            if (e.getKey() == null || !e.getKey().equalsIgnoreCase("Set-Cookie")) continue;
            List<String> values = e.getValue();
            if (values == null) continue;
            for (String value : values) {
                if (value == null) continue;
                int semi = value.indexOf(';');
                String pair = semi > 0 ? value.substring(0, semi) : value;
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    jar.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }
    }

    private static String join(Map<String, String> jar) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    JSONArray search(String type, String keyword) throws SourceException {
        for (int attempt = 0; attempt < 2; attempt++) {
            String ck = ensureCookie();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", UA);
            headers.put("Accept", "application/json, text/javascript, */*; q=0.01");
            headers.put("X-Requested-With", "XMLHttpRequest");
            headers.put("Referer", BASE);
            headers.put("Origin", "https://www.jbsou.cn");
            headers.put("Cookie", ck);
            String form = Http.form("input", keyword, "filter", "name", "type", type, "page", "1");
            Http.Response resp = Http.postForm(BASE, headers, form);
            boolean retry = resp.code == 403 || resp.body.contains("刷新页面");
            if (!retry) {
                try {
                    JSONObject root = new JSONObject(resp.body);
                    if (root.optInt("code", 0) == 200) {
                        JSONArray data = root.optJSONArray("data");
                        if (data != null) return data;
                    }
                    if (root.optInt("code", 0) == 403) retry = true;
                } catch (Exception ignored) {
                    retry = resp.code >= 400;
                }
            }
            if (!retry) break;
            reset();
        }
        throw new SourceException(SourceException.API, "煎饼渠道搜索失败或会话失效");
    }

    /** 请求带签名的临时地址；返回原始响应（302 时 Location 即目标）。 */
    Http.Response fetchRef(String ref) throws SourceException {
        if (ref == null || ref.length() == 0) {
            throw new SourceException(SourceException.NO_URL, "煎饼渠道解析地址为空");
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            String ck = ensureCookie();
            String url = ref.startsWith("http") ? ref
                    : BASE + (ref.startsWith("/") ? ref.substring(1) : ref);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", UA);
            headers.put("Referer", BASE);
            headers.put("Cookie", ck);
            Http.Response resp = Http.getNoRedirect(url, headers);
            if (resp.code == 403 || resp.body.contains("刷新页面")) {
                reset();
                continue;
            }
            return resp;
        }
        throw new SourceException(SourceException.API, "煎饼渠道会话失效，请重试");
    }

    /** 解析临时地址得到最终 302 目标；若不是跳转则尝试从 JSON/文本里取 http 地址。 */
    String resolveUrl(String ref) throws SourceException {
        Http.Response resp = fetchRef(ref);
        if (resp.location != null && resp.location.startsWith("http")) return resp.location;
        if (resp.body != null) {
            String trimmed = resp.body.trim();
            if (trimmed.startsWith("http")) return trimmed;
            if (trimmed.startsWith("{")) {
                try {
                    JSONObject root = new JSONObject(trimmed);
                    JSONObject data = root.optJSONObject("data");
                    String url = data == null ? "" : data.optString("url", "");
                    if (url.startsWith("http")) return url;
                    url = root.optString("url", "");
                    if (url.startsWith("http")) return url;
                } catch (Exception ignored) { }
            }
        }
        return "";
    }
}
