package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.PopupWindow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** 1920×720 风格横屏驾驶界面。所有尺寸按较短边缩放，只绘制可见行。 */
public final class PlayerView extends View {
    interface Actions {
        PlayerService player();
        void refresh();
        void select(List<Track> tracks, int index);
        void resetQueue();
        /** 在线搜索。空关键词不触发。 */
        void searchOnline(String keyword);
        /** 下载某条在线结果。 */
        void downloadOnline(OnlineTrack track);
        /** 播放某条在线结果（走流式试听）。 */
        void previewOnline(OnlineTrack track);
        void cancelOnline();
        /** 打开项目说明。 */
        void editServer();
        /** 清空 MusicTemp 里的下载缓存。 */
        void clearTempCache();
        /** 卸载：先清理缓存与下载，再调系统卸载。 */
        void uninstall();
        /** 打开设置页。 */
        void openSettings();
        /** 删除本地音乐文件。 */
        void deleteLocal(Track track);
    }

    private static final int BG = Color.rgb(10, 14, 20);
    private static final int PANEL = Color.rgb(19, 25, 34);
    private static final int CARD = Color.rgb(25, 32, 43);
    private static final int TEXT = Color.rgb(240, 244, 248);
    private static final int MUTED = Color.rgb(135, 147, 162);
    private static final int ACCENT = Color.rgb(106, 220, 176);
    private static final int LINE = Color.rgb(44, 54, 68);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF rect = new RectF();
    private final MusicLibrary library;
    private final Library favorites;
    /** 当前生效的设置，供字体缩放、长按行为等使用。 */
    private Settings settings;
    private final Actions actions;
    private final CoverStore covers;
    private final List<Track> visible = new ArrayList<>();
    private List<Track> all = Collections.emptyList();
    private final int touchSlop;
    private float density;
    private float scale;
    private float listWidth;
    private float rowHeight;
    private float listTop;
    private float scroll;
    private float maxScroll;
    private float lastY;
    private float downX;
    private float downY;
    private boolean dragging;
    private boolean searchActive;
    private String query = "";
    private boolean loading = true;
    private String error = "";
    private String permissionError = "";
    private VelocityTracker velocity;
    private float flingVelocity;
    private long lastFrame;
    private int selected = -1;
    private Bitmap bigCover;
    private long bigCoverId = -1;
    // 已发起解码的曲目 id。没有它，每帧都会往工作线程塞一次新的解码任务。
    private final java.util.HashSet<Long> coverRequested = new java.util.HashSet<>();
    private boolean seeking;
    private int seekPreview;

    // ---------------- 设置影响布局 ----------------
    /** Dock 留白开关（1=留白）。 */
    private float dockPaddingFactor = 1f;
    /** 列表行高缩放。 */
    private float rowScaleFactor = 1f;
    /** 字号缩放。 */
    private float fontScaleFactor = 1f;
    /** 底部为 Dock 预留的高度。 */
    private float dockReserved;
    /** 顶部安全区内边距（已含状态栏）。 */
    private float contentTop;
    /** 顶部状态栏占位。 */
    private float safeTop;
    /** 底部 Dock 占位。 */
    private float safeBottom;

    /** 由 Activity 传入真实系统栏高度。 */
    public void setSafeInsets(float top, float bottom) {
        if (Math.abs(top - safeTop) < 1 && Math.abs(bottom - safeBottom) < 1) return;
        safeTop = top;
        safeBottom = bottom;
        recomputeLayout();
        filter();
        invalidate();
    }

    // ---------------- 在线搜索状态 ----------------
    /** true = 左栏显示在线搜索结果，false = 本地曲库。 */
    private boolean onlineMode;
    private boolean onlineBusy;
    private String onlineQuery = "";
    private String onlineError = "";
    private String onlineStatus = "";
    private final List<OnlineTrack> onlineResults = new ArrayList<>();
    /** 正在下载的 token -> 已下字节。仅作界面提示，实际进度由 Activity 回填。 */
    private final java.util.HashMap<String, long[]> downloadProgress = new java.util.HashMap<>();
    private final java.util.HashSet<String> downloadedTokens = new java.util.HashSet<>();
    /** 最近一次搜索的滚动位置，切回本地列表时恢复。 */
    private float localScroll;

    // ---------------- 视图状态 ----------------
    /** true = 显示「最近播放」页。 */
    private boolean recentOnly;
    /** true = 显示独立搜索页（覆盖整个左栏）。 */
    private boolean searchPage;
    /** 最近播放的 key 列表，最新在前。 */
    private final java.util.List<String> recentKeys = new ArrayList<>();

    // ---------------- 喜欢 / 歌单 ----------------
    /** true = 只显示喜欢的曲目。 */
    private boolean likedOnly;
    /** true = 左栏显示歌单列表。 */
    private boolean playlistOpen;
    /** 当前打开的歌单名，空表示在歌单列表层。 */
    private String openedPlaylist = "";
    /** 底部弹层：0=none, 1=歌单选择, 2=卸载确认。 */
    private int sheet;
    private final java.util.List<String> sheetItems = new ArrayList<>();
    /** 弹层待加入歌单的目标曲目。 */
    private String sheetTargetKey = "";
    private String sheetTargetLabel = "";
    /** 长按命中的位置，决定是长按列表项还是长按标题。 */
    private float pressX, pressY;
    /** 长按已处理本次手势，ACTION_UP 不应再触发 click。 */
    private boolean consumedByLongPress;

    /** 播放列表抽屉的滚动位置。 */
    private float queueScroll;
    /** 待删除的本地曲目。 */
    private Track sheetDeleteTrack;
    /** 键盘当前是否可见，决定搜索页右侧按钮文案。 */
    private boolean keyboardVisible;

    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (dragging) return;
            // 搜索页里长按不做任何事，避免误触其它功能
            if (searchPage) return;
            // 长按"标题文字区"（y < 60，且不在搜索框范围内）才看项目说明
            boolean inSearchBar = pressY >= 88 * scale && pressY <= 116 * scale;
            boolean inTitleArea = pressY < 60 * scale && pressX < listWidth;
            if (inTitleArea && !inSearchBar) {
                actions.editServer();
                return;
            }
            int index = (int) ((scroll + pressY - listTop) / rowHeight);
            if (pressY >= listTop && index >= 0 && index < rows.size()) {
                Row row = rows.get(index);
                int action = settings == null ? 0 : settings.longPressAction();
                if (action == 1) {
                    // 直接喜欢
                    favorites.toggleLike(row.key(),
                            row.isLocal() ? row.local.displayTitle() : row.online.songName);
                    filter();
                    invalidate();
                    consumedByLongPress = true;
                    return;
                }
                if (action == 2 && !row.isLocal()) {
                    // 立即下载（仅在线条目）
                    actions.downloadOnline(row.online);
                    consumedByLongPress = true;
                    return;
                }
                if (row.isLocal()) {
                    // 本地歌曲：长按删除
                    sheetDeleteTrack = row.local;
                    sheet = 4;
                } else {
                    // 在线结果：长按加入歌单
                    sheetTargetKey = Library.keyOf(row.online);
                    sheetTargetLabel = row.online.songName + " - " + row.online.singers;
                    sheet = 1;
                }
                consumedByLongPress = true;
                invalidate();
            }
        }
    };

    public PlayerView(Context context, MusicLibrary library, Library favorites, Actions actions) {
        super(context);
        this.library = library;
        this.favorites = favorites;
        this.actions = actions;
        this.covers = new CoverStore(context);
        // 从持久化数据恢复最近播放
        recentKeys.addAll(favorites.recent());
        this.density = getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(BG);
    }

    public void updateLibrary(List<Track> tracks, boolean loading, String error) {
        all = tracks;
        this.loading = loading;
        this.error = error;
        filter();
        invalidate();
    }

    /**
     * 应用用户设置。
     * 主要是 Dock 留白与列表行高缩放，两者都会影响布局。
     */
    public void applySettings(Settings s) {
        boolean needLayout = false;
        this.settings = s;
        float newFont = s.fontScale();
        if (Math.abs(newFont - fontScaleFactor) > 0.01f) {
            fontScaleFactor = newFont;
            needLayout = true;
        }
        // 系统栏避让是固定行为，不再由开关控制
        dockPaddingFactor = 1f;
        float newRow = s.rowScale();
        if (Math.abs(newRow - rowScaleFactor) > 0.001f) {
            rowScaleFactor = newRow;
            needLayout = true;
        }
        if (needLayout) {
            // 重新计算 listTop / rowHeight 并重建列表
            recomputeLayout();
            filter();
        }
        invalidate();
    }

    /** 依据当前尺寸与设置重算布局参数。 */
    /** 系统栏兜底高度：拿不到真实 inset 时的经验值（2560×1600 @2x）。 */
    private static final float FALLBACK_TOP = 112f;
    private static final float FALLBACK_BOTTOM = 160f;

    private void recomputeLayout() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        scale = Math.max(0.58f, Math.min(w / 1280f, h / 720f)) * fontScaleFactor;
        listWidth = w * (w < h ? 0.52f : 0.43f);
        android.util.Log.i("lynk-layout", "w=" + w + " h=" + h + " scale=" + scale
                + " listWidth=" + listWidth + " safeTop=" + safeTop + " safeBottom=" + safeBottom);
        rowHeight = 82 * scale * rowScaleFactor;

        // 顶部：状态栏真实高度 + 一点呼吸空间
        float top = safeTop > 0 ? safeTop : FALLBACK_TOP;
        // 底部：Dock 真实高度；dockPaddingFactor 恒为 1（固定避让）
        float bottom = safeBottom > 0 ? safeBottom : FALLBACK_BOTTOM;

        // View 本身就是安全区，safeTop/safeBottom 不再参与布局计算
        contentTop = 0;
        dockReserved = 0;
        listTop = 186 * scale;
    }

    public void permissionDenied() {
        permissionError = "请允许读取本地音乐后重试";
        invalidate();
    }

    public void refresh() {
        permissionError = "";
        actions.refresh();
        invalidate();
    }

    public void tick() { invalidate(); }
    public void destroy() {
        coverRequested.clear();
        covers.destroy();
        releaseCover();
    }

    // ---------------- 在线搜索：由 Activity 回填 ----------------
    /** 兼容旧调用：合并搜索后不再区分本地/在线视图。 */
    public void setMode(boolean online) {
        if (!online) setLocalView();
    }

    public boolean isOnlineMode() { return onlineMode; }

    public void onlineStart(String keyword) {
        onlineBusy = true;
        onlineQuery = keyword;
        onlineError = "";
        onlineResults.clear();
        onlineStatus = "正在搜索…";
        scroll = 0;
        selected = -1;
        filter();
        invalidate();
    }

    public void onlineAppend(OnlineTrack track) {
        onlineResults.add(track);
        onlineStatus = "已找到 " + onlineResults.size() + " 首";
        // 关键：把新结果并入合并列表，否则界面上永远看不到
        filter();
        invalidate();
    }

    public void onlineFinish(int total, String error) {
        onlineBusy = false;
        onlineError = error == null ? "" : error;
        if (total == 0 && onlineError.isEmpty()) onlineStatus = "";
        else if (total > 0) onlineStatus = "共 " + total + " 首";
        filter();
        invalidate();
    }

    public void downloadStart(String token) {
        downloadProgress.put(token, new long[]{0, -1});
        invalidate();
    }

    public void downloadProgress(String token, long done, long total) {
        downloadProgress.put(token, new long[]{done, total});
        invalidate();
    }

    public void downloadFinish(String token, boolean ok, String message) {
        downloadProgress.remove(token);
        if (ok) downloadedTokens.add(token);
        if (!ok && message != null && message.length() > 0) onlineError = message;
        filter();
        invalidate();
    }

    /** 已合并的列表行：本地或在线。 */
    private static final class Row {
        final Track local;
        final OnlineTrack online;
        /** 在线条目但本地已有同名曲目。 */
        final boolean localDuplicate;

        Row(Track local, OnlineTrack online, boolean localDuplicate) {
            this.local = local;
            this.online = online;
            this.localDuplicate = localDuplicate;
        }

        boolean isLocal() { return local != null; }
        String title() { return isLocal() ? local.displayTitle() : online.songName; }
        String subtitle() {
            return isLocal() ? local.artist + "  ·  " + local.album
                    : online.singers + "  ·  " + online.album;
        }
        String key() { return isLocal() ? Library.keyOf(local) : Library.keyOf(online); }
    }

    /** 合并后的行列表。 */
    private final List<Row> rows = new ArrayList<>();

    private void releaseCover() {
        if (bigCover != null && !bigCover.isRecycled()) bigCover.recycle();
        bigCover = null;
        bigCoverId = -1;
    }

    /**
     * 统一重建列表：
     * 1) 先放本地曲目（按当前视图过滤：全部 / 喜欢 / 某个歌单）
     * 2) 再放在线结果，且标记「本地已有」——本地命中会和在线结果并排出现
     */
    private void filter() {
        String needle = query.trim().toLowerCase(Locale.getDefault());
        visible.clear();
        rows.clear();

        // 「最近播放」：按记录顺序重建（本地优先查 all，在线查快照）
        if (recentOnly) {
            for (String key : recentKeys) {
                if (key.startsWith("L:")) {
                    for (Track t : all) {
                        if (Library.keyOf(t).equals(key)) { rows.add(new Row(t, null, false)); break; }
                    }
                } else if (key.startsWith("O:")) {
                    String[] snap = favorites.onlineSnapshot(key);
                    if (snap != null) {
                        OnlineTrack t = new OnlineTrack(key, snap[0], snap[1], snap[2],
                                snap[4], "", "", "", snap[3], 0L);
                        rows.add(new Row(null, t, containsLocal(t)));
                    }
                }
            }
            scroll = 0;
            selected = -1;
            return;
        }

        // 「喜欢」页：先补上收藏过的在线曲目（用快照重建，不依赖搜索结果还在）
        if (likedOnly) {
            for (String key : favorites.likedKeys()) {
                if (!key.startsWith("O:")) continue;
                String[] snap = favorites.onlineSnapshot(key);
                if (snap != null) {
                    OnlineTrack t = new OnlineTrack(key, snap[0], snap[1], snap[2],
                            snap[4], "", "", "", snap[3], 0L);
                    rows.add(new Row(null, t, containsLocal(t)));
                } else {
                    // 旧数据没有快照：从 key 里拆出歌名|歌手，至少能看见条目
                    String body = key.substring(2);
                    int bar = body.indexOf('|');
                    String name = bar > 0 ? body.substring(0, bar) : body;
                    String singer = bar > 0 ? body.substring(bar + 1) : "";
                    OnlineTrack t = new OnlineTrack(key, name, singer, "",
                            "mp3", "", "", "", "", 0L);
                    rows.add(new Row(null, t, false));
                }
            }
        }

        for (Track track : all) {
            String key = Library.keyOf(track);
            if (likedOnly && !favorites.isLiked(key)) continue;
            if (playlistOpen && openedPlaylist.length() > 0
                    && !favorites.inPlaylist(openedPlaylist, key)) continue;

            // 搜索页：只保留与关键词匹配的本地项；空关键词时不列出整个曲库
            if (searchPage) {
                if (needle.length() == 0) continue;
                boolean hit = track.displayTitle().toLowerCase(Locale.getDefault()).contains(needle)
                        || track.artist.toLowerCase(Locale.getDefault()).contains(needle)
                        || track.album.toLowerCase(Locale.getDefault()).contains(needle);
                if (!hit) continue;
                visible.add(track);
                rows.add(new Row(track, null, false));
                continue;
            }

            if (needle.isEmpty()
                    || track.displayTitle().toLowerCase(Locale.getDefault()).contains(needle)
                    || track.artist.toLowerCase(Locale.getDefault()).contains(needle)
                    || track.album.toLowerCase(Locale.getDefault()).contains(needle)) {
                visible.add(track);
                rows.add(new Row(track, null, false));
            }
        }

        // 在线结果只在「搜索结果」语义下展示：
        // 本地歌单页不混入在线结果，喜欢页只展示收藏过的。
        // 在线结果只在「搜索页」展示；本地音乐页保持纯净
        if (searchPage && !likedOnly && !playlistOpen && !recentOnly) {
            for (OnlineTrack item : onlineResults) {
                boolean localHit = containsLocal(item);
                rows.add(new Row(null, item, localHit));
            }
        }

        scroll = Math.max(0, Math.min(scroll, Math.max(0, rows.size() * rowHeight - (getHeight() - listTop))));
        selected = -1;
    }

    /** 记录一条最近播放，最多保留 500 首。 */
    private void rememberRecent(String key) {
        if (key == null || key.length() == 0) return;
        recentKeys.remove(key);
        recentKeys.add(0, key);
        while (recentKeys.size() > 500) recentKeys.remove(recentKeys.size() - 1);
        // 立刻落盘，避免重启后丢失
        favorites.setRecent(recentKeys);
    }

    /** 按喜欢键找回在线条目（在线结果可能已被清空，此时返回 null）。 */
    private OnlineTrack findOnline(String key) {
        for (OnlineTrack t : onlineResults) {
            if (Library.keyOf(t).equals(key)) return t;
        }
        return null;
    }

    /** 本地曲库里是否已有这首（按歌名模糊匹配，歌手不强制）。 */
    private boolean containsLocal(OnlineTrack item) {
        String want = item.songName.toLowerCase(Locale.getDefault()).trim();
        if (want.length() == 0) return false;
        for (Track t : all) {
            String have = t.displayTitle().toLowerCase(Locale.getDefault());
            if (have.equals(want) || have.contains(want) || want.contains(have)) return true;
        }
        return false;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeLayout();
        filter();
    }

    /**
     * 不再用 onMeasure 高度变化来判断键盘显隐。
     *
     * 原逻辑的致命缺陷：键盘弹出 → 高度变小 → 判定 visible，
     * 随即 lastMeasuredHeight 被更新为新高度，下一帧又判定 "没变小"，
     * 于是误认为键盘收起，立刻调 closeSearchInput() 把键盘关掉，
     * 表现就是"键盘闪一下就退回"。
     *
     * 现在键盘状态只由 openSearch() / closeSearchInput() 显式维护，
     * 不再做任何自动推断。
     */
    private int lastMeasuredHeight;



    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BG);
        canvas.drawRect(0, 0, w, h, paint);

        // 实测：View 的尺寸已经是 2560x1328 —— 系统把顶部状态栏(112)
        // 与底部 Dock(160) 都从布局中扣掉了，View 本身就等于「安全区」。
        // 所以这里直接用 w/h 绘制即可，不需要任何平移或裁剪；
        // MotionEvent 坐标同样落在 0..h 内，与绘制坐标天然一致。
        drawList(canvas, w, h);
        drawNowPlaying(canvas, w, h);
        if (sheet == 1) drawPlaylistSheet(canvas, w, h);
        if (sheet == 2) drawUninstallSheet(canvas, w, h);
        if (sheet == 3) drawQueueSheet(canvas, w, h);
        if (sheet == 4) drawDeleteSheet(canvas, w, h);
    }

    /** 删除本地音乐的确认弹层。 */
    private void drawDeleteSheet(Canvas c, float w, float h) {
        paint.setColor(Color.argb(200, 0, 0, 0));
        c.drawRect(0, 0, w, h, paint);
        float pad = 180 * scale;
        float top = h * 0.30f;
        float bottom = h * 0.72f;
        rect.set(pad, top, w - pad, bottom);
        paint.setColor(Color.rgb(20, 26, 35));
        c.drawRoundRect(rect, 20 * scale, 20 * scale, paint);

        centered(c, "删除这首歌？", w / 2, top + 66 * scale, 26, TEXT, true);
        if (sheetDeleteTrack != null) {
            centered(c, sheetDeleteTrack.displayTitle(), w / 2, top + 112 * scale, 19, TEXT, false);
            centered(c, sheetDeleteTrack.artist, w / 2, top + 146 * scale, 14, MUTED, false);
        }
        centered(c, "文件会从 Download/Music 中永久删除，不可恢复",
                w / 2, top + 194 * scale, 14, Color.rgb(224, 140, 130), false);

        float btnH = 70 * scale;
        float btnY = bottom - btnH - 34 * scale;
        float bw = 210 * scale;

        rect.set(pad + 50 * scale, btnY, pad + 50 * scale + bw, btnY + btnH);
        paint.setColor(Color.rgb(38, 46, 58));
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "取消", rect.centerX(), btnY + btnH / 2 + 9 * scale, 20, TEXT, true);

        rect.set(w - pad - 50 * scale - bw, btnY, w - pad - 50 * scale, btnY + btnH);
        paint.setColor(Color.rgb(214, 84, 74));
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "确认删除", rect.centerX(), btnY + btnH / 2 + 9 * scale, 20, Color.WHITE, true);
    }

    /**
     * 播放列表：右侧竖向长条抽屉。
     *
     * 从右边滑出一块窄面板，宽度只占 1/3，不遮挡左侧列表，
     * 纵向滚动浏览队列，点某项直接播放。
     */
    private void drawQueueSheet(Canvas c, float w, float h) {
        PlayerService service = actions.player();
        java.util.List<Track> q = service == null ? new ArrayList<>() : service.queue();
        Track cur = service == null ? null : service.current();

        // 面板尺寸：右侧 1/3 宽，上下留边
        float panelW = Math.min(w * 0.34f, 620 * scale);
        float progress = Math.max(0f, Math.min(1f, queueAnim));
        // 从右侧滑入：x 偏移 (1-progress) * panelW
        float slide = (1f - progress) * panelW;
        float left = w - panelW + slide;
        float top = 16 * scale;
        float bottom = h - 16 * scale;

        // 遮罩随进度淡入
        paint.setColor(Color.argb((int) (90 * progress), 0, 0, 0));
        c.drawRect(0, 0, Math.max(0, left), h, paint);

        // 面板
        rect.set(left, top, w - 12 * scale, bottom);
        paint.setColor(Color.rgb(20, 26, 35));
        c.drawRoundRect(rect, 18 * scale, 18 * scale, paint);
        paint.setColor(Color.rgb(40, 50, 64));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * scale);
        c.drawRoundRect(rect, 18 * scale, 18 * scale, paint);
        paint.setStyle(Paint.Style.FILL);

        // 标题
        label(c, "播放列表", left + 28 * scale, top + 46 * scale, 19, TEXT, true);
        String count = q.size() + " 首";
        label(c, count, left + 28 * scale, top + 72 * scale, 12, MUTED, false);

        // 关闭按钮
        rect.set(w - 68 * scale, top + 20 * scale, w - 32 * scale, top + 56 * scale);
        round(c, rect, 10 * scale, Color.rgb(38, 46, 58));
        centered(c, "✕", rect.centerX(), rect.centerY() + 7 * scale, 16, MUTED, false);

        // 分隔线
        paint.setColor(Color.rgb(36, 44, 56));
        c.drawRect(left + 20 * scale, top + 88 * scale, w - 32 * scale, top + 89 * scale, paint);

        // 竖向列表：一行一首，可滚动
        float rowH = 62 * scale;
        float listTopY = top + 98 * scale;
        float listBottom = bottom - 20 * scale;
        float viewport = listBottom - listTopY;
        float maxScrollQ = Math.max(0, q.size() * rowH - viewport);
        queueScroll = clamp(queueScroll, 0, maxScrollQ);

        if (q.isEmpty()) {
            centered(c, "队列为空", left + panelW / 2, top + 200 * scale, 15, MUTED, false);
            return;
        }

        c.save();
        c.clipRect(left, listTopY, w, listBottom);
        for (int i = 0; i < q.size(); i++) {
            float y = listTopY + i * rowH - queueScroll;
            if (y + rowH < listTopY || y > listBottom) continue;

            Track t = q.get(i);
            boolean playing = cur != null && cur.id == t.id;

            if (playing) {
                rect.set(left + 12 * scale, y + 2 * scale, w - 24 * scale, y + rowH - 4 * scale);
                round(c, rect, 10 * scale, Color.rgb(28, 62, 52));
            }

            // 序号
            label(c, playing ? "▶" : String.valueOf(i + 1),
                    left + 24 * scale, y + rowH / 2 + 6 * scale, 12,
                    playing ? ACCENT : MUTED, playing);
            // 歌名
            ellipsized(c, t.displayTitle(), left + 58 * scale, y + rowH / 2 + 6 * scale,
                    panelW - 150 * scale, 15, playing ? ACCENT : TEXT, playing);
            // 时长
            String dur = Track.time(t.duration);
            label(c, dur, w - 32 * scale - textWidth(dur, 11), y + rowH / 2 + 5 * scale,
                    11, MUTED, false);
        }
        c.restore();

        // 滚动条
        if (maxScrollQ > 0) {
            float thumbH = Math.max(50 * scale, viewport * viewport / (q.size() * rowH));
            float thumbY = listTopY + (viewport - thumbH) * queueScroll / maxScrollQ;
            paint.setColor(Color.rgb(64, 76, 92));
            rect.set(w - 16 * scale, thumbY, w - 12 * scale, thumbY + thumbH);
            round(c, rect, 2 * scale, paint.getColor());
        }
    }

    /** 歌单选择弹层：把当前曲目加入某个歌单，或新建。 */
    private void drawPlaylistSheet(Canvas c, float w, float h) {
        paint.setColor(Color.argb(200, 0, 0, 0));
        c.drawRect(0, 0, w, h, paint);
        float pad = 60 * scale;
        float top = h * 0.22f;
        float bottom = h - h * 0.12f;
        rect.set(pad, top, w - pad, bottom);
        paint.setColor(PANEL);
        c.drawRoundRect(rect, 20 * scale, 20 * scale, paint);

        label(c, "添加到歌单", pad + 34 * scale, top + 54 * scale, 26, TEXT, true);
        // 新建入口
        float rowH = 64 * scale;
        float y = top + 84 * scale;
        rect.set(pad + 24 * scale, y, w - pad - 24 * scale, y + rowH);
        paint.setColor(Color.rgb(30, 44, 40));
        c.drawRoundRect(rect, 12 * scale, 12 * scale, paint);
        centered(c, "＋ 新建歌单", rect.centerX(), y + rowH / 2 + 8 * scale, 20, ACCENT, true);
        y += rowH + 12 * scale;

        java.util.List<String> names = favorites.playlistNames();
        if (names.isEmpty()) {
            centered(c, "还没有歌单，先点上面新建一个", (pad + w - pad) / 2,
                    y + 40 * scale, 18, MUTED, false);
        }
        for (String name : names) {
            if (y + rowH > bottom - 20 * scale) break;
            rect.set(pad + 24 * scale, y, w - pad - 24 * scale, y + rowH);
            paint.setColor(CARD);
            c.drawRoundRect(rect, 12 * scale, 12 * scale, paint);
            label(c, name, pad + 48 * scale, y + rowH / 2 + 8 * scale, 20, TEXT, false);
            String count = favorites.playlistCount(name) + " 首";
            label(c, count, w - pad - 48 * scale - textWidth(count, 15),
                    y + rowH / 2 + 6 * scale, 15, MUTED, false);
            y += rowH + 10 * scale;
        }
        centered(c, "点击空白处取消", w / 2, bottom - 24 * scale, 14, MUTED, false);
    }

    /** 卸载确认弹层：说明会删什么。 */
    private void drawUninstallSheet(Canvas c, float w, float h) {
        paint.setColor(Color.argb(210, 0, 0, 0));
        c.drawRect(0, 0, w, h, paint);
        float pad = 140 * scale;
        float top = h * 0.3f;
        float bottom = h * 0.74f;
        rect.set(pad, top, w - pad, bottom);
        paint.setColor(PANEL);
        c.drawRoundRect(rect, 22 * scale, 22 * scale, paint);

        centered(c, "卸载 lynk音乐", w / 2, top + 64 * scale, 30, TEXT, true);
        float y = top + 118 * scale;
        String[] notes = {
                "卸载前会先删除本软件产生的内容：",
                "· Download/Music 里下载的歌曲",
                "· Download/MusicTemp 里的缓存文件",
                "· 喜欢与歌单等本地记录",
                "",
                "然后打开系统卸载界面，由系统确认移除应用本体。",
        };
        for (String line : notes) {
            if (line.length() == 0) { y += 14 * scale; continue; }
            centered(c, line, w / 2, y, 17, line.startsWith("然后") ? MUTED : TEXT, false);
            y += 34 * scale;
        }

        float btnH = 72 * scale;
        float btnY = bottom - btnH - 34 * scale;
        float bw = 240 * scale;
        rect.set(pad + 44 * scale, btnY, pad + 44 * scale + bw, btnY + btnH);
        paint.setColor(Color.rgb(38, 46, 58));
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "取消", rect.centerX(), btnY + btnH / 2 + 9 * scale, 21, TEXT, true);

        rect.set(w - pad - 44 * scale - bw, btnY, w - pad - 44 * scale, btnY + btnH);
        paint.setColor(Color.rgb(214, 84, 74));
        c.drawRoundRect(rect, btnH / 2, btnH / 2, paint);
        centered(c, "确认卸载", rect.centerX(), btnY + btnH / 2 + 9 * scale, 21, Color.WHITE, true);
    }

    private void drawList(Canvas c, float w, float h) {
        paint.setColor(PANEL);
        c.drawRect(0, 0, listWidth, h, paint);
        paint.setColor(LINE);
        c.drawRect(listWidth - 1, 0, listWidth, h, paint);

        String headTitle;
        if (playlistOpen && openedPlaylist.length() > 0) headTitle = "‹ " + openedPlaylist;
        else if (playlistOpen) headTitle = "我的歌单";
        else if (likedOnly) headTitle = "我喜欢";
        else headTitle = "本地音乐";
        label(c, headTitle, 24 * scale, 28 * scale, 23, TEXT, true);

        String status;
        if (playlistOpen) {
            status = openedPlaylist.length() > 0
                    ? favorites.playlistCount(openedPlaylist) + " 首  ·  返回键回上级"
                    : favorites.playlistNames().size() + " 个歌单";
        } else if (likedOnly) {
            status = favorites.likedCount() + " 首喜欢";
        } else {
            int localN = all.size();
            int onlineN = onlineResults.size();
            if (loading) status = "正在扫描曲库…";
            else if (onlineBusy) status = "本地 " + localN + " 首  ·  在线搜索中…";
            else if (onlineN > 0) status = "本地 " + localN + " 首  ·  在线 " + onlineN + " 首";
            else status = localN + " 首曲目";
        }
        label(c, status, 24 * scale, 50 * scale, 11, MUTED, false);
        // 右上角按钮：歌单页新建，其他刷新
        String cornerIcon = playlistOpen ? "＋" : "↻";
        button(c, listWidth - 72 * scale, 18 * scale, 44 * scale, 44 * scale,
                cornerIcon, loading ? MUTED : TEXT);

        // 搜索框在普通状态与搜索状态下使用完全相同的矩形（96..124），
        // 保证点击前后位置和尺寸绝对不变，避免视觉跳动。
        final float barTop = 96 * scale;
        final float barBottom = 124 * scale;
        final float barLeft = 24 * scale;
        final float barRight = listWidth - 24 * scale;

        if (searchPage) {
            rect.set(barLeft, barTop, barRight, barBottom);
            round(c, rect, 12 * scale, CARD);

            // 框内左端：返回
            rect.set(barLeft + 4 * scale, barTop + 4 * scale,
                    barLeft + 74 * scale, barBottom - 4 * scale);
            round(c, rect, 10 * scale, Color.rgb(38, 46, 58));
            centered(c, "‹返回", rect.centerX(), barTop + 19 * scale, 11, TEXT, true);

            // 框内中间：输入文本
            String shown = query.isEmpty() ? "输入歌名 / 歌手" : query;
            label(c, shown, barLeft + 88 * scale, barTop + 19 * scale, 12,
                    query.isEmpty() ? MUTED : TEXT, false);
            if (query.isEmpty() && (System.currentTimeMillis() / 700) % 2 == 0) {
                paint.setColor(ACCENT);
                c.drawRect(barLeft + 88 * scale, barTop + 7 * scale,
                        barLeft + 90 * scale, barBottom - 7 * scale, paint);
                postInvalidateDelayed(700);
            }

            // 框内右端：搜索
            rect.set(barRight - 66 * scale, barTop + 4 * scale,
                    barRight - 4 * scale, barBottom - 4 * scale);
            round(c, rect, 10 * scale, Color.rgb(30, 62, 54));
            drawSearchIcon(c, rect.centerX(), rect.centerY(), 11 * scale, ACCENT);
        } else {
            rect.set(barLeft, barTop, barRight, barBottom);
            round(c, rect, 12 * scale, CARD);
            label(c, "搜索在线音乐", barLeft + 14 * scale, barTop + 19 * scale, 12, MUTED, false);
            centered(c, "搜索", barRight - 22 * scale, barTop + 19 * scale, 11, MUTED, false);
        }
        if (!query.isEmpty() && !onlineBusy && (System.currentTimeMillis() / 600) % 2 == 0) {
            float cursor = 38 * scale + textWidth(query, 12) + 2 * scale;
            paint.setColor(ACCENT);
            c.drawRect(cursor, 74 * scale, cursor + Math.max(1, scale), 89 * scale, paint);
            postInvalidateDelayed(600);
        }

        if (searchPage) {
            // 搜索页：列表从搜索框下方(136)开始，绝不覆盖搜索框(96~124)
            float sTop = 136 * scale;
            c.save();
            c.clipRect(0, sTop, listWidth, h);
            float viewport0 = h - sTop - dockReserved;
            drawRows(c, sTop, viewport0, h);
            c.restore();
            return;
        }

        // 标签：最近播放 / 本地音乐 / 喜欢 / 我的歌单
        float tabY = 158 * scale;
        float tabTop = 142 * scale, tabBottom = 174 * scale;
        float tabX = 20 * scale;

        boolean inRecent = recentOnly && !searchPage;
        rect.set(tabX, tabTop, tabX + 120 * scale, tabBottom);
        round(c, rect, 14 * scale, inRecent ? Color.rgb(36, 49, 60) : CARD);
        centered(c, "最近播放", rect.centerX(), tabY + 4 * scale, 12,
                inRecent ? ACCENT : MUTED, true);
        tabX = rect.right + 10 * scale;

        boolean inLocal = !likedOnly && !playlistOpen && !recentOnly;
        rect.set(tabX, tabTop, tabX + 112 * scale, tabBottom);
        round(c, rect, 14 * scale, inLocal ? Color.rgb(36, 49, 60) : CARD);
        centered(c, "本地音乐", rect.centerX(), tabY + 4 * scale, 12,
                inLocal ? ACCENT : MUTED, true);
        tabX = rect.right + 10 * scale;

        int likedN = favorites.likedCount();
        String likeText = likedN > 0 ? "喜欢 " + likedN : "喜欢";
        rect.set(tabX, tabTop, tabX + (likedN > 0 ? 132 : 96) * scale, tabBottom);
        round(c, rect, 14 * scale, likedOnly ? Color.rgb(36, 49, 60) : CARD);
        centered(c, likeText, rect.centerX(), tabY + 4 * scale, 12,
                likedOnly ? ACCENT : MUTED, true);
        tabX = rect.right + 10 * scale;

        int playlistN = favorites.playlistNames().size();
        String plText = playlistN > 0 ? "歌单 " + playlistN : "歌单";
        rect.set(tabX, tabTop, tabX + (playlistN > 0 ? 110 : 88) * scale, tabBottom);
        round(c, rect, 14 * scale, playlistOpen ? Color.rgb(36, 49, 60) : CARD);
        centered(c, plText, rect.centerX(), tabY + 4 * scale, 12,
                playlistOpen ? ACCENT : MUTED, true);

        c.save();
        c.clipRect(0, listTop, listWidth, h);
        if (playlistOpen) {
            drawPlaylistRows(c, h);
            c.restore();
            return;
        }
        if (rows.isEmpty()) {
            String title = loading ? "正在读取音乐" : (onlineBusy ? "正在搜索…" : "没有找到曲目");
            String detail = !permissionError.isEmpty() ? permissionError
                    : !error.isEmpty() ? error
                    : !onlineError.isEmpty() && query.isEmpty() ? onlineError
                    : !query.isEmpty() ? "换个关键词试试"
                    : likedOnly ? "还没有喜欢的歌，点列表项右侧心形可加入"
                    : "将音乐放入本机或 U 盘，或直接搜索在线";
            centered(c, title, listWidth / 2, h / 2 - 12 * scale, 20, TEXT, true);
            centered(c, detail, listWidth / 2, h / 2 + 22 * scale, 13, MUTED, false);
            if (!loading && query.isEmpty() && !likedOnly && !playlistOpen) {
                rect.set(listWidth / 2 - 70 * scale, h / 2 + 47 * scale,
                        listWidth / 2 + 70 * scale, h / 2 + 94 * scale);
                round(c, rect, 23 * scale, ACCENT);
                centered(c, "重新扫描", listWidth / 2, h / 2 + 77 * scale, 15, BG, true);
            }
            c.restore();
            return;
        }

        // h 已是安全区高度，无需再减 Dock
        float viewport = h - listTop;
        maxScroll = Math.max(0, rows.size() * rowHeight - viewport);
        scroll = clamp(scroll, 0, maxScroll);
        int first = Math.max(0, (int) (scroll / rowHeight));
        int last = Math.min(rows.size() - 1, (int) ((scroll + viewport) / rowHeight) + 1);
        Track now = actions.player() == null ? null : actions.player().current();

        for (int i = first; i <= last; i++) {
            Row row = rows.get(i);
            float y = listTop + i * rowHeight - scroll;

            boolean playing = row.isLocal() && now != null && now.id == row.local.id;
            if (i == selected || playing) {
                paint.setColor(i == selected ? Color.rgb(36, 49, 60) : Color.rgb(26, 48, 44));
                c.drawRect(10 * scale, y + 3, listWidth - 10 * scale, y + rowHeight - 3, paint);
            }
            if (playing) {
                paint.setColor(ACCENT);
                c.drawRect(10 * scale, y + 17 * scale, 13 * scale, y + rowHeight - 17 * scale, paint);
            }

            // 封面 / 占位
            float art = 54 * scale;
            rect.set(26 * scale, y + (rowHeight - art) / 2, 26 * scale + art, y + (rowHeight + art) / 2);
            if (row.isLocal()) {
                drawCover(c, row.local, rect, false);
            } else {
                round(c, rect, 10 * scale, CARD);
                centered(c, "♪", rect.centerX(), rect.centerY() + 9 * scale, 22, MUTED, false);
            }

            float tx = 94 * scale;
            // 右侧固定留出：下载区 + 心形
            float rightReserve = 172 * scale;
            float tw = listWidth - tx - rightReserve;
            ellipsized(c, row.title(), tx, y + 32 * scale, tw, 17,
                    playing ? ACCENT : TEXT, true);

            // 副标题：在线行若本地已有，标出来
            String sub = row.subtitle();
            ellipsized(c, sub, tx, y + 56 * scale, tw, 12, MUTED, false);
            if (!row.isLocal() && row.localDuplicate) {
                String tag = "✓ 本地已有";
                label(c, tag, listWidth - 200 * scale - textWidth(tag, 11),
                        y + 56 * scale, 11, Color.rgb(120, 200, 150), false);
            }

            // 右侧：在线行显示大小/进度，本地行显示时长
            String rightText;
            int rightColor;
            if (row.isLocal()) {
                rightText = Track.time(row.local.duration);
                rightColor = MUTED;
            } else {
                long[] progress = downloadProgress.get(row.online.token);
                if (progress != null) {
                    rightText = progress[1] > 0 ? (progress[0] * 100 / progress[1]) + "%"
                            : Downloader.humanSize(progress[0]);
                    rightColor = ACCENT;
                } else if (downloadedTokens.contains(row.online.token)) {
                    rightText = "已下载";
                    rightColor = ACCENT;
                } else {
                    rightText = row.online.fileSize.isEmpty() ? "下载" : row.online.fileSize;
                    rightColor = MUTED;
                }
            }
            float rw = textWidth(rightText, 12);
            label(c, rightText, listWidth - 76 * scale - rw, y + 46 * scale, 12, rightColor, false);

            // 心形：本地行和在线行都有，点它切换喜欢
            boolean liked = favorites.isLiked(row.key());
            label(c, liked ? "♥" : "♡", listWidth - 48 * scale, y + 48 * scale, 19,
                    liked ? ACCENT : Color.rgb(84, 96, 110), false);

            paint.setColor(LINE);
            c.drawRect(26 * scale, y + rowHeight - 1, listWidth - 20 * scale, y + rowHeight, paint);
        }
        if (maxScroll > 0) {
            float thumbH = Math.max(40 * scale, viewport * viewport / (rows.size() * rowHeight));
            float thumbY = listTop + (viewport - thumbH) * scroll / maxScroll;
            paint.setColor(Color.rgb(68, 80, 96));
            rect.set(listWidth - 5 * scale, thumbY, listWidth - 2 * scale, thumbY + thumbH);
            round(c, rect, 2 * scale, paint.getColor());
        }
        c.restore();
    }

    /** 通用列表渲染：从 startY 开始画 rows，viewport 为可视高度。 */
    private void drawRows(Canvas c, float startY, float viewport, float h) {
        maxScroll = Math.max(0, rows.size() * rowHeight - viewport);
        scroll = clamp(scroll, 0, maxScroll);
        int first = Math.max(0, (int) (scroll / rowHeight));
        int last = Math.min(rows.size() - 1, (int) ((scroll + viewport) / rowHeight) + 1);
        Track now = actions.player() == null ? null : actions.player().current();

        if (rows.isEmpty()) {
            centered(c, "没有结果", listWidth / 2, startY + viewport / 2, 18, MUTED, false);
            return;
        }

        for (int i = first; i <= last; i++) {
            Row row = rows.get(i);
            float y = startY + i * rowHeight - scroll;
            if (row.isLocal()) {
                drawLocalRowInline(c, row, y, i, now);
            } else {
                drawOnlineRowInline(c, row, y, i);
            }
        }
    }

    private void drawLocalRowInline(Canvas c, Row row, float y, int i, Track now) {
        Track track = row.local;
        boolean playing = now != null && now.id == track.id;
        if (i == selected || playing) {
            paint.setColor(i == selected ? Color.rgb(36, 49, 60) : Color.rgb(26, 48, 44));
            c.drawRect(10 * scale, y + 3, listWidth - 10 * scale, y + rowHeight - 3, paint);
        }
        float art = 54 * scale;
        rect.set(26 * scale, y + (rowHeight - art) / 2, 26 * scale + art, y + (rowHeight + art) / 2);
        drawCover(c, track, rect, false);
        float tx2 = 94 * scale;
        float tw = listWidth - tx2 - 108 * scale;
        boolean liked = favorites.isLiked(Library.keyOf(track));
        ellipsized(c, track.displayTitle(), tx2, y + 32 * scale, tw, 17,
                playing ? ACCENT : TEXT, true);
        ellipsized(c, track.artist + "  ·  " + track.album, tx2, y + 56 * scale, tw, 12, MUTED, false);
        label(c, Track.time(track.duration), listWidth - 82 * scale, y + 46 * scale, 12, MUTED, false);
        label(c, liked ? "♥" : "♡", listWidth - 48 * scale, y + 48 * scale, 19,
                liked ? ACCENT : Color.rgb(84, 96, 110), false);
        paint.setColor(LINE);
        c.drawRect(26 * scale, y + rowHeight - 1, listWidth - 20 * scale, y + rowHeight, paint);
    }

    private void drawOnlineRowInline(Canvas c, Row row, float y, int i) {
        OnlineTrack item = row.online;
        if (i == selected) {
            paint.setColor(Color.rgb(36, 49, 60));
            c.drawRect(10 * scale, y + 3, listWidth - 10 * scale, y + rowHeight - 3, paint);
        }
        float art = 54 * scale;
        rect.set(26 * scale, y + (rowHeight - art) / 2, 26 * scale + art, y + (rowHeight + art) / 2);
        round(c, rect, 10 * scale, CARD);
        centered(c, "♪", rect.centerX(), rect.centerY() + 9 * scale, 22, MUTED, false);

        float tx2 = 94 * scale;
        float tw = listWidth - tx2 - 172 * scale;
        ellipsized(c, item.songName, tx2, y + 32 * scale, tw, 17, TEXT, true);
        ellipsized(c, item.singers + "  ·  " + item.album, tx2, y + 56 * scale, tw, 12, MUTED, false);

        long[] progress = downloadProgress.get(item.token);
        String rightText;
        int rightColor;
        if (progress != null) {
            rightText = progress[1] > 0 ? (progress[0] * 100 / progress[1]) + "%"
                    : Downloader.humanSize(progress[0]);
            rightColor = ACCENT;
        } else if (downloadedTokens.contains(item.token)) {
            rightText = "已下载";
            rightColor = ACCENT;
        } else {
            rightText = item.fileSize.isEmpty() ? "下载" : item.fileSize;
            rightColor = MUTED;
        }
        float rw = textWidth(rightText, 12);
        label(c, rightText, listWidth - 76 * scale - rw, y + 46 * scale, 12, rightColor, false);

        boolean liked = favorites.isLiked(row.key());
        label(c, liked ? "♥" : "♡", listWidth - 48 * scale, y + 48 * scale, 19,
                liked ? ACCENT : Color.rgb(84, 96, 110), false);

        paint.setColor(LINE);
        c.drawRect(26 * scale, y + rowHeight - 1, listWidth - 20 * scale, y + rowHeight, paint);
    }

    /** 歌单列表：未进具体歌单时显示歌单名，进去后显示歌单内曲目。 */
    private void drawPlaylistRows(Canvas c, float h) {
        java.util.List<String> names = favorites.playlistNames();
        if (openedPlaylist.length() == 0) {
            if (names.isEmpty()) {
                centered(c, "还没有歌单", listWidth / 2, h / 2 - 12 * scale, 20, TEXT, true);
                centered(c, "点右上角 ＋ 新建，或长按歌曲加入",
                        listWidth / 2, h / 2 + 22 * scale, 13, MUTED, false);
                return;
            }
            for (int i = 0; i < names.size(); i++) {
                float y = listTop + i * rowHeight - scroll;
                if (y > h || y + rowHeight < listTop) continue;
                String name = names.get(i);
                if (i == selected) {
                    paint.setColor(Color.rgb(36, 49, 60));
                    c.drawRect(10 * scale, y + 3, listWidth - 10 * scale, y + rowHeight - 3, paint);
                }
                // 圆形歌单图标
                float art = 54 * scale;
                rect.set(26 * scale, y + (rowHeight - art) / 2, 26 * scale + art, y + (rowHeight + art) / 2);
                round(c, rect, 10 * scale, CARD);
                centered(c, "♪", rect.centerX(), rect.centerY() + 9 * scale, 22, ACCENT, false);
                ellipsized(c, name, 94 * scale, y + 36 * scale,
                        listWidth - 94 * scale - 40 * scale, 18, TEXT, true);
                String count = favorites.playlistCount(name) + " 首";
                label(c, count, 94 * scale, y + 58 * scale, 12, MUTED, false);
                paint.setColor(LINE);
                c.drawRect(26 * scale, y + rowHeight - 1, listWidth - 20 * scale, y + rowHeight, paint);
            }
            return;
        }
        // 歌单内曲目——复用本地列表渲染太绕，这里直接画
        java.util.List<Track> inside = new ArrayList<>();
        for (Track t : all) {
            if (favorites.inPlaylist(openedPlaylist, Library.keyOf(t))) inside.add(t);
        }
        if (inside.isEmpty()) {
            centered(c, "这个歌单还是空的", listWidth / 2, h / 2 - 12 * scale, 20, TEXT, true);
            centered(c, "长按本地列表里的歌可加入", listWidth / 2, h / 2 + 22 * scale, 13, MUTED, false);
            return;
        }
        Track now = actions.player() == null ? null : actions.player().current();
        for (int i = 0; i < inside.size(); i++) {
            Track track = inside.get(i);
            float y = listTop + i * rowHeight - scroll;
            if (y > h || y + rowHeight < listTop) continue;
            if (now != null && now.id == track.id) {
                paint.setColor(Color.rgb(26, 48, 44));
                c.drawRect(10 * scale, y + 3, listWidth - 10 * scale, y + rowHeight - 3, paint);
            }
            float art = 54 * scale;
            rect.set(26 * scale, y + (rowHeight - art) / 2, 26 * scale + art, y + (rowHeight + art) / 2);
            drawCover(c, track, rect, false);
            ellipsized(c, track.displayTitle(), 94 * scale, y + 32 * scale,
                    listWidth - 94 * scale - 108 * scale, 17,
                    now != null && now.id == track.id ? ACCENT : TEXT, true);
            ellipsized(c, track.artist + "  ·  " + track.album, 94 * scale, y + 56 * scale,
                    listWidth - 94 * scale - 108 * scale, 12, MUTED, false);
            label(c, Track.time(track.duration), listWidth - 82 * scale, y + 46 * scale, 12, MUTED, false);
            boolean liked = favorites.isLiked(Library.keyOf(track));
            label(c, liked ? "♥" : "♡", listWidth - 52 * scale, y + 48 * scale, 17,
                    liked ? ACCENT : Color.rgb(84, 96, 110), false);
            paint.setColor(LINE);
            c.drawRect(26 * scale, y + rowHeight - 1, listWidth - 20 * scale, y + rowHeight, paint);
        }
    }

    /** 在线结果列表：每行右侧带「试听」和「下载」两个可点区域。 */

    private void drawNowPlaying(Canvas c, float w, float h) {
        float left = listWidth;
        PlayerService service = actions.player();
        Track track = service == null ? null : service.current();
        label(c, "正在播放", left + 46 * scale, 48 * scale, 14, MUTED, false);
        label(c, "LYNK / 音乐", w - 128 * scale, 48 * scale, 12, MUTED, true);
        // 设置齿轮：与「LYNK / 音乐」同一基线，紧贴右侧
        rect.set(w - 58 * scale, 24 * scale, w - 14 * scale, 72 * scale);
        centered(c, "⚙", rect.centerX(), 48 * scale, 19, MUTED, false);

        // 封面尺寸：让标题、进度条、按钮行都能排进剩余空间
        float artSize = Math.min(w - left - 150 * scale, h * 0.42f);
        artSize = Math.max(170 * scale, artSize);
        float artX = left + (w - left - artSize) / 2;
        float artY = 76 * scale;
        rect.set(artX, artY, artX + artSize, artY + artSize);
        // CD 唱片：封面作为盘面，中间挖空露出「标签」
        boolean playingNow = service != null && service.isPlaying();
        drawDisc(c, rect, track, playingNow);

        // 标题 / 副标题
        float titleY = artY + artSize + 44 * scale;
        String title = track == null ? "选择一首音乐开始播放" : track.displayTitle();
        String artist = track == null ? "本地曲库 · 离线播放" : track.artist + "  ·  " + track.album;
        ellipsizedCentered(c, title, left + 34 * scale, w - 34 * scale, titleY, 26, TEXT, true);
        ellipsizedCentered(c, artist, left + 44 * scale, w - 44 * scale, titleY + 32 * scale, 14, MUTED, false);

        // ---------- 进度条：加粗到 10dp，并放大拖动圆点 ----------
        int duration = service == null ? 0 : service.duration();
        int position = service == null ? 0 : service.position();
        if (seeking) position = seekPreview;
        float progressY = h - 190 * scale;
        float progressLeft = left + 68 * scale, progressRight = w - 68 * scale;
        float trackH = 10 * scale;

        // 轨道
        paint.setColor(Color.rgb(52, 62, 76));
        rect.set(progressLeft, progressY - trackH / 2, progressRight, progressY + trackH / 2);
        round(c, rect, trackH / 2, Color.rgb(52, 62, 76));
        // 已播放
        float fraction = duration <= 0 ? 0 : clamp((float) position / duration, 0, 1);
        if (fraction > 0) {
            paint.setColor(ACCENT);
            rect.set(progressLeft, progressY - trackH / 2,
                    progressLeft + (progressRight - progressLeft) * fraction, progressY + trackH / 2);
            round(c, rect, trackH / 2, ACCENT);
        }
        // 拖动手柄
        float knobX = progressLeft + (progressRight - progressLeft) * fraction;
        paint.setColor(ACCENT);
        c.drawCircle(knobX, progressY, 12 * scale, paint);
        paint.setColor(BG);
        c.drawCircle(knobX, progressY, 5 * scale, paint);

        label(c, Track.time(position), progressLeft, progressY + 34 * scale, 13, MUTED, false);
        String total = Track.time(duration);
        label(c, total, progressRight - textWidth(total, 13), progressY + 34 * scale, 13, MUTED, false);

        // ---------- 按钮行 ----------
        float cy = h - 90 * scale;
        float center = left + (w - left) / 2;

        // 主播放键：80dp 圆，视觉中心
        float mainR = 46 * scale;
        paint.setColor(service != null && service.isPlaying() ? ACCENT : Color.rgb(38, 48, 60));
        c.drawCircle(center, cy, mainR, paint);
        if (service != null && service.isPlaying()) {
            // 暂停：两根竖条
            paint.setColor(BG);
            c.drawRect(center - 11 * scale, cy - 21 * scale, center - 3 * scale, cy + 21 * scale, paint);
            c.drawRect(center + 3 * scale, cy - 21 * scale, center + 11 * scale, cy + 21 * scale, paint);
        } else {
            // 播放：三角形
            paint.setColor(TEXT);
            Path tri = new Path();
            tri.moveTo(center - 10 * scale, cy - 20 * scale);
            tri.lineTo(center + 20 * scale, cy);
            tri.lineTo(center - 10 * scale, cy + 20 * scale);
            tri.close();
            c.drawPath(tri, paint);
        }

        // 上一首 / 下一首：距主键 130dp
        icon(c, "prev", center - 130 * scale, cy, 26 * scale, TEXT);
        icon(c, "next", center + 130 * scale, cy, 26 * scale, TEXT);

        // 播放列表：与「模式」按钮对称放在最左
        float listX = left + 96 * scale;
        paint.setColor(Color.rgb(30, 38, 48));
        c.drawCircle(listX, cy, 34 * scale, paint);
        drawQueueIcon(c, listX, cy, 16 * scale, Color.rgb(132, 146, 162));

        // 播放模式：单个按钮，点一下切到下一个模式
        float modeX = w - 96 * scale;
        int mode = service == null ? 0 : service.playMode();
        boolean modeActive = mode != 0;

        // 四种模式共用同一底色，仅图标与角标不同，避免"有的亮有的灰"观感不一致
        paint.setColor(Color.rgb(30, 38, 48));
        c.drawCircle(modeX, cy, 34 * scale, paint);

        int modeColor = Color.rgb(176, 188, 202);
        if (mode == 3) {
            icon(c, "shuffle", modeX, cy, 16 * scale, modeColor);
        } else if (mode == 1 || mode == 2) {
            icon(c, "repeat", modeX, cy, 16 * scale, modeColor);
            if (mode == 2) centered(c, "1", modeX, cy + 6 * scale, 12, modeColor, true);
        } else {
            // 顺序播放：用「三横线 + 箭头」表示列表顺序，避免与「下一首」的 ▶| 混淆
            drawSequentialIcon(c, modeX, cy, 16 * scale, modeColor);
        }

        if (service != null && !service.error().isEmpty()) {
            centered(c, service.error(), left + (w - left) / 2, h - 8 * scale, 12,
                    Color.rgb(255, 145, 135), false);
        }
    }

    /** 唱片角度：播放时按时间推进，暂停时停住。 */
    private float discAngle;
    /** 上一帧时间戳，用于按真实时间推进角度。 */
    private long lastDiscTick;

    /**
     * 画一张 CD：圆形盘面 + 封面 + 中心孔。
     * 播放时盘面持续旋转，暂停则静止。
     */
    private void drawDisc(Canvas c, RectF bounds, Track track, boolean playing) {
        float cx = bounds.centerX(), cy = bounds.centerY();
        float r = bounds.width() / 2;

        // 播放时按时间推进角度：每秒 12°，约 30 秒一圈，肉眼能看出在转
        if (playing) {
            long now = System.currentTimeMillis();
            if (lastDiscTick > 0) {
                long dt = Math.min(120, now - lastDiscTick);
                discAngle = (discAngle + dt * 0.012f) % 360f;
            }
            lastDiscTick = now;
            postInvalidateOnAnimation();
        } else {
            lastDiscTick = 0;
        }

        // 盘体
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(14, 18, 25));
        c.drawCircle(cx, cy, r, paint);

        Bitmap bmp = coverForDisc(track);

        c.save();
        Path clip = new Path();
        clip.addCircle(cx, cy, r * 0.94f, Path.Direction.CW);
        c.clipPath(clip);

        if (bmp != null && !bmp.isRecycled()) {
            // 有封面：封面本身参与旋转
            c.save();
            c.rotate(discAngle, cx, cy);
            Rect src = new Rect(0, 0, bmp.getWidth(), bmp.getHeight());
            RectF dst = new RectF(cx - r, cy - r, cx + r, cy + r);
            paint.setAlpha(215);
            c.drawBitmap(bmp, src, dst, paint);
            paint.setAlpha(255);
            c.restore();
        } else {
            paint.setColor(Color.rgb(26, 33, 43));
            c.drawCircle(cx, cy, r * 0.94f, paint);
        }

        // 唱片纹路：跟着一起转，这样即使是纯色封面也能看出转动
        c.save();
        c.rotate(discAngle, cx, cy);
        paint.setStyle(Paint.Style.STROKE);
        for (float rr = r * 0.40f; rr < r * 0.92f; rr += r * 0.055f) {
            // 明暗交替的细纹，比单色更容易看出旋转
            boolean bright = ((int) (rr / (r * 0.055f)) % 2) == 0;
            paint.setColor(bright ? Color.argb(26, 255, 255, 255) : Color.argb(30, 0, 0, 0));
            paint.setStrokeWidth(2.2f * scale);
            c.drawCircle(cx, cy, rr, paint);
        }
        // 一条反光弧：旋转时最明显的视觉线索
        paint.setStrokeWidth(9 * scale);
        paint.setColor(Color.argb(46, 255, 255, 255));
        RectF arcRect = new RectF(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f);
        c.drawArc(arcRect, -38, 62, false, paint);
        paint.setStrokeWidth(5 * scale);
        paint.setColor(Color.argb(30, 255, 255, 255));
        RectF arcRect2 = new RectF(cx - r * 0.60f, cy - r * 0.60f, cx + r * 0.60f, cy + r * 0.60f);
        c.drawArc(arcRect2, 152, 44, false, paint);
        paint.setStyle(Paint.Style.FILL);
        c.restore();

        c.restore();

        // 外圈描边
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * scale);
        paint.setColor(Color.rgb(38, 48, 60));
        c.drawCircle(cx, cy, r * 0.94f, paint);
        paint.setStyle(Paint.Style.FILL);

        // 中心孔（唱片标签）
        paint.setColor(Color.rgb(10, 14, 20));
        c.drawCircle(cx, cy, r * 0.30f, paint);
        paint.setColor(Color.rgb(24, 31, 40));
        c.drawCircle(cx, cy, r * 0.26f, paint);
        // 中心小孔
        paint.setColor(Color.rgb(8, 11, 16));
        c.drawCircle(cx, cy, r * 0.055f, paint);

        // 播放时中心一圈呼吸光，静止时不亮
        if (playing) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f * scale);
            paint.setColor(Color.argb(90, 106, 220, 176));
            c.drawCircle(cx, cy, r * 0.30f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** 取当前曲目的封面位图，按需异步加载。 */
    private Bitmap coverForDisc(Track track) {
        if (track == null) return null;
        if (bigCoverId != track.id) {
            releaseCover();
            bigCoverId = track.id;
            int size = Math.max(128, (int) (200 * scale));
            covers.load(track, size, bitmap -> {
                if (bigCoverId == track.id) { bigCover = bitmap; invalidate(); }
            });
        }
        return bigCover;
    }

    private void drawCover(Canvas c, Track track, RectF bounds, boolean large) {
        Bitmap bitmap;
        if (large) {
            bitmap = bigCover;
        } else {
            bitmap = covers.cached(track.id);
            if (bitmap == null && coverRequested.add(track.id)) {
                covers.load(track, Math.max(54, (int) bounds.width()), b -> {
                    if (b == null) coverRequested.remove(track.id);
                    invalidate();
                });
            }
        }
        round(c, bounds, 10 * scale, CARD);
        if (bitmap != null && !bitmap.isRecycled()) {
            c.save();
            Path clip = new Path();
            clip.addRoundRect(bounds, 10 * scale, 10 * scale, Path.Direction.CW);
            c.clipPath(clip);
            Rect source = new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
            c.drawBitmap(bitmap, source, bounds, paint);
            c.restore();
        } else {
            centered(c, "♪", bounds.centerX(), bounds.centerY() + 9 * scale, large ? 48 : 22, MUTED, false);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // 实测：MotionEvent.getY() 在这台车机上已经是「扣除状态栏后的相对坐标」
        // （raw=1198 对应画布 y=1198，无需再减 safeTop）。
        // onDraw 里的 canvas.translate(0, top) 只影响绘制，不影响事件坐标，
        // 两者坐标系本来就一致，绝不能再减一次。
        float x = event.getX();
        float y = event.getY();
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downX = x; downY = y; lastY = y;
                pressX = x; pressY = y;
                consumedByLongPress = false;
                dragging = false; flingVelocity = 0;
                // 左栏长按：标题区看项目说明，列表项加入歌单。
                if (x < listWidth) {
                    postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout());
                }
                if (x > listWidth && inProgress(y)) {
                    seeking = true;
                    updateSeek(x);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (seeking) { updateSeek(x); return true; }
                if (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop) {
                    removeCallbacks(longPress);
                }
                if (x < listWidth && y > listTop) {
                    float dy = y - lastY;
                    if (Math.abs(y - downY) > touchSlop) dragging = true;
                    if (dragging) {
                        scroll = clamp(scroll - dy, 0, maxScroll);
                        invalidate();
                    }
                    lastY = y;
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (seeking) {
                    seeking = false;
                    if (actions.player() != null) actions.player().seek(seekPreview);
                    invalidate();
                } else if (!dragging && !consumedByLongPress) click(x, y);
                else {
                    velocity.computeCurrentVelocity(1000, 6000);
                    flingVelocity = -velocity.getYVelocity();
                    lastFrame = SystemClock.uptimeMillis();
                    postInvalidateOnAnimation();
                }
                velocity.recycle(); velocity = null;
                return true;
            case MotionEvent.ACTION_CANCEL:
                seeking = false;
                velocity.recycle(); velocity = null;
                return true;
            default: return true;
        }
    }

    private boolean inProgress(float y) {
        float h = getHeight();
        // 进度条在 h-168，加粗到 10dp；热区上下各留 30dp 便于车机点击
        return y >= h - 222 * scale && y <= h - 158 * scale;
    }

    private void updateSeek(float x) {
        PlayerService service = actions.player();
        if (service == null || service.duration() <= 0) return;
        float left = listWidth + 46 * scale, right = getWidth() - 46 * scale;
        seekPreview = (int) (service.duration() * clamp((x - left) / (right - left), 0, 1));
        invalidate();
    }

    /** 播放列表抽屉的滑入进度：0=完全收起，1=完全展开。 */
    private float queueAnim;
    /** 正在播放关闭动画。 */
    private boolean queueClosing;

    private void toggleQueueSheet() {
        if (sheet == 3 && queueClosing) return;
        if (sheet == 3) {
            // 退出：动画播完才真正隐藏
            queueClosing = true;
            animateQueue(1f, 0f, () -> {
                sheet = 0;
                queueClosing = false;
                invalidate();
            });
        } else {
            sheet = 3;
            queueClosing = false;
            queueAnim = 0f;
            animateQueue(0f, 1f, null);
        }
    }

    /** 用 ValueAnimator 平滑推进 queueAnim。 */
    private void animateQueue(float from, float to, Runnable onEnd) {
        android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(from, to);
        anim.setDuration(240);
        anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            queueAnim = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                queueAnim = to;
                if (onEnd != null) onEnd.run();
                invalidate();
            }
        });
        anim.start();
    }

    /** 播放列表竖向抽屉的点击。 */
    private boolean clickQueueBar(float x, float y) {
        float h = getHeight(), w = getWidth();
        float panelW = Math.min(w * 0.34f, 620 * scale);
        float progress = Math.max(0f, Math.min(1f, queueAnim));
        float left = w - panelW + (1f - progress) * panelW;
        float top = 16 * scale;
        float bottom = h - 16 * scale;

        // 点面板左侧区域 = 关闭（带动画）
        if (x < left) { toggleQueueSheet(); return true; }

        // 关闭按钮（带动画）
        if (x >= w - 68 * scale && x <= w - 32 * scale
                && y >= top + 20 * scale && y <= top + 56 * scale) {
            toggleQueueSheet();
            return true;
        }

        // 列表项
        float rowH = 62 * scale;
        float listTopY = top + 98 * scale;
        float listBottom = bottom - 20 * scale;
        if (y >= listTopY && y <= listBottom) {
            int idx = (int) ((queueScroll + y - listTopY) / rowH);
            PlayerService service = actions.player();
            if (service != null) {
                java.util.List<Track> q = service.queue();
                if (idx >= 0 && idx < q.size()) {
                    long id = System.nanoTime();
                    service.setQueue(q, id);
                    service.play(idx, id);
                    invalidate();
                }
            }
        }
        return true;
    }

    /** 弹层点击分发。弹层绘制用的 h 是安全区高度，这里必须一致。 */
    private void clickSheet(float x, float y) {
        float w = getWidth(), h = getHeight();
        if (sheet == 2) {
            // 卸载确认
            float pad = 140 * scale;
            float top = h * 0.3f, bottom = h * 0.74f;
            float btnH = 72 * scale;
            float btnY = bottom - btnH - 34 * scale;
            float bw = 240 * scale;
            if (y >= btnY && y <= btnY + btnH) {
                if (x >= pad + 44 * scale && x <= pad + 44 * scale + bw) {
                    sheet = 0; invalidate(); return;            // 取消
                }
                if (x >= w - pad - 44 * scale - bw && x <= w - pad - 44 * scale) {
                    sheet = 0; actions.uninstall(); return;      // 确认卸载
                }
            }
            sheet = 0; invalidate();
            return;
        }
        if (sheet == 4) {
            // 删除确认
            float pad = 180 * scale;
            float top = h * 0.30f, bottom = h * 0.72f;
            float btnH = 70 * scale;
            float btnY = bottom - btnH - 34 * scale;
            float bw = 210 * scale;
            if (y >= btnY && y <= btnY + btnH) {
                if (x >= pad + 50 * scale && x <= pad + 50 * scale + bw) {
                    sheet = 0; sheetDeleteTrack = null; invalidate(); return;
                }
                if (x >= w - pad - 50 * scale - bw && x <= w - pad - 50 * scale) {
                    Track t = sheetDeleteTrack;
                    sheet = 0;
                    sheetDeleteTrack = null;
                    if (t != null) actions.deleteLocal(t);
                    invalidate();
                    return;
                }
            }
            sheet = 0; sheetDeleteTrack = null; invalidate();
            return;
        }
        // 歌单选择
        float pad = 60 * scale;
        float top = h * 0.22f, bottom = h - h * 0.12f;
        float rowH = 64 * scale;
        float y0 = top + 84 * scale;
        // 新建歌单
        if (y >= y0 && y <= y0 + rowH && x >= pad && x <= w - pad) {
            promptNewPlaylist();
            return;
        }
        float cur = y0 + rowH + 12 * scale;
        java.util.List<String> names = favorites.playlistNames();
        for (String name : names) {
            if (cur + rowH > bottom - 20 * scale) break;
            if (y >= cur && y <= cur + rowH && x >= pad && x <= w - pad) {
                String key = sheetTargetKey;
                String label = sheetTargetLabel;
                if (key.length() > 0) favorites.addToPlaylist(name, key, label);
                sheet = 0;
                invalidate();
                return;
            }
            cur += rowH + 10 * scale;
        }
        // 点空白关闭
        if (y < top + 84 * scale || y > bottom) { sheet = 0; invalidate(); }
    }

    /** 切换喜欢状态。 */
    private void toggleLike(Track track) {
        String key = Library.keyOf(track);
        favorites.toggleLike(key, track.displayTitle() + " - " + track.artist);
        filter();
        invalidate();
    }

    /** 打开加入歌单弹层。 */
    private void openPlaylistSheet(Track track) {
        sheetTargetKey = Library.keyOf(track);
        sheetTargetLabel = track.displayTitle() + " - " + track.artist;
        sheet = 1;
        invalidate();
    }

    /** 新建歌单（用系统输入框，车机拼音可用）。 */
    private void promptNewPlaylist() {
        final android.widget.EditText input = new android.widget.EditText(getContext());
        input.setSingleLine(true);
        input.setHint("歌单名称");
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setBackgroundColor(CARD);
        input.setPadding(28, 16, 28, 16);
        new android.app.AlertDialog.Builder(getContext())
                .setTitle("新建歌单")
                .setView(input)
                .setPositiveButton("创建", (d, w2) -> {
                    String name = input.getText().toString().trim();
                    if (name.length() > 0) {
                        favorites.createPlaylist(name);
                        if (sheetTargetKey.length() > 0) {
                            favorites.addToPlaylist(name, sheetTargetKey, sheetTargetLabel);
                        }
                    }
                    sheet = 0;
                    invalidate();
                })
                .setNegativeButton("取消", (d, w2) -> { sheet = 0; invalidate(); })
                .show();
    }

    /** 进入独立搜索页：清空旧结果，聚焦输入。 */
    private void enterSearchPage() {
        searchPage = true;
        recentOnly = false;
        likedOnly = false;
        playlistOpen = false;
        openedPlaylist = "";
        // 每次进入都是全新搜索：清空关键词与残留结果
        query = "";
        onlineResults.clear();
        onlineError = "";
        scroll = 0;
        selected = -1;
        filter();
        invalidate();
        // 进入即唤起键盘：用户点搜索框的意图就是输入
        openSearch();
    }

    /** 退出搜索页，回到本地音乐。 */
    private void exitSearchPage() {
        searchPage = false;
        // 彻底清空：结果、关键词、输入框文本，避免下次进来带上一次的内容
        onlineResults.clear();
        query = "";
        onlineError = "";
        onlineStatus = "";
        onlineBusy = false;
        query = "";
        if (actions.player() != null) actions.cancelOnline();
        filter();
        invalidate();
    }

    /** 最近播放页。 */
    private void showRecent() {
        searchPage = false;
        recentOnly = true;
        likedOnly = false;
        playlistOpen = false;
        openedPlaylist = "";
        scroll = 0;
        filter();
        invalidate();
    }

    public void showLocal() { setLocalView(); }

    public void showLiked() { setLikedView(); }

    public void showPlaylists() { openPlaylists(); }

    private void setLocalView() {
        searchPage = false;
        recentOnly = false;
        likedOnly = false;
        playlistOpen = false;
        openedPlaylist = "";
        filter();
        invalidate();
    }

    private void setLikedView() {
        searchPage = false;
        recentOnly = false;
        likedOnly = true;
        playlistOpen = false;
        openedPlaylist = "";
        filter();
        invalidate();
    }

    private void openPlaylists() {
        searchPage = false;
        recentOnly = false;
        likedOnly = false;
        playlistOpen = true;
        openedPlaylist = "";
        filter();
        invalidate();
    }

    /** 打开卸载确认弹层（对外供长按或按钮调用）。 */
    public void showUninstallSheet() {
        sheet = 2;
        invalidate();
    }

    private void click(float x, float y) {
        PlayerService service = actions.player();
        // 弹层优先吃点击
        if (sheet == 3) { clickQueueBar(x, y); return; }
        if (sheet != 0) { clickSheet(x, y); return; }
        if (x < listWidth) {
            // 歌单详情：点标题区返回歌单列表
            if (playlistOpen && openedPlaylist.length() > 0 && y < 66 * scale) {
                openedPlaylist = "";
                selected = -1;
                invalidate();
                return;
            }
            // 右上角按钮：歌单页新建，其他刷新
            if (y < 70 * scale && x > listWidth - 100 * scale) {
                if (playlistOpen) { promptNewPlaylist(); }
                else refresh();
                return;
            }
            // 搜索页左侧返回
            if (searchPage && y >= 28 * scale && y <= 96 * scale
                    && x >= 16 * scale && x <= 100 * scale) {
                closeSearchInput();
                exitSearchPage();
                return;
            }
            // 搜索页右侧搜索（放大镜）
            if (searchPage && y >= 28 * scale && y <= 96 * scale
                    && x >= listWidth - 100 * scale && x <= listWidth - 16 * scale) {
                doSearch();
                return;
            }
            // 搜索页：点输入框唤起键盘
            if (searchPage && y >= 28 * scale && y <= 96 * scale) {
                openSearch();
                return;
            }
            // 普通视图搜索入口：直接启动独立搜索页
            if (!searchPage && y >= 90 * scale && y <= 128 * scale) {
                actions.searchOnline("");
                return;
            }
            // 标签行：本地歌单 / 喜欢 / 我的歌单
            if (y >= 138 * scale && y <= 180 * scale) {
                float tx = 20 * scale;
                // 最近播放
                if (x >= tx && x <= tx + 120 * scale) { showRecent(); return; }
                tx += 120 * scale + 10 * scale;
                // 本地音乐
                if (x >= tx && x <= tx + 112 * scale) { setLocalView(); return; }
                tx += 112 * scale + 10 * scale;
                // 喜欢
                int likedN = favorites.likedCount();
                float lw = (likedN > 0 ? 132 : 96) * scale;
                if (x >= tx && x <= tx + lw) { setLikedView(); return; }
                tx += lw + 10 * scale;
                // 歌单
                int playlistN = favorites.playlistNames().size();
                float pw = (playlistN > 0 ? 110 : 88) * scale;
                if (x >= tx && x <= tx + pw) { openPlaylists(); return; }
            }
            // 歌单视图单独处理
            if (playlistOpen) {
                int pidx = (int) ((scroll + y - listTop) / rowHeight);
                if (y >= listTop && pidx >= 0) {
                    if (openedPlaylist.length() == 0) {
                        java.util.List<String> names = favorites.playlistNames();
                        if (pidx < names.size()) {
                            openedPlaylist = names.get(pidx);
                            selected = pidx;
                            invalidate();
                        }
                        return;
                    }
                    java.util.List<Track> inside = new ArrayList<>();
                    for (Track t : all) {
                        if (favorites.inPlaylist(openedPlaylist, Library.keyOf(t))) inside.add(t);
                    }
                    if (pidx < inside.size()) {
                        Track track = inside.get(pidx);
                        if (x > listWidth - 66 * scale) {
                            toggleLike(track);
                            invalidate();
                            return;
                        }
                        selected = pidx;
                        actions.select(new ArrayList<>(inside), pidx);
                        invalidate();
                    }
                }
                return;
            }
            // 合并列表：本地与在线共用一套点击逻辑
            // 搜索页的列表起点是 136*scale，与绘制保持一致
            float rowStart = searchPage ? 136 * scale : listTop;
            int index = (int) ((scroll + y - rowStart) / rowHeight);
            if (y < rowStart || index < 0 || index >= rows.size()) return;
            selected = index;
            Row row = rows.get(index);

            // 1) 最右侧心形 -> 切换喜欢（本地与在线都支持）
            if (x > listWidth - 66 * scale) {
                if (row.isLocal()) {
                    favorites.toggleLike(row.key(), row.local.displayTitle());
                } else {
                    String key = row.key();
                    boolean willLike = !favorites.isLiked(key);
                    if (willLike) {
                        // 收藏时把元数据与直链一起存，保证「喜欢」页能展示与播放
                        favorites.saveOnlineSnapshot(key, row.online.songName, row.online.singers,
                                row.online.album, row.online.directUrl, row.online.ext);
                    }
                    favorites.toggleLike(key, row.online.songName);
                }
                filter();
                invalidate();
                return;
            }
            android.util.Log.i("lynk-dl", "click x=" + x + " y=" + y
                    + " idx=" + index + " listWidth=" + listWidth + " scale=" + scale
                    + " listTop=" + listTop + " rowH=" + rowHeight
                    + " isLocal=" + row.isLocal()
                    + " zoneStart=" + (listWidth - 190 * scale));
            // 2) 在线行的下载区
            if (!row.isLocal() && x > listWidth - 190 * scale) {
                if (!downloadProgress.containsKey(row.online.token)) {
                    actions.downloadOnline(row.online);
                }
                invalidate();
                return;
            }
            // 记录到最近播放（置顶，去重，最多 50 条）
            rememberRecent(row.key());

            // 3) 其余：本地播放 / 在线试听
            if (row.isLocal()) {
                List<Track> localRows = new ArrayList<>();
                for (Row r : rows) {
                    if (r.isLocal()) localRows.add(r.local);
                }
                int localIndex = localRows.indexOf(row.local);
                actions.select(localRows, Math.max(0, localIndex));
            } else {
                actions.previewOnline(row.online);
            }
            invalidate();
            return;
        }
        // 设置齿轮（与「LYNK / 音乐」同行右侧）
        if (y >= 18 * scale && y <= 78 * scale
                && x >= getWidth() - 72 * scale && x <= getWidth() - 6 * scale) {
            actions.openSettings();
            return;
        }
        if (service == null) return;
        // 与 drawNowPlaying 的新布局严格对齐
        float cy = getHeight() - 74 * scale;
        float center = listWidth + (getWidth() - listWidth) / 2;
        float modeX = getWidth() - 96 * scale;

        // 播放列表
        float listX2 = listWidth + 96 * scale;
        if (Math.abs(y - cy) < 36 * scale
                && Math.hypot(x - listX2, y - cy) < 42 * scale) {
            toggleQueueSheet();
            return;
        }
        // 播放模式：单点切换 顺序->列表循环->单曲循环->随机
        if (Math.abs(y - cy) < 36 * scale
                && Math.hypot(x - modeX, y - cy) < 42 * scale) {
            service.cyclePlayMode();
            invalidate();
            return;
        }
        // 中间一排
        if (Math.abs(y - cy) < 50 * scale) {
            if (Math.hypot(x - center, y - cy) < 56 * scale) service.toggle();
            else if (Math.abs(x - (center - 130 * scale)) < 48 * scale) service.previous();
            else if (Math.abs(x - (center + 130 * scale)) < 48 * scale) service.next();
        }
    }

    @Override public void computeScroll() {
        if (Math.abs(flingVelocity) < 8 || dragging) { flingVelocity = 0; return; }
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(0.04f, (now - lastFrame) / 1000f);
        lastFrame = now;
        scroll = clamp(scroll + flingVelocity * dt, 0, maxScroll);
        flingVelocity *= Math.pow(0.055, dt);
        if (scroll == 0 || scroll == maxScroll) flingVelocity = 0;
        invalidate();
        postInvalidateOnAnimation();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 返回键逐层退出：弹层 -> 歌单内 -> 歌单列表 -> 默认
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (sheet != 0) { sheet = 0; invalidate(); return true; }
            if (playlistOpen && openedPlaylist.length() > 0) {
                openedPlaylist = ""; selected = -1; invalidate(); return true;
            }
            if (playlistOpen) {
                setLocalView(); return true;
            }
            return super.onKeyDown(keyCode, event);
        }
        if (rows.isEmpty()) return super.onKeyDown(keyCode, event);
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selected = clamp(selected + (keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1), 0, rows.size() - 1);
            float rowTop = listTop + selected * rowHeight - scroll;
            if (rowTop < listTop) scroll = selected * rowHeight;
            if (rowTop + rowHeight > getHeight()) scroll = (selected + 1) * rowHeight - (getHeight() - listTop);
            scroll = clamp(scroll, 0, maxScroll);
            invalidate();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (selected >= 0 && selected < rows.size()) {
                Row row = rows.get(selected);
                if (row.isLocal()) {
                    List<Track> localRows = new ArrayList<>();
                    for (Row r : rows) {
                        if (r.isLocal()) localRows.add(r.local);
                    }
                    actions.select(localRows, Math.max(0, localRows.indexOf(row.local)));
                } else {
                    actions.previewOnline(row.online);
                }
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /**
     * 唤起输入法。
     *
     * 之前无论是 PopupWindow、往 DecorView addView、还是 WindowManager 加 attached dialog，
     * 都会因为焦点/窗口类型问题导致：光标有、键盘不弹、随后闪退。
     *
     * 现在改为最干净的做法：让 PlayerView 自己成为输入目标。
     * 通过 override onCreateInputConnection 返回一个 InputConnection，
     * 输入法直接往这里提交字符，不需要任何额外 View 或窗口。
     */
    private void openSearch() {
        requestFocus();
        setFocusableInTouchMode(true);

        Context ctx = getContext();
        InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;

        keyboardVisible = true;
        invalidate();
        imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }
    /** 收起输入法。 */
    private void closeSearchInput() {
        Context ctx = getContext();
        InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            try { imm.hideSoftInputFromWindow(getWindowToken(), 0); } catch (Exception ignored) { }
        }
        keyboardVisible = false;
        invalidate();
    }

    /** 把本 View 变成可编辑目标。 */
    @Override public boolean onCheckIsTextEditor() {
        // 必须恒为 true，否则系统不会把它当输入目标，键盘会闪退
        return true;
    }

    /**
     * 输入连接。
     *
     * 关键点（之前输入不进去的原因）：
     *   中文输入法提交字符走 setComposingText → commitText / finishComposingText 两条路，
     *   只实现 commitText 会漏掉拼音输入。
     *   另外 onCheckIsTextEditor 必须返回 true，否则系统根本不把本 View 当输入目标。
     */
    @Override public InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo outAttrs) {
        if (!searchPage) return null;
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT;
        outAttrs.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN;

        return new android.view.inputmethod.BaseInputConnection(this, true) {
            @Override public boolean commitText(CharSequence text, int newCursorPosition) {
                if (text != null && text.length() > 0) appendText(text.toString());
                return true;
            }

            @Override public boolean setComposingText(CharSequence text, int newCursorPosition) {
                // 预编辑不落字，等 finishComposingText
                composing = text == null ? "" : text.toString();
                return true;
            }

            @Override public boolean finishComposingText() {
                if (composing != null && composing.length() > 0) {
                    appendText(composing);
                    composing = "";
                }
                return true;
            }

            @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                deleteChars(beforeLength);
                return true;
            }

            @Override public boolean sendKeyEvent(android.view.KeyEvent event) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    int code = event.getKeyCode();
                    if (code == android.view.KeyEvent.KEYCODE_DEL) { deleteChars(1); return true; }
                    if (code == android.view.KeyEvent.KEYCODE_ENTER) { doSearch(); return true; }
                }
                return super.sendKeyEvent(event);
            }
        };
    }

    /** 输入法预编辑中的文本。 */
    private String composing = "";

    @Override protected void onFocusChanged(boolean gainFocus, int direction,
                                             android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (gainFocus && searchPage) {
            Context ctx = getContext();
            InputMethodManager imm = (InputMethodManager)
                    ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
            keyboardVisible = true;
            invalidate();
        }
    }

    /** 追加输入文本。 */
    private void appendText(String text) {
        if (text == null || text.length() == 0) return;
        query = query + text;
        filter();
        invalidate();
    }

    /** 退格。 */
    private void deleteChars(int n) {
        if (n <= 0 || query.length() == 0) return;
        int cut = Math.min(n, query.length());
        query = query.substring(0, query.length() - cut);
        filter();
        invalidate();
    }

    /** 执行搜索。 */
    private void doSearch() {
        String kw = query.trim();
        if (kw.length() > 0) actions.searchOnline(kw);
    }


    private void label(Canvas c, String value, float x, float baseline, float sp, int color, boolean bold) {
        text.setTextSize(sp * scale);
        text.setColor(color);
        text.setTypeface(android.graphics.Typeface.create("sans-serif", bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        c.drawText(value, x, baseline, text);
    }

    private void centered(Canvas c, String value, float x, float baseline, float sp, int color, boolean bold) {
        label(c, value, x - textWidth(value, sp) / 2, baseline, sp, color, bold);
    }

    private float textWidth(String value, float sp) {
        text.setTextSize(sp * scale);
        return text.measureText(value);
    }

    private void ellipsized(Canvas c, String value, float x, float baseline, float maxWidth, int sp, int color, boolean bold) {
        text.setTextSize(sp * scale);
        text.setTypeface(android.graphics.Typeface.create("sans-serif", bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        CharSequence output = TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END);
        label(c, output.toString(), x, baseline, sp, color, bold);
    }

    private void ellipsizedCentered(Canvas c, String value, float left, float right, float baseline,
                                    int sp, int color, boolean bold) {
        text.setTextSize(sp * scale);
        CharSequence output = TextUtils.ellipsize(value, text, right - left, TextUtils.TruncateAt.END);
        centered(c, output.toString(), (left + right) / 2, baseline, sp, color, bold);
    }

    private void round(Canvas c, RectF bounds, float radius, int color) {
        paint.setColor(color); paint.setStyle(Paint.Style.FILL);
        c.drawRoundRect(bounds, radius, radius, paint);
    }

    private void button(Canvas c, float x, float y, float w, float h, String value, int color) {
        rect.set(x, y, x + w, y + h);
        round(c, rect, Math.min(w, h) / 2, CARD);
        centered(c, value, rect.centerX(), rect.centerY() + 8 * scale, 22, color, true);
    }

    /** 放大镜图标。 */
    private void drawSearchIcon(Canvas c, float x, float y, float size, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f * scale);
        c.drawCircle(x - size * 0.15f, y - size * 0.15f, size * 0.62f, paint);
        c.drawLine(x + size * 0.32f, y + size * 0.32f,
                x + size * 0.85f, y + size * 0.85f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** 播放列表图标：三条横线（列表）。 */
    private void drawQueueIcon(Canvas c, float x, float y, float size, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float w = size * 1.5f;
        for (int i = -1; i <= 1; i++) {
            float ly = y + i * size * 0.72f;
            c.drawRect(x - w / 2, ly - size * 0.1f, x + w / 2, ly + size * 0.1f, paint);
        }
    }

    /** 顺序播放图标：三条递减横线 + 向右箭头，与「下一首」明显区分。 */
    private void drawSequentialIcon(Canvas c, float x, float y, float size, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        float w = size * 0.62f;
        float gap = size * 0.36f;
        // 三条横线，长度递减，像列表
        c.drawRect(x - size * 0.9f, y - gap * 1.6f - size * 0.09f,
                x - size * 0.9f + w * 1.25f, y - gap * 1.6f + size * 0.09f, paint);
        c.drawRect(x - size * 0.9f, y - size * 0.09f,
                x - size * 0.9f + w, y + size * 0.09f, paint);
        c.drawRect(x - size * 0.9f, y + gap * 1.6f - size * 0.09f,
                x - size * 0.9f + w * 0.72f, y + gap * 1.6f + size * 0.09f, paint);
        // 向右箭头，指向"顺序往下"
        Path p = new Path();
        float ax = x + size * 0.35f, ay = y;
        p.moveTo(ax - size * 0.1f, ay - size * 0.62f);
        p.lineTo(ax + size * 0.85f, ay);
        p.lineTo(ax - size * 0.1f, ay + size * 0.62f);
        p.close();
        c.drawPath(p, paint);
    }

    private void icon(Canvas c, String kind, float x, float y, float size, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        Path p = new Path();
        // 约定：上一首 = |◀（竖条在左、三角顶点朝左），下一首 = ▶|（三角朝右、竖条在右）。
        if (kind.equals("prev") || kind.equals("next")) {
            boolean forward = kind.equals("next");
            float barX = forward ? x + size * 0.95f : x - size * 0.95f;
            // 竖条：贴着三角底边外侧
            c.drawRect(barX - 2 * scale, y - size * 0.66f, barX + 2 * scale, y + size * 0.66f, paint);
            // 三角形：顶点朝行进方向，底边贴着竖条
            float apex = forward ? x + size * 0.70f : x - size * 0.70f;
            float base = forward ? x - size * 0.72f : x + size * 0.72f;
            p.moveTo(apex, y);
            p.lineTo(base, y - size * 0.66f);
            p.lineTo(base, y + size * 0.66f);
            p.close();
            c.drawPath(p, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * scale);
            if (kind.equals("shuffle")) {
                c.drawLine(x - size, y - size / 2, x + size / 2, y + size / 2, paint);
                c.drawLine(x - size, y + size / 2, x + size / 2, y - size / 2, paint);
                c.drawLine(x + size / 2, y - size / 2, x + size, y - size / 2, paint);
                c.drawLine(x + size / 2, y + size / 2, x + size, y + size / 2, paint);
            } else {
                RectF arc = new RectF(x - size, y - size * 0.7f, x + size, y + size * 0.7f);
                c.drawArc(arc, 30, 285, false, paint);
                p.moveTo(x + size, y - size * 0.7f); p.lineTo(x + size * 0.3f, y - size * 0.75f);
                p.lineTo(x + size * 0.8f, y - size * 0.1f); p.close();
                paint.setStyle(Paint.Style.FILL); c.drawPath(p, paint);
            }
        }
    }

    private static float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }
    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
