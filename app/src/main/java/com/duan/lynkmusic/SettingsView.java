package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.duan.lynkmusic.UiTheme.*;

/**
 * 设置页：左侧分组导航 + 右侧分组行（无卡片堆叠，分隔线 + 留白）。
 *
 * 基准 2560x1600 等比缩放，所有绘制和触摸共用同一套 Hit Rect（onDraw 登记、onTouch 命中），
 * 不再手算坐标，避免错位。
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
        void openUrl(String url);
        void openSupport();
        void onSettingsChanged();
    }

    private static final int HIT_GROUP = 1;
    private static final int HIT_BACK = 2;
    private static final int HIT_SWITCH = 3;
    private static final int HIT_CHOICE = 4;
    private static final int HIT_ACTION = 5;
    private static final int HIT_PROJECT_URL = 6;
    private static final int HIT_ABOUT_BACK = 7;

    private static final int ACT_CLEAR_TEMP = 0;
    private static final int ACT_CLEAR_DOWNLOADS = 1;
    private static final int ACT_OPEN_DIR = 2;
    private static final int ACT_UNINSTALL = 3;
    private static final int ACT_ABOUT = 4;
    private static final int ACT_LICENSE = 5;
    private static final int ACT_SUPPORT = 6;
    private static final int ACT_LICENSE_BACK = 7;

    private static final int[] COUNTS = {5, 8, 12, 20};
    private static final String[] COUNT_LABELS = {"5 条", "8 条", "12 条", "20 条"};
    private static final String[] DEFAULT_VIEWS = {"本地歌单", "喜欢", "我的歌单"};
    private static final String[] LONG_PRESS = {"加入歌单", "直接喜欢", "立即下载"};
    private static final String[] GROUPS = {"存储", "搜索", "下载", "界面", "播放", "关于"};

    private static final class Hit {
        int type;
        String arg;
        int value;
        float l, t, r, b;

        void set(int type, String arg, int value, float l, float t, float r, float b) {
            this.type = type; this.arg = arg; this.value = value;
            this.l = l; this.t = t; this.r = r; this.b = b;
        }

        boolean contains(float x, float y) {
            return x >= l && x <= r && y >= t && y <= b;
        }
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Typeface tfMono = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Host host;
    private Hit[] hitPool = new Hit[160];
    private int hitCount;
    private final int touchSlop;

    private float s = 1f;
    private int group;
    private float contentScroll;
    private float maxContentScroll;
    private float touchDownY;
    private float touchLastY;
    private boolean touchDragging;
    private float safeTop;
    private float safeBottom;
    private int aboutSubPage = 0; // 0 关于主页，1 MIT 许可证全文
    private final java.util.List<String> licenseLines = new java.util.ArrayList<>();
    private float licenseMaxWidth;
    /** 目录统计在后台线程算，onDraw 只读缓存文本，避免每次重绘遍历文件系统。 */
    private final ExecutorService statsExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lynk-settings-stats");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private volatile boolean statsShutdown;
    private String downloadPathText = "读取中…";
    private String tempPathText = "读取中…";
    private String downloadStatsText = "读取中…";
    private String tempStatsText = "读取中…";
    private String downloadSizeText = "读取中…";
    private String tempSizeText = "读取中…";
    private final String versionName;

    public void setSafeInsets(float top, float bottom) {
        safeTop = top;
        safeBottom = bottom;
        invalidate();
    }

    public SettingsView(Context context, Host host) {
        super(context);
        this.host = host;
        for (int i = 0; i < hitPool.length; i++) hitPool[i] = new Hit();
        this.touchSlop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 16);
        String ver = "1.0.0";
        try {
            String pn = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            if (pn != null && pn.length() > 0) ver = pn;
        } catch (Exception ignored) { }
        this.versionName = ver;
        setBackgroundColor(BG);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        s = Math.min(w / 2560f, h / 1600f);
        if (s < 0.35f) s = 0.35f;
        if (aboutSubPage == 1) buildLicenseLines(Math.max(100f, w - navWidth() - 52f * s * 2f - 40f * s));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshStorageStats();
    }

    @Override protected void onDetachedFromWindow() {
        statsShutdown = true;
        statsExecutor.shutdownNow();
        super.onDetachedFromWindow();
    }

    public void refreshStorageStats() {
        if (statsShutdown) return;
        statsExecutor.execute(() -> {
            try {
                File dl = Downloader.targetDir();
                File tmp = Downloader.tempDir();
                long dlSize = dirSize(dl);
                int dlCount = countFiles(dl);
                long tmpSize = dirSize(tmp);
                if (statsShutdown) return;
                final String dlPath = dl.getAbsolutePath();
                final String tmpPath = tmp.getAbsolutePath();
                final String dlSizeText = Downloader.humanSize(dlSize);
                final String tmpSizeText = Downloader.humanSize(tmpSize);
                final String dlStats = dlSizeText + "  ·  " + dlCount + " 首";
                post(() -> {
                    if (statsShutdown) return;
                    downloadPathText = dlPath;
                    tempPathText = tmpPath;
                    downloadSizeText = dlSizeText;
                    tempSizeText = tmpSizeText;
                    downloadStatsText = dlStats;
                    tempStatsText = tmpSizeText;
                    invalidate();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private float navWidth() { return 300f * s; }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (s <= 0) s = Math.min(w / 2560f, h / 1600f);
        hitCount = 0;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        c.drawRect(0, 0, w, h, paint);

        float navW = navWidth();
        paint.setColor(PANEL);
        c.drawRect(0, 0, navW, h, paint);
        paint.setColor(HAIRLINE);
        c.drawRect(navW - Math.max(1f, 1f * s), 0, navW, h, paint);

        text(c, "设置", 36f * s, 72f * s, 42f * s, TEXT, tfBold);

        float itemY = 116f * s;
        float itemH = 76f * s;
        for (int i = 0; i < GROUPS.length; i++) {
            float l = 20f * s, r = navW - 20f * s, t = itemY, b = itemY + itemH - 10f * s;
            boolean sel = i == group;
            if (sel) {
                round(c, l, t, r, b, R_BTN * s, alpha(ACCENT, 0x16));
                roundStroke(c, l, t, r, b, R_BTN * s, Math.max(1f, 1f * s), alpha(ACCENT, 0x38));
                float barW = Math.max(4f, 4f * s);
                round(c, l + 4f * s, t + 16f * s, l + 4f * s + barW, b - 16f * s, barW / 2f, ACCENT);
            }
            text(c, GROUPS[i], l + 22f * s, (t + b) / 2f + 9f * s, 27f * s,
                    sel ? ACCENT_HI : MUTED, sel ? tfBold : tfRegular);
            addHit(HIT_GROUP, "", i, l, t, r, b);
            itemY += itemH;
        }

        // 底部返回：圆角描边按钮
        float backL = 20f * s, backR = navW - 20f * s;
        float backT = h - 112f * s, backB = h - 28f * s;
        paint.setColor(SURFACE);
        c.drawRoundRect(backL, backT, backR, backB, R_BTN * s, R_BTN * s, paint);
        roundStroke(c, backL, backT, backR, backB, R_BTN * s, Math.max(1f, 1f * s), HAIRLINE);
        textCentered(c, "‹  返回播放", (backL + backR) / 2f, (backT + backB) / 2f + 9f * s,
                27f * s, TEXT, tfBold);
        addHit(HIT_BACK, "", 0, backL, backT, backR, backB);

        c.save();
        c.clipRect(navW + 1.5f * s, 0, w, h);
        float bottomY = drawContent(c, navW, w, h);
        c.restore();
        maxContentScroll = Math.max(0, bottomY + contentScroll + 30f * s - h);
        if (contentScroll > maxContentScroll) contentScroll = maxContentScroll;
        if (contentScroll < 0) contentScroll = 0;

        if (maxContentScroll > 0) {
            float trackTop = 28f * s, trackBottom = h - 28f * s;
            float viewport = trackBottom - trackTop;
            float total = viewport + maxContentScroll;
            float thumbH = Math.max(60f * s, viewport * viewport / total);
            float thumbY = trackTop + (viewport - thumbH) * contentScroll / maxContentScroll;
            round(c, w - 12f * s, thumbY, w - 5f * s, thumbY + thumbH, 3.5f * s, LINE);
        }
    }

    private float drawContent(Canvas c, float navW, float w, float h) {
        float pad = 52f * s;
        float x = navW + pad;
        float right = Math.min(w - pad, x + 1480f * s);
        float y = 60f * s - contentScroll;
        Settings st = host.settings();

        switch (group) {
            case 0: {
                y = head(c, x, right, y, "存储");
                y = infoRow(c, x, right, y, "下载目录", downloadPathText, downloadStatsText);
                y = infoRow(c, x, right, y, "缓存目录", tempPathText, tempStatsText);
                y += 16f * s;
                y = actionRow(c, x, right, y, "清空缓存", "删除 MusicTemp 里的临时文件", false, ACT_CLEAR_TEMP);
                y = actionRow(c, x, right, y, "清空下载目录", "删除 Music 里全部歌曲，不可恢复", true, ACT_CLEAR_DOWNLOADS);
                y = actionRow(c, x, right, y, "打开下载目录", "用系统文件管理器查看", false, ACT_OPEN_DIR);
                y = actionRow(c, x, right, y, "卸载本软件", "先删除缓存与下载，再移除应用", true, ACT_UNINSTALL);
                break;
            }
            case 1: {
                y = head(c, x, right, y, "搜索");
                y = switchRow(c, x, right, y, "在线音乐", "可选模块总开关；关闭后不显示在线搜索入口",
                        st.onlineEnabled(), "online");
                y = switchRow(c, x, right, y, "网易云", "主源 · 官方公开搜索与播放接口",
                        st.sourceNetease(), "netease");
                y = switchRow(c, x, right, y, "酷我", "主源 · 公开搜索与移动端播放接口",
                        st.sourceKuwo(), "kuwo");
                y = switchRow(c, x, right, y, "QQ 音乐", "公开搜索 + 脚本渠道解析",
                        st.sourceQq(), "qq");
                y = switchRow(c, x, right, y, "酷狗", "公开搜索 + 移动端播放接口",
                        st.sourceKugou(), "kugou");
                y = switchRow(c, x, right, y, "咪咕", "公开搜索 + 匿名试听接口",
                        st.sourceMigu(), "migu");
                y = switchRow(c, x, right, y, "优先无损", "关闭则优先较小的 mp3，下载更快",
                        st.losslessFirst(), "lossless");
                y += 10f * s;
                y = choiceRow(c, x, right, y, "每源结果数", "条数越多搜索越慢",
                        COUNT_LABELS, indexOf(COUNTS, st.searchCount()), "count");
                break;
            }
            case 2: {
                y = head(c, x, right, y, "下载");
                y = switchRow(c, x, right, y, "下载后自动入库", "通知系统媒体库，本地列表立刻可见",
                        st.scanAfterDownload(), "scan");
                y = switchRow(c, x, right, y, "同名文件覆盖", "关闭则自动加序号避免覆盖",
                        st.overwriteExisting(), "overwrite");
                y += 10f * s;
                y = infoRow(c, x, right, y, "保存位置", "Download/Music", downloadSizeText);
                y = infoRow(c, x, right, y, "临时位置", "Download/MusicTemp", tempSizeText);
                break;
            }
            case 3: {
                y = head(c, x, right, y, "界面");
                y = choiceRow(c, x, right, y, "默认打开", "启动后显示哪个标签",
                        DEFAULT_VIEWS, st.defaultView(), "defaultView");
                y = choiceRow(c, x, right, y, "长按歌曲", "长按列表项时的动作",
                        LONG_PRESS, st.longPressAction(), "longPress");
                break;
            }
            case 4: {
                y = head(c, x, right, y, "播放");
                y = switchRow(c, x, right, y, "导航时压低音量", "收到音频焦点变化时降低音量而非暂停",
                        st.duckOnFocusLoss(), "duck");
                y = switchRow(c, x, right, y, "启动自动扫描", "打开应用时刷新本地曲库",
                        st.autoScan(), "autoscan");
                break;
            }
            case 5: {
                if (aboutSubPage == 1) {
                    y = licensePage(c, x, right, y, w);
                    break;
                }
                y = head(c, x, right, y, "关于");
        y = infoRow(c, x, right, y, "应用名称", "云朵音乐", "");
                y = infoRow(c, x, right, y, "版本", versionName, "");
                y = infoRow(c, x, right, y, "在线音源", "网易云 / 酷我 / QQ / 酷狗 / 咪咕", "");
                y += 14f * s;
                y = actionRow(c, x, right, y, "使用条款与隐私说明",
                        "查看首次启动同意的使用条款、隐私说明与开源致谢", false, ACT_ABOUT);

                y += 8f * s;
                text(c, "开源致谢", x + 4f * s, y + 34f * s, 32f * s, TEXT, tfBold);
                divider(c, x + 4f * s, right, y + 48f * s);
                y += 72f * s;
                text(c, "以下 MIT 开源项目的设计思路已用 Java 重写，点击打开仓库链接：",
                        x + 4f * s, y + 4f * s, 23f * s, MUTED, tfRegular);
                y += 26f * s;
                for (Policies.Project project : Policies.PROJECTS) {
                    y = projectCard(c, x, right, y, project);
                }
                y = actionRow(c, x, right, y, "查看 MIT 许可证全文",
                        "三项目 MIT License 全文与版权声明", false, ACT_LICENSE);
                y += 8f * s;
                y = actionRow(c, x, right, y, "赞赏支持",
                        "微信 / 支付宝收款码 · 自愿支持开发，不解锁任何功能", false, ACT_SUPPORT);
                break;
            }
        }
        return y;
    }

    private void divider(Canvas c, float x, float right, float y) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x12));
        c.drawRect(x, y, right, y + Math.max(1f, 1f * s), paint);
    }

    private float head(Canvas c, float x, float right, float y, String title) {
        text(c, title, x, y + 38f * s, 40f * s, TEXT, tfBold);
        divider(c, x, right, y + 58f * s);
        return y + 86f * s;
    }

    private float infoRow(Canvas c, float x, float right, float y, String title,
                          String value, String extra) {
        float rowH = 108f * s;
        text(c, title, x + 4f * s, y + 42f * s, 28f * s, TEXT, tfBold);
        c.save();
        c.clipRect(x + 4f * s, y + 56f * s, right - 200f * s, y + 100f * s);
        text(c, value, x + 4f * s, y + 82f * s, 23f * s, MUTED, tfRegular);
        c.restore();
        if (extra != null && extra.length() > 0) {
            textRight(c, extra, right - 4f * s, y + 52f * s, 23f * s, MUTED, tfMono);
        }
        divider(c, x, right, y + rowH - 1f * s);
        return y + rowH;
    }

    private float switchRow(Canvas c, float x, float right, float y, String title,
                            String desc, boolean on, String key) {
        float rowH = 112f * s;
        text(c, title, x + 4f * s, y + 44f * s, 29f * s, TEXT, tfBold);
        c.save();
        c.clipRect(x + 4f * s, y + 60f * s, right - 150f * s, y + 102f * s);
        text(c, desc, x + 4f * s, y + 86f * s, 22f * s, MUTED, tfRegular);
        c.restore();
        drawSwitch(c, right - 4f * s - 98f * s, y + rowH / 2f, on);
        addHit(HIT_SWITCH, key, 0, x, y, right, y + rowH);
        divider(c, x, right, y + rowH - 1f * s);
        return y + rowH;
    }

    private void drawSwitch(Canvas c, float x, float cy, boolean on) {
        // 通透胶囊拨钮：选中青绿实底 + 白圆球，关闭深色轨道 + 细描边
        float sw = 98f * s, sh = 54f * s;
        float rad = sh / 2f;
        round(c, x, cy - sh / 2f, x + sw, cy + sh / 2f, rad, on ? ACCENT : SWITCH_OFF);
        if (!on) {
            roundStroke(c, x, cy - sh / 2f, x + sw, cy + sh / 2f, rad,
                    Math.max(1f, 1f * s), alpha(TEXT, 0x16));
        }
        float thumbR = 20f * s;
        float cx = on ? x + sw - 7f * s - thumbR : x + 7f * s + thumbR;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? TEXT : MUTED);
        c.drawCircle(cx, cy, thumbR, paint);
    }

    private float actionRow(Canvas c, float x, float right, float y, String title,
                            String desc, boolean danger, int action) {
        float rowH = 112f * s;
        text(c, title, x + 4f * s, y + 48f * s, 29f * s, danger ? DANGER : TEXT, tfBold);
        c.save();
        c.clipRect(x + 4f * s, y + 62f * s, right - 44f * s, y + 104f * s);
        text(c, desc, x + 4f * s, y + 88f * s, 22f * s, MUTED, tfRegular);
        c.restore();
        textRight(c, "›", right - 8f * s, y + rowH / 2f + 10f * s, 32f * s,
                danger ? alpha(DANGER, 0x99) : DIM, tfRegular);
        addHit(HIT_ACTION, "", action, x, y, right, y + rowH);
        divider(c, x, right, y + rowH - 1f * s);
        return y + rowH;
    }

    private float choiceRow(Canvas c, float x, float right, float y, String title,
                            String desc, String[] options, int selected, String key) {
        float rowH = 156f * s;
        text(c, title, x + 4f * s, y + 42f * s, 29f * s, TEXT, tfBold);
        text(c, desc, x + 4f * s, y + 70f * s, 22f * s, MUTED, tfRegular);
        float chipY = y + 90f * s;
        float chipH = 54f * s;
        float cx = x + 4f * s;
        for (int i = 0; i < options.length; i++) {
            boolean sel = i == selected;
            float tw = textWidth(options[i], 24f * s, sel ? tfBold : tfRegular);
            float cw = tw + 44f * s;
            round(c, cx, chipY, cx + cw, chipY + chipH, chipH / 2f,
                    sel ? alpha(ACCENT, 0x18) : SURFACE);
            roundStroke(c, cx, chipY, cx + cw, chipY + chipH, chipH / 2f,
                    Math.max(1f, 1f * s), sel ? alpha(ACCENT, 0x55) : alpha(TEXT, 0x14));
            textCentered(c, options[i], cx + cw / 2f, chipY + chipH / 2f + 8f * s, 24f * s,
                    sel ? ACCENT_HI : MUTED, sel ? tfBold : tfRegular);
            addHit(HIT_CHOICE, key, i, cx, chipY, cx + cw, chipY + chipH);
            cx += cw + 12f * s;
        }
        divider(c, x, right, y + rowH - 1f * s);
        return y + rowH;
    }

    private float projectCard(Canvas c, float x, float right, float y, Policies.Project project) {
        float rowH = 164f * s;
        text(c, project.name, x + 4f * s, y + 42f * s, 30f * s, TEXT, tfBold);
        float nameW = textWidth(project.name, 30f * s, tfBold);
        text(c, project.license, x + 4f * s + nameW + 16f * s, y + 40f * s, 20f * s, DIM, tfMono);
        text(c, project.copyright, x + 4f * s, y + 72f * s, 22f * s, MUTED, tfRegular);
        c.save();
        c.clipRect(x + 4f * s, y + 82f * s, right - 4f * s, y + 122f * s);
        text(c, project.borrowNote, x + 4f * s, y + 104f * s, 22f * s, TEXT, tfRegular);
        c.restore();
        c.save();
        c.clipRect(x + 4f * s, y + 124f * s, right - 120f * s, y + 154f * s);
        text(c, project.url, x + 4f * s, y + 142f * s, 22f * s, ACCENT, tfRegular);
        c.restore();
        textRight(c, "打开 ›", right - 4f * s, y + 142f * s, 22f * s, ACCENT_HI, tfBold);
        addHit(HIT_PROJECT_URL, project.url, 0, x, y, right, y + rowH);
        divider(c, x, right, y + rowH - 1f * s);
        return y + rowH;
    }

    private float licensePage(Canvas c, float x, float right, float y, float w) {
        y = actionRow(c, x, right, y, "‹ 返回关于", "MIT License 全文与版权声明", false, ACT_LICENSE_BACK);
        text(c, "MIT License", x + 4f * s, y + 36f * s, 34f * s, TEXT, tfBold);
        divider(c, x, right, y + 54f * s);
        y += 78f * s;
        if (licenseLines.isEmpty()) buildLicenseLines(right - x - 8f * s);
        float lineH = 40f * s;
        for (int i = 0; i < licenseLines.size(); i++) {
            String line = licenseLines.get(i);
            if (line.length() == 0) {
                y += lineH * 0.55f;
                continue;
            }
            boolean heading = i == 0;
            text(c, line, x + 4f * s, y + 30f * s, heading ? 28f * s : 23f * s,
                    heading ? TEXT : MUTED, heading ? tfBold : tfRegular);
            y += lineH;
        }
        return y + 20f * s;
    }

    private void buildLicenseLines(float maxWidth) {
        licenseLines.clear();
        licenseMaxWidth = maxWidth;
        text.setTextSize(23f * s);
        text.setTypeface(tfRegular);
        for (String raw : Policies.MIT_FULL) {
            if (raw.length() == 0) {
                licenseLines.add("");
                continue;
            }
            text.setTextSize(23f * s);
            if (text.measureText(raw) <= maxWidth) {
                licenseLines.add(raw);
                continue;
            }
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                current.append(raw.charAt(i));
                if (text.measureText(current.toString()) > maxWidth) {
                    current.deleteCharAt(current.length() - 1);
                    licenseLines.add(current.toString());
                    current.setLength(0);
                    current.append(raw.charAt(i));
                }
            }
            if (current.length() > 0) licenseLines.add(current.toString());
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownY = y;
                touchLastY = y;
                touchDragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (x < navWidth()) return true;
                if (Math.abs(y - touchDownY) > touchSlop) touchDragging = true;
                if (touchDragging) {
                    float dy = y - touchLastY;
                    if (maxContentScroll > 0) {
                        contentScroll = clamp(contentScroll - dy, 0, maxContentScroll);
                        invalidate();
                    }
                }
                touchLastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!touchDragging) {
                    for (int i = hitCount - 1; i >= 0; i--) {
                        Hit hit = hitPool[i];
                        if (hit.contains(x, y)) {
                            perform(hit);
                            return true;
                        }
                    }
                }
                touchDragging = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                touchDragging = false;
                return true;
            default:
                return true;
        }
    }

    private void addHit(int type, String arg, int value, float l, float t, float r, float b) {
        if (hitCount >= hitPool.length) {
            Hit[] bigger = new Hit[hitPool.length * 2];
            System.arraycopy(hitPool, 0, bigger, 0, hitPool.length);
            for (int i = hitPool.length; i < bigger.length; i++) bigger[i] = new Hit();
            hitPool = bigger;
        }
        Hit hit = hitPool[hitCount++];
        hit.set(type, arg, value, l, t, r, b);
    }

    private void perform(Hit hit) {
        Settings st = host.settings();
        switch (hit.type) {
            case HIT_GROUP:
                group = hit.value;
                aboutSubPage = 0;
                contentScroll = 0;
                invalidate();
                return;
            case HIT_PROJECT_URL:
                if (hit.arg != null && hit.arg.length() > 0) host.openUrl(hit.arg);
                return;
            case HIT_BACK:
                host.onCloseSettings();
                return;
            case HIT_SWITCH:
                switch (hit.arg) {
                    case "online": st.setOnlineEnabled(!st.onlineEnabled()); break;
                    case "netease": st.setSourceNetease(!st.sourceNetease()); break;
                    case "kuwo": st.setSourceKuwo(!st.sourceKuwo()); break;
                    case "qq": st.setSourceQq(!st.sourceQq()); break;
                    case "kugou": st.setSourceKugou(!st.sourceKugou()); break;
                    case "migu": st.setSourceMigu(!st.sourceMigu()); break;
                    case "lossless": st.setLosslessFirst(!st.losslessFirst()); break;
                    case "scan": st.setScanAfterDownload(!st.scanAfterDownload()); break;
                    case "overwrite": st.setOverwriteExisting(!st.overwriteExisting()); break;
                    case "duck": st.setDuckOnFocusLoss(!st.duckOnFocusLoss()); break;
                    case "autoscan": st.setAutoScan(!st.autoScan()); break;
                    default: return;
                }
                done();
                return;
            case HIT_CHOICE:
                switch (hit.arg) {
                    case "count":
                        if (hit.value >= 0 && hit.value < COUNTS.length) st.setSearchCount(COUNTS[hit.value]);
                        break;
                    case "defaultView": st.setDefaultView(hit.value); break;
                    case "longPress": st.setLongPressAction(hit.value); break;
                    default: return;
                }
                done();
                return;
            case HIT_ACTION:
                switch (hit.value) {
                    case ACT_CLEAR_TEMP:
                        host.onClearTemp();
                        refreshStorageStats();
                        break;
                    case ACT_CLEAR_DOWNLOADS: host.onClearDownloads(); break;
                    case ACT_OPEN_DIR: host.onOpenDownloadDir(); break;
                    case ACT_UNINSTALL: host.onUninstall(); break;
                    case ACT_ABOUT: host.onAbout(); break;
                    case ACT_LICENSE:
                        aboutSubPage = 1;
                        contentScroll = 0;
                        buildLicenseLines(Math.max(100f, getWidth() - navWidth() - 52f * s * 2f - 40f * s));
                        break;
                    case ACT_LICENSE_BACK:
                        aboutSubPage = 0;
                        contentScroll = 0;
                        break;
                    case ACT_SUPPORT: host.openSupport(); break;
                    default: break;
                }
                invalidate();
                return;
            default:
                break;
        }
    }

    private void done() {
        host.onSettingsChanged();
        invalidate();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        long total = 0;
        for (File f : files) total += f.isDirectory() ? dirSize(f) : f.length();
        return total;
    }

    private static int countFiles(File dir) {
        if (dir == null || !dir.exists()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int n = 0;
        for (File f : files) if (f.isFile()) n++;
        return n;
    }

    private static int indexOf(int[] arr, int value) {
        for (int i = 0; i < arr.length; i++) if (arr[i] == value) return i;
        return 1;
    }

    private void text(Canvas c, String value, float x, float baseline, float sizePx, int color, Typeface tf) {
        text.setTextSize(sizePx);
        text.setColor(color);
        text.setTypeface(tf);
        c.drawText(value, x, baseline, text);
    }

    private void textCentered(Canvas c, String value, float cx, float baseline, float sizePx,
                              int color, Typeface tf) {
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        float w = text.measureText(value);
        text.setColor(color);
        c.drawText(value, cx - w / 2f, baseline, text);
    }

    private void textRight(Canvas c, String value, float right, float baseline, float sizePx,
                           int color, Typeface tf) {
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        float w = text.measureText(value);
        text.setColor(color);
        c.drawText(value, right - w, baseline, text);
    }

    private float textWidth(String value, float sizePx, Typeface tf) {
        text.setTextSize(sizePx);
        text.setTypeface(tf);
        return text.measureText(value);
    }

    private void round(Canvas c, float l, float t, float r, float b, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void roundStroke(Canvas c, float l, float t, float r, float b, float radius,
                             float width, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(width);
        strokePaint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, strokePaint);
    }
}
