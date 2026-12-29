package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.duan.lynkmusic.UiTheme.*;

/**
 * 在线搜索结果画布：来源徽标 / 音质 / VIP 或不可播状态 / 下载进度 / 失败重试，
 * 搜索中、无结果、网络失败三种状态分开绘制。所有文本在状态变化时预计算，onDraw 不分配对象。
 */
public final class SearchResultsView extends View {
    public interface Listener {
        void onPreviewClick(OnlineTrack track);
        void onPlayNextClick(OnlineTrack track);
        void onDownloadClick(OnlineTrack track);
        void onRetryClick();
        void onHistoryClick(String keyword);
        void onHistoryClear();
    }

    public static final int DL_NONE = 0;
    public static final int DL_RESOLVING = 1;
    public static final int DL_DOWNLOADING = 2;
    public static final int DL_DONE = 3;
    public static final int DL_FAILED = 4;

    public static final int PREVIEW_NONE = 0;
    public static final int PREVIEW_RESOLVING = 1;
    public static final int PREVIEW_PLAYING = 2;
    public static final int PREVIEW_FAILED = 3;

    private static final int MODE_IDLE = 0;
    private static final int MODE_SEARCHING = 1;
    private static final int MODE_RESULTS = 2;
    private static final int MODE_EMPTY = 3;
    private static final int MODE_FAILED = 4;
    private static final int MODE_HISTORY = 5;

    private static final class ResultRow {
        OnlineTrack track;
        String token;
        String title;
        String sub;
        String source;
        String quality;
        int dlState = DL_NONE;
        int progress;
        String statusText = "";
        boolean vip;
        int previewState = PREVIEW_NONE;
    }

    private static final class Hit {
        int type; // 1 试听 2 下载 3 重试 4 下一首播放 5 搜索历史 6 清空历史
        int index;
        float l, t, r, b;

        void set(int type, int index, float l, float t, float r, float b) {
            this.type = type; this.index = index;
            this.l = l; this.t = t; this.r = r; this.b = b;
        }

        boolean contains(float x, float y) {
            return x >= l && x <= r && y >= t && y <= b;
        }
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path iconPath = new Path();
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Typeface tfMono = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Listener listener;
    private final List<ResultRow> rows = new ArrayList<>();
    private final Map<String, ResultRow> rowByToken = new HashMap<>();
    private final List<String> history = new ArrayList<>();
    private float s;
    private final int touchSlop;
    private Hit[] hitPool = new Hit[96];
    private int hitCount;

    private int mode = MODE_IDLE;
    private String keyword = "";
    private String headerText = "";
    private String stateTitle = "输入歌名 / 歌手开始搜索";
    private String stateMessage = "支持网易云、酷我、QQ、酷狗、咪咕五个音源";
    private String retryText = "";
    private String errorDetail = "";
    private String totalText = "";

    private float scroll;
    private float maxScroll;
    private float downY, lastY;
    private boolean dragging;
    private VelocityTracker velocity;
    private float flingVelocity;
    private long lastFrame;
    private float pad, rowH;
    private float listTop;

    public SearchResultsView(Context context, float scale, Listener listener) {
        super(context);
        this.s = scale;
        this.listener = listener;
        for (int i = 0; i < hitPool.length; i++) hitPool[i] = new Hit();
        this.touchSlop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 16);
        this.pad = 28f * s;
        this.rowH = 156f * s;
        this.listTop = 64f * s;
        setBackgroundColor(BG);
        setFocusable(true);
    }

    private void ensureScale() {
        if (pad <= 0) {
            pad = 28f * s;
            rowH = 156f * s;
            listTop = 64f * s;
        }
    }

    /** 分辨率切换（如 2560×1600 ↔ 1920×1080）时同步缩放。 */
    public void updateScale(float scale) {
        if (Math.abs(scale - s) < 0.0005f) return;
        s = scale;
        pad = 28f * s;
        rowH = 156f * s;
        listTop = 64f * s;
        invalidate();
    }

    public void showIdle() {
        mode = MODE_IDLE;
        rows.clear();
        rowByToken.clear();
        stateTitle = "输入歌名 / 歌手开始搜索";
        stateMessage = "支持网易云、酷我、QQ、酷狗、咪咕五个音源";
        retryText = "";
        headerText = "";
        errorDetail = "";
        scroll = 0;
        invalidate();
    }

    public void setHistory(List<String> keywords) {
        history.clear();
        if (keywords != null) {
            for (String item : keywords) {
                if (item != null && item.trim().length() > 0) history.add(item);
            }
        }
    }

    public void showHistory() {
        if (history.isEmpty()) {
            showIdle();
            return;
        }
        mode = MODE_HISTORY;
        rows.clear();
        rowByToken.clear();
        retryText = "";
        headerText = "";
        errorDetail = "";
        scroll = 0;
        maxScroll = 0;
        flingVelocity = 0;
        dragging = false;
        invalidate();
    }

    public void startSearching(String keyword) {
        this.keyword = keyword == null ? "" : keyword;
        mode = MODE_SEARCHING;
        rows.clear();
        rowByToken.clear();
        scroll = 0;
        errorDetail = "";
        retryText = "";
        headerText = "";
        stateTitle = "正在搜索「" + this.keyword + "」";
        stateMessage = "正在并发查询五个音源…";
        invalidate();
    }

    public void addResult(OnlineTrack track) {
        if (track == null) return;
        ResultRow row = new ResultRow();
        row.track = track;
        row.token = track.token;
        row.title = track.songName;
        String sub = track.singers;
        if (track.album != null && track.album.length() > 0 && !"未知专辑".equals(track.album)) {
            sub = sub + "  ·  " + track.album;
        }
        row.sub = sub;
        row.source = track.source == null ? "" : track.source;
        row.quality = (track.ext == null || track.ext.length() == 0)
                ? "MP3" : track.ext.toUpperCase(Locale.ROOT);
        rows.add(row);
        rowByToken.put(row.token, row);
        if (mode == MODE_SEARCHING) {
            totalText = "已找到 " + rows.size() + " 首";
        }
        invalidate();
    }

    public void finishSearch(int total, String error) {
        String err = error == null ? "" : error;
        if (total > 0 || rows.size() > 0) {
            mode = MODE_RESULTS;
        headerText = "共 " + rows.size() + " 首  ·  点歌曲条目播放，点左侧播放箭头插播或「下载」保存";
            scroll = 0;
        } else if (err.length() == 0 || err.contains("没有找到")) {
            mode = MODE_EMPTY;
            stateTitle = "没有找到相关歌曲";
            stateMessage = "换个关键词试试，或检查在线音源开关";
            retryText = "重新搜索";
            headerText = "";
        } else {
            mode = MODE_FAILED;
            stateTitle = "网络异常 / 接口无响应";
            stateMessage = err;
            retryText = "重试";
            headerText = "";
            errorDetail = err;
        }
        invalidate();
    }

    public void setDownloadState(String token, int state, int progress, String message) {
        ResultRow row = token == null ? null : rowByToken.get(token);
        if (row == null) return;
        row.dlState = state;
        row.progress = Math.max(0, Math.min(100, progress));
        if (state == DL_RESOLVING) {
            row.vip = false;
        } else if (state == DL_DONE) {
            row.progress = 100;
            row.vip = false;
        } else if (state == DL_FAILED) {
            boolean vip = message != null && (message.contains("会员") || message.contains("付费")
                    || message.contains("版权") || message.contains("登录") || message.contains("VIP")
                    || message.contains("vip"));
            row.vip = vip;
            errorDetail = message == null ? "" : message;
        }
        updateRowStatus(row);
        invalidate();
    }

    public void setPreviewState(String token, int state, String message) {
        ResultRow row = token == null ? null : rowByToken.get(token);
        if (row == null) return;
        row.previewState = state;
        if (state == PREVIEW_PLAYING) {
            // 列表里同一时刻只能有一首处于「播放中」：切到新条目后清掉旧条目的高亮/状态
            for (int i = 0; i < rows.size(); i++) {
                ResultRow other = rows.get(i);
                if (other != row && other.previewState == PREVIEW_PLAYING) {
                    other.previewState = PREVIEW_NONE;
                    updateRowStatus(other);
                }
            }
        }
        if (state == PREVIEW_FAILED) {
            boolean vip = message != null && (message.contains("会员") || message.contains("付费")
                    || message.contains("版权") || message.contains("登录") || message.contains("VIP")
                    || message.contains("vip"));
            if (vip) row.vip = true;
            if (message != null && message.length() > 0) errorDetail = message;
        }
        updateRowStatus(row);
        invalidate();
    }

    private void updateRowStatus(ResultRow row) {
        if (row.dlState == DL_RESOLVING) {
            row.statusText = "解析中…";
        } else if (row.dlState == DL_DOWNLOADING) {
            row.statusText = "下载中 " + row.progress + "%";
        } else if (row.dlState == DL_DONE) {
            row.statusText = "已下载";
        } else if (row.dlState == DL_FAILED) {
            row.statusText = row.vip ? "VIP/不可播 · 重试" : "失败 · 点击重试";
        } else if (row.previewState == PREVIEW_RESOLVING) {
            row.statusText = "正在解析播放…";
        } else if (row.previewState == PREVIEW_PLAYING) {
            row.statusText = "播放中";
        } else if (row.previewState == PREVIEW_FAILED) {
            row.statusText = row.vip ? "VIP/不可播" : "播放失败 · 点击重试";
        } else {
            row.statusText = "";
        }
    }

    public boolean isDone(String token) {
        ResultRow row = rowByToken.get(token);
        return row != null && row.dlState == DL_DONE;
    }

    public boolean isBusy(String token) {
        ResultRow row = rowByToken.get(token);
        return row != null && (row.dlState == DL_RESOLVING || row.dlState == DL_DOWNLOADING);
    }

    public boolean isPreviewBusy(String token) {
        ResultRow row = rowByToken.get(token);
        return row != null && (row.previewState == PREVIEW_RESOLVING || row.previewState == PREVIEW_PLAYING);
    }

    @Override protected void onDraw(Canvas c) {
        ensureScale();
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        hitCount = 0;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        if (mode == MODE_RESULTS) {
            drawResults(c, w, h);
        } else if (mode == MODE_HISTORY) {
            drawHistory(c, w, h);
        } else {
            drawState(c, w, h);
        }
    }

    /** 空闲输入态：标题 + 清空按钮 + 自动换行的搜索历史胶囊。 */
    private void drawHistory(Canvas c, int w, int h) {
        float l = pad, r = w - pad;
        text(c, "搜索历史", l, 62f * s, 28f * s, TEXT, tfBold);
        float clearW = 110f * s, clearH = 64f * s;
        float clearR = r;
        float clearL = clearR - clearW;
        float clearT = 18f * s;
        textCentered(c, "清空", (clearL + clearR) / 2f, clearT + clearH / 2f + 8f * s,
                23f * s, MUTED, tfRegular);
        addHit(6, 0, clearL, clearT, clearR, clearT + clearH);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(HAIRLINE);
        c.drawRect(l, 82f * s, r, 82f * s + Math.max(1f, 1f * s), paint);

        float padH = 22f * s;
        float gapX = 16f * s;
        float gapY = 16f * s;
        float chipH = 64f * s;
        float textSize = 25f * s;
        float x = l;
        float y = 102f * s;
        text.setTextSize(textSize);
        text.setTypeface(tfRegular);
        for (int i = 0; i < history.size(); i++) {
            String kw = history.get(i);
            float tw = text.measureText(kw);
            float chipW = Math.min(r - l, tw + padH * 2f);
            if (x > l && x + chipW > r) {
                x = l;
                y += chipH + gapY;
            }
            if (y + chipH > h - 20f * s) break;
            round(c, x, y, x + chipW, y + chipH, chipH / 2f, SURFACE);
            roundStroke(c, x, y, x + chipW, y + chipH, chipH / 2f,
                    Math.max(1f, 1f * s), alpha(TEXT, 0x16));
            float textLeft = x + padH;
            float textMax = Math.max(1f, chipW - padH * 2f);
            float cy = y + chipH / 2f + 9f * s;
            if (tw > textMax) {
                textClipped(c, kw, textLeft, cy, textMax, textSize, TEXT, tfRegular);
            } else {
                text(c, kw, textLeft, cy, textSize, TEXT, tfRegular);
            }
            addHit(5, i, x, y, x + chipW, y + chipH);
            x += chipW + gapX;
        }
    }

    private void drawResults(Canvas c, int w, int h) {
        text(c, headerText, pad, 40f * s, 24f * s, MUTED, tfRegular);
        if (errorDetail.length() > 0) {
            c.save();
            c.clipRect(pad, 8f * s, w - pad, 52f * s);
            textRight(c, errorDetail, w - pad, 38f * s, 21f * s, DANGER, tfRegular);
            c.restore();
        }
        float viewport = h - listTop - 12f * s;
        maxScroll = Math.max(0, rows.size() * rowH - viewport);
        scroll = clamp(scroll, 0, maxScroll);
        int first = Math.max(0, (int) (scroll / rowH));
        int last = Math.min(rows.size() - 1, (int) ((scroll + viewport) / rowH) + 1);
        c.save();
        c.clipRect(0, listTop, w, h);
        for (int i = first; i <= last; i++) {
            drawRow(c, rows.get(i), i, listTop + i * rowH - scroll, w);
        }
        c.restore();
        if (maxScroll > 0) {
            float thumbH = Math.max(52f * s, viewport * viewport / (rows.size() * rowH));
            float thumbY = listTop + (viewport - thumbH) * scroll / maxScroll;
            round(c, w - 10f * s, thumbY, w - 4f * s, thumbY + thumbH, 3f * s, alpha(TEXT, 0x24));
        }
    }

    private void drawRow(Canvas c, ResultRow row, int index, float top, int w) {
        float l = pad, r = w - pad;
        float bottom = top + rowH;
        boolean playing = row.previewState == PREVIEW_PLAYING;

        // 当前播放行：通透青绿圆角高亮 + 圆角 4px 左侧指示条
        if (playing) {
            float hiT = top + 8f * s;
            float hiB = bottom - 8f * s;
            round(c, l, hiT, r, hiB, R_CARD * s, alpha(ACCENT, 0x16));
            roundStroke(c, l, hiT, r, hiB, R_CARD * s, Math.max(1f, 1f * s), alpha(ACCENT, 0x38));
            float barW = Math.max(4f, 4f * s);
            round(c, l + 4f * s, top + 28f * s, l + 4f * s + barW, bottom - 28f * s,
                    barW / 2f, ACCENT);
        }
        // 点击整行 = 播放（先登记，下载文字按钮后登记覆盖自身区域）
        addHit(1, index, l, top, r, bottom - Math.max(1f, 1f * s));

        // 左侧「下一首播放」图标 +「下载/重试」：纯线条图标/文字，无底色无边框，保留大触控热区
        float btnH = 76f * s;
        float nextW = 96f * s;
        float btnW = 124f * s;
        float btnL = l + 14f * s;
        float btnT = top + (rowH - btnH) / 2f;
        float nextR = btnL + nextW;
        iconPlayNext(c, (btnL + nextR) / 2f, btnT + btnH / 2f, 15f * s, MUTED);
        addHit(4, index, btnL, btnT, nextR, btnT + btnH);

        float dlL = nextR + 2f * s;
        float btnR = dlL + btnW;
        int dFg;
        String dLabel;
        if (row.dlState == DL_DONE) {
            dFg = DIM; dLabel = "已下载";
        } else if (row.dlState == DL_FAILED) {
            dFg = row.vip ? WARN : DANGER; dLabel = "重试";
        } else if (row.dlState == DL_RESOLVING) {
            dFg = MUTED; dLabel = "解析中";
        } else if (row.dlState == DL_DOWNLOADING) {
            dFg = TEXT; dLabel = "下载中";
        } else {
            dFg = TEXT; dLabel = "下载";
        }
        textCentered(c, dLabel, (dlL + btnR) / 2f, btnT + btnH / 2f + 8f * s,
                24f * s, dFg, tfBold);
        addHit(2, index, dlL, btnT, btnR, btnT + btnH);

        // 右侧文本区（标题/歌手/来源音质纯文本），行自身不再放播放按钮
        float tx = btnR + 8f * s;
        float statusRight = r - 12f * s;
        textClipped(c, row.title, tx, top + 44f * s, statusRight - tx, 32f * s,
                playing ? ACCENT_HI : TEXT, tfBold);
        textClipped(c, row.sub, tx, top + 74f * s, statusRight - tx, 23f * s, MUTED, tfRegular);

        // 来源 / 音质 / VIP：小号灰字纯文本，无彩色徽标底
        float stW = row.statusText.length() > 0 ? textWidth(row.statusText, 21f * s, tfBold) : 0f;
        float metaRight = statusRight - (stW > 0 ? stW + 20f * s : 0f);
        c.save();
        c.clipRect(tx, top + 84f * s, Math.max(tx + 1f, metaRight), top + 112f * s);
        float bx = tx;
        float metaY = top + 104f * s;
        if (row.source.length() > 0) {
            text(c, row.source, bx, metaY, 19f * s, DIM, tfRegular);
            bx += textWidth(row.source, 19f * s, tfRegular);
        }
        if (row.quality.length() > 0) {
            if (bx > tx) {
                text(c, "  ·  ", bx, metaY, 19f * s, DIM, tfRegular);
                bx += textWidth("  ·  ", 19f * s, tfRegular);
            }
            text(c, row.quality, bx, metaY, 19f * s, DIM, tfMono);
            bx += textWidth(row.quality, 19f * s, tfMono);
        }
        if (row.vip) {
            if (bx > tx) {
                text(c, "  ·  ", bx, metaY, 19f * s, DIM, tfRegular);
                bx += textWidth("  ·  ", 19f * s, tfRegular);
            }
            text(c, "VIP/不可播", bx, metaY, 19f * s, WARN, tfRegular);
        }
        c.restore();

        // 播放/下载状态文字 + 细进度线
        if (row.statusText.length() > 0) {
            int stColor;
            if (row.dlState == DL_FAILED || row.previewState == PREVIEW_FAILED) {
                stColor = row.vip ? WARN : DANGER;
            } else if (row.dlState == DL_DONE) {
                stColor = DIM;
            } else if (playing || row.dlState == DL_DOWNLOADING) {
                stColor = TEXT;
            } else {
                stColor = MUTED;
            }
            textRight(c, row.statusText, statusRight, top + 132f * s, 21f * s, stColor, tfBold);
        }
        if (row.dlState == DL_DOWNLOADING) {
            float barL = statusRight - 180f * s;
            float by = top + 139f * s;
            float barH = Math.max(4f, 5f * s);
            round(c, barL, by, statusRight, by + barH, barH / 2f, alpha(TEXT, 0x1A));
            float fillW = Math.max(barH, (statusRight - barL) * row.progress / 100f);
            round(c, barL, by, Math.min(statusRight, barL + fillW), by + barH, barH / 2f, ACCENT);
        }

        // 行间微弱发丝分隔线
        if (!playing) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(alpha(TEXT, 0x12));
            c.drawRect(tx, bottom - Math.max(1f, 1f * s), r, bottom, paint);
        }
    }

    private void drawState(Canvas c, int w, int h) {
        if (mode == MODE_SEARCHING) {
            // 键盘弹出时可见区域只有屏幕上半部分，状态提示上移，避免被键盘遮住
            float cx = w / 2f, cy = h * 0.28f;
            float angle = (SystemClock.uptimeMillis() % 1200L) / 1200f * 360f;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(6f * s);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setColor(alpha(TEXT, 0x14));
            c.drawCircle(cx, cy - 36f * s, 36f * s, strokePaint);
            strokePaint.setColor(ACCENT);
            c.save();
            c.rotate(angle, cx, cy - 36f * s);
            c.drawArc(cx - 36f * s, cy - 72f * s, cx + 36f * s, cy, -70f, 250f, false, strokePaint);
            c.restore();
            strokePaint.setStrokeCap(Paint.Cap.BUTT);
            textCentered(c, stateTitle, cx, cy + 40f * s, 30f * s, TEXT, tfBold);
            textCentered(c, stateMessage, cx, cy + 82f * s, 23f * s, MUTED, tfRegular);
            postInvalidateDelayed(80);
            return;
        }
        float cx = w / 2f;
        float cy = h * 0.28f;
        float iconR = 50f * s;
        if (mode == MODE_EMPTY) {
            iconSearch(c, cx, cy, 30f * s, MUTED);
        } else if (mode == MODE_FAILED) {
            iconCloudOff(c, cx, cy, 30f * s, DANGER);
        } else {
            iconNote(c, cx, cy, 30f * s, MUTED);
        }
        textCentered(c, stateTitle, cx, cy + iconR + 42f * s, 32f * s,
                mode == MODE_FAILED ? DANGER : TEXT, tfBold);
        if (stateMessage.length() > 0) {
            c.save();
            c.clipRect(pad, cy + iconR + 58f * s, w - pad, cy + iconR + 150f * s);
            textCentered(c, stateMessage, cx, cy + iconR + 86f * s, 23f * s, MUTED, tfRegular);
            c.restore();
        }
        if (retryText.length() > 0) {
            float bw = 200f * s, bh = 76f * s;
            float l = cx - bw / 2f, t = cy + iconR + 122f * s;
            round(c, l, t, l + bw, t + bh, R_BTN * s, SURFACE);
            roundStroke(c, l, t, l + bw, t + bh, R_BTN * s, Math.max(1f, 1f * s), LINE);
            textCentered(c, retryText, cx, t + bh / 2f + 10f * s, 27f * s, TEXT, tfBold);
            addHit(3, 0, l, t, l + bw, t + bh);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                downY = y;
                lastY = y;
                dragging = false;
                flingVelocity = 0;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = y - lastY;
                if (Math.abs(y - downY) > touchSlop) dragging = true;
                if (dragging) {
                    if (rows.isEmpty()) {
                        scroll = clamp(scroll - dy, 0, maxScroll);
                    } else {
                        scroll = clamp(scroll - dy, 0, maxScroll);
                    }
                    invalidate();
                }
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                boolean was = dragging;
                dragging = false;
                VelocityTracker vt = velocity;
                velocity = null;
                if (was && vt != null) {
                    try {
                        vt.computeCurrentVelocity(1000, 6000);
                        flingVelocity = -vt.getYVelocity();
                        lastFrame = SystemClock.uptimeMillis();
                    } catch (Exception ignored) { }
                }
                if (vt != null) vt.recycle();
                if (!was) {
                    Hit hit = findHit(x, y);
                    if (hit != null) {
                        if (hit.type == 6) {
                            if (listener != null) listener.onHistoryClear();
                        } else if (hit.type == 5) {
                            if (listener != null && hit.index >= 0 && hit.index < history.size()) {
                                listener.onHistoryClick(history.get(hit.index));
                            }
                        } else if (hit.type == 3) {
                            if (listener != null) listener.onRetryClick();
                        } else if (hit.index >= 0 && hit.index < rows.size()) {
                            OnlineTrack track = rows.get(hit.index).track;
                            if (hit.type == 1) {
                                if (listener != null) listener.onPreviewClick(track);
                            } else if (hit.type == 4) {
                                if (listener != null) listener.onPlayNextClick(track);
                            } else if (hit.type == 2) {
                                if (listener != null) listener.onDownloadClick(track);
                            }
                        }
                    }
                } else if (Math.abs(flingVelocity) > 20) {
                    postInvalidateOnAnimation();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (velocity != null) { velocity.recycle(); velocity = null; }
                return true;
            default:
                return true;
        }
    }

    @Override public void computeScroll() {
        if (Math.abs(flingVelocity) < 8 || dragging) {
            flingVelocity = 0;
            return;
        }
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.04f, (now - lastFrame) / 1000f);
        lastFrame = now;
        scroll = clamp(scroll + flingVelocity * dt, 0, maxScroll);
        flingVelocity *= Math.pow(0.05, dt);
        if (scroll <= 0 || scroll >= maxScroll) flingVelocity = 0;
        invalidate();
        postInvalidateOnAnimation();
    }

    private void addHit(int type, int index, float l, float t, float r, float b) {
        if (hitCount >= hitPool.length) {
            Hit[] bigger = new Hit[hitPool.length * 2];
            System.arraycopy(hitPool, 0, bigger, 0, hitPool.length);
            for (int i = hitPool.length; i < bigger.length; i++) bigger[i] = new Hit();
            hitPool = bigger;
        }
        hitPool[hitCount++].set(type, index, l, t, r, b);
    }

    private Hit findHit(float x, float y) {
        for (int i = hitCount - 1; i >= 0; i--) {
            if (hitPool[i].contains(x, y)) return hitPool[i];
        }
        return null;
    }

    // ---------------- 绘制工具 ----------------
    private void round(Canvas c, float l, float t, float r, float b, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void roundStroke(Canvas c, float l, float t, float r, float b, float radius, float width, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(width);
        strokePaint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, strokePaint);
    }

    private void text(Canvas c, String value, float x, float baseline, float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        text.setTextSize(sizePx);
        text.setColor(color);
        text.setTypeface(tf);
        c.drawText(value, x, baseline, text);
    }

    private void textRight(Canvas c, String value, float right, float baseline, float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        float w = text.measureText(value);
        text.setColor(color);
        c.drawText(value, right - w, baseline, text);
    }

    private void textCentered(Canvas c, String value, float cx, float baseline, float sizePx,
                              int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        float w = text.measureText(value);
        text.setColor(color);
        c.drawText(value, cx - w / 2f, baseline, text);
    }

    private void textClipped(Canvas c, String value, float x, float baseline, float maxWidth,
                             float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0 || maxWidth <= 0) return;
        c.save();
        c.clipRect(x, baseline - sizePx * 1.2f, x + maxWidth, baseline + sizePx * 0.42f);
        text(c, value, x, baseline, sizePx, color, tf);
        c.restore();
    }

    private float textWidth(String value, float sizePx, Typeface tf) {
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        return text.measureText(value);
    }

    private float badge(Canvas c, String value, float x, float top, float sizePx, int bg, int fg) {
        if (value == null || value.length() == 0) return 0;
        float tw = textWidth(value, sizePx, tfBold);
        float padH = 12f * s;
        float h = sizePx + 14f * s;
        float w = tw + padH * 2f;
        round(c, x, top, x + w, top + h, h / 2f, bg);
        text(c, value, x + padH, top + h / 2f + sizePx * 0.36f, sizePx, fg, tfBold);
        return w;
    }

    private void iconNote(Canvas c, float cx, float cy, float size, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawCircle(cx - size * 0.42f, cy + size * 0.62f, size * 0.42f, paint);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.4f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx - size * 0.04f, cy + size * 0.5f, cx - size * 0.04f, cy - size * 0.86f, strokePaint);
        c.drawLine(cx - size * 0.04f, cy - size * 0.86f, cx + size * 0.62f, cy - size * 0.58f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 下一首播放：空心播放三角 + 右侧顺时针弯箭头。 */
    private void iconPlayNext(Canvas c, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.3f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        iconPath.reset();
        iconPath.moveTo(cx - size * 1.05f, cy - size * 1.02f);
        iconPath.lineTo(cx - size * 0.10f, cy);
        iconPath.lineTo(cx - size * 1.05f, cy + size * 1.02f);
        iconPath.close();
        c.drawPath(iconPath, strokePaint);

        float ox = cx + size * 0.55f;
        float oy = cy - size * 0.05f;
        float r = size * 0.72f;
        float start = -55f;
        float sweep = 175f;
        c.drawArc(ox - r, oy - r, ox + r, oy + r, start, sweep, false, strokePaint);
        double end = Math.toRadians(start + sweep);
        float ex = ox + (float) Math.cos(end) * r;
        float ey = oy + (float) Math.sin(end) * r;
        float tx = (float) Math.cos(end + Math.PI / 2.0);
        float ty = (float) Math.sin(end + Math.PI / 2.0);
        float nx = -ty;
        float ny = tx;
        float bx = ex - tx * size * 0.58f;
        float by = ey - ty * size * 0.58f;
        iconPath.reset();
        iconPath.moveTo(ex + tx * size * 0.16f, ey + ty * size * 0.16f);
        iconPath.lineTo(bx + nx * size * 0.38f, by + ny * size * 0.38f);
        iconPath.lineTo(bx - nx * size * 0.38f, by - ny * size * 0.38f);
        iconPath.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
    }

    private void iconSearch(Canvas c, float cx, float cy, float r, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.6f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.62f, strokePaint);
        c.drawLine(cx + r * 0.32f, cy + r * 0.32f, cx + r * 0.9f, cy + r * 0.9f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void iconCloudOff(Canvas c, float cx, float cy, float r, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.8f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawArc(cx - r, cy - r * 0.55f, cx + r * 0.4f, cy + r * 0.7f, 120f, 180f, false, strokePaint);
        c.drawArc(cx - r * 0.2f, cy - r * 0.95f, cx + r * 1.0f, cy + r * 0.25f, 180f, 180f, false, strokePaint);
        c.drawLine(cx - r * 0.85f, cy + r * 0.85f, cx + r * 0.85f, cy - r * 0.85f, strokePaint);
        c.drawLine(cx - r * 0.55f, cy + r * 0.55f, cx + r * 0.35f, cy + r * 0.55f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void iconDownload(Canvas c, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.4f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawLine(cx, cy - size * 0.85f, cx, cy + size * 0.28f, strokePaint);
        c.drawLine(cx - size * 0.48f, cy - size * 0.12f, cx, cy + size * 0.32f, strokePaint);
        c.drawLine(cx + size * 0.48f, cy - size * 0.12f, cx, cy + size * 0.32f, strokePaint);
        c.drawLine(cx - size * 0.72f, cy + size * 0.78f, cx + size * 0.72f, cy + size * 0.78f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void iconCheck(Canvas c, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.8f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setColor(color);
        iconPath.reset();
        iconPath.moveTo(cx - size, cy);
        iconPath.lineTo(cx - size * 0.25f, cy + size * 0.72f);
        iconPath.lineTo(cx + size, cy - size * 0.72f);
        c.drawPath(iconPath, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void iconRetry(Canvas c, float cx, float cy, float size, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.6f * s);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(color);
        c.drawArc(cx - size, cy - size, cx + size, cy + size, -50f, 280f, false, strokePaint);
        iconPath.reset();
        iconPath.moveTo(cx + size * 0.35f, cy - size * 0.92f);
        iconPath.lineTo(cx + size * 0.98f, cy - size * 0.55f);
        iconPath.lineTo(cx + size * 0.32f, cy - size * 0.16f);
        iconPath.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawPath(iconPath, paint);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
