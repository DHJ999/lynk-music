package com.duan.lynkmusic;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 在线音源公共 HTTP 工具：只用 HttpURLConnection + org.json，零第三方依赖。
 * 请求/重试/容错思路参考 MusicDock 的 http.py 与 CoCo Downloader 的 api-error.ts。
 */
final class Http {
    /** 单次接口响应体上限，避免异常大响应撑爆车机堆内存。 */
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    static final String UA_PC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private Http() { }

    static final class Response {
        final int code;
        final String body;
        final byte[] raw;
        final String contentType;
        final String location;
        final Map<String, List<String>> headers;

        Response(int code, String body, byte[] raw, String contentType, String location,
                 Map<String, List<String>> headers) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.raw = raw == null ? new byte[0] : raw;
            this.contentType = contentType == null ? "" : contentType;
            this.location = location == null ? "" : location;
            this.headers = headers;
        }

        /** 大小写不敏感读取响应头。 */
        String header(String name) {
            if (headers == null || name == null) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    List<String> values = e.getValue();
                    return values == null || values.isEmpty() ? "" : values.get(0);
                }
            }
            return "";
        }

        boolean ok() { return code >= 200 && code < 400; }
    }

    static Response request(String method, String url, Map<String, String> headers, byte[] body)
            throws SourceException {
        return request(method, url, headers, body, true, OnlineConfig.SEARCH_TIMEOUT_MS);
    }

    static Response request(String method, String url, Map<String, String> headers, byte[] body,
                            boolean followRedirects, int readTimeoutMs) throws SourceException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(followRedirects);
            conn.setConnectTimeout(OnlineConfig.CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs > 0 ? readTimeoutMs : OnlineConfig.SEARCH_TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", UA_PC);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream out = conn.getOutputStream();
                try {
                    out.write(body);
                    out.flush();
                } finally {
                    out.close();
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] raw = in == null ? new byte[0] : readAllStrict(in, MAX_RESPONSE_BYTES);
            if (in != null) try { in.close(); } catch (Exception ignored) { }
            return new Response(code, new String(raw, StandardCharsets.UTF_8), raw,
                    conn.getContentType(), conn.getHeaderField("Location"), conn.getHeaderFields());
        } catch (UnknownHostException e) {
            throw new SourceException(SourceException.NETWORK, "无法解析接口域名，请检查联网", e);
        } catch (SocketTimeoutException e) {
            throw new SourceException(SourceException.TIMEOUT, "接口请求超时", e);
        } catch (IOException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            int kind = msg.toLowerCase(Locale.ROOT).contains("timed out")
                    ? SourceException.TIMEOUT : SourceException.NETWORK;
            throw new SourceException(kind, "网络请求失败：" + msg, e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static Response get(String url, Map<String, String> headers) throws SourceException {
        return request("GET", url, headers, null, true, OnlineConfig.SEARCH_TIMEOUT_MS);
    }

    static Response getNoRedirect(String url, Map<String, String> headers) throws SourceException {
        return request("GET", url, headers, null, false, OnlineConfig.SEARCH_TIMEOUT_MS);
    }

    static Response postForm(String url, Map<String, String> headers, String form)
            throws SourceException {
        java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
        if (headers != null) h.putAll(headers);
        if (!containsIgnoreCase(h, "Content-Type")) {
            h.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        }
        return request("POST", url, h, form.getBytes(StandardCharsets.UTF_8),
                true, OnlineConfig.SEARCH_TIMEOUT_MS);
    }

    static Response postJson(String url, Map<String, String> headers, String json)
            throws SourceException {
        java.util.Map<String, String> h = new java.util.LinkedHashMap<>();
        if (headers != null) h.putAll(headers);
        if (!containsIgnoreCase(h, "Content-Type")) {
            h.put("Content-Type", "application/json; charset=UTF-8");
        }
        return request("POST", url, h, json.getBytes(StandardCharsets.UTF_8),
                true, OnlineConfig.SEARCH_TIMEOUT_MS);
    }

    private static boolean containsIgnoreCase(Map<String, String> map, String key) {
        for (String k : map.keySet()) if (k.equalsIgnoreCase(key)) return true;
        return false;
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            int allow = maxBytes > 0 ? Math.min(n, maxBytes - out.size()) : n;
            if (allow > 0) out.write(buf, 0, allow);
            if (maxBytes > 0 && out.size() >= maxBytes) break;
        }
        return out.toByteArray();
    }

    private static byte[] readAllStrict(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > maxBytes) throw new IOException("响应体超过大小上限");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 校验 HTTP 状态并解析 JSON 对象。 */
    static JSONObject jsonObject(Response r) throws SourceException {
        if (r.code >= 400) {
            throw new SourceException(SourceException.API, "接口返回 HTTP " + r.code);
        }
        try {
            return new JSONObject(r.body);
        } catch (JSONException e) {
            throw new SourceException(SourceException.PARSE, "接口返回了无法解析的数据", e);
        }
    }

    static JSONArray jsonArray(Response r) throws SourceException {
        if (r.code >= 400) {
            throw new SourceException(SourceException.API, "接口返回 HTTP " + r.code);
        }
        try {
            return new JSONArray(r.body);
        } catch (JSONException e) {
            throw new SourceException(SourceException.PARSE, "接口返回了无法解析的数据", e);
        }
    }

    static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return value == null ? "" : value;
        }
    }

    static String form(Object... pairs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (sb.length() > 0) sb.append('&');
            sb.append(encode(String.valueOf(pairs[i]))).append('=')
                    .append(encode(String.valueOf(pairs[i + 1])));
        }
        return sb.toString();
    }

    static Map<String, String> headers(String... pairs) {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    static String guessExt(String url, String fallback) {
        if (url != null) {
            String clean = url.split("\\?")[0].toLowerCase(Locale.ROOT);
            int dot = clean.lastIndexOf('.');
            if (dot > 0 && dot < clean.length() - 1) {
                String ext = clean.substring(dot + 1);
                if (ext.length() <= 5 && ext.matches("[a-z0-9]+")) return ext;
            }
        }
        return fallback == null || fallback.length() == 0 ? "mp3" : fallback;
    }

    static String durationText(long millis) {
        if (millis <= 0) return "";
        long sec = millis / 1000;
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    static String durationTextFromSeconds(long seconds) {
        if (seconds <= 0) return "";
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    /** 清理 HTML 实体与常见多余空白。 */
    static String cleanHtml(String value) {
        if (value == null) return "";
        String s = value
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
        s = s.replaceAll("&#(\\d+);", "");
        return s.trim();
    }

    /** 酷我接口偶尔返回字面量 Unicode 转义、反斜杠转义以及 HTML 实体。 */
    static String cleanKuwoText(String value) {
        if (value == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                if (next == 'u' && i + 5 < value.length()) {
                    try {
                        sb.append((char) Integer.parseInt(value.substring(i + 2, i + 6), 16));
                        i += 5;
                        continue;
                    } catch (Exception ignored) { }
                }
                if (next == '&' || next == '/') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(ch);
        }
        return cleanHtml(sb.toString()).replace("\\&", "&").replace("\\/", "/");
    }

    /**
     * 兼容单引号伪 JSON（酷我 r.s 接口返回 {'abslist':[...]}）。
     * 逐字符扫描，把单引号字符串转成合法 JSON 字符串。
     */
    static String normalizeLooseJson(String raw) {
        StringBuilder out = new StringBuilder(raw.length() + 16);
        boolean inSingle = false;
        boolean inDouble = false;
        boolean escape = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (inSingle) {
                if (escape) {
                    if (ch == '\'') {
                        out.append('\'');
                    } else if (ch == '"') {
                        out.append("\\\"");
                    } else if (ch == '\\') {
                        out.append("\\\\");
                    } else {
                        out.append('\\').append(ch);
                    }
                    escape = false;
                } else if (ch == '\\') {
                    escape = true;
                } else if (ch == '\'') {
                    out.append('"');
                    inSingle = false;
                } else if (ch == '"') {
                    out.append("\\\"");
                } else {
                    out.append(ch);
                }
            } else {
                if (inDouble) {
                    if (escape) {
                        escape = false;
                    } else if (ch == '\\') {
                        escape = true;
                    } else if (ch == '"') {
                        inDouble = false;
                    }
                    out.append(ch);
                } else if (ch == '\'') {
                    inSingle = true;
                    out.append('"');
                } else {
                    if (ch == '"') inDouble = true;
                    out.append(ch);
                }
            }
        }
        return out.toString();
    }

    static JSONObject parseLooseObject(String raw) throws SourceException {
        try {
            return new JSONObject(raw);
        } catch (JSONException ignored) { }
        try {
            return new JSONObject(normalizeLooseJson(raw));
        } catch (JSONException e) {
            throw new SourceException(SourceException.PARSE, "接口返回了无法解析的数据", e);
        }
    }

    // ---------------- Base64（纯 Java，兼容 Android 7 / JVM 测试） ----------------
    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    static String base64Encode(byte[] data) {
        if (data == null) return "";
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            sb.append(B64[b0 >> 2]);
            sb.append(B64[((b0 & 3) << 4) | (b1 >> 4)]);
            sb.append(i + 1 < data.length ? B64[((b1 & 15) << 2) | (b2 >> 6)] : '=');
            sb.append(i + 2 < data.length ? B64[b2 & 63] : '=');
        }
        return sb.toString();
    }

    static byte[] base64Decode(String text) {
        if (text == null) return new byte[0];
        StringBuilder clean = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '-' ) clean.append('+');
            else if (ch == '_') clean.append('/');
            else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '+' || ch == '/' || ch == '=') {
                clean.append(ch);
            }
        }
        int len = clean.length();
        while (len > 0 && clean.charAt(len - 1) == '=') len--;
        ByteArrayOutputStream out = new ByteArrayOutputStream(len * 3 / 4 + 3);
        int buffer = 0, bits = 0;
        for (int i = 0; i < len; i++) {
            int val = indexOfB64(clean.charAt(i));
            if (val < 0) continue;
            buffer = (buffer << 6) | val;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static int indexOfB64(char ch) {
        if (ch >= 'A' && ch <= 'Z') return ch - 'A';
        if (ch >= 'a' && ch <= 'z') return ch - 'a' + 26;
        if (ch >= '0' && ch <= '9') return ch - '0' + 52;
        if (ch == '+') return 62;
        if (ch == '/') return 63;
        return -1;
    }

    // ---------------- 音频探测（借鉴 MusicDock probe_audio） ----------------
    static final class Probe {
        final boolean ok;
        final String ext;
        final long size;

        Probe(boolean ok, String ext, long size) {
            this.ok = ok;
            this.ext = ext == null ? "" : ext;
            this.size = Math.max(0L, size);
        }
    }

    static Probe probeAudio(String url, Map<String, String> headers) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(OnlineConfig.CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(12000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", UA_PC);
            conn.setRequestProperty("Range", "bytes=0-2047");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            int code = conn.getResponseCode();
            if (code >= 400) return new Probe(false, "", 0);
            InputStream in = conn.getInputStream();
            byte[] head = readAll(in, 2048);
            try { in.close(); } catch (Exception ignored) { }
            String contentType = conn.getContentType() == null ? "" : conn.getContentType().toLowerCase(Locale.ROOT);
            if (contentType.startsWith("text/html")) return new Probe(false, "", 0);
            String ext = sniffExt(head);
            long total = 0;
            String range = conn.getHeaderField("Content-Range");
            if (range != null) {
                int slash = range.lastIndexOf('/');
                if (slash > 0) {
                    try { total = Long.parseLong(range.substring(slash + 1).trim()); } catch (Exception ignored) { }
                }
            }
            if (total <= 0) {
                String len = conn.getHeaderField("Content-Length");
                if (len != null) {
                    try { total = Long.parseLong(len.trim()); } catch (Exception ignored) { }
                }
            }
            return new Probe(head.length > 0, ext, total);
        } catch (Exception e) {
            return new Probe(false, "", 0);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String sniffExt(byte[] head) {
        if (head == null || head.length < 4) return "";
        if (head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') return "flac";
        if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') return "mp3";
        if (head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return "ogg";
        if (head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F') return "wav";
        if (head.length >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') return "m4a";
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xE0) == 0xE0) return "mp3";
        return "";
    }
}
