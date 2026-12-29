package com.duan.lynkmusic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 播放页歌词加载：复用已有 MusicSource.lyric() 接口，不修改音源逻辑。
 *
 * 本地曲目没有在线 ID，按「歌名 + 歌手」在已启用/全部音源里找最匹配的一首，
 * 再调用该音源的 lyric() 取 LRC，解析成带时间轴的行后缓存。
 */
public final class LyricsFetcher {
    public static final class Line {
        public final long timeMs;
        public final String text;

        Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    public interface Callback {
        /** 在后台线程回调；调用方自行切回主线程。coverUrl 可为空。 */
        void onLyric(List<Line> lines, String source, String error, String coverUrl);
    }

    private static final Pattern TIME_TAG =
            Pattern.compile("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lynk-lyric");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Map<String, Cached> cache = new HashMap<>();

    private static final class Cached {
        final List<Line> lines;
        final String source;
        final String error;
        final String coverUrl;

        Cached(List<Line> lines, String source, String error, String coverUrl) {
            this.lines = lines;
            this.source = source;
            this.error = error;
            this.coverUrl = coverUrl == null ? "" : coverUrl;
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    public static String keyOf(String title, String artist) {
        return (title == null ? "" : title.trim().toLowerCase(Locale.ROOT))
                + "|" + (artist == null ? "" : artist.trim().toLowerCase(Locale.ROOT));
    }

    public void fetch(String title, String artist, Callback callback) {
        final String safeTitle = title == null ? "" : title.trim();
        final String safeArtist = artist == null ? "" : artist.trim();
        final String key = keyOf(safeTitle, safeArtist);
        Cached hit;
        synchronized (this) {
            hit = cache.get(key);
        }
        if (hit != null) {
            callback.onLyric(hit.lines, hit.source, hit.error, hit.coverUrl);
            return;
        }
        if (safeTitle.length() == 0 || "未知曲目".equals(safeTitle)) {
            callback.onLyric(null, "", "没有可用的歌名，无法匹配歌词", "");
            return;
        }
        executor.execute(() -> {
            Cached loaded = load(safeTitle, safeArtist);
            synchronized (LyricsFetcher.this) {
                if (cache.size() > 40) cache.clear();
                cache.put(key, loaded);
            }
            callback.onLyric(loaded.lines, loaded.source, loaded.error, loaded.coverUrl);
        });
    }

    private static Cached load(String title, String artist) {
        String searchTitle = title;
        String searchArtist = artist;
        if (artist.length() == 0 || "未知艺术家".equals(artist)) {
            int sep = title.indexOf(" - ");
            if (sep > 0 && sep < title.length() - 3) {
                searchTitle = title.substring(0, sep).trim();
                searchArtist = title.substring(sep + 3).trim();
            }
        }
        String coreTitle = searchTitle.replaceAll("\\([^)]*\\)", "")
                .replaceAll("（[^）]*）", "").trim();
        if (coreTitle.length() == 0) coreTitle = searchTitle;
        String query = (searchArtist.length() == 0 || "未知艺术家".equals(searchArtist))
                ? coreTitle : coreTitle + " " + searchArtist;
        String bestCover = "";
        List<Line> bestLines = null;
        String bestSource = "";
        MusicSource fallbackSource = null;
        OnlineTrack fallbackTrack = null;
        String fallbackCover = "";
        for (MusicSource source : OnlineSearch.allSources()) {
            try {
                List<OnlineTrack> candidates = source.search(query, 3);
                OnlineTrack best = pick(candidates, coreTitle, searchArtist, true);
                if (best == null) {
                    OnlineTrack titleOnly = pick(candidates, coreTitle, searchArtist, false);
                    if (titleOnly != null && fallbackTrack == null) {
                        fallbackTrack = titleOnly;
                        fallbackSource = source;
                        fallbackCover = readCover(source, titleOnly);
                    }
                    continue;
                }
                String cover = readCover(source, best);
                if (cover.length() > 0 && bestCover.length() == 0) bestCover = cover;
                if (bestLines == null) {
                    LyricResult lyric = source.lyric(best);
                    if (lyric != null && lyric.lrc != null) {
                        List<Line> lines = parseLrc(lyric.lrc);
                        if (!lines.isEmpty()) {
                            bestLines = lines;
                            bestSource = source.name();
                        }
                    }
                }
                if (bestLines != null && bestCover.length() > 0) break;
            } catch (Exception ignored) {
                // 单源失败继续下一个源
            }
        }
        if (bestLines != null) {
            return new Cached(bestLines, bestSource, "", bestCover.length() > 0 ? bestCover : fallbackCover);
        }
        // 没有找到歌名+歌手完全匹配的曲目时，才回退到仅歌名匹配
        if (fallbackTrack != null && fallbackSource != null) {
            try {
                LyricResult lyric = fallbackSource.lyric(fallbackTrack);
                if (lyric != null && lyric.lrc != null) {
                    List<Line> lines = parseLrc(lyric.lrc);
                    if (!lines.isEmpty()) {
                        return new Cached(lines, fallbackSource.name(), "", fallbackCover);
                    }
                }
            } catch (Exception ignored) { }
        }
        return new Cached(null, "", "暂无歌词", fallbackCover);
    }

    private static String readCover(MusicSource source, OnlineTrack track) {
        try {
            String cover = source.coverUrl(track);
            if (cover != null && cover.length() > 0) {
                return cover.contains("param=240y240")
                        ? cover.replace("param=240y240", "param=800y800") : cover;
            }
        } catch (Exception ignored) { }
        return "";
    }

    private static OnlineTrack pick(List<OnlineTrack> candidates, String title, String artist, boolean requireArtist) {
        if (candidates == null || candidates.isEmpty()) return null;
        String wantTitle = normalize(title);
        String wantArtist = normalize(artist);
        OnlineTrack titleOnly = null;
        for (OnlineTrack track : candidates) {
            String haveTitle = normalize(track.songName);
            boolean titleMatch = haveTitle.length() > 0 && wantTitle.length() > 0
                    && (haveTitle.equals(wantTitle) || haveTitle.contains(wantTitle) || wantTitle.contains(haveTitle));
            if (!titleMatch) continue;
            if (titleOnly == null) titleOnly = track;
            String haveArtist = normalize(track.singers);
            if (haveArtist.length() > 0 && wantArtist.length() > 0
                    && (haveArtist.contains(wantArtist) || wantArtist.contains(haveArtist))) {
                return track;
            }
        }
        return requireArtist ? null : titleOnly;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return value.replaceAll("\\([^)]*\\)", "")
                .replaceAll("（[^）]*）", "")
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    /** 制作信息行：不进入歌词流（录音/混音工程、作词作曲、制作人、编曲、发行等）。 */
    private static final java.util.regex.Pattern CREDIT_LINE = java.util.regex.Pattern.compile(
            "^(?:作词|作詞|词|詞|作曲|曲|作词作曲|词曲|词曲作者|作词人|作曲人|编曲|編曲|制作人|製作人|"
                    + "制作|製作|监制|監製|出品人|出品|发行|發行|唱片公司|录音工程|錄音工程|录音师|錄音師|"
                    + "录音|錄音|混音工程|混音师|混音師|混音|母带工程|母帶工程|母带|母帶|人声编辑|人聲編輯|"
                    + "人声|和声|和聲|合声|合聲|和音|配唱|原唱|演唱|歌手|吉他|贝斯|貝斯|鼓|键盘|鍵盤|弦乐|弦樂|"
                    + "弦乐编写|制作统筹|製作統籌|音乐统筹|企劃|企划|宣发|宣發|策划|企画|录音棚|錄音棚|"
                    + "producer|produced\\s+by|arranger|arranged\\s+by|composer|composed\\s+by|"
                    + "lyricist|lyrics?\\s+by|written\\s+by|recorded\\s+by|recording\\s+engineer|"
                    + "mixing\\s+engineer|mixed\\s+by|mastered\\s+by|mastering\\s+engineer|"
                    + "engineer|engineered\\s+by|vocals?|vocal\\s+producer|backing\\s+vocals?|"
                    + "guitar|bass|drums?|keyboards?|strings|studio|a&r|op|sp)"
                    + "(?:[^:：\\n]{0,10}[:：]|\\s*[/／\\-–—]|\\s+|$)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    static boolean isCreditLine(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.length() == 0) return false;
        // 去掉行首装饰括号/星号，兼容「（作词：xxx）」「* 混音工程：xxx」
        while (t.length() > 0) {
            char c = t.charAt(0);
            if (c == '(' || c == '（' || c == '[' || c == '【' || c == '*' || c == '·') {
                t = t.substring(1).trim();
            } else {
                break;
            }
        }
        return t.length() > 0 && CREDIT_LINE.matcher(t).find();
    }

    /** 解析 LRC 时间轴，支持一行多个时间戳、[mm:ss]、[mm:ss.xx]、[mm:ss.xxx]；过滤制作信息行。 */
    public static List<Line> parseLrc(String lrc) {
        if (lrc == null || lrc.length() == 0) return Collections.emptyList();
        List<Line> out = new ArrayList<>();
        String[] rawLines = lrc.replace("\r", "").split("\n");
        for (String raw : rawLines) {
            Matcher matcher = TIME_TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            while (matcher.find()) {
                String min = matcher.group(1);
                String sec = matcher.group(2);
                String frac = matcher.group(3);
                long ms = 0;
                try {
                    ms = Long.parseLong(min) * 60000L + Long.parseLong(sec) * 1000L;
                } catch (Exception ignored) { }
                if (frac != null && frac.length() > 0) {
                    String padded = frac.length() == 1 ? frac + "00"
                            : (frac.length() == 2 ? frac + "0" : frac);
                    try { ms += Long.parseLong(padded); } catch (Exception ignored) { }
                }
                times.add(ms);
            }
            if (times.isEmpty()) continue;
            String text = TIME_TAG.matcher(raw).replaceAll("").trim();
            if (text.length() == 0 || isCreditLine(text)) continue;
            for (Long time : times) out.add(new Line(time, text));
        }
        Collections.sort(out, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.timeMs, b.timeMs);
            }
        });
        return out;
    }
}
