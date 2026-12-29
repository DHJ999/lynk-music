package com.duan.lynkmusic;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 在线音乐统一入口：多源并发搜索 + 单源失败自动切源 + 明确错误分类。
 *
 * 抽象层设计借鉴 Meting 的 Provider 模式（每个平台独立 provider，统一 search/url/lyric/pic），
 * 多源并发与容错参考 CoCo Downloader 的渠道思路与 api-error.ts，搜索/解析接口参考
 * RuiC-MusicDock 的网易云、酷我公开接口。所有网络请求均用 HttpURLConnection 重写。
 */
public final class OnlineSearch {
    private static final MusicSource[] ALL = {
            new NeteaseSource(),
            new KuwoSource(),
            new QqSource(),
            new KugouSource(),
            new MiguSource(),
    };

    public interface Callback {
        void onItem(OnlineTrack track);
        void onDone(int total, String error);
    }

    private final Context context;
    private Settings settings;
    private volatile boolean cancelled;
    private volatile ExecutorService pool;

    public OnlineSearch(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
    }

    public void setSettings(Settings s) { this.settings = s; }

    public void cancel() {
        cancelled = true;
        ExecutorService p = pool;
        if (p != null) p.shutdownNow();
    }

    public static List<MusicSource> allSources() {
        List<MusicSource> list = new ArrayList<>();
        for (MusicSource s : ALL) list.add(s);
        return list;
    }

    /** 按设置筛出启用的音源。 */
    public List<MusicSource> enabledSources() {
        List<MusicSource> out = new ArrayList<>();
        Settings s = settings;
        for (MusicSource source : ALL) {
            if (s == null) { out.add(source); continue; }
            switch (source.key()) {
                case "netease": if (s.sourceNetease()) out.add(source); break;
                case "kuwo": if (s.sourceKuwo()) out.add(source); break;
                case "qq": if (s.sourceQq()) out.add(source); break;
                case "kugou": if (s.sourceKugou()) out.add(source); break;
                case "migu": if (s.sourceMigu()) out.add(source); break;
                default: break;
            }
        }
        return out;
    }

    private static MusicSource sourceFor(String key) {
        if (key == null) return null;
        for (MusicSource s : ALL) if (s.key().equals(key)) return s;
        return null;
    }

    public boolean isNetworkAvailable() {
        if (context == null) return true;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network network = cm.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    /** 多源并发搜索；单源失败不影响其它源。 */
    public void search(String keyword, Callback callback) {
        cancelled = false;
        final String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) {
            callback.onDone(0, "请输入关键词");
            return;
        }
        if (settings != null && !settings.onlineEnabled()) {
            callback.onDone(0, "在线音乐已在设置中关闭");
            return;
        }
        if (!isNetworkAvailable()) {
            callback.onDone(0, "网络未连接，请检查车机网络后重试");
            return;
        }
        final List<MusicSource> sources = enabledSources();
        if (sources.isEmpty()) {
            callback.onDone(0, "没有启用任何在线音源，请到设置中开启");
            return;
        }
        final int limit = settings == null ? OnlineConfig.SEARCH_COUNT : settings.searchCount();
        final int threads = Math.min(sources.size(), 5);
        final ExecutorService executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "lynk-online-source");
            t.setDaemon(true);
            return t;
        });
        pool = executor;
        CompletionService<SourceResult> cs = new ExecutorCompletionService<>(executor);
        for (final MusicSource source : sources) {
            cs.submit(() -> {
                SourceResult result = new SourceResult();
                result.source = source;
                if (cancelled) return result;
                try {
                    result.tracks = source.search(kw, limit);
                } catch (SourceException e) {
                    result.error = e;
                } catch (Exception e) {
                    result.error = new SourceException(SourceException.PARSE,
                            source.name() + "：" + e.getClass().getSimpleName());
                }
                return result;
            });
        }

        int total = 0;
        boolean anySuccess = false;
        boolean anyTransportFailure = false;
        boolean anyApiFailure = false;
        final List<String> failureMessages = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 30000L;
        for (int i = 0; i < sources.size(); i++) {
            if (cancelled) break;
            long remaining = deadline - System.currentTimeMillis();
            try {
                Future<SourceResult> future = remaining > 0
                        ? cs.poll(remaining, TimeUnit.MILLISECONDS)
                        : cs.poll();
                if (future == null) {
                    anyTransportFailure = true;
                    failureMessages.add("搜索超时");
                    break;
                }
                SourceResult result = future.get();
                if (result.error != null) {
                    if (result.error.isTransport()) anyTransportFailure = true;
                    else anyApiFailure = true;
                    failureMessages.add(withSource(result.source, result.error.getMessage()));
                } else {
                    anySuccess = true;
                    List<OnlineTrack> list = result.tracks;
                    if (list != null) {
                        for (OnlineTrack track : list) {
                            if (cancelled) break;
                            total++;
                            callback.onItem(track);
                        }
                    }
                }
            } catch (Exception e) {
                anyApiFailure = true;
                failureMessages.add("搜索异常：" + e.getClass().getSimpleName());
            }
        }
        executor.shutdownNow();
        if (cancelled) return;
        String error = "";
        if (total == 0) {
            if (!anySuccess) {
                if (anyTransportFailure && !anyApiFailure) {
                    error = "网络异常，无法访问音乐接口（" + join(failureMessages, "；") + "）";
                } else {
                    error = "音乐接口无响应或已失效（" + join(failureMessages, "；") + "）";
                }
            } else {
                error = "没有找到相关歌曲，换个关键词试试";
            }
        }
        callback.onDone(total, error);
    }

    /**
     * 解析播放直链；当前音源失败时自动在其他已启用音源里按歌名+歌手搜索并切源解析。
     * 返回带 directUrl 的新条目。
     */
    public OnlineTrack resolve(OnlineTrack track, boolean preferLossless) throws SourceException {
        if (track == null) {
            throw new SourceException(SourceException.NO_URL, "没有可播放的曲目");
        }
        if (track.hasDirectUrl()) return track;
        if (!isNetworkAvailable()) {
            throw new SourceException(SourceException.NETWORK, "网络未连接，请检查车机网络后重试");
        }
        MusicSource primary = sourceFor(track.sourceKey);
        SourceException primaryError = null;
        if (primary != null) {
            try {
                ResolvedAudio audio = primary.resolve(track, preferLossless);
                return track.withResolved(audio);
            } catch (SourceException e) {
                primaryError = e;
            }
        }

        List<MusicSource> fallbacks = enabledSources();
        List<String> failMessages = new ArrayList<>();
        if (primaryError != null) {
            failMessages.add(withSource(primary, primaryError.getMessage()));
        }
        for (MusicSource source : fallbacks) {
            if (source == primary) continue;
            if (cancelled) break;
            try {
                List<OnlineTrack> candidates = source.search(track.songName + " " + track.singers, 3);
                OnlineTrack match = pickCandidate(candidates, track);
                if (match == null) continue;
                ResolvedAudio audio = source.resolve(match, preferLossless);
                return originalWithResolved(track, audio);
            } catch (SourceException e) {
                failMessages.add(withSource(source, e.getMessage()));
            } catch (Exception e) {
                failMessages.add(source.name() + "：" + e.getClass().getSimpleName());
            }
        }
        String detail = failMessages.isEmpty() ? "" : "（" + join(failMessages, "；") + "）";
        int kind = primaryError != null ? primaryError.kind() : SourceException.NO_URL;
        throw new SourceException(kind, "所有音源均未取到可用播放地址" + detail);
    }

    public LyricResult lyric(OnlineTrack track) throws SourceException {
        if (track == null) return null;
        MusicSource source = sourceFor(track.sourceKey);
        if (source == null) return null;
        return source.lyric(track);
    }

    public String coverUrl(OnlineTrack track) throws SourceException {
        if (track == null) return "";
        MusicSource source = sourceFor(track.sourceKey);
        if (source == null) return track.coverUrl;
        return source.coverUrl(track);
    }

    /** 切源成功后保留原条目用于界面展示，只把直链/大小/格式补上。 */
    private static OnlineTrack originalWithResolved(OnlineTrack original, ResolvedAudio audio) {
        return original.withResolved(audio);
    }

    private static String withSource(MusicSource source, String message) {
        if (message == null) return source.name();
        String prefix = source.name() + "：";
        if (message.startsWith(prefix)) return message;
        // 部分源内部已用简称（如「酷狗音乐：」），避免再叠一层
        if (message.startsWith("酷狗音乐：") && source.key().equals("kugou")) return message;
        return prefix + message;
    }

    private static OnlineTrack pickCandidate(List<OnlineTrack> candidates, OnlineTrack wanted) {
        if (candidates == null || candidates.isEmpty()) return null;
        String wantTitle = wanted.songName == null ? "" : wanted.songName.toLowerCase().trim();
        String wantArtist = wanted.singers == null ? "" : wanted.singers.toLowerCase().trim();
        OnlineTrack firstTitleMatch = null;
        for (OnlineTrack candidate : candidates) {
            String title = candidate.songName == null ? "" : candidate.songName.toLowerCase().trim();
            String artist = candidate.singers == null ? "" : candidate.singers.toLowerCase().trim();
            boolean titleMatch = title.length() > 0 && wantTitle.length() > 0
                    && (title.equals(wantTitle) || title.contains(wantTitle) || wantTitle.contains(title));
            if (!titleMatch) continue;
            if (firstTitleMatch == null) firstTitleMatch = candidate;
            if (artist.length() > 0 && wantArtist.length() > 0
                    && (artist.contains(wantArtist) || wantArtist.contains(artist))) {
                return candidate;
            }
        }
        return firstTitleMatch;
    }

    private static String join(List<String> values, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (v == null || v.length() == 0) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(v);
        }
        return sb.toString();
    }

    private static final class SourceResult {
        MusicSource source;
        List<OnlineTrack> tracks;
        SourceException error;
    }

    /** 把异常翻译成明确的中文提示（断网 / 超时 / 连接失败 / 明文拦截）。 */
    static String describe(Throwable e) {
        if (e == null) return "未知错误";
        if (e instanceof SourceException) return e.getMessage();
        String name = e.getClass().getSimpleName();
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (e instanceof UnknownHostException || name.contains("UnknownHost")) {
            return "无法解析接口域名，检查车机是否联网";
        }
        if (e instanceof SocketTimeoutException || name.contains("Timeout")) {
            return "网络超时，稍后重试";
        }
        if (e instanceof ConnectException || name.contains("Connect")) {
            return "连不上音频服务器，检查车机网络";
        }
        if (message.contains("cleartext")) return "系统拦截明文 HTTP";
        return "网络请求失败：" + name + (message.isEmpty() ? "" : " " + message);
    }
}
