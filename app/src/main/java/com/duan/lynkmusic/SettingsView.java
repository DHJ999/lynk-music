package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 设置页。左栏分组导航，右栏具体项。
 *
 * 所有控件自绘，尺寸按屏幕高度缩放，车机上触控目标不低于 88dp。
 */
public final class SettingsView extends View {

    interface Host {
        Settings settings();
        void onCloseSettings();
        void onClearTemp();
        void onClearDownloads();
        void onUninstall();
        void onOpenDownloadDir();
        void onAbout();
        /** 设置变更后让主界面重新读取。 */
        void onSettingsChanged();
    }

    private static final int BG = Color.rgb(10, 14, 20);
    private static final int PANEL = Color.rgb(19, 25, 34);
    private static final int CARD = Color.rgb(25, 32, 43);
    private static final int TEXT = Color.rgb(240, 244, 248);
    private static final int MUTED = Color.rgb(135, 147, 162);
    private static final int ACCENT = Color.rgb(106, 220, 176);
    private static final int LINE = Color.rgb(44, 54, 68);
    private static final int DANGER = Color.rgb(224, 96, 86);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF rect = new RectF();
    private final Host host;

    private float scale;
    private int group;          // 当前分组
    private float scroll;
    /** 系统栏占位，避免内容被状态栏与 Dock 遮住。 */
    private float safeTop;
    private float safeBottom;

    private static final float FALLBACK_TOP = 112f;
    private static final float FALLBACK_BOTTOM = 160f;

    public void setSafeInsets(float top, float bottom) {
        safeTop = top;
        safeBottom = bottom;
        invalidate();
    }

    private static final String[] GROUPS = {"存储", "搜索", "下载", "界面", "播放", "关于"};

    public SettingsView(Context context, Host host) {
        super(context);
        this.host = host;
        setBackgroundColor(BG);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        scale = Math.min(w / 1280f, h / 720f);
        scale = Math.max(scale, 0.6f);
    }

    @Override protected void onDraw(Canvas c) {
        // View 已扣除状态栏与 Dock（实测 2560x1328），直接按 w/h 绘制
        float w = getWidth(), h = getHeight();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        float navW = 240 * scale;
        // 左栏
        paint.setColor(PANEL);
        c.drawRect(0, 0, navW, h, paint);
        paint.setColor(LINE);
        c.drawRect(navW - 1, 0, navW, h, paint);

        label(c, "设置", 32 * scale, 58 * scale, 26, TEXT, true);

        float itemY = 96 * scale;
        for (int i = 0; i < GROUPS.length; i++) {
            rect.set(16 * scale, itemY, navW - 16 * scale, itemY + 56 * scale);
            if (i == group) round(c, rect, 12 * scale, Color.rgb(34, 48, 58));
            label(c, GROUPS[i], 40 * scale, itemY + 36 * scale, 17,
                    i == group ? ACCENT : MUTED, i == group);
            itemY += 62 * scale;
        }

        // 底部返回：以卡片中心为准，保证文字居中
        rect.set(16 * scale, h - 78 * scale, navW - 16 * scale, h - 18 * scale);
        round(c, rect, 14 * scale, CARD);
        centered(c, "‹  返回播放", rect.centerX(),
                rect.centerY() + 6 * scale, 17, TEXT, true);

        // 右栏
        c.save();
        c.clipRect(navW + 1, 0, w, h);
        drawContent(c, navW, w, h);
        c.restore();
    }

    private void drawContent(Canvas c, float navW, float w, float h) {
        float pad = 44 * scale;
        float x = navW + pad;
        float right = w - pad;
        float y = 78 * scale;
        Settings s = host.settings();

        switch (group) {
            case 0: { // 存储
                head(c, x, y, "存储");
                y += 56 * scale;

                File dl = Downloader.targetDir();
                File tmp = Downloader.tempDir();
                y = infoRow(c, x, right, y, "下载目录", dl.getAbsolutePath(),
                        Downloader.humanSize(dirSize(dl)) + "  ·  " + countFiles(dl) + " 首");
                y = infoRow(c, x, right, y, "缓存目录", tmp.getAbsolutePath(),
                        Downloader.humanSize(dirSize(tmp)));
                y += 12 * scale;

                y = actionRow(c, x, right, y, "清空缓存", "删除 MusicTemp 里的临时文件", false);
                y = actionRow(c, x, right, y, "清空下载目录", "删除 Music 里全部歌曲，不可恢复", true);
                y = actionRow(c, x, right, y, "打开下载目录", "用系统文件管理器查看", false);
                y += 12 * scale;
                y = actionRow(c, x, right, y, "卸载本软件", "先删除缓存与下载，再移除应用", true);
                break;
            }
            case 1: { // 搜索
                head(c, x, y, "搜索");
                y += 56 * scale;

                y = switchRow(c, x, right, y, "网易云音源", "主音源，曲库全", s.sourceNetease());
                y = switchRow(c, x, right, y, "JOOX 音源", "补充源，版权差异大", s.sourceJoox());
                y = switchRow(c, x, right, y, "优先无损", "关闭则优先较小的 mp3，下载更快", s.losslessFirst());
                y += 8 * scale;

                int[] counts = {5, 8, 12, 20};
                String[] labels = {"5 条", "8 条", "12 条", "20 条"};
                y = choiceRow(c, x, right, y, "每源结果数",
                        "条数越多搜索越慢", labels, indexOf(counts, s.searchCount()));
                break;
            }
            case 2: { // 下载
                head(c, x, y, "下载");
                y += 56 * scale;

                y = switchRow(c, x, right, y, "下载后自动入库", "通知系统媒体库，本地列表立刻可见", s.scanAfterDownload());
                y = switchRow(c, x, right, y, "同名文件覆盖", "关闭则自动加序号避免覆盖", s.overwriteExisting());
                y += 8 * scale;
                y = infoRow(c, x, right, y, "保存位置", "Download/Music",
                        Downloader.humanSize(dirSize(Downloader.targetDir())));
                y = infoRow(c, x, right, y, "临时位置", "Download/MusicTemp",
                        Downloader.humanSize(dirSize(Downloader.tempDir())));
                break;
            }
            case 3: { // 界面
                head(c, x, y, "界面");
                y += 56 * scale;



                String[] defaultViews = {"本地歌单", "喜欢", "我的歌单"};
                y = choiceRow(c, x, right, y, "默认打开", "启动后显示哪个标签",
                        defaultViews, s.defaultView());
                String[] longPress = {"加入歌单", "直接喜欢", "立即下载"};
                y = choiceRow(c, x, right, y, "长按歌曲", "长按列表项时的动作",
                        longPress, s.longPressAction());
                break;
            }
            case 4: { // 播放
                head(c, x, y, "播放");
                y += 56 * scale;

                y = switchRow(c, x, right, y, "导航时压低音量", "收到音频焦点变化时降低音量而非暂停",
                        s.duckOnFocusLoss());
                y = switchRow(c, x, right, y, "启动自动扫描", "打开应用时刷新本地曲库", s.autoScan());
                break;
            }
            case 5: { // 关于
                head(c, x, y, "关于");
                y += 56 * scale;

                y = infoRow(c, x, right, y, "应用名称", "lynk音乐", "");
                y = infoRow(c, x, right, y, "版本", "0.1.0", "");
                y = infoRow(c, x, right, y, "上游项目", "CharlesPikachu/musicdl", "");
                y += 12 * scale;

                y = actionRow(c, x, right, y, "使用条款与免责声明", "查看首次启动同意的内容", false);
                break;
            }
        }
    }

    // ---------------- 行绘制 ----------------
    private float head(Canvas c, float x, float y, String title) {
        label(c, title, x, y, 30, TEXT, true);
        paint.setColor(ACCENT);
        c.drawRect(x, y + 12 * scale, x + 68 * scale, y + 17 * scale, paint);
        return y + 40 * scale;
    }

    private float infoRow(Canvas c, float x, float right, float y, String title,
                          String value, String extra) {
        float rowH = 76 * scale;
        rect.set(x, y, right, y + rowH);
        round(c, rect, 14 * scale, CARD);
        label(c, title, x + 24 * scale, y + 32 * scale, 18, TEXT, false);
        ellipsized(c, value, x + 24 * scale, y + 58 * scale, right - x - 48 * scale, 13, MUTED);
        if (extra != null && extra.length() > 0) {
            label(c, extra, right - 26 * scale - textWidth(extra, 14), y + 36 * scale, 14, ACCENT, false);
        }
        return y + rowH + 8 * scale;
    }

    private float switchRow(Canvas c, float x, float right, float y, String title,
                            String desc, boolean on) {
        float rowH = 82 * scale;
        rect.set(x, y, right, y + rowH);
        round(c, rect, 14 * scale, CARD);
        label(c, title, x + 24 * scale, y + 34 * scale, 18, TEXT, false);
        ellipsized(c, desc, x + 24 * scale, y + 60 * scale, right - x - 190 * scale, 13, MUTED);
        drawSwitch(c, right - 110 * scale, y + rowH / 2, on);
        return y + rowH + 8 * scale;
    }

    private void drawSwitch(Canvas c, float x, float cy, boolean on) {
        float sw = 88 * scale, sh = 44 * scale;
        rect.set(x, cy - sh / 2, x + sw, cy + sh / 2);
        round(c, rect, sh / 2, on ? ACCENT : Color.rgb(52, 62, 76));
        paint.setColor(on ? Color.rgb(10, 20, 16) : Color.rgb(150, 162, 176));
        c.drawCircle(x + (on ? sw - sh / 2 : sh / 2), cy, sh / 2 - 5 * scale, paint);
    }

    private float actionRow(Canvas c, float x, float right, float y, String title,
                            String desc, boolean danger) {
        float rowH = 82 * scale;
        rect.set(x, y, right, y + rowH);
        round(c, rect, 14 * scale, danger ? Color.rgb(46, 30, 32) : CARD);
        label(c, title, x + 26 * scale, y + 40 * scale, 19, danger ? DANGER : TEXT, false);
        ellipsized(c, desc, x + 24 * scale, y + 60 * scale, right - x - 48 * scale, 13, MUTED);
        return y + rowH + 8 * scale;
    }

    private float choiceRow(Canvas c, float x, float right, float y, String title,
                            String desc, String[] options, int selected) {
        float rowH = 112 * scale;
        rect.set(x, y, right, y + rowH);
        round(c, rect, 14 * scale, CARD);
        label(c, title, x + 24 * scale, y + 32 * scale, 18, TEXT, false);
        label(c, desc, x + 24 * scale, y + 54 * scale, 12, MUTED, false);

        float chipY = y + 66 * scale;
        float chipH = 36 * scale;
        float cx = x + 24 * scale;
        for (int i = 0; i < options.length; i++) {
            float cw = textWidth(options[i], 15) + 40 * scale;
            rect.set(cx, chipY, cx + cw, chipY + chipH);
            round(c, rect, chipH / 2, i == selected ? ACCENT : Color.rgb(38, 46, 58));
            centered(c, options[i], cx + cw / 2, chipY + chipH / 2 + 6 * scale, 15,
                    i == selected ? Color.rgb(10, 20, 16) : TEXT, i == selected);
            cx += cw + 12 * scale;
        }
        return y + rowH + 8 * scale;
    }

    // ---------------- 触摸 ----------------
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_UP) return true;
        float w = getWidth(), h = getHeight();
        float x = event.getX();
        float y = event.getY();
        float navW = 240 * scale;

        // 左栏分组
        if (x < navW) {
            if (y >= h - 84 * scale && y <= h - 24 * scale) {
                host.onCloseSettings();
                return true;
            }
            float itemY = 96 * scale;
            for (int i = 0; i < GROUPS.length; i++) {
                if (y >= itemY && y <= itemY + 62 * scale) {
                    group = i;
                    scroll = 0;
                    invalidate();
                    return true;
                }
                itemY += 62 * scale;
            }
            return true;
        }

        // 右栏：按当前分组重新算行位置
        Settings s = host.settings();
        float pad = 44 * scale;
        float left = navW + pad;
        float right = w - pad;
        float cy = 96 * scale + 62 * scale;

        switch (group) {
            case 0: {
                cy += 88 * scale + 12 * scale;   // 下载目录
                cy += 88 * scale + 12 * scale;   // 缓存目录
                cy += 12 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { host.onClearTemp(); invalidate(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { host.onClearDownloads(); invalidate(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { host.onOpenDownloadDir(); return true; }
                cy += 96 * scale + 12 * scale + 12 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { host.onUninstall(); return true; }
                break;
            }
            case 1: {
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setSourceNetease(!s.sourceNetease()); done(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setSourceJoox(!s.sourceJoox()); done(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setLosslessFirst(!s.losslessFirst()); done(); return true; }
                cy += 96 * scale + 8 * scale;
                // 每源结果数 chip
                int[] counts = {5, 8, 12, 20};
                String[] labels = {"5 条", "8 条", "12 条", "20 条"};
                float chipY = cy + 76 * scale;
                float chipH = 40 * scale;
                float cx = left + 26 * scale;
                for (int i = 0; i < labels.length; i++) {
                    float cw = textWidth(labels[i], 15) + 40 * scale;
                    if (x >= cx && x <= cx + cw && y >= chipY && y <= chipY + chipH) {
                        s.setSearchCount(counts[i]);
                        done();
                        return true;
                    }
                    cx += cw + 12 * scale;
                }
                break;
            }
            case 2: {
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setScanAfterDownload(!s.scanAfterDownload()); done(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setOverwriteExisting(!s.overwriteExisting()); done(); return true; }
                break;
            }
            case 3: {
                cy += 8 * scale;
                String[] defaultViews = {"本地歌单", "喜欢", "我的歌单"};
                float chipY = cy + 76 * scale, chipH = 40 * scale, cx = left + 26 * scale;
                for (int i = 0; i < defaultViews.length; i++) {
                    float cw = textWidth(defaultViews[i], 15) + 40 * scale;
                    if (x >= cx && x <= cx + cw && y >= chipY && y <= chipY + chipH) {
                        s.setDefaultView(i); done(); return true;
                    }
                    cx += cw + 12 * scale;
                }
                cy += 128 * scale + 10 * scale;
                String[] longPress = {"加入歌单", "直接喜欢", "立即下载"};
                chipY = cy + 76 * scale;
                cx = left + 26 * scale;
                for (int i = 0; i < longPress.length; i++) {
                    float cw = textWidth(longPress[i], 15) + 40 * scale;
                    if (x >= cx && x <= cx + cw && y >= chipY && y <= chipY + chipH) {
                        s.setLongPressAction(i); done(); return true;
                    }
                    cx += cw + 12 * scale;
                }
                break;
            }
            case 4: {
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setDuckOnFocusLoss(!s.duckOnFocusLoss()); done(); return true; }
                cy += 106 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { s.setAutoScan(!s.autoScan()); done(); return true; }
                break;
            }
            case 5: {
                cy += 88 * scale + 12 * scale;  // 名称
                cy += 88 * scale + 12 * scale;  // 版本
                cy += 88 * scale + 12 * scale;  // 上游
                cy += 12 * scale;
                if (hit(x, y, left, right, cy, 96 * scale)) { host.onAbout(); return true; }
                break;
            }
        }
        return true;
    }

    private void done() {
        host.onSettingsChanged();
        invalidate();
    }

    private static boolean hit(float x, float y, float left, float right, float top, float height) {
        return x >= left && x <= right && y >= top && y <= top + height;
    }

    // ---------------- 工具 ----------------
    private static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long total = 0;
        for (File f : files) {
            total += f.isDirectory() ? dirSize(f) : f.length();
        }
        return total;
    }

    private static int countFiles(File dir) {
        if (dir == null || !dir.exists()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int n = 0;
        for (File f : files) {
            if (f.isFile()) n++;
        }
        return n;
    }

    private static int indexOf(int[] arr, int value) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == value) return i;
        }
        return 1;
    }

    private void label(Canvas c, String value, float x, float baseline, float sp, int color, boolean bold) {
        text.setTextSize(sp * scale);
        text.setColor(color);
        text.setTypeface(android.graphics.Typeface.create("sans-serif",
                bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        c.drawText(value, x, baseline, text);
    }

    private void centered(Canvas c, String value, float cx, float baseline, float sp, int color, boolean bold) {
        label(c, value, cx - textWidth(value, sp) / 2, baseline, sp, color, bold);
    }

    private float textWidth(String value, float sp) {
        text.setTextSize(sp * scale);
        return text.measureText(value);
    }

    private void ellipsized(Canvas c, String value, float x, float baseline, float maxWidth, float sp, int color) {
        text.setTextSize(sp * scale);
        text.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        CharSequence out = android.text.TextUtils.ellipsize(value, text, maxWidth,
                android.text.TextUtils.TruncateAt.END);
        label(c, out.toString(), x, baseline, sp, color, false);
    }

    private void round(Canvas c, RectF bounds, float radius, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        c.drawRoundRect(bounds, radius, radius, paint);
    }
}
