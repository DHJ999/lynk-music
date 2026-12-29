package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LongSparseArray;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static com.duan.lynkmusic.UiTheme.*;

/**
 * 中控屏横屏主界面（纯 Canvas 自绘，零第三方依赖）。
 *
 * 基准画布 2560x1600，所有尺寸按 min(w/2560, h/1600) 等比缩放，不依赖 density；
 * 同时兼容 1920x1080（按比例缩小，左右栏用百分比宽度）。
 * 绘制热区与触摸命中共用同一套 Hit 池（onDraw 期间只复用、不新建对象）。
 */
public final class PlayerView extends View {
    interface Actions {
        PlayerService player();
        void refresh();
        void select(List<Track> tracks, int index);
        void playNext(Track track);
        void resetQueue();
        void searchOnline(String keyword);
        void downloadOnline(OnlineTrack track);
        void previewOnline(OnlineTrack track);
        void cancelOnline();
        void editServer();
        void clearTempCache();
        void uninstall();
        void openSettings();
        void deleteLocal(Track track);
    }

    // Hit 类型
    private static final int HIT_SEARCH_BOX = 1;
    private static final int HIT_REFRESH = 2;
    private static final int HIT_SETTINGS = 3;
    private static final int HIT_TAB = 4;
    private static final int HIT_ROW = 5;
    private static final int HIT_ROW_ADD = 6;
    private static final int HIT_ROW_LIKE = 7;
    private static final int HIT_EMPTY_RESCAN = 8;
    private static final int HIT_EMPTY_SEARCH = 9;
    private static final int HIT_PLAYLIST_ROOT = 10;
    private static final int HIT_PLAYLIST_ITEM = 11;
    private static final int HIT_HERO_MODE = 12;
    private static final int HIT_LIKE_CURRENT = 13;
    private static final int HIT_PLAY = 14;
    private static final int HIT_PREV = 15;
    private static final int HIT_NEXT = 16;
    private static final int HIT_MODE = 17;
    private static final int HIT_QUEUE = 18;
    private static final int HIT_ROW_PLAY_NEXT = 19;
    private static final int HIT_DOWNLOAD_CURRENT = 20;

    private static final int HIT_QUEUE_CLOSE = 30;
    private static final int HIT_QUEUE_ROW = 31;
    private static final int HIT_QUEUE_OUTSIDE = 32;
    private static final int HIT_PL_NEW = 40;
    private static final int HIT_PL_ITEM = 41;
    private static final int HIT_PL_DELETE = 42;
    private static final int HIT_BACKDROP = 43;
    private static final int HIT_MENU_ADD = 50;
    private static final int HIT_MENU_LIKE = 51;
    private static final int HIT_MENU_DOWNLOAD = 52;
    private static final int HIT_MENU_DELETE = 53;
    private static final int HIT_MENU_REMOVE_RECENT = 54;
    private static final int HIT_MENU_PLAY_NEXT = 55;
    private static final int HIT_DELETE_CANCEL = 60;
    private static final int HIT_DELETE_CONFIRM = 61;

    private static final String[] HERO_MODE_LABELS = {"封面 + 歌词", "封面模式", "歌词模式"};
    /** 与 PlayerService.MODE_* 一一对应，显示在播放顺序按钮下方。 */
    private static final String[] PLAY_MODE_LABELS = {"顺序播放", "列表循环", "单曲循环", "随机播放"};

    private static final class Hit {
        int layer;
        int type;
        int index;
        String text;
        float l, t, r, b;

        void set(int layer, int type, int index, String text, float l, float t, float r, float b) {
            this.layer = layer; this.type = type; this.index = index; this.text = text;
            this.l = l; this.t = t; this.r = r; this.b = b;
        }

        boolean contains(float x, float y) {
            return x >= l && x <= r && y >= t && y <= b;
        }
    }

    private static final class Row {
        Track local;
        OnlineTrack online;
        String key;
        String titleText;
        String subtitleText;
        String badgeText;
        String durationText;
        boolean liked;
    }

    private final MusicLibrary library;
    private final Library favorites;
    private final Actions actions;
    private final CoverStore covers;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LyricsFetcher lyricsFetcher = new LyricsFetcher();
    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif", Typeface.BOLD);
    // 数字类文本（时长/计数）改用无衬线体：等宽字体在中英混排时字距松散，
    // Roboto 自带等宽数字（tabular figures），时间跳动时也不会左右抖动。
    private final Typeface tfMono = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfMonoBold = Typeface.create("sans-serif", Typeface.BOLD);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint bgPaint = new Paint();
    private final Paint gradPaint = new Paint();
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coverShadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ambientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playBtnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path musicNotePath = UiIcons.buildMusicNotePath();
    private final Path clipPath = new Path();
    private final Path iconPath = new Path();
    private final Rect clipBounds = new Rect();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final LongSparseArray<Boolean> coverRequested = new LongSparseArray<>();
    private final LongSparseArray<Boolean> heroCoverRequested = new LongSparseArray<>();
    private Hit[] hitPool = new Hit[220];
    private int hitCount;

    private Settings settings;
    private List<Track> all = Collections.emptyList();
    private boolean loading = true;
    private String error = "";
    private String permissionError = "";
    private final List<Row> rows = new ArrayList<>();
    private final List<String> recentKeys = new ArrayList<>();
    private final List<String> playlistNamesCache = new ArrayList<>();
    private final List<String> playlistCountsCache = new ArrayList<>();

    private int viewMode = 0; // 0 本地 1 喜欢 2 歌单 3 最近
    private String openedPlaylist = "";
    private int sheet = 0; // 0 无 1 歌单选择 3 队列 4 删除确认 5 行操作菜单
    private Track sheetTargetLocal;
    private OnlineTrack sheetTargetOnline;
    private String sheetTargetKey = "";
    private String sheetTargetLabel = "";
    private String sheetTargetSub = "";
    private Track sheetDeleteTrack;

    private float s = 1f;
    private float leftW, rightX, rightW, pad, rowH, rowGap, rowCardH, listTop;
    private float tabsTop, tabsH;
    private float capsuleL, capsuleR, capsuleT, capsuleB;
    private float capsuleIconX, capsuleTextX, capsuleTextSize;
    private float rightPad, heroTop, heroH, coverL, coverT, coverR, coverB;
    private float lyricL, lyricT, lyricR, lyricB;
    private float vinylCx, vinylCy, vinylR;
    private float vinylAngle;
    private long vinylLastMs;
    private float coverDirtyL, coverDirtyT, coverDirtyR, coverDirtyB;
    private float seekL, seekT, seekR, seekB;
    /** 进度条中线 / 当前歌名基线：右栏自下而上锚定（控制区 → 进度条 → 歌曲信息 → 封面）。 */
    private float progressY, metaTitleY;
    /** 封面主色调：用于右栏环境光，随歌曲封面变化。 */
    private int tintColor = ACCENT;
    private boolean tintFromCover;
    private Bitmap tintSource;
    private float queueLeft, queuePanelW, queueRowH, queueListTop, queueListBottom;
    private Shader bgShader;
    private Shader ambientShader;
    private Shader progressShader;
    private Shader playBtnShader;
    private Shader placeholderShader;
    private Shader coverShadeShader;
    private Shader vinylShader;
    private final RectF vinylArcRect = new RectF();

    private float scroll;
    private float maxScroll;
    private float lastY;
    private float downX, downY;
    private boolean dragging;
    private boolean seeking;
    private int seekPreview;
    private VelocityTracker velocity;
    private float flingVelocity;
    private long lastFrame;
    private float pressX, pressY;
    private boolean consumedByLongPress;
    private int pressRow = -1;
    private final int touchSlop;

    private float queueScroll;
    private float queueMaxScroll;
    private boolean queueDragging;
    private float queueDownY;
    private float queueLastY;

    private int heroMode = 0;
    private String heroModeLabel = HERO_MODE_LABELS[0];
    /** 0=主界面正常，1=搜索页完全展开；中间值用于 Canvas 过渡动画。 */
    private float searchMorph;

    // 预计算文本缓存（避免 onDraw 分配字符串）
    private String headerTitle = "本地";
    private String headerCount = "0 首曲目";
    private final String[] tabTexts = {"最近播放", "本地", "喜欢", "歌单"};
    private String nowTitle = "选择一首音乐开始播放";
    private String nowArtist = "本地曲库 · 离线播放";
    private String nowFormat = "";
    private String nowSource = "";
    private String positionText = "0:00";
    private String durationText = "0:00";
    private String queueCountText = "0 首";
    /** 队列序号 1..N 预计算，避免队列抽屉 onDraw 里 Integer.toString 分配。 */
    private final List<String> queueIndexLabels = new ArrayList<>();
    private final CoverStore.Callback invalidateCover = bitmap -> invalidate();
    private boolean currentLiked;
    private Track syncedTrack;
    private int lastPosSec = -1;
    private int lastDur = -1;
    private int lastQueueSize = -1;

    private int lyricGeneration;
    private List<LyricsFetcher.Line> lyricLines;
    private int lyricIndex = -1;
    private boolean lyricLoading;
    private String lyricStatusText = "开始播放后显示歌词";
    private String lyricSourceText = "";

    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (dragging || sheet != 0) return;
            if (pressRow >= 0 && pressRow < rows.size()) {
                if ((viewMode == 2 && openedPlaylist.length() > 0) || viewMode == 3) {
                    consumedByLongPress = true;
                    openRowMenu(pressRow);
                    invalidate();
                    return;
                }
                consumedByLongPress = true;
                Row row = rows.get(pressRow);
                int action = settings == null ? 0 : settings.longPressAction();
                if (action == 1) {
                    toggleRowLike(row);
                    filter();
                    invalidate();
                } else if (action == 2 && row.online != null) {
                    actions.downloadOnline(row.online);
                    invalidate();
                } else {
                    openRowMenu(pressRow);
                    invalidate();
                }
            }
        }
    };

    private final Runnable coverTick = new Runnable() {
        @Override public void run() {
            coverTickPosted = false;
            if (sheet == 0 && searchMorph <= 0.001f && coverDirtyR > coverDirtyL && isPlayingNow()) {
                invalidate((int) Math.floor(coverDirtyL), (int) Math.floor(coverDirtyT),
                        (int) Math.ceil(coverDirtyR), (int) Math.ceil(coverDirtyB));
            }
        }
    };
    private boolean coverTickPosted;

    public PlayerView(Context context, MusicLibrary library, Library favorites, Actions actions) {
        super(context);
        this.library = library;
        this.favorites = favorites;
        this.actions = actions;
        this.covers = new CoverStore(context);
        for (int i = 0; i < hitPool.length; i++) hitPool[i] = new Hit();
        recentKeys.addAll(favorites.recent());
        this.touchSlop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 16);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(BG);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeLayout();
    }

    private void recomputeLayout() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        s = Math.min(w / 2560f, h / 1600f);
        if (s < 0.35f) s = 0.35f;
        leftW = w * 0.38f;
        rightX = leftW;
        rightW = w - leftW;
        pad = 28f * s;
        rowH = 116f * s;
        rowGap = 12f * s;
        rowCardH = rowH - rowGap;
        listTop = 206f * s;
        tabsTop = 114f * s;
        tabsH = 68f * s;
        rightPad = 40f * s;
        // 左上角标题右侧窄胶囊搜索框：高度与标题行一致，放大镜 + 占位文字。
        // 旧顶部中间胶囊已取消，右栏顶栏保持留空（仅保留右上歌词模式/设置按钮）。
        capsuleT = 15f * s;
        capsuleB = capsuleT + 64f * s;
        capsuleL = 236f * s;
        capsuleR = leftW - pad;
        if (capsuleR - capsuleL < 220f * s) capsuleL = Math.max(pad, capsuleR - 260f * s);
        capsuleTextSize = 23f * s;
        float capIconR = 13f * s;
        float capTextW = textWidth("搜索在线音乐", capsuleTextSize, tfRegular);
        float capGroupW = capIconR * 2f + 10f * s + capTextW;
        float capCenter = (capsuleL + capsuleR) / 2f;
        float capGroupL = capCenter - capGroupW / 2f;
        capsuleIconX = capGroupL + capIconR;
        capsuleTextX = capGroupL + capIconR * 2f + 10f * s;
        // 右栏自下而上排布：控制区固定在底部，进度条、歌曲信息紧贴其上，
        // 封面/歌词区吃掉剩余全部高度，避免信息区与进度条之间出现大块空白。
        heroTop = 100f * s;
        progressY = h - 262f * s;
        metaTitleY = progressY - 136f * s;
        heroH = Math.max(220f * s, metaTitleY - 96f * s - heroTop);
        seekL = rightX + rightPad;
        seekR = w - rightPad;
        seekT = progressY - 40f * s;
        seekB = progressY + 44f * s; // 不再侵入下方放大后的控制按钮热区
        computeHeroRects();
        queuePanelW = Math.min(rightW * 0.46f, 720f * s);
        queueLeft = w - queuePanelW;
        queueRowH = 76f * s;
        queueListTop = 12f * s + 118f * s;
        queueListBottom = h - 24f * s;
        progressShader = new LinearGradient(seekL + 6f * s, progressY, seekR - 6f * s, progressY,
                ACCENT, ACCENT_HI, Shader.TileMode.CLAMP);
        progressFillPaint.setShader(progressShader);
        float cy = h - 122f * s;
        float centerX = rightX + rightW / 2f;
        float mainR = 88f * s;
        playBtnShader = new LinearGradient(centerX - mainR, cy - mainR, centerX + mainR, cy + mainR,
                ACCENT_HI, ACCENT, Shader.TileMode.CLAMP);
        playBtnPaint.setShader(playBtnShader);
    }

    private void computeHeroRects() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float contentL = rightX + rightPad;
        float contentR = w - rightPad;
        float contentW = contentR - contentL;
        if (heroMode == 0) {
            // 封面 + 歌词：封面占约一半宽度，黑胶只露出一小截，歌词区从黑胶外沿之后开始，
            // 不再与黑胶纹路叠在一起。
            float size = Math.min(heroH, contentW * 0.48f);
            coverL = contentL;
            coverT = heroTop + (heroH - size) / 2f;
            coverR = coverL + size;
            coverB = coverT + size;
            vinylR = size * 0.42f;
            vinylCx = coverR - size * 0.20f;
            lyricL = vinylCx + vinylR + 36f * s;
            lyricT = heroTop;
            lyricR = contentR;
            lyricB = heroTop + heroH;
        } else if (heroMode == 1) {
            // 封面模式：封面略向左让位，右侧露出大块黑胶碟片（含外沿高光与旋转标记）。
            float size = Math.min(heroH, contentW / 1.46f);
            float groupW = size * 1.44f;
            coverL = contentL + Math.max(0f, (contentW - groupW) / 2f);
            coverT = heroTop + (heroH - size) / 2f;
            coverR = coverL + size;
            coverB = coverT + size;
            vinylR = size * 0.48f;
            vinylCx = coverR - size * 0.04f;
            lyricL = lyricR = lyricT = lyricB = 0;
        } else {
            coverL = coverR = coverT = coverB = 0;
            lyricL = contentL;
            lyricT = heroTop;
            lyricR = contentR;
            lyricB = heroTop + heroH;
        }
        if (coverR > coverL) {
            float size = coverR - coverL;
            vinylCy = coverT + size / 2f;
            vinylArcRect.set(vinylCx - vinylR * 0.88f, vinylCy - vinylR * 0.88f,
                    vinylCx + vinylR * 0.88f, vinylCy + vinylR * 0.88f);
            vinylShader = new RadialGradient(vinylCx - vinylR * 0.20f, vinylCy - vinylR * 0.24f,
                    vinylR * 1.30f,
                    new int[]{VINYL_TOP, VINYL_MID, VINYL_BOT},
                    new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP);
            float margin = 20f * s;
            coverDirtyL = Math.min(coverL, vinylCx - vinylR) - margin;
            coverDirtyT = Math.min(coverT, vinylCy - vinylR) - margin;
            coverDirtyR = Math.max(coverR, vinylCx + vinylR) + margin;
            coverDirtyB = Math.max(coverB, vinylCy + vinylR) + margin;
            placeholderShader = new LinearGradient(coverL, coverT, coverR, coverB,
                    new int[]{PH_TOP, PH_MID, PH_BOT}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
            placeholderPaint.setShader(placeholderShader);
            coverShadeShader = new LinearGradient(coverL, coverT + size * 0.55f, coverL, coverB,
                    new int[]{TRANSPARENT, COVER_SHADE}, null, Shader.TileMode.CLAMP);
            coverShadePaint.setShader(coverShadeShader);
        } else {
            coverDirtyL = coverDirtyT = coverDirtyR = coverDirtyB = 0;
        }
        rebuildAmbient();
    }

    /** 右栏背景渐变 + 环境光：光源跟随封面位置，颜色取自封面主色调（无封面时用品牌青绿）。 */
    private void rebuildAmbient() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        int glow = tintColor;
        bgShader = new LinearGradient(rightX, 0, w, h, blend(BG_TOP, glow, tintFromCover ? 0.10f : 0.04f),
                BG, Shader.TileMode.CLAMP);
        gradPaint.setShader(bgShader);
        float glowCx, glowCy;
        if (coverR > coverL) {
            glowCx = (coverL + coverR) / 2f;
            glowCy = (coverT + coverB) / 2f;
        } else {
            glowCx = rightX + rightW * 0.5f;
            glowCy = heroTop + heroH * 0.5f;
        }
        float glowR = Math.max(240f * s, rightW * 0.64f);
        ambientShader = new RadialGradient(glowCx, glowCy, glowR,
                new int[]{alpha(glow, tintFromCover ? 0x3C : 0x26), alpha(glow, tintFromCover ? 0x14 : 0x0E),
                        TRANSPARENT},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        ambientPaint.setShader(ambientShader);
    }

    /** 当前封面位图变化时重新取色（每首歌只算一次，不在逐帧路径上分配）。 */
    private void syncTint(Track track) {
        Bitmap bmp = track == null ? null : covers.cachedHero(track.id);
        if (bmp != null && bmp.isRecycled()) bmp = null;
        if (bmp == tintSource) return;
        tintSource = bmp;
        tintFromCover = bmp != null;
        tintColor = bmp == null ? ACCENT : dominantColor(bmp);
        rebuildAmbient();
    }

    /** 按饱和度加权求封面平均色，再把明度/饱和度拉到适合暗色背景发光的区间。 */
    private static int dominantColor(Bitmap bmp) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 16, 16, true);
            float[] hsv = new float[3];
            double r = 0, g = 0, b = 0, sum = 0;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int px = small.getPixel(x, y);
                    Color.colorToHSV(px, hsv);
                    double wgt = 0.04 + hsv[1] * hsv[2] * hsv[2];
                    r += Color.red(px) * wgt;
                    g += Color.green(px) * wgt;
                    b += Color.blue(px) * wgt;
                    sum += wgt;
                }
            }
            if (small != bmp) small.recycle();
            if (sum <= 0) return ACCENT;
            int avg = Color.rgb((int) (r / sum), (int) (g / sum), (int) (b / sum));
            Color.colorToHSV(avg, hsv);
            hsv[1] = clamp(hsv[1] * 1.25f, 0.30f, 0.80f);
            hsv[2] = clamp(hsv[2] * 1.25f, 0.62f, 0.92f);
            return Color.HSVToColor(hsv);
        } catch (Throwable e) {
            return ACCENT;
        }
    }

    private static int blend(int a, int b, float t) {
        float u = 1f - t;
        return Color.rgb(
                Math.round(Color.red(a) * u + Color.red(b) * t),
                Math.round(Color.green(a) * u + Color.green(b) * t),
                Math.round(Color.blue(a) * u + Color.blue(b) * t));
    }

    // ------------------------------------------------------------------
    // 外部回调
    // ------------------------------------------------------------------
    public void setSafeInsets(float top, float bottom) {
        // View 已由系统裁到安全区，这里只需保证布局已计算
        if (getWidth() > 0 && s <= 0) recomputeLayout();
    }

    public void updateLibrary(List<Track> tracks, boolean loading, String error) {
        all = tracks == null ? Collections.<Track>emptyList() : tracks;
        this.loading = loading;
        this.error = error == null ? "" : error;
        filter();
        invalidate();
    }

    public void applySettings(Settings settings) {
        this.settings = settings;
        invalidate();
    }

    public void permissionDenied() {
        permissionError = "请在系统设置里允许读取本地音乐后重试";
        invalidate();
    }

    public void refresh() {
        permissionError = "";
        actions.refresh();
        invalidate();
    }

    public void tick() {
        syncState();
        invalidate();
    }

    /** 搜索页展开进度：0 主界面正常，1 主界面元素完全散开。 */
    public void setSearchMorph(float p) {
        float next = clamp(p, 0f, 1f);
        if (Math.abs(next - searchMorph) < 0.0005f) return;
        searchMorph = next;
        invalidate();
    }

    /** 左上角窄搜索框在 PlayerView 本地坐标中的矩形，供 Canvas 过渡动画起点使用。 */
    public void getHeaderSearchRect(RectF out) {
        if (s <= 0) recomputeLayout();
        out.set(capsuleL, capsuleT, capsuleR, capsuleB);
    }

    public void destroy() {
        handler.removeCallbacksAndMessages(null);
        removeCallbacks(longPress);
        removeCallbacks(coverTick);
        lyricsFetcher.shutdown();
        coverRequested.clear();
        covers.destroy();
    }

    public void showLocal() {
        viewMode = 0;
        openedPlaylist = "";
        scroll = 0;
        filter();
        invalidate();
    }

    public void showLiked() {
        viewMode = 1;
        openedPlaylist = "";
        scroll = 0;
        filter();
        invalidate();
    }

    public void showPlaylists() {
        viewMode = 2;
        openedPlaylist = "";
        scroll = 0;
        filter();
        invalidate();
    }

    // ------------------------------------------------------------------
    // 数据筛选与文本缓存（非 onDraw 路径，可分配对象）
    // ------------------------------------------------------------------
    private void filter() {
        rows.clear();
        refreshPlaylistCache();
        if (viewMode == 2) {
            if (openedPlaylist.length() > 0) {
                for (String key : favorites.playlistKeys(openedPlaylist)) appendRowForKey(key);
            }
        } else if (viewMode == 3) {
            for (String key : recentKeys) appendRowForKey(key);
        } else {
            if (viewMode == 1) {
                for (String key : favorites.likedKeys()) {
                    if (!key.startsWith("O:")) continue;
                    String[] snap = favorites.onlineSnapshot(key);
                    if (snap != null) rows.add(buildOnlineRow(key, snap));
                }
            }
            for (Track track : all) {
                String key = Library.keyOf(track);
                if (viewMode == 1 && !favorites.isLiked(key)) continue;
                rows.add(buildRow(track, null, key));
            }
        }
        refreshTexts();
    }

    private void appendRowForKey(String key) {
        if (key == null || key.length() == 0) return;
        if (key.startsWith("L:")) {
            for (Track track : all) {
                if (Library.keyOf(track).equals(key)) {
                    rows.add(buildRow(track, null, key));
                    return;
                }
            }
        } else if (key.startsWith("O:")) {
            String[] snap = favorites.onlineSnapshot(key);
            if (snap != null) rows.add(buildOnlineRow(key, snap));
        }
    }

    /** 最近播放的完整曲目队列（本地 + 在线快照），供搜索播放时按最近播放顺序续播。 */
    public List<Track> recentTracks() {
        List<Track> out = new ArrayList<>();
        for (String key : recentKeys) {
            if (key.startsWith("L:")) {
                for (Track track : all) {
                    if (Library.keyOf(track).equals(key)) {
                        out.add(track);
                        break;
                    }
                }
            } else if (key.startsWith("O:")) {
                Track online = onlineTrack(favorites.onlineSnapshot(key));
                if (online != null) out.add(online);
            }
        }
        return out;
    }

    private static Track onlineTrack(String[] snap) {
        if (snap == null || snap.length < 4 || snap[3] == null || snap[3].length() == 0) return null;
        return new Track(-System.nanoTime(), 0L, snap[0], snap[1], snap[2], 0L, 0L, "", snap[3]);
    }

    private static Track trackForRow(Row row) {
        if (row == null) return null;
        return trackFor(row.local, row.online);
    }

    private static Track trackFor(Track local, OnlineTrack online) {
        if (local != null) return local;
        if (online != null && online.hasDirectUrl()) {
            return new Track(-System.nanoTime(), 0L, online.songName, online.singers,
                    online.album, 0L, 0L, "", online.directUrl);
        }
        return null;
    }

    private void refreshPlaylistCache() {
        playlistNamesCache.clear();
        playlistCountsCache.clear();
        List<String> names = favorites.playlistNames();
        for (String name : names) {
            playlistNamesCache.add(name);
            playlistCountsCache.add(favorites.playlistCount(name) + " 首");
        }
    }

    private Row buildRow(Track track, OnlineTrack online, String key) {
        Row row = new Row();
        row.local = track;
        row.online = online;
        row.key = key;
        row.titleText = track.displayTitle();
        row.subtitleText = track.artist + "  ·  " + track.album;
        row.badgeText = extOf(track);
        row.durationText = track.durationLabel;
        row.liked = favorites.isLiked(key);
        return row;
    }

    private Row buildOnlineRow(String key, String[] snap) {
        Row row = new Row();
        row.key = key;
        OnlineTrack track = new OnlineTrack(key, snap[0], snap[1], snap[2], snap[4], "", "", "在线",
                snap[3], 0L);
        row.online = track;
        row.titleText = track.songName;
        row.subtitleText = track.singers + "  ·  " + track.album;
        row.badgeText = (track.ext == null || track.ext.length() == 0) ? "在线" : track.ext.toUpperCase(Locale.US);
        row.durationText = "在线";
        row.liked = favorites.isLiked(key);
        return row;
    }

    private static String extOf(Track track) {
        if (track == null) return "";
        String path = track.path;
        if (track.isOnline()) return "在线";
        int dot = path == null ? -1 : path.lastIndexOf('.');
        if (dot > 0 && dot < path.length() - 1) {
            String ext = path.substring(dot + 1).toUpperCase(Locale.ROOT);
            if (ext.length() > 5) ext = ext.substring(0, 5);
            return ext;
        }
        return "MP3";
    }

    private void refreshTexts() {
        int likedN = favorites.likedCount();
        int playlistN = favorites.playlistNames().size();
        tabTexts[0] = "最近播放";
        tabTexts[1] = "本地";
        tabTexts[2] = likedN > 0 ? "喜欢 " + likedN : "喜欢";
        tabTexts[3] = playlistN > 0 ? "歌单 " + playlistN : "歌单";
        if (viewMode == 2 && openedPlaylist.length() > 0) {
            headerTitle = "‹ " + openedPlaylist;
            headerCount = rows.size() + " 首";
        } else if (viewMode == 2) {
            headerTitle = "我的歌单";
            headerCount = playlistNamesCache.size() + " 个歌单";
        } else if (viewMode == 1) {
            headerTitle = "我喜欢";
            headerCount = likedN + " 首喜欢";
        } else if (viewMode == 3) {
            headerTitle = "最近播放";
            headerCount = rows.size() + " 首";
        } else {
            headerTitle = "本地";
            headerCount = all.size() + " 首曲目";
        }
    }

    /** 在线搜索结果/收藏点播放后写入最近播放（带直链快照，最近播放页可直接再次播放）。 */
    public void recordOnlineRecent(OnlineTrack track) {
        if (track == null) return;
        String key = Library.keyOf(track);
        if (key.length() == 0) return;
        favorites.saveOnlineSnapshot(key, track.songName, track.singers, track.album,
                track.directUrl, track.ext);
        rememberRecent(key);
        if (viewMode == 3) {
            filter();
            invalidate();
        }
    }

    private void toggleRowLike(Row row) {
        if (row.local != null) {
            favorites.toggleLike(row.key, row.local.displayTitle());
        } else if (row.online != null) {
            String key = row.key;
            boolean willLike = !favorites.isLiked(key);
            if (willLike) {
                favorites.saveOnlineSnapshot(key, row.online.songName, row.online.singers,
                        row.online.album, row.online.directUrl, row.online.ext);
            }
            favorites.toggleLike(key, row.online.songName);
        }
    }

    private void rememberRecent(String key) {
        if (key == null || key.length() == 0) return;
        recentKeys.remove(key);
        recentKeys.add(0, key);
        while (recentKeys.size() > 500) recentKeys.remove(recentKeys.size() - 1);
        favorites.setRecent(recentKeys);
    }

    // ------------------------------------------------------------------
    // 播放状态同步与歌词
    // ------------------------------------------------------------------
    private void syncState() {
        PlayerService service = actions.player();
        Track cur = service == null ? null : service.current();
        int dur = service == null ? 0 : service.duration();
        int pos = service == null ? 0 : service.position();
        if (seeking) pos = seekPreview;
        if (cur != syncedTrack) {
            syncedTrack = cur;
            updateNowTexts(cur);
            startLyricFetch(cur);
            requestCurrentCover(cur);
            lastPosSec = -1;
            lastDur = -1;
        }
        int sec = pos / 1000;
        if (sec != lastPosSec) {
            lastPosSec = sec;
            positionText = formatTime(pos);
        }
        if (dur != lastDur) {
            lastDur = dur;
            durationText = formatTime(dur);
        }
        if (service != null) {
            int qs = service.queue().size();
            if (qs != lastQueueSize) {
                lastQueueSize = qs;
                queueCountText = qs + " 首";
                queueIndexLabels.clear();
                for (int i = 1; i <= qs; i++) queueIndexLabels.add(Integer.toString(i));
            }
            updateLyricIndex(pos);
        }
    }

    private void updateNowTexts(Track cur) {
        if (cur == null) {
            nowTitle = "选择一首音乐开始播放";
            nowArtist = "本地曲库 · 离线播放";
            nowFormat = "";
            nowSource = "";
            currentLiked = false;
            return;
        }
        nowTitle = cur.displayTitle();
        nowArtist = cur.artist + "  ·  " + cur.album;
        nowFormat = extOf(cur);
        nowSource = cur.isOnline() ? "在线播放" : "本地";
        currentLiked = !cur.isOnline() && favorites.isLiked(Library.keyOf(cur));
    }

    private static String formatTime(int ms) {
        if (ms < 0) ms = 0;
        int total = ms / 1000;
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60);
    }

    private void requestCurrentCover(Track cur) {
        if (cur == null || cur.isOnline()) return;
        final long id = cur.id;
        if (covers.hasHero(id)) return;
        if (!Boolean.TRUE.equals(heroCoverRequested.get(id))) {
            heroCoverRequested.put(id, Boolean.TRUE);
            covers.loadHero(cur, 640, bitmap -> {
                if (bitmap == null) heroCoverRequested.remove(id);
                invalidate();
            });
        }
    }

    private void startLyricFetch(Track cur) {
        lyricGeneration++;
        lyricLines = null;
        lyricIndex = -1;
        lyricSourceText = "";
        lyricLoading = cur != null;
        lyricStatusText = cur == null ? "开始播放后显示歌词" : "歌词加载中…";
        if (cur == null) return;
        final int gen = lyricGeneration;
        final Track fetchedTrack = cur;
        final String title = cur.displayTitle();
        final String artist = cur.artist;
        lyricsFetcher.fetch(title, artist, (lines, source, failure, coverUrl) -> handler.post(() -> {
            if (gen != lyricGeneration) return;
            lyricLoading = false;
            if (lines != null && !lines.isEmpty()) {
                lyricLines = lines;
                lyricSourceText = "歌词 · " + source;
                lyricStatusText = "";
                PlayerService service = actions.player();
                updateLyricIndex(service == null ? 0 : service.position());
            } else {
                lyricLines = null;
                lyricStatusText = (failure == null || failure.length() == 0) ? "暂无歌词" : failure;
            }
            if (coverUrl != null && coverUrl.length() > 0 && !covers.hasHero(fetchedTrack.id)) {
                covers.loadUrl(fetchedTrack.id, coverUrl, 640, bitmap -> invalidate());
            }
            invalidate();
        }));
    }

    private void updateLyricIndex(int posMs) {
        List<LyricsFetcher.Line> lines = lyricLines;
        if (lines == null || lines.isEmpty()) {
            lyricIndex = -1;
            return;
        }
        int idx = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= posMs) idx = i;
            else break;
        }
        lyricIndex = idx;
    }

    private boolean isPlayingNow() {
        PlayerService service = actions.player();
        return service != null && service.isPlaying();
    }

    // ------------------------------------------------------------------
    // 绘制入口
    // ------------------------------------------------------------------
    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (s <= 0) recomputeLayout();
        canvas.getClipBounds(clipBounds);
        boolean full = clipBounds.left <= 0 && clipBounds.top <= 0
                && clipBounds.right >= w && clipBounds.bottom >= h;
        if (!full) {
            if (searchMorph > 0.001f) {
                invalidate();
                return;
            }
            // 局部重绘只可能是封面/黑胶区域（旋转动画），不重建 hit 池。
            // 歌词卡片盖在黑胶上方、覆盖层会遮住右栏，必须一并重画或跳过局部刷新。
            if (coverDirtyR > coverDirtyL) {
                if (sheet != 0) return;
                drawRightBackground(canvas, w, h);
                drawHeroCover(canvas);
                if (lyricR > lyricL) drawLyricsCard(canvas);
                scheduleCoverTick();
            }
            return;
        }
        hitCount = 0;
        bgPaint.setColor(BG);
        canvas.drawRect(0, 0, w, h, bgPaint);
        drawLeftPanel(canvas, w, h);
        drawRightPanel(canvas, w, h);
        drawOverlays(canvas, w, h);
        scheduleCoverTick();
    }

    private void scheduleCoverTick() {
        if (coverTickPosted) return;
        if (sheet != 0 || searchMorph > 0.001f) return;
        if (coverDirtyR <= coverDirtyL) return;
        if (!isPlayingNow()) return;
        coverTickPosted = true;
        postDelayed(coverTick, 40);
    }

    private void addHit(int layer, int type, int index, String text, float l, float t, float r, float b) {
        if (hitCount >= hitPool.length) {
            Hit[] bigger = new Hit[hitPool.length * 2];
            System.arraycopy(hitPool, 0, bigger, 0, hitPool.length);
            for (int i = hitPool.length; i < bigger.length; i++) bigger[i] = new Hit();
            hitPool = bigger;
        }
        Hit hit = hitPool[hitCount++];
        hit.set(layer, type, index, text, l, t, r, b);
    }

    private Hit findHit(float x, float y, int layer) {
        for (int i = hitCount - 1; i >= 0; i--) {
            Hit hit = hitPool[i];
            if (hit.layer == layer && hit.contains(x, y)) return hit;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 通用绘制工具（无对象分配）
    // ------------------------------------------------------------------
    private void setTextStyle(float sizePx, int color, Typeface tf) {
        textPaint.setTextSize(sizePx);
        textPaint.setColor(color);
        textPaint.setTypeface(tf);
    }

    private float textWidth(String value, float sizePx, Typeface tf) {
        if (value == null) return 0;
        textPaint.setTextSize(sizePx);
        textPaint.setTypeface(tf);
        return textPaint.measureText(value);
    }

    private void text(Canvas c, String value, float x, float baseline, float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        setTextStyle(sizePx, color, tf);
        c.drawText(value, x, baseline, textPaint);
    }

    private void textRight(Canvas c, String value, float right, float baseline, float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        float w = textWidth(value, sizePx, tf);
        setTextStyle(sizePx, color, tf);
        c.drawText(value, right - w, baseline, textPaint);
    }

    private void textCentered(Canvas c, String value, float cx, float baseline, float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0) return;
        float w = textWidth(value, sizePx, tf);
        setTextStyle(sizePx, color, tf);
        c.drawText(value, cx - w / 2f, baseline, textPaint);
    }

    private void textClipped(Canvas c, String value, float x, float baseline, float maxWidth,
                             float sizePx, int color, Typeface tf) {
        if (value == null || value.length() == 0 || maxWidth <= 0) return;
        c.save();
        c.clipRect(x, baseline - sizePx * 1.2f, x + maxWidth, baseline + sizePx * 0.42f);
        text(c, value, x, baseline, sizePx, color, tf);
        c.restore();
    }

    private void roundRect(Canvas c, float l, float t, float r, float b, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void drawMusicSymbol(Canvas c, float cx, float cy, float box, int color) {
        UiIcons.drawMusicSymbol(c, paint, musicNotePath, cx, cy, box, color);
    }

    private void roundRectStroke(Canvas c, float l, float t, float r, float b, float radius,
                                 float width, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(width);
        strokePaint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, strokePaint);
    }

    private float badge(Canvas c, String value, float x, float top, float textSize, int bg, int fg) {
        if (value == null || value.length() == 0) return 0;
        float tw = textWidth(value, textSize, tfBold);
        float padH = 12f * s;
        float h = textSize + 14f * s;
        float w = tw + padH * 2f;
        roundRect(c, x, top, x + w, top + h, h / 2f, bg);
        text(c, value, x + padH, top + h / 2f + textSize * 0.36f, textSize, fg, tfBold);
        return w;
    }

    private float badgeRight(Canvas c, String value, float right, float top, float textSize, int bg, int fg) {
        if (value == null || value.length() == 0) return 0;
        float tw = textWidth(value, textSize, tfBold);
        float padH = 12f * s;
        float w = tw + padH * 2f;
        return badge(c, value, right - w, top, textSize, bg, fg);
    }

    // ------------------------------------------------------------------
    // 左栏
    // ------------------------------------------------------------------
    private void drawLeftPanel(Canvas c, int w, int h) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(PANEL);
        c.drawRect(0, 0, leftW, h, paint);
        paint.setColor(alpha(TEXT, 0x14));
        c.drawRect(leftW - Math.max(1f, 1f * s), 0, leftW, h, paint);

        boolean morphing = searchMorph > 0.001f;
        if (morphing) {
            if (searchMorph >= 0.999f) return; // 搜索页已完全盖住，省去底层绘制
            c.save();
            c.clipRect(0, 0, leftW, h);
            c.translate(-leftW * 0.38f * searchMorph, 0f);
        }

        // 顶部标题 + 数量
        if (viewMode == 2 && openedPlaylist.length() > 0) {
            addHit(0, HIT_PLAYLIST_ROOT, 0, null, 0, 24f * s, leftW - pad, 108f * s);
        }
        textClipped(c, headerTitle, pad, 62f * s, Math.max(40f * s, capsuleL - pad - 22f * s),
                44f * s, TEXT, tfBold);
        text(c, headerCount, pad, 98f * s, 23f * s, DIM, tfMono);

        // 左上角标题右侧窄胶囊在线搜索框（动画中由过渡层绘制并拉伸到全屏输入框）
        if (!morphing) drawHeaderSearchCapsule(c);

        // 标签行：选中项带通透青绿底与底部圆角短指示条，未选中低调灰字
        float tabGap = 10f * s;
        float tabW = (leftW - pad * 2f - tabGap * 3f) / 4f;
        float tx = pad;
        float tabSize = 25f * s;
        for (int i = 0; i < 4; i++) {
            boolean selected = i == tabIndexForMode();
            float l = tx, t = tabsTop, r = tx + tabW, b = tabsTop + tabsH;
            if (selected) {
                roundRect(c, l, t + 6f * s, r, b - 6f * s, R_BTN * s, alpha(ACCENT, 0x16));
                roundRectStroke(c, l, t + 6f * s, r, b - 6f * s, R_BTN * s,
                        Math.max(1f, 1f * s), alpha(ACCENT, 0x38));
                float indW = Math.min(tabW * 0.44f, 44f * s);
                float indH = Math.max(3f, 3.5f * s);
                float cx = l + tabW / 2f;
                float uy = b - 11f * s;
                roundRect(c, cx - indW / 2f, uy, cx + indW / 2f, uy + indH, indH / 2f, ACCENT);
            }
            textCentered(c, tabTexts[i], l + tabW / 2f, t + tabsH / 2f + 8f * s, tabSize,
                    selected ? TEXT : MUTED, selected ? tfBold : tfRegular);
            addHit(0, HIT_TAB, i, null, l, t, r, b);
            tx += tabW + tabGap;
        }

        // 列表区域
        c.save();
        c.clipRect(0, listTop, leftW, h);
        if (viewMode == 2 && openedPlaylist.length() == 0) {
            drawPlaylistList(c, h);
        } else if (rows.isEmpty()) {
            drawEmptyState(c, h);
        } else {
            float viewport = h - listTop - 16f * s;
            maxScroll = Math.max(0, rows.size() * rowH - viewport);
            scroll = clamp(scroll, 0, maxScroll);
            int first = Math.max(0, (int) (scroll / rowH));
            int last = Math.min(rows.size() - 1, (int) ((scroll + viewport) / rowH) + 1);
            for (int i = first; i <= last; i++) {
                float y = listTop + i * rowH - scroll;
                drawTrackRow(c, rows.get(i), i, y);
            }
            if (maxScroll > 0) {
                float thumbH = Math.max(48f * s, viewport * viewport / (rows.size() * rowH));
                float thumbY = listTop + (viewport - thumbH) * scroll / maxScroll;
                roundRect(c, leftW - 9f * s, thumbY, leftW - 3.5f * s, thumbY + thumbH,
                        3f * s, alpha(TEXT, 0x24));
            }
        }
        c.restore();
        if (morphing) c.restore();
    }

    private void drawHeaderSearchCapsule(Canvas c) {
        float cy = (capsuleT + capsuleB) / 2f;
        float radius = (capsuleB - capsuleT) / 2f;
        roundRect(c, capsuleL, capsuleT, capsuleR, capsuleB, radius, SURFACE);
        roundRectStroke(c, capsuleL, capsuleT, capsuleR, capsuleB, radius,
                Math.max(1f, 1.2f * s), alpha(TEXT, 0x1A));
        iconSearch(c, capsuleIconX, cy, 13f * s, alpha(ACCENT, 0xCC));
        text(c, "搜索在线音乐", capsuleTextX, cy + 8f * s, capsuleTextSize, MUTED, tfRegular);
        addHit(0, HIT_SEARCH_BOX, 0, null, capsuleL, capsuleT, capsuleR, capsuleB);
    }

    private int tabIndexForMode() {
        if (viewMode == 3) return 0;
        if (viewMode == 0) return 1;
        if (viewMode == 1) return 2;
        return 3;
    }

    private void drawEmptyState(Canvas c, int h) {
        float cx = leftW / 2f;
        float cy = (listTop + h) / 2f - 36f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(LINE);
        c.drawRect(cx - 22f * s, cy - 118f * s, cx + 22f * s, cy - 118f * s + Math.max(1f, 1.2f * s), paint);

        String title;
        String desc;
        boolean showButtons = false;
        if (loading) {
            title = "正在读取音乐…";
            desc = "正在扫描本机与 U 盘曲库";
        } else if (viewMode == 2) {
            title = "还没有歌单";
            desc = "点右上角 ＋ 新建，或长按歌曲加入歌单";
        } else if (viewMode == 1) {
            title = "还没有喜欢的歌";
            desc = "点歌曲右侧心形即可加入喜欢";
        } else if (permissionError.length() > 0) {
            title = "需要读取本地音乐权限";
            desc = permissionError;
            showButtons = true;
        } else if (error.length() > 0) {
            title = "曲库扫描失败";
            desc = error;
            showButtons = true;
        } else {
            title = "还没有本地歌曲";
            desc = "把音乐放进 U 盘或 Download/Music，或直接在线搜索";
            showButtons = true;
        }
        textCentered(c, title, cx, cy - 10f * s, 34f * s, TEXT, tfBold);
        c.save();
        c.clipRect(pad, cy + 14f * s, leftW - pad, cy + 62f * s);
        textCentered(c, desc, cx, cy + 42f * s, 23f * s, MUTED, tfRegular);
        c.restore();
        if (showButtons) {
            float bw = 210f * s;
            float bh = 78f * s;
            float gap = 22f * s;
            float totalW = bw * 2 + gap;
            float l1 = cx - totalW / 2f;
            float l2 = l1 + bw + gap;
            float bt = cy + 86f * s;
            roundRect(c, l1, bt, l1 + bw, bt + bh, R_BTN * s, ACCENT);
            textCentered(c, "重新扫描", l1 + bw / 2f, bt + bh / 2f + 10f * s, 27f * s, ACCENT_DK, tfBold);
            addHit(0, HIT_EMPTY_RESCAN, 0, null, l1, bt, l1 + bw, bt + bh);
            roundRect(c, l2, bt, l2 + bw, bt + bh, R_BTN * s, SURFACE);
            roundRectStroke(c, l2, bt, l2 + bw, bt + bh, R_BTN * s, 1.2f * s, HAIRLINE);
            textCentered(c, "在线搜索", l2 + bw / 2f, bt + bh / 2f + 10f * s, 27f * s, TEXT, tfBold);
            addHit(0, HIT_EMPTY_SEARCH, 0, null, l2, bt, l2 + bw, bt + bh);
        }
    }

    private void drawPlaylistList(Canvas c, int h) {
        if (playlistNamesCache.isEmpty()) {
            drawEmptyState(c, h);
            return;
        }
        float viewport = h - listTop - 16f * s;
        maxScroll = Math.max(0, playlistNamesCache.size() * rowH - viewport);
        scroll = clamp(scroll, 0, maxScroll);
        for (int i = 0; i < playlistNamesCache.size(); i++) {
            float top = listTop + i * rowH - scroll;
            float bottom = top + rowH;
            if (bottom < listTop || top > h) continue;
            float l = pad, r = leftW - pad;
            float iconSize = 64f * s;
            float ix = l + 8f * s, iy = top + (rowH - iconSize) / 2f;
            roundRect(c, ix, iy, ix + iconSize, iy + iconSize, R_CARD * s, SURFACE);
            drawMusicSymbol(c, ix + iconSize / 2f, iy + iconSize / 2f,
                    iconSize * 0.58f, alpha(TEXT, 0x99));
            float tx = ix + iconSize + 22f * s;
            textClipped(c, playlistNamesCache.get(i), tx, top + 50f * s,
                    r - tx - 150f * s, 32f * s, TEXT, tfBold);
            textRight(c, playlistCountsCache.get(i), r - 6f * s, top + 52f * s,
                    23f * s, MUTED, tfMono);
            addHit(0, HIT_PLAYLIST_ITEM, i, null, l, top, r, bottom);
            if (i < playlistNamesCache.size() - 1) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(alpha(TEXT, 0x12));
                c.drawRect(tx, bottom - Math.max(1f, 1f * s), r, bottom, paint);
            }
        }
    }

    private void drawTrackRow(Canvas c, Row row, int index, float top) {
        PlayerService service = actions.player();
        Track current = service == null ? null : service.current();
        boolean playing = current != null && ((row.local != null && !current.isOnline()
                && current.id == row.local.id)
                || (row.online != null && current.isOnline()
                && current.title.equals(row.online.songName)
                && current.artist.equals(row.online.singers)));
        float l = pad, r = leftW - pad, rowBottom = top + rowH;

        // 当前播放行：通透青绿圆角卡片高亮 + 圆角 4px 左侧指示条
        if (playing) {
            float hiT = top + 6f * s;
            float hiB = rowBottom - 6f * s;
            roundRect(c, l, hiT, r, hiB, R_CARD * s, alpha(ACCENT, 0x16));
            roundRectStroke(c, l, hiT, r, hiB, R_CARD * s,
                    Math.max(1f, 1f * s), alpha(ACCENT, 0x3A));
            float barW = Math.max(4f, 4f * s);
            roundRect(c, l + 4f * s, top + 28f * s, l + 4f * s + barW, rowBottom - 28f * s,
                    barW / 2f, ACCENT);
        }

        // 封面缩略图（正在播放时叠加暗色遮罩与四条均衡器指示）
        float coverSize = 76f * s;
        float cx = l + 18f * s;
        float cy = top + (rowH - coverSize) / 2f;
        drawRowCover(c, row, cx, cy, coverSize);
        if (playing) {
            float rad = 12f * s;
            roundRect(c, cx, cy, cx + coverSize, cy + coverSize, rad, alpha(BG, 0x88));
            if (isPlayingNow()) {
                double ph = SystemClock.uptimeMillis() * 0.0065;
                float h0 = 0.40f + 0.50f * (float) Math.abs(Math.sin(ph));
                float h1 = 0.40f + 0.55f * (float) Math.abs(Math.sin(ph + 1.1));
                float h2 = 0.35f + 0.55f * (float) Math.abs(Math.sin(ph + 2.3));
                float h3 = 0.35f + 0.45f * (float) Math.abs(Math.sin(ph + 3.4));
                UiIcons.equalizer(c, paint, cx + coverSize / 2f, cy + coverSize / 2f,
                        coverSize * 0.46f, ACCENT_HI, h0, h1, h2, h3);
            } else {
                UiIcons.equalizer(c, paint, cx + coverSize / 2f, cy + coverSize / 2f,
                        coverSize * 0.46f, ACCENT_HI, 0.28f, 0.45f, 0.32f, 0.22f);
            }
        }

        // 整行点击热区先登记，子按钮（更多 / 喜欢）后登记以便后命中
        addHit(0, HIT_ROW, index, null, l, top, r, rowBottom);

        // 右侧仅保留两个高频/入口按钮：更多（三点）+ 喜欢（心形），释放歌名宽度
        float addSize = 72f * s;
        float addR = r - 8f * s;
        float addL = addR - addSize;
        float addT = top + (rowH - addSize) / 2f;
        UiIcons.more(c, paint, addL + addSize / 2f, addT + addSize / 2f, 20f * s, MUTED);
        addHit(0, HIT_ROW_ADD, index, null, addL, addT, addR, addT + addSize);

        float actionGap = 10f * s;
        float likeSize = 76f * s;
        float likeR = addL - actionGap;
        float likeL = likeR - likeSize;
        float likeT = top + (rowH - likeSize) / 2f;
        iconHeart(c, likeL + likeSize / 2f, likeT + likeSize / 2f, 23f * s,
                row.liked ? LIKE : MUTED, row.liked);
        addHit(0, HIT_ROW_LIKE, index, null, likeL, likeT, likeR, likeT + likeSize);

        // 文本区域（标题 / 歌手·专辑 小一号灰字）
        float textRight = likeL - 18f * s;
        float tx = cx + coverSize + 20f * s;
        float durW = textWidth(row.durationText, 21f * s, tfMono);
        float fmtW = textWidth(row.badgeText, 19f * s, tfMono);
        textClipped(c, row.titleText, tx, top + 50f * s,
                Math.max(24f * s, textRight - tx - durW - 18f * s),
                35f * s, playing ? ACCENT_HI : TEXT, tfBold);
        textClipped(c, row.subtitleText, tx, top + 84f * s,
                Math.max(24f * s, textRight - tx - fmtW - 20f * s),
                23f * s, MUTED, tfRegular);

        // 时长等宽灰字；格式改小号纯文本灰字，无彩色底
        textRight(c, row.durationText, textRight, top + 50f * s, 21f * s, MUTED, tfMono);
        textRight(c, row.badgeText, textRight, top + 84f * s, 19f * s, DIM, tfMono);

        if (!playing && index < rows.size() - 1) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(alpha(TEXT, 0x12));
            c.drawRect(tx, rowBottom - Math.max(1f, 1f * s), r - 8f * s, rowBottom, paint);
        }
    }

    private void drawRowCover(Canvas c, Row row, float l, float t, float size) {
        float rad = 12f * s;
        if (row.local != null) {
            Bitmap bmp = covers.cached(row.local.id);
            if (bmp == null) requestRowCover(row.local, (int) size);
            c.save();
            clipPath.reset();
            clipPath.addRoundRect(l, t, l + size, t + size, rad, rad, Path.Direction.CW);
            c.clipPath(clipPath);
            if (bmp != null && !bmp.isRecycled()) {
                centerCrop(c, bmp, l, t, size, size);
            } else {
                roundRect(c, l, t, l + size, t + size, rad, SURFACE);
                drawMusicSymbol(c, l + size / 2f, t + size / 2f,
                        size * 0.56f, alpha(TEXT, 0x99));
            }
            c.restore();
        } else {
            roundRect(c, l, t, l + size, t + size, rad, SURFACE);
            drawMusicSymbol(c, l + size / 2f, t + size / 2f,
                    size * 0.56f, alpha(TEXT, 0x99));
        }
        roundRectStroke(c, l, t, l + size, t + size, rad, Math.max(1f, 1f * s), alpha(TEXT, 0x18));
    }

    private void requestRowCover(Track track, int pixels) {
        long id = track.id;
        if (!Boolean.TRUE.equals(coverRequested.get(id))) {
            coverRequested.put(id, Boolean.TRUE);
            covers.load(track, pixels, invalidateCover);
        }
    }

    private void centerCrop(Canvas c, Bitmap bmp, float l, float t, float w, float h) {
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float scale = Math.max(w / bw, h / bh);
        float sw = w / scale, sh = h / scale;
        float sx = (bw - sw) / 2f, sy = (bh - sh) / 2f;
        srcRect.set((int) sx, (int) sy, (int) (sx + sw), (int) (sy + sh));
        dstRect.set(l, t, l + w, t + h);
        // 上次绘制阴影可能把 paint 的 alpha 调低，画封面位图前必须恢复不透明
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(TEXT);
        paint.setAlpha(255);
        paint.setFilterBitmap(true);
        c.drawBitmap(bmp, srcRect, dstRect, paint);
    }

    // ------------------------------------------------------------------
    // 右栏
    // ------------------------------------------------------------------
    private void drawRightBackground(Canvas c, int w, int h) {
        paint.setStyle(Paint.Style.FILL);
        c.drawRect(rightX, 0, w, h, gradPaint);
        if (ambientShader != null) {
            c.drawRect(rightX, 0, w, h, ambientPaint);
        }
    }

    private void drawRightPanel(Canvas c, int w, int h) {
        PlayerService service = actions.player();
        Track currentTrack = service == null ? null : service.current();
        syncTint(currentTrack);
        drawRightBackground(c, w, h);
        float contentL = rightX + rightPad;
        float contentR = w - rightPad;

        // 顶栏：右上角歌词模式 + 设置按钮，轻盈通透胶囊
        float morph = searchMorph;
        boolean dispersing = morph > 0.001f;
        if (dispersing) {
            if (morph >= 0.999f) return;
            c.save();
            c.translate(0f, -h * 0.12f * morph);
        }
        float gearSize = 64f * s;
        float gearL = contentR - gearSize;
        float gearT = 20f * s;
        roundRect(c, gearL, gearT, gearL + gearSize, gearT + gearSize, gearSize / 2f,
                alpha(TEXT, 0x0A));
        roundRectStroke(c, gearL, gearT, gearL + gearSize, gearT + gearSize, gearSize / 2f,
                Math.max(1f, 1f * s), alpha(TEXT, 0x18));
        iconGear(c, gearL + gearSize / 2f, gearT + gearSize / 2f, 18f * s, MUTED);
        addHit(0, HIT_SETTINGS, 0, null, gearL, gearT, gearL + gearSize, gearT + gearSize);

        float modeW = 198f * s;
        float modeH = 64f * s;
        float modeL = gearL - 12f * s - modeW;
        float modeT = gearT;
        roundRect(c, modeL, modeT, modeL + modeW, modeT + modeH, modeH / 2f, alpha(TEXT, 0x0A));
        roundRectStroke(c, modeL, modeT, modeL + modeW, modeT + modeH, modeH / 2f,
                Math.max(1f, 1f * s), alpha(TEXT, 0x18));
        iconLayers(c, modeL + 28f * s, modeT + modeH / 2f, 12f * s, alpha(ACCENT, 0xCC));
        text(c, heroModeLabel, modeL + 50f * s, modeT + modeH / 2f + 8f * s, 22f * s, TEXT, tfRegular);
        addHit(0, HIT_HERO_MODE, 0, null, modeL, modeT, modeL + modeW, modeT + modeH);
        if (dispersing) c.restore();

        if (dispersing) {
            c.save();
            c.translate(rightW * 0.30f * morph, h * 0.10f * morph);
        }

        // 封面与歌词
        drawHeroCover(c);
        if (lyricR > lyricL) drawLyricsCard(c);

        // 歌名 / 歌手 / 徽标（自下而上锚定，紧贴进度条上方）
        float metaTop = metaTitleY;
        float actionSize = 72f * s;
        float likeL = contentR - actionSize;
        float likeT = metaTop - 42f * s;
        roundRect(c, likeL, likeT, likeL + actionSize, likeT + actionSize, R_BTN * s,
                currentLiked ? alpha(LIKE, 0x1A) : alpha(TEXT, 0x09));
        roundRectStroke(c, likeL, likeT, likeL + actionSize, likeT + actionSize, R_BTN * s,
                Math.max(1f, 1f * s), currentLiked ? alpha(LIKE, 0x44) : alpha(TEXT, 0x18));
        iconHeart(c, likeL + actionSize / 2f, likeT + actionSize / 2f, 20f * s,
                currentLiked ? LIKE : MUTED, currentLiked);
        addHit(0, HIT_LIKE_CURRENT, 0, null, likeL, likeT, likeL + actionSize, likeT + actionSize);

        boolean currentOnline = currentTrack != null && currentTrack.isOnline();
        float titleRight = likeL - 18f * s;
        if (currentOnline) {
            float dlL = likeL - 12f * s - actionSize;
            roundRect(c, dlL, likeT, dlL + actionSize, likeT + actionSize, R_BTN * s, alpha(TEXT, 0x09));
            roundRectStroke(c, dlL, likeT, dlL + actionSize, likeT + actionSize, R_BTN * s,
                    Math.max(1f, 1f * s), alpha(TEXT, 0x18));
            iconDownload(c, dlL + actionSize / 2f, likeT + actionSize / 2f, 16f * s, MUTED);
            addHit(0, HIT_DOWNLOAD_CURRENT, 0, null, dlL, likeT, dlL + actionSize, likeT + actionSize);
            titleRight = dlL - 18f * s;
        }
        textClipped(c, nowTitle, contentL, metaTop, titleRight - contentL, 44f * s, TEXT, tfBold);
        textClipped(c, nowArtist, contentL, metaTop + 40f * s, titleRight - contentL, 26f * s, MUTED, tfRegular);

        // 格式 / 来源：小号灰字纯文本
        float metaInfoY = metaTop + 82f * s;
        float bx = contentL;
        if (nowFormat.length() > 0) {
            text(c, nowFormat, bx, metaInfoY, 20f * s, DIM, tfMono);
            bx += textWidth(nowFormat, 20f * s, tfMono);
            if (nowSource.length() > 0) {
                text(c, "  ·  ", bx, metaInfoY, 20f * s, DIM, tfRegular);
                bx += textWidth("  ·  ", 20f * s, tfRegular);
            }
        }
        if (nowSource.length() > 0) {
            text(c, nowSource, bx, metaInfoY, 20f * s, DIM, tfRegular);
        }

        // 进度条：圆润渐变轨 + 微光手柄
        int duration = service == null ? 0 : service.duration();
        int position = service == null ? 0 : service.position();
        if (seeking) position = seekPreview;
        float barL = seekL + 6f * s;
        float barR = seekR - 6f * s;
        float trackH = Math.max(4f, 6f * s);
        float trackRad = trackH / 2f;
        roundRect(c, barL, progressY - trackH / 2f, barR, progressY + trackH / 2f,
                trackRad, alpha(TEXT, 0x1A));
        float fraction = duration <= 0 ? 0 : clamp((float) position / duration, 0f, 1f);
        if (fraction > 0) {
            float fillR = Math.max(barL + trackH, barL + (barR - barL) * fraction);
            if (progressShader != null) {
                c.drawRoundRect(barL, progressY - trackH / 2f, fillR, progressY + trackH / 2f,
                        trackRad, trackRad, progressFillPaint);
            } else {
                roundRect(c, barL, progressY - trackH / 2f, fillR, progressY + trackH / 2f,
                        trackRad, ACCENT);
            }
        }
        float knobX = barL + (barR - barL) * fraction;
        float haloR = (seeking ? 22f : 16f) * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(ACCENT, seeking ? 0x42 : 0x2E));
        c.drawCircle(knobX, progressY, haloR, paint);
        paint.setColor(ACCENT_HI);
        c.drawCircle(knobX, progressY, (seeking ? 11.5f : 9.5f) * s, paint);
        paint.setColor(TEXT);
        c.drawCircle(knobX, progressY, (seeking ? 5.5f : 4.5f) * s, paint);
        text(c, positionText, seekL, progressY + 44f * s, 22f * s, MUTED, tfMono);
        textRight(c, durationText, seekR, progressY + 44f * s, 22f * s, MUTED, tfMono);

        if (service != null && service.error().length() > 0) {
            textCentered(c, service.error(), rightX + rightW / 2f, progressY - 34f * s,
                    21f * s, DANGER, tfRegular);
        }

        // 控制按钮行：座舱级对称触控布局
        float cy = h - 122f * s;
        float centerX = rightX + rightW / 2f;
        float sideY = cy;

        // 播放列表（上一首左侧）
        float queueX = centerX - 348f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x06));
        c.drawCircle(queueX, sideY, 48f * s, paint);
        iconQueue(c, queueX, sideY, 27f * s, MUTED);
        textCentered(c, "队列", queueX, sideY + 72f * s, 19f * s, DIM, tfRegular);
        addHit(0, HIT_QUEUE, 0, null, queueX - 72f * s, sideY - 72f * s, queueX + 72f * s, sideY + 84f * s);

        // 上一首（圆角实心）
        float prevX = centerX - 174f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x09));
        c.drawCircle(prevX, sideY, 56f * s, paint);
        roundBtnStroke(c, prevX, sideY, 56f * s, Math.max(1f, 1f * s), alpha(TEXT, 0x14));
        UiIcons.skipFilled(c, paint, iconPath, prevX, sideY, 27f * s, TEXT, false);
        addHit(0, HIT_PREV, 0, null, prevX - 72f * s, sideY - 72f * s, prevX + 72f * s, sideY + 72f * s);

        // 下一首（圆角实心）
        float nextX = centerX + 174f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x09));
        c.drawCircle(nextX, sideY, 56f * s, paint);
        roundBtnStroke(c, nextX, sideY, 56f * s, Math.max(1f, 1f * s), alpha(TEXT, 0x14));
        UiIcons.skipFilled(c, paint, iconPath, nextX, sideY, 27f * s, TEXT, true);
        addHit(0, HIT_NEXT, 0, null, nextX - 72f * s, sideY - 72f * s, nextX + 72f * s, sideY + 72f * s);

        // 主播放键：通透青绿渐变实心圆 + 柔光外环 + 高光边缘
        boolean playing = service != null && service.isPlaying();
        float mainR = 88f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(ACCENT, playing ? 0x26 : 0x1C));
        c.drawCircle(centerX, sideY, mainR + 12f * s, paint);
        if (playBtnShader != null) {
            c.drawCircle(centerX, sideY, mainR, playBtnPaint);
        } else {
            c.drawCircle(centerX, sideY, mainR, fillPaint(ACCENT));
        }
        roundBtnStroke(c, centerX, sideY, mainR - 1f * s, Math.max(1f, 1.5f * s), alpha(0xFFFFFFFF, 0x35));
        if (playing) iconPause(c, centerX, sideY, 32f * s, ACCENT_DK);
        else iconPlay(c, centerX, sideY, 33f * s, ACCENT_DK);
        addHit(0, HIT_PLAY, 0, null, centerX - 96f * s, sideY - 96f * s, centerX + 96f * s, sideY + 96f * s);

        // 播放顺序（下一首右侧）：随机/循环高亮提示 + 模式标签
        float modeX = centerX + 348f * s;
        int playMode = service == null ? 0 : service.playMode();
        if (playMode < 0 || playMode >= PLAY_MODE_LABELS.length) playMode = 0;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x06));
        c.drawCircle(modeX, sideY, 48f * s, paint);
        iconMode(c, modeX, sideY, 27f * s, playMode != 0 ? ACCENT : MUTED, playMode);
        textCentered(c, PLAY_MODE_LABELS[playMode], modeX, sideY + 72f * s, 19f * s,
                playMode != 0 ? ACCENT : DIM, tfRegular);
        addHit(0, HIT_MODE, 0, null, modeX - 72f * s, sideY - 72f * s, modeX + 72f * s, sideY + 84f * s);
        if (dispersing) c.restore();
    }

    private Paint fillPaint(int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        return paint;
    }

    private void roundBtnStroke(Canvas c, float cx, float cy, float r, float width, int color) {
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(width);
        strokePaint.setColor(color);
        c.drawCircle(cx, cy, r, strokePaint);
    }

    private void drawHeroCover(Canvas c) {
        if (coverR <= coverL) return;
        PlayerService service = actions.player();
        Track track = service == null ? null : service.current();
        float size = coverR - coverL;

        // 黑胶唱盘：暖炭色盘面 + 细纹路 + 非对称高光弧与随盘旋转的米白标记点（不发光）
        boolean prominent = heroMode == 1;
        if (prominent) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(alpha(SCRIM_SOFT, 0x55));
            c.drawCircle(vinylCx, vinylCy + 6f * s, vinylR, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        if (vinylShader != null) paint.setShader(vinylShader);
        else paint.setColor(VINYL_MID);
        c.drawCircle(vinylCx, vinylCy, vinylR, paint);
        paint.setShader(null);
        long now = SystemClock.uptimeMillis();
        if (isPlayingNow()) {
            if (vinylLastMs > 0) {
                long dt = Math.min(100L, Math.max(0L, now - vinylLastMs));
                vinylAngle = (vinylAngle + dt * 0.03f) % 360f;
            }
            vinylLastMs = now;
        } else {
            vinylLastMs = 0;
        }
        c.save();
        c.rotate(vinylAngle, vinylCx, vinylCy);

        // 同心纹路（暗色为主，低对比）
        strokePaint.setStyle(Paint.Style.STROKE);
        int ringIndex = 0;
        for (float rr = vinylR * 0.30f; rr < vinylR * 0.93f; rr += vinylR * 0.055f) {
            boolean bright = (ringIndex++ % 2) == 0;
            strokePaint.setColor(bright ? alpha(TEXT, 0x1F) : alpha(BG, 0x52));
            strokePaint.setStrokeWidth(1.4f * s);
            c.drawCircle(vinylCx, vinylCy, rr, strokePaint);
        }

        // 盘面中心标签
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(VINYL_LABEL);
        c.drawCircle(vinylCx, vinylCy, vinylR * 0.21f, paint);
        strokePaint.setColor(VINYL_RIM);
        strokePaint.setStrokeWidth(1.8f * s);
        c.drawCircle(vinylCx, vinylCy, vinylR * 0.21f, strokePaint);

        // 随盘旋转的非对称高光弧
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        vinylArcRect.set(vinylCx - vinylR * 0.88f, vinylCy - vinylR * 0.88f,
                vinylCx + vinylR * 0.88f, vinylCy + vinylR * 0.88f);
        strokePaint.setColor(alpha(TEXT, prominent ? 0x88 : 0x55));
        strokePaint.setStrokeWidth((prominent ? 9f : 6f) * s);
        c.drawArc(vinylArcRect, -36f, prominent ? 64f : 58f, false, strokePaint);
        vinylArcRect.set(vinylCx - vinylR * 0.74f, vinylCy - vinylR * 0.74f,
                vinylCx + vinylR * 0.74f, vinylCy + vinylR * 0.74f);
        strokePaint.setColor(alpha(TEXT, prominent ? 0x55 : 0x30));
        strokePaint.setStrokeWidth((prominent ? 5.5f : 4f) * s);
        c.drawArc(vinylArcRect, 132f, 32f, false, strokePaint);
        vinylArcRect.set(vinylCx - vinylR * 0.61f, vinylCy - vinylR * 0.61f,
                vinylCx + vinylR * 0.61f, vinylCy + vinylR * 0.61f);
        strokePaint.setColor(alpha(TEXT, prominent ? 0x66 : 0x33));
        strokePaint.setStrokeWidth((prominent ? 4.5f : 3f) * s);
        c.drawArc(vinylArcRect, 212f, 25f, false, strokePaint);

        // 三枚随盘旋转的米白标记点（外圈，旋转时沿圆周移动）
        paint.setStyle(Paint.Style.FILL);
        for (int k = 0; k < 3; k++) {
            double a = Math.toRadians(50 + k * 120);
            float mx = vinylCx + (float) Math.cos(a) * vinylR * 0.84f;
            float my = vinylCy + (float) Math.sin(a) * vinylR * 0.84f;
            paint.setColor(alpha(TEXT, prominent ? 0xFF : 0x99));
            c.drawCircle(mx, my, (prominent ? 5f : 3.2f) * s, paint);
            paint.setColor(alpha(ACCENT_DK, 0xCC));
            c.drawCircle(mx, my, (prominent ? 1.8f : 1.2f) * s, paint);
        }
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.restore();

        // 外沿描边（低对比暖灰，不发光）
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(prominent ? VINYL_RIM : LINE);
        strokePaint.setStrokeWidth((prominent ? 2.4f : 1.4f) * s);
        c.drawCircle(vinylCx, vinylCy, vinylR, strokePaint);

        Bitmap bmp = track != null ? covers.cachedHero(track.id) : null;
        float heroRad = R_HERO * s;
        // 封面柔投影
        roundRect(c, coverL + 4f * s, coverT + 12f * s, coverR + 4f * s, coverB + 12f * s,
                heroRad + 2f * s, alpha(0xFF000000, 0x62));
        c.save();
        clipPath.reset();
        clipPath.addRoundRect(coverL, coverT, coverR, coverB, heroRad, heroRad, Path.Direction.CW);
        c.clipPath(clipPath);
        if (bmp != null && !bmp.isRecycled()) {
            centerCrop(c, bmp, coverL, coverT, size, size);
        } else {
            paint.setStyle(Paint.Style.FILL);
            if (placeholderShader != null) c.drawRect(coverL, coverT, coverR, coverB, placeholderPaint);
            else { paint.setColor(PH_MID); c.drawRect(coverL, coverT, coverR, coverB, paint); }
            drawMusicSymbol(c, coverL + size / 2f, coverT + size / 2f,
                    size * 0.38f, alpha(ACCENT_HI, 0x99));
        }
        // 底部轻微渐暗
        if (coverShadeShader != null) {
            c.drawRect(coverL, coverT + size * 0.55f, coverR, coverB, coverShadePaint);
        }
        c.restore();
        roundRectStroke(c, coverL, coverT, coverR, coverB, heroRad,
                Math.max(1f, 1.3f * s), alpha(TEXT, 0x24));
    }

    private void drawLyricsCard(Canvas c) {
        // 歌词直接排在右栏背景上：分栏模式左对齐（避开黑胶），纯歌词模式居中放大
        boolean lyricsOnly = heroMode == 2;
        float cx = (lyricL + lyricR) / 2f;
        float textX = lyricL + 22f * s;
        float maxW = lyricR - textX - 8f * s;
        String head = lyricSourceText.length() > 0 ? lyricSourceText : "歌词";
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ACCENT);
        c.drawCircle(lyricL + 12f * s, lyricT + 37f * s, 4f * s, paint);
        text(c, head, lyricL + 26f * s, lyricT + 44f * s, 21f * s, DIM, tfBold);

        List<LyricsFetcher.Line> lines = lyricLines;
        if (lines == null || lines.isEmpty()) {
            if (lyricsOnly) {
                textCentered(c, lyricStatusText, cx, lyricT + (lyricB - lyricT) / 2f + 10f * s,
                        32f * s, MUTED, tfRegular);
            } else {
                textClipped(c, lyricStatusText, textX, lyricT + (lyricB - lyricT) / 2f + 10f * s,
                        maxW, 28f * s, MUTED, tfRegular);
            }
            return;
        }
        int idx = lyricIndex < 0 ? 0 : Math.min(lyricIndex, lines.size() - 1);
        float centerY = lyricT + (lyricB - lyricT) / 2f + 12f * s;
        float currentSize = (lyricsOnly ? 48f : 38f) * s;
        float nearSize = (lyricsOnly ? 31f : 26f) * s;
        float farSize = (lyricsOnly ? 26f : 22f) * s;
        float gap = (lyricsOnly ? 82f : 68f) * s;
        c.save();
        c.clipRect(lyricL + 2f * s, lyricT + 68f * s, lyricR - 8f * s, lyricB - 10f * s);
        for (int off = -2; off <= 2; off++) {
            int i = idx + off;
            if (i < 0 || i >= lines.size()) continue;
            String lineText = lines.get(i).text;
            float baseline = centerY + off * gap;
            if (lyricsOnly) {
                if (off == 0) {
                    float tw = textWidth(lineText, currentSize, tfBold);
                    float barX = Math.max(lyricL + 8f * s, cx - tw / 2f - 20f * s);
                    float barW = Math.max(4f, 4f * s);
                    roundRect(c, barX, baseline - currentSize * 0.78f,
                            barX + barW, baseline + currentSize * 0.16f, barW / 2f, ACCENT);
                    textCentered(c, lineText, cx, baseline, currentSize, TEXT, tfBold);
                } else if (off == -1 || off == 1) {
                    textCentered(c, lineText, cx, baseline - 4f * s, nearSize, alpha(TEXT, 0x99), tfRegular);
                } else {
                    textCentered(c, lineText, cx, baseline - 8f * s, farSize, alpha(TEXT, 0x42), tfRegular);
                }
            } else {
                if (off == 0) {
                    float barW = Math.max(4f, 4f * s);
                    roundRect(c, lyricL + 8f * s, baseline - currentSize * 0.78f,
                            lyricL + 8f * s + barW, baseline + currentSize * 0.16f, barW / 2f, ACCENT);
                    textClipped(c, lineText, textX, baseline, maxW, currentSize, TEXT, tfBold);
                } else if (off == -1 || off == 1) {
                    textClipped(c, lineText, textX, baseline - 4f * s, maxW, nearSize, alpha(TEXT, 0x99), tfRegular);
                } else {
                    textClipped(c, lineText, textX, baseline - 8f * s, maxW, farSize, alpha(TEXT, 0x42), tfRegular);
                }
            }
        }
        c.restore();
    }

    // ------------------------------------------------------------------
    // 覆盖层：队列 / 歌单 / 行菜单 / 删除确认
    // ------------------------------------------------------------------
    private void drawOverlays(Canvas c, int w, int h) {
        if (sheet == 3) drawQueueSheet(c, w, h);
        else if (sheet == 1) drawPlaylistSheet(c, w, h);
        else if (sheet == 4) drawDeleteSheet(c, w, h);
        else if (sheet == 5) drawRowMenuSheet(c, w, h);
    }

    private void drawQueueSheet(Canvas c, int w, int h) {
        PlayerService service = actions.player();
        List<Track> q = service == null ? Collections.<Track>emptyList() : service.queue();
        Track current = service == null ? null : service.current();
        float top = 12f * s, bottom = h - 12f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(SCRIM_SOFT);
        c.drawRect(0, 0, queueLeft, h, paint);
        addHit(1, HIT_QUEUE_OUTSIDE, 0, null, 0, 0, queueLeft, h);

        roundRect(c, queueLeft, top, w - 8f * s, bottom, R_SHEET * s, PANEL);
        roundRectStroke(c, queueLeft, top, w - 8f * s, bottom, R_SHEET * s,
                Math.max(1f, 1.2f * s), alpha(TEXT, 0x1C));
        text(c, "播放队列", queueLeft + 30f * s, top + 56f * s, 34f * s, TEXT, tfBold);
        text(c, queueCountText, queueLeft + 30f * s, top + 90f * s, 23f * s, MUTED, tfMono);

        float closeSize = 68f * s;
        float closeL = w - 12f * s - 18f * s - closeSize;
        float closeT = top + 18f * s;
        roundRect(c, closeL, closeT, closeL + closeSize, closeT + closeSize, closeSize / 2f,
                alpha(TEXT, 0x0A));
        iconClose(c, closeL + closeSize / 2f, closeT + closeSize / 2f, 15f * s, MUTED);
        addHit(1, HIT_QUEUE_CLOSE, 0, null, closeL, closeT, closeL + closeSize, closeT + closeSize);

        float listT = queueListTop;
        float listB = queueListBottom;
        float viewport = listB - listT;
        queueMaxScroll = Math.max(0, q.size() * queueRowH - viewport);
        queueScroll = clamp(queueScroll, 0, queueMaxScroll);
        if (q.isEmpty()) {
            textCentered(c, "队列为空", (queueLeft + w - 8f * s) / 2f, top + 220f * s, 26f * s, MUTED, tfRegular);
            return;
        }
        c.save();
        c.clipRect(queueLeft + 8f * s, listT, w - 12f * s, listB);
        for (int i = 0; i < q.size(); i++) {
            float y = listT + i * queueRowH - queueScroll;
            if (y + queueRowH < listT || y > listB) continue;
            Track track = q.get(i);
            boolean playing = current != null && current.id == track.id && track.path.equals(current.path);
            float rowLeft = queueLeft + 18f * s;
            float rowRight = w - 26f * s;
            if (playing) {
                roundRect(c, rowLeft, y + 4f * s, rowRight, y + queueRowH - 6f * s,
                        R_BTN * s, alpha(ACCENT, 0x16));
                roundRectStroke(c, rowLeft, y + 4f * s, rowRight, y + queueRowH - 6f * s,
                        R_BTN * s, Math.max(1f, 1f * s), alpha(ACCENT, 0x38));
                float barW = Math.max(3.5f, 3.5f * s);
                roundRect(c, rowLeft + 4f * s, y + 20f * s, rowLeft + 4f * s + barW,
                        y + queueRowH - 22f * s, barW / 2f, ACCENT);
            }
            if (i < queueIndexLabels.size()) {
                textCentered(c, queueIndexLabels.get(i), rowLeft + 28f * s, y + queueRowH / 2f + 8f * s,
                        21f * s, playing ? ACCENT_HI : DIM, tfMono);
            }
            float tx = rowLeft + 56f * s;
            float durW = textWidth(track.durationLabel, 20f * s, tfMono);
            textClipped(c, track.displayTitleText, tx, y + queueRowH / 2f + 9f * s,
                    rowRight - tx - durW - 22f * s, 27f * s,
                    playing ? ACCENT_HI : TEXT, playing ? tfBold : tfRegular);
            textRight(c, track.durationLabel, rowRight - 14f * s, y + queueRowH / 2f + 8f * s,
                    20f * s, MUTED, tfMono);
            if (!playing) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(alpha(TEXT, 0x12));
                c.drawRect(tx, y + queueRowH - 2f * s, rowRight, y + queueRowH - 2f * s + Math.max(1f, 1f * s), paint);
            }
            addHit(1, HIT_QUEUE_ROW, i, null, rowLeft, y, rowRight, y + queueRowH - 2f * s);
        }
        c.restore();
        if (queueMaxScroll > 0) {
            float thumbH = Math.max(52f * s, viewport * viewport / (q.size() * queueRowH));
            float thumbY = listT + (viewport - thumbH) * queueScroll / queueMaxScroll;
            roundRect(c, w - 18f * s, thumbY, w - 12f * s, thumbY + thumbH, 3f * s, alpha(TEXT, 0x24));
        }
    }

    private void drawSheetBackdrop(Canvas c, int w, int h) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(SCRIM);
        c.drawRect(0, 0, w, h, paint);
        addHit(1, HIT_BACKDROP, 0, null, 0, 0, w, h);
    }

    private void sheetDivider(Canvas c, float l, float r, float y) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(TEXT, 0x14));
        c.drawRect(l, y, r, y + Math.max(1f, 1f * s), paint);
    }

    private void drawPlaylistSheet(Canvas c, int w, int h) {
        drawSheetBackdrop(c, w, h);
        float sheetW = Math.min(760f * s, w - 140f * s);
        float rowH2 = 88f * s;
        int namesN = playlistNamesCache.size();
        float maxH = h - 160f * s;
        float sheetH = Math.min(maxH, 150f * s + 100f * s + (sheetTargetLocal != null ? 98f * s : 0) + namesN * 98f * s + 70f * s);
        float l = (w - sheetW) / 2f, t = (h - sheetH) / 2f, r = l + sheetW, b = t + sheetH;
        roundRect(c, l, t, r, b, R_SHEET * s, PANEL);
        roundRectStroke(c, l, t, r, b, R_SHEET * s, Math.max(1f, 1.2f * s), alpha(TEXT, 0x1C));
        text(c, "添加到歌单", l + 36f * s, t + 60f * s, 34f * s, TEXT, tfBold);
        textClipped(c, sheetTargetLabel, l + 36f * s, t + 100f * s, sheetW - 72f * s, 24f * s, MUTED, tfRegular);

        float y = t + 126f * s;
        float rowL = l + 24f * s, rowR = r - 24f * s;
        text(c, "＋ 新建歌单", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, ACCENT_HI, tfBold);
        addHit(1, HIT_PL_NEW, 0, null, rowL, y, rowR, y + rowH2);
        sheetDivider(c, rowL, rowR, y + rowH2);
        y += rowH2 + 2f * s;

        if (sheetTargetLocal != null) {
            text(c, "删除本地文件", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, DANGER, tfBold);
            addHit(1, HIT_PL_DELETE, 0, null, rowL, y, rowR, y + rowH2);
            sheetDivider(c, rowL, rowR, y + rowH2);
            y += rowH2 + 2f * s;
        }

        if (namesN == 0) {
            textCentered(c, "还没有歌单，先点上面新建一个", (rowL + rowR) / 2f, y + 44f * s, 24f * s, MUTED, tfRegular);
        } else {
            for (int i = 0; i < namesN; i++) {
                if (y + rowH2 > b - 26f * s) break;
                textClipped(c, playlistNamesCache.get(i), rowL + 12f * s, y + rowH2 / 2f + 9f * s,
                        rowR - rowL - 150f * s, 28f * s, TEXT, tfRegular);
                textRight(c, playlistCountsCache.get(i), rowR - 12f * s, y + rowH2 / 2f + 8f * s,
                        22f * s, MUTED, tfMono);
                addHit(1, HIT_PL_ITEM, i, null, rowL, y, rowR, y + rowH2);
                if (i < namesN - 1) sheetDivider(c, rowL, rowR, y + rowH2);
                y += rowH2 + 2f * s;
            }
        }
        textCentered(c, "点空白处取消", w / 2f, b - 26f * s, 21f * s, DIM, tfRegular);
    }

    private void drawRowMenuSheet(Canvas c, int w, int h) {
        drawSheetBackdrop(c, w, h);
        float sheetW = Math.min(720f * s, w - 160f * s);
        float rowH2 = 88f * s;
        boolean local = sheetTargetLocal != null;
        boolean fromRecent = viewMode == 3;
        int count = fromRecent ? 5 : 4;
        float sheetH = 172f * s + count * 98f * s + 50f * s;
        float l = (w - sheetW) / 2f, t = (h - sheetH) / 2f, r = l + sheetW, b = t + sheetH;
        roundRect(c, l, t, r, b, R_SHEET * s, PANEL);
        roundRectStroke(c, l, t, r, b, R_SHEET * s, Math.max(1f, 1.2f * s), alpha(TEXT, 0x1C));
        text(c, "歌曲操作", l + 36f * s, t + 58f * s, 33f * s, TEXT, tfBold);
        textClipped(c, sheetTargetLabel, l + 36f * s, t + 98f * s, sheetW - 72f * s, 26f * s, TEXT, tfRegular);
        textClipped(c, sheetTargetSub, l + 36f * s, t + 132f * s, sheetW - 72f * s, 22f * s, MUTED, tfRegular);

        float rowL = l + 24f * s, rowR = r - 24f * s;
        float y = t + 158f * s;
        text(c, "下一首播放", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, ACCENT_HI, tfBold);
        iconPlayNext(c, rowR - 30f * s, y + rowH2 / 2f, 15f * s, ACCENT);
        addHit(1, HIT_MENU_PLAY_NEXT, 0, null, rowL, y, rowR, y + rowH2);
        sheetDivider(c, rowL, rowR, y + rowH2);
        y += rowH2 + 2f * s;

        text(c, "加入歌单", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, TEXT, tfRegular);
        iconPlus(c, rowR - 30f * s, y + rowH2 / 2f, 15f * s, MUTED);
        addHit(1, HIT_MENU_ADD, 0, null, rowL, y, rowR, y + rowH2);
        sheetDivider(c, rowL, rowR, y + rowH2);
        y += rowH2 + 2f * s;

        boolean liked = favorites.isLiked(sheetTargetKey);
        text(c, liked ? "取消喜欢" : "加入喜欢", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, TEXT, tfRegular);
        iconHeart(c, rowR - 30f * s, y + rowH2 / 2f, 16f * s, liked ? LIKE : MUTED, liked);
        addHit(1, HIT_MENU_LIKE, 0, null, rowL, y, rowR, y + rowH2);
        sheetDivider(c, rowL, rowR, y + rowH2);
        y += rowH2 + 2f * s;

        if (local) {
            text(c, "删除本地文件", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, DANGER, tfBold);
            addHit(1, HIT_MENU_DELETE, 0, null, rowL, y, rowR, y + rowH2);
        } else {
            text(c, "立即下载", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, TEXT, tfBold);
            iconDownload(c, rowR - 30f * s, y + rowH2 / 2f, 15f * s, MUTED);
            addHit(1, HIT_MENU_DOWNLOAD, 0, null, rowL, y, rowR, y + rowH2);
        }
        if (fromRecent) {
            sheetDivider(c, rowL, rowR, y + rowH2);
            y += rowH2 + 2f * s;
            text(c, "从最近播放中删除", rowL + 12f * s, y + rowH2 / 2f + 9f * s, 28f * s, DANGER, tfBold);
            addHit(1, HIT_MENU_REMOVE_RECENT, 0, null, rowL, y, rowR, y + rowH2);
        }
        textCentered(c, "点空白处取消", w / 2f, b - 24f * s, 21f * s, DIM, tfRegular);
    }

    private void drawDeleteSheet(Canvas c, int w, int h) {
        drawSheetBackdrop(c, w, h);
        float sheetW = Math.min(720f * s, w - 160f * s);
        float sheetH = 430f * s;
        float l = (w - sheetW) / 2f, t = (h - sheetH) / 2f, r = l + sheetW, b = t + sheetH;
        roundRect(c, l, t, r, b, R_SHEET * s, PANEL);
        roundRectStroke(c, l, t, r, b, R_SHEET * s, Math.max(1f, 1.2f * s), alpha(TEXT, 0x1C));
        textCentered(c, "删除这首歌？", w / 2f, t + 66f * s, 34f * s, TEXT, tfBold);
        if (sheetDeleteTrack != null) {
            textCentered(c, sheetDeleteTrack.displayTitleText, w / 2f, t + 118f * s, 28f * s, TEXT, tfRegular);
            textCentered(c, sheetDeleteTrack.artist, w / 2f, t + 154f * s, 23f * s, MUTED, tfRegular);
        }
        textCentered(c, "文件会从 Download/Music 永久删除，不可恢复", w / 2f, t + 204f * s,
                22f * s, DANGER, tfRegular);
        float btnH = 78f * s, bw = 210f * s;
        float by = b - btnH - 38f * s;
        roundRect(c, l + 44f * s, by, l + 44f * s + bw, by + btnH, R_BTN * s, SURFACE);
        roundRectStroke(c, l + 44f * s, by, l + 44f * s + bw, by + btnH, R_BTN * s,
                Math.max(1f, 1f * s), HAIRLINE);
        textCentered(c, "取消", l + 44f * s + bw / 2f, by + btnH / 2f + 9f * s, 27f * s, TEXT, tfBold);
        addHit(1, HIT_DELETE_CANCEL, 0, null, l + 44f * s, by, l + 44f * s + bw, by + btnH);
        roundRect(c, r - 44f * s - bw, by, r - 44f * s, by + btnH, R_BTN * s, DANGER);
        textCentered(c, "确认删除", r - 44f * s - bw / 2f, by + btnH / 2f + 9f * s, 27f * s, ACCENT_DK, tfBold);
        addHit(1, HIT_DELETE_CONFIRM, 0, null, r - 44f * s - bw, by, r - 44f * s, by + btnH);
    }

    // ------------------------------------------------------------------
    // 触摸事件（速度跟踪器在分发动作前先回收，避免重入 CANCEL 后 NPE）
    // ------------------------------------------------------------------
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || searchMorph > 0.001f) return false;
        float x = event.getX();
        float y = event.getY();
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                downX = x; downY = y; lastY = y;
                pressX = x; pressY = y;
                consumedByLongPress = false;
                dragging = false; flingVelocity = 0;
                pressRow = -1;
                if (sheet == 3) {
                    queueDragging = false;
                    queueDownY = y;
                    queueLastY = y;
                    return true;
                }
                if (sheet != 0) return true;
                if (x >= seekL && x <= seekR && y >= seekT && y <= seekB) {
                    seeking = true;
                    updateSeek(x);
                    return true;
                }
                if (x < leftW && y > listTop) {
                    Hit hit = findHit(x, y, 0);
                    if (hit != null && hit.type == HIT_ROW) {
                        pressRow = hit.index;
                        postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    }
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (sheet == 3) {
                    if (Math.abs(y - queueDownY) > touchSlop) queueDragging = true;
                    if (queueDragging) {
                        float dy = y - queueLastY;
                        queueScroll = clamp(queueScroll - dy, 0, queueMaxScroll);
                        invalidate();
                    }
                    queueLastY = y;
                    return true;
                }
                if (sheet != 0) return true;
                if (seeking) { updateSeek(x); return true; }
                if (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop) {
                    removeCallbacks(longPress);
                }
                if (x < leftW && y > listTop) {
                    float dy = y - lastY;
                    if (Math.abs(y - downY) > touchSlop) dragging = true;
                    if (dragging) {
                        scroll = clamp(scroll - dy, 0, maxScroll);
                        invalidate();
                    }
                    lastY = y;
                }
                return true;
            case MotionEvent.ACTION_UP: {
                removeCallbacks(longPress);
                boolean wasSeeking = seeking;
                boolean wasDragging = dragging;
                seeking = false;
                // 长按菜单是按住期间弹出的：松手这一下不能当成「点击遮罩/菜单项」，
                // 否则菜单刚出现就被松手事件关掉。
                if (consumedByLongPress) {
                    consumedByLongPress = false;
                    recycleVelocity(false);
                    return true;
                }
                if (sheet == 3) {
                    boolean qDrag = queueDragging;
                    queueDragging = false;
                    recycleVelocity(!qDrag);
                    if (!qDrag) clickHit(findHit(x, y, 1));
                    return true;
                }
                if (sheet != 0) {
                    recycleVelocity(false);
                    clickHit(findHit(x, y, 1));
                    return true;
                }
                if (wasSeeking) {
                    recycleVelocity(false);
                    PlayerService service = actions.player();
                    if (service != null) service.seek(seekPreview);
                    syncState();
                    invalidate();
                    return true;
                }
                recycleVelocity(wasDragging);
                if (!wasDragging && !consumedByLongPress) {
                    clickHit(findHit(x, y, 0));
                } else if (wasDragging) {
                    lastFrame = SystemClock.uptimeMillis();
                    postInvalidateOnAnimation();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                seeking = false;
                queueDragging = false;
                recycleVelocity(false);
                return true;
            default:
                return true;
        }
    }

    private void recycleVelocity(boolean computeFling) {
        VelocityTracker tracker = velocity;
        velocity = null;
        if (tracker == null) return;
        if (computeFling) {
            try {
                tracker.computeCurrentVelocity(1000, 6000);
                flingVelocity = -tracker.getYVelocity();
            } catch (Exception ignored) { }
        }
        tracker.recycle();
    }

    private void updateSeek(float x) {
        PlayerService service = actions.player();
        if (service == null || service.duration() <= 0) return;
        float barL = seekL + 6f * s, barR = seekR - 6f * s;
        seekPreview = (int) (service.duration() * clamp((x - barL) / (barR - barL), 0f, 1f));
        positionText = formatTime(seekPreview);
        invalidate();
    }

    @Override public void computeScroll() {
        if (Math.abs(flingVelocity) < 8 || dragging || sheet != 0) {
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

    // ------------------------------------------------------------------
    // 点击动作
    // ------------------------------------------------------------------
    private void clickHit(Hit hit) {
        if (hit == null) return;
        PlayerService service = actions.player();
        switch (hit.type) {
            case HIT_SEARCH_BOX:
            case HIT_EMPTY_SEARCH:
                actions.searchOnline("");
                return;
            case HIT_REFRESH:
            case HIT_EMPTY_RESCAN:
                refresh();
                return;
            case HIT_SETTINGS:
                actions.openSettings();
                return;
            case HIT_TAB: {
                int i = hit.index;
                viewMode = i == 0 ? 3 : (i == 1 ? 0 : (i == 2 ? 1 : 2));
                openedPlaylist = "";
                scroll = 0;
                filter();
                invalidate();
                return;
            }
            case HIT_PLAYLIST_ROOT:
                openedPlaylist = "";
                scroll = 0;
                filter();
                invalidate();
                return;
            case HIT_PLAYLIST_ITEM:
                if (hit.index >= 0 && hit.index < playlistNamesCache.size()) {
                    openedPlaylist = playlistNamesCache.get(hit.index);
                    scroll = 0;
                    filter();
                    invalidate();
                }
                return;
            case HIT_ROW: {
                if (hit.index < 0 || hit.index >= rows.size()) return;
                Row row = rows.get(hit.index);
                rememberRecent(row.key);
                // 队列 = 当前可见列表（本地/喜欢/歌单/最近），点击哪首就从哪首开始，
                // 后续按播放顺序在当前列表内续播。
                List<Track> queue = new ArrayList<>();
                int queueIndex = -1;
                for (int i = 0; i < rows.size(); i++) {
                    Track track = trackForRow(rows.get(i));
                    if (track == null) continue;
                    if (i == hit.index) queueIndex = queue.size();
                    queue.add(track);
                }
                if (queueIndex >= 0) {
                    actions.select(queue, queueIndex);
                } else if (row.online != null && !row.online.hasDirectUrl()) {
                    actions.previewOnline(row.online);
                }
                invalidate();
                return;
            }
            case HIT_ROW_PLAY_NEXT: {
                if (hit.index >= 0 && hit.index < rows.size()) {
                    Track track = trackForRow(rows.get(hit.index));
                    if (track != null) actions.playNext(track);
                }
                invalidate();
                return;
            }
            case HIT_ROW_ADD:
                if (hit.index >= 0 && hit.index < rows.size()) {
                    openRowMenu(hit.index);
                    invalidate();
                }
                return;
            case HIT_ROW_LIKE:
                if (hit.index >= 0 && hit.index < rows.size()) {
                    toggleRowLike(rows.get(hit.index));
                    filter();
                    invalidate();
                }
                return;
            case HIT_HERO_MODE:
                heroMode = (heroMode + 1) % 3;
                heroModeLabel = HERO_MODE_LABELS[heroMode];
                computeHeroRects();
                invalidate();
                return;
            case HIT_LIKE_CURRENT:
                toggleCurrentLike();
                return;
            case HIT_DOWNLOAD_CURRENT:
                if (service != null && service.current() != null && service.current().isOnline()) {
                    Track cur = service.current();
                    String ext = extOf(cur).toLowerCase(Locale.US);
                    if (ext.length() == 0) ext = "mp3";
                    OnlineTrack dl = new OnlineTrack(
                            "online:" + Math.abs(cur.id),
                            cur.displayTitle(),
                            cur.artist,
                            cur.album,
                            ext,
                            "",
                            formatTime((int) cur.duration),
                            "在线播放",
                            cur.streamUrl,
                            cur.size
                    );
                    actions.downloadOnline(dl);
                }
                return;
            case HIT_PLAY:
                if (service != null) { service.toggle(); syncState(); }
                invalidate();
                return;
            case HIT_PREV:
                if (service != null) { service.previous(); syncState(); }
                invalidate();
                return;
            case HIT_NEXT:
                if (service != null) { service.next(); syncState(); }
                invalidate();
                return;
            case HIT_MODE:
                if (service != null) { service.cyclePlayMode(); syncState(); }
                invalidate();
                return;
            case HIT_QUEUE:
                openQueue(service);
                return;
            case HIT_QUEUE_CLOSE:
            case HIT_QUEUE_OUTSIDE:
                sheet = 0;
                invalidate();
                return;
            case HIT_QUEUE_ROW: {
                if (service == null) {
                    sheet = 0; invalidate(); return;
                }
                List<Track> q = service.queue();
                if (hit.index < 0 || hit.index >= q.size()) return;
                long id = System.nanoTime();
                service.setQueue(q, id);
                service.play(hit.index, id);
                syncState();
                invalidate();
                return;
            }
            case HIT_BACKDROP:
                sheet = 0;
                invalidate();
                return;
            case HIT_PL_NEW:
                promptNewPlaylist();
                return;
            case HIT_PL_ITEM:
                if (hit.index >= 0 && hit.index < playlistNamesCache.size() && sheetTargetKey.length() > 0) {
                    favorites.addToPlaylist(playlistNamesCache.get(hit.index), sheetTargetKey, sheetTargetLabel);
                    sheet = 0;
                    sheetTargetLocal = null;
                    filter();
                    invalidate();
                }
                return;
            case HIT_PL_DELETE:
                if (sheetTargetLocal != null) {
                    sheetDeleteTrack = sheetTargetLocal;
                    sheet = 4;
                    invalidate();
                }
                return;
            case HIT_MENU_PLAY_NEXT: {
                Track t = trackFor(sheetTargetLocal, sheetTargetOnline);
                sheet = 0;
                sheetTargetLocal = null;
                sheetTargetOnline = null;
                sheetTargetKey = "";
                if (t != null) actions.playNext(t);
                invalidate();
                return;
            }
            case HIT_MENU_ADD:
                sheet = 1;
                invalidate();
                return;
            case HIT_MENU_LIKE:
                if (sheetTargetOnline != null && !favorites.isLiked(sheetTargetKey)) {
                    favorites.saveOnlineSnapshot(sheetTargetKey, sheetTargetOnline.songName,
                            sheetTargetOnline.singers, sheetTargetOnline.album,
                            sheetTargetOnline.directUrl, sheetTargetOnline.ext);
                }
                favorites.toggleLike(sheetTargetKey, sheetTargetLabel);
                sheet = 0;
                sheetTargetLocal = null;
                sheetTargetOnline = null;
                filter();
                invalidate();
                return;
            case HIT_MENU_DOWNLOAD:
                if (sheetTargetOnline != null) actions.downloadOnline(sheetTargetOnline);
                sheet = 0;
                sheetTargetOnline = null;
                invalidate();
                return;
            case HIT_MENU_DELETE:
                if (sheetTargetLocal != null) {
                    sheetDeleteTrack = sheetTargetLocal;
                    sheet = 4;
                    invalidate();
                }
                return;
            case HIT_MENU_REMOVE_RECENT: {
                String key = sheetTargetKey;
                sheet = 0;
                sheetTargetLocal = null;
                sheetTargetOnline = null;
                sheetTargetKey = "";
                if (key.length() > 0 && recentKeys.remove(key)) {
                    favorites.setRecent(recentKeys);
                    filter();
                }
                invalidate();
                return;
            }
            case HIT_DELETE_CANCEL:
                sheet = 0;
                sheetDeleteTrack = null;
                sheetTargetLocal = null;
                invalidate();
                return;
            case HIT_DELETE_CONFIRM: {
                Track target = sheetDeleteTrack;
                sheet = 0;
                sheetDeleteTrack = null;
                sheetTargetLocal = null;
                if (target != null) actions.deleteLocal(target);
                invalidate();
                return;
            }
            default:
                return;
        }
    }

    private void toggleCurrentLike() {
        PlayerService service = actions.player();
        Track cur = service == null ? null : service.current();
        if (cur == null || cur.isOnline()) return;
        String key = Library.keyOf(cur);
        favorites.toggleLike(key, cur.displayTitle() + " - " + cur.artist);
        currentLiked = favorites.isLiked(key);
        filter();
        invalidate();
    }

    private void openRowMenu(int rowIndex) {
        if (rowIndex < 0 || rowIndex >= rows.size()) return;
        Row row = rows.get(rowIndex);
        sheet = 5;
        sheetTargetLocal = row.local;
        sheetTargetOnline = row.online;
        sheetTargetKey = row.key;
        sheetTargetLabel = row.titleText;
        sheetTargetSub = row.subtitleText;
    }

    private void openQueue(PlayerService service) {
        syncState();
        sheet = 3;
        queueDragging = false;
        queueScroll = 0;
        if (service != null) {
            List<Track> q = service.queue();
            Track cur = service.current();
            int idx = 0;
            if (cur != null) {
                for (int i = 0; i < q.size(); i++) {
                    Track t = q.get(i);
                    if (t == cur || (t.id == cur.id && t.path.equals(cur.path))) { idx = i; break; }
                }
            }
            float h = getHeight();
            float viewport = (h - 24f * s) - queueListTop;
            float maxQ = Math.max(0, q.size() * queueRowH - viewport);
            queueMaxScroll = maxQ;
            queueScroll = clamp(idx * queueRowH - viewport / 2f + queueRowH / 2f, 0, maxQ);
        }
        invalidate();
    }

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
                    sheetTargetLocal = null;
                    refreshPlaylistCache();
                    filter();
                    invalidate();
                })
                .setNegativeButton("取消", (d, w2) -> {
                    sheet = 0;
                    sheetTargetLocal = null;
                    invalidate();
                })
                .show();
    }

    @Override public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            if (sheet != 0) {
                sheet = 0;
                sheetTargetLocal = null;
                sheetDeleteTrack = null;
                invalidate();
                return true;
            }
            if (viewMode == 2 && openedPlaylist.length() > 0) {
                openedPlaylist = "";
                filter();
                invalidate();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ------------------------------------------------------------------
    // 矢量图标（委托给 UiIcons，复用 Path/Paint 零分配）
    // ------------------------------------------------------------------
    private void iconSearch(Canvas c, float cx, float cy, float r, int color) {
        UiIcons.search(c, strokePaint, s, cx, cy, r, color);
    }

    private void iconGear(Canvas c, float cx, float cy, float r, int color) {
        UiIcons.gear(c, paint, iconPath, cx, cy, r, color);
    }

    private void iconHeart(Canvas c, float cx, float cy, float size, int color, boolean filled) {
        UiIcons.heart(c, paint, strokePaint, iconPath, s, cx, cy, size, color, filled);
    }

    private void iconPlus(Canvas c, float cx, float cy, float r, int color) {
        UiIcons.plus(c, strokePaint, s, cx, cy, r, color);
    }

    private void iconClose(Canvas c, float cx, float cy, float r, int color) {
        UiIcons.close(c, strokePaint, s, cx, cy, r, color);
    }

    private void iconPlay(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.play(c, paint, iconPath, cx, cy, size, color);
    }

    private void iconPause(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.pause(c, paint, cx, cy, size, color);
    }

    private void iconSkip(Canvas c, float cx, float cy, float size, int color, boolean forward) {
        UiIcons.skip(c, strokePaint, iconPath, s, cx, cy, size, color, forward);
    }

    private void iconMode(Canvas c, float cx, float cy, float size, int color, int mode) {
        UiIcons.modeArrows(c, paint, strokePaint, iconPath, s, cx, cy, size, color, mode);
        if (mode == 2) {
            textCentered(c, "1", cx, cy + size * 0.34f, size * 0.95f, color, tfBold);
        }
    }

    private void iconQueue(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.queue(c, strokePaint, iconPath, s, cx, cy, size, color);
    }

    private void iconPlayNext(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.playNext(c, paint, strokePaint, iconPath, s, cx, cy, size, color);
    }

    private void iconDownload(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.download(c, strokePaint, s, cx, cy, size, color);
    }

    private void iconLayers(Canvas c, float cx, float cy, float size, int color) {
        UiIcons.layers(c, strokePaint, iconPath, s, cx, cy, size, color);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
