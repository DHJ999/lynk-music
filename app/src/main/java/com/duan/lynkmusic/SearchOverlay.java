package com.duan.lynkmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONArray;

import static com.duan.lynkmusic.UiTheme.*;

/**
 * 全屏搜索页（嵌在主界面里的覆盖层，配合 MainActivity 的 Canvas 过渡动画）：
 * - ChromeView 用 Canvas 绘制搜索页背景、返回/搜索按钮、可拉伸的输入框（含占位文字）；
 * - 原生 EditText 透明背景覆盖在输入框上，负责中文输入法、光标与键盘；
 * - SearchResultsView 负责结果列表 / 空状态 / 搜索中 / 失败重试。
 * 搜索、试听、下载逻辑与原独立搜索页保持一致。
 */
public final class SearchOverlay extends FrameLayout {
    public interface Host {
        PlayerService player();
        Settings settings();
        void onSearchBackRequested();
        void onSearchDownloadDone();
        void onOnlinePlayed(OnlineTrack track);
        List<Track> recentQueue();
        void showToast(String message);
    }

    private final Host host;
    private static final String HISTORY_PREFS = "search_history";
    private static final String HISTORY_KEY = "keywords";
    private static final int MAX_HISTORY = 12;
    private final List<String> history = new ArrayList<>();
    private final ChromeView chrome;
    private final SearchResultsView resultsView;
    private final EditText input;
    private final RectF morphOrigin = new RectF();
    private final RectF inputRect = new RectF();
    private final RectF backRect = new RectF();
    private final RectF searchRect = new RectF();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService previewWorker = Executors.newSingleThreadExecutor();
    private final Set<String> downloading = new HashSet<>();
    private final Set<String> previewing = new HashSet<>();
    private final Set<String> nexting = new HashSet<>();

    private float scale = 1f;
    private float resultL, resultT, resultR, resultB;
    private int lastW, lastH;
    private float openAmount;
    private boolean interactive;
    private boolean hasText;
    private boolean destroyed;
    private boolean keyboardDismissed;
    private final float touchSlop;
    private float touchDownX, touchDownY;
    private boolean touchStartedInInput;
    private boolean touchMoved;

    private OnlineSearch search;
    private boolean busy;
    private int searchGen;
    private final Set<Downloader> activeDownloads = new HashSet<>();

    public SearchOverlay(Context context, Host host) {
        super(context);
        this.host = host;
        this.touchSlop = Math.max(ViewConfiguration.get(context).getScaledTouchSlop(), 16f);
        setVisibility(INVISIBLE);
        DisplayMetrics initDm = context.getResources().getDisplayMetrics();
        float initScale = Math.min(initDm.widthPixels / 2560f, initDm.heightPixels / 1600f);
        if (initScale < 0.35f) initScale = 0.35f;
        scale = initScale;

        chrome = new ChromeView(context);
        resultsView = new SearchResultsView(context, scale, new SearchResultsView.Listener() {
            @Override public void onPreviewClick(OnlineTrack track) {
                dismissKeyboard();
                preview(track);
            }
            @Override public void onPlayNextClick(OnlineTrack track) {
                dismissKeyboard();
                enqueueNext(track);
            }
            @Override public void onDownloadClick(OnlineTrack track) {
                dismissKeyboard();
                download(track);
            }
            @Override public void onRetryClick() {
                dismissKeyboard();
                doSearch();
            }
            @Override public void onHistoryClick(String keyword) {
                if (keyword == null || keyword.trim().length() == 0) return;
                input.setText(keyword);
                input.setSelection(input.getText().length());
                dismissKeyboard();
                doSearch();
            }
            @Override public void onHistoryClear() {
                history.clear();
                saveHistory();
                showSearchHome();
            }
        });
        resultsView.setAlpha(0f);
        loadHistory();
        resultsView.setHistory(history);

        input = new EditText(context) {
            @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) host.onSearchBackRequested();
                    return true;
                }
                return super.onKeyPreIme(keyCode, event);
            }
        };
        input.setSingleLine(true);
        input.setBackground(null);
        input.setHint("");
        input.setTextColor(TEXT);
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setIncludeFontPadding(false);
        input.setAlpha(0f);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                hasText = s != null && s.length() > 0;
                if (!hasText) {
                    if (search != null) {
                        search.cancel();
                        search = null;
                    }
                    busy = false;
                    searchGen++;
                    showSearchHome();
                }
                chrome.invalidate();
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                doSearch();
                return true;
            }
            return false;
        });
        input.setOnClickListener(v -> {
            keyboardDismissed = false;
            showKeyboard();
        });

        addView(chrome);
        addView(resultsView);
        addView(input);
        // 初始化尺寸/字体（真实尺寸在 onMeasure/onLayout 里按当前分辨率计算）
        computeGeometry(Math.max(1, getResources().getDisplayMetrics().widthPixels),
                Math.max(1, getResources().getDisplayMetrics().heightPixels));
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        if (h <= 0) h = getResources().getDisplayMetrics().heightPixels;
        if (w != lastW || h != lastH) {
            lastW = w;
            lastH = h;
            computeGeometry(w, h);
        }
        int rw = Math.max(1, Math.round(resultR - resultL));
        int rh = Math.max(1, Math.round(resultB - resultT));
        int iw = Math.max(1, Math.round(inputRect.width()));
        int ih = Math.max(1, Math.round(inputRect.height()));
        chrome.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        resultsView.measure(MeasureSpec.makeMeasureSpec(rw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rh, MeasureSpec.EXACTLY));
        input.measure(MeasureSpec.makeMeasureSpec(iw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ih, MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        if (w != lastW || h != lastH) {
            lastW = w;
            lastH = h;
            computeGeometry(w, h);
        }
        chrome.layout(0, 0, w, h);
        resultsView.layout(Math.round(resultL), Math.round(resultT),
                Math.round(resultR), Math.round(resultB));
        input.layout(Math.round(inputRect.left), Math.round(inputRect.top),
                Math.round(inputRect.right), Math.round(inputRect.bottom));
    }

    private void computeGeometry(int w, int h) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float newScale = Math.min(dm.widthPixels / 2560f, dm.heightPixels / 1600f);
        if (newScale < 0.35f) newScale = 0.35f;
        scale = newScale;
        if (resultsView != null) resultsView.updateScale(scale);
        float pad = 28f * scale, top = 10f * scale, bottom = 8f * scale;
        float barH = 84f * scale, btnW = 132f * scale, btnH = 78f * scale, margin = 12f * scale;
        float btnTop = top + (barH - btnH) / 2f;
        // 顶栏靠左：返回 + 搜索两个按钮都放在左侧，宽输入框占右侧剩余宽度
        backRect.set(pad, btnTop, pad + btnW, btnTop + btnH);
        float searchL = backRect.right + margin;
        searchRect.set(searchL, btnTop, searchL + btnW, btnTop + btnH);
        inputRect.set(searchRect.right + margin, btnTop, w - pad, btnTop + btnH);
        resultL = pad;
        resultT = top + barH + 10f * scale;
        resultR = w - pad;
        resultB = h - bottom;

        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, 29f * scale);
        int hp = Math.round(24f * scale);
        input.setPadding(hp, 0, hp, 0);
    }

    public void prepareOpen(RectF origin) {
        if (origin != null) morphOrigin.set(origin);
        keyboardDismissed = false;
        searchGen++;
        if (search != null) {
            search.cancel();
            search = null;
        }
        busy = false;
        interactive = false;
        openAmount = 0f;
        hasText = false;
        input.setText("");
        input.clearFocus();
        input.setAlpha(0f);
        showSearchHome();
        resultsView.setAlpha(0f);
        resultsView.setTranslationY(14f * scale);
        resultsView.setVisibility(INVISIBLE);
        resultsView.setEnabled(false);
        setVisibility(VISIBLE);
        chrome.invalidate();
    }

    /** 0=主界面，1=搜索页完全展开；由 MainActivity 的 300ms 缓出动画逐帧驱动。 */
    public void setOpenAmount(float p) {
        openAmount = Math.max(0f, Math.min(1f, p));
        float reveal = revealFor(openAmount);
        if (reveal <= 0.001f) {
            if (resultsView.getVisibility() != INVISIBLE) resultsView.setVisibility(INVISIBLE);
            resultsView.setAlpha(0f);
        } else {
            if (resultsView.getVisibility() != VISIBLE) resultsView.setVisibility(VISIBLE);
            resultsView.setAlpha(reveal);
            resultsView.setTranslationY((1f - reveal) * 14f * scale);
        }
        input.setAlpha(reveal);
        chrome.invalidate();
    }

    public float revealFor(float p) {
        float x = Math.max(0f, Math.min(1f, (p - 0.55f) / 0.45f));
        return x * x * (3f - 2f * x);
    }

    public void finishOpen() {
        interactive = true;
        resultsView.setEnabled(true);
        input.setAlpha(1f);
        input.requestFocus();
        keyboardDismissed = false;
        showKeyboard();
        handler.postDelayed(this::showKeyboard, 120);
    }

    public void beginClose() {
        interactive = false;
        resultsView.setEnabled(false);
        hideKeyboard();
    }

    public void finishClose() {
        interactive = false;
        hideKeyboard();
        input.clearFocus();
        input.setAlpha(0f);
        input.setText("");
        hasText = false;
        resultsView.setAlpha(0f);
        resultsView.setVisibility(INVISIBLE);
        resultsView.showIdle();
        openAmount = 0f;
        setVisibility(INVISIBLE);
    }

    private void showKeyboard() {
        if (destroyed || !interactive || input == null || keyboardDismissed) return;
        input.requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    public void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && input != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            if (input != null) input.clearFocus();
        } catch (Exception ignored) { }
    }

    private void dismissKeyboard() {
        keyboardDismissed = true;
        hideKeyboard();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        // 动画期间 / 未完全展开时禁止任何点击穿透或重复触发
        if (!interactive) return true;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = ev.getX();
                touchDownY = ev.getY();
                touchMoved = false;
                touchStartedInInput = inputRect.contains(touchDownX, touchDownY);
                if (touchStartedInInput) keyboardDismissed = false;
                break;
            case MotionEvent.ACTION_MOVE:
                // 在输入框以外滑动列表/页面时自动收起键盘，避免遮挡搜索结果
                float dx = ev.getX() - touchDownX;
                float dy = ev.getY() - touchDownY;
                if (dx * dx + dy * dy > touchSlop * touchSlop) {
                    touchMoved = true;
                    if (!touchStartedInInput && !keyboardDismissed) dismissKeyboard();
                }
                break;
            case MotionEvent.ACTION_UP:
                // 点击输入框以外的空白处/任意非输入区域也收起键盘（原逻辑只处理了滑动）
                if (!touchStartedInInput && !keyboardDismissed && !touchMoved) dismissKeyboard();
                touchMoved = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                touchMoved = false;
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(ev);
    }

    // ------------------------------------------------------------------
    // 搜索 / 试听 / 下载（与原 SearchActivity 一致的逻辑）
    // ------------------------------------------------------------------
    private void doSearch() {
        String keyword = input.getText().toString().trim();
        if (keyword.length() == 0) {
            showSearchHome();
            return;
        }
        addHistory(keyword);
        if (busy && search != null) search.cancel();
        busy = true;
        final int gen = ++searchGen;
        resultsView.startSearching(keyword);
        Settings st = host.settings();
        if (st == null) st = new Settings(getContext());
        final OnlineSearch engine = new OnlineSearch(getContext());
        engine.setSettings(st);
        search = engine;
        worker.execute(() -> engine.search(keyword, new OnlineSearch.Callback() {
            @Override public void onItem(final OnlineTrack track) {
                handler.post(() -> {
                    if (!destroyed && gen == searchGen) resultsView.addResult(track);
                });
            }
            @Override public void onDone(final int total, final String error) {
                handler.post(() -> {
                    if (destroyed || gen != searchGen) return;
                    busy = false;
                    resultsView.finishSearch(total, error);
                });
            }
        }));
    }

    private void loadHistory() {
        history.clear();
        try {
            String raw = getContext().getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
                    .getString(HISTORY_KEY, "");
            if (raw != null && raw.length() > 0) {
                JSONArray array = new JSONArray(raw);
                for (int i = 0; i < array.length() && history.size() < MAX_HISTORY; i++) {
                    String item = array.optString(i, "").trim();
                    if (item.length() == 0) continue;
                    boolean dup = false;
                    for (String old : history) {
                        if (old.equalsIgnoreCase(item)) { dup = true; break; }
                    }
                    if (!dup) history.add(item);
                }
            }
        } catch (Throwable ignored) {
            history.clear();
        }
    }

    private void saveHistory() {
        try {
            JSONArray array = new JSONArray();
            for (String item : history) array.put(item);
            getContext().getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(HISTORY_KEY, array.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void addHistory(String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) return;
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).equalsIgnoreCase(kw)) history.remove(i);
        }
        history.add(0, kw);
        while (history.size() > MAX_HISTORY) history.remove(history.size() - 1);
        saveHistory();
        if (resultsView != null) {
            resultsView.setHistory(history);
            // 正在输入时不清掉候选结果；空输入或下次打开时展示历史
            if (input != null && input.getText().length() == 0) showSearchHome();
        }
    }

    private void showSearchHome() {
        if (resultsView == null) return;
        if (history.isEmpty()) {
            resultsView.showIdle();
        } else {
            resultsView.setHistory(history);
            resultsView.showHistory();
        }
    }

    private void preview(final OnlineTrack track) {
        if (track == null) return;
        final String token = track.token;
        if (resultsView.isPreviewBusy(token) || !previewing.add(token)) return;
        resultsView.setPreviewState(token, SearchResultsView.PREVIEW_RESOLVING, null);
        Settings st = host.settings();
        if (st == null) st = new Settings(getContext());
        final Settings stRef = st;
        final OnlineSearch engine = new OnlineSearch(getContext());
        engine.setSettings(stRef);
        previewWorker.execute(() -> {
            OnlineTrack ready = track;
            if (!track.hasDirectUrl()) {
                try {
                    ready = engine.resolve(track, stRef.losslessFirst());
                } catch (final SourceException e) {
                    handler.post(() -> {
                        previewing.remove(token);
                        resultsView.setPreviewState(token, SearchResultsView.PREVIEW_FAILED, e.getMessage());
                    });
                    return;
                } catch (final Exception e) {
                    handler.post(() -> {
                        previewing.remove(token);
                        resultsView.setPreviewState(token, SearchResultsView.PREVIEW_FAILED,
                                "无法解析播放地址：网络请求失败");
                    });
                    return;
                }
            }
            if (!ready.hasDirectUrl()) {
                handler.post(() -> {
                    previewing.remove(token);
                    resultsView.setPreviewState(token, SearchResultsView.PREVIEW_FAILED, "没有获取到可播放地址");
                });
                return;
            }
            final OnlineTrack target = ready;
            handler.post(() -> {
                previewing.remove(token);
                PlayerService service = host.player();
                if (service == null) {
                    resultsView.setPreviewState(token, SearchResultsView.PREVIEW_FAILED, "播放服务未就绪");
                    return;
                }
                // 搜索点击播放：先写入最近播放，再以「最近播放」列表作为队列，
                // 后续按设定的播放顺序在最近播放里续播。
                host.onOnlinePlayed(target);
                List<Track> queue = host.recentQueue();
                int index = -1;
                for (int i = 0; i < queue.size(); i++) {
                    Track item = queue.get(i);
                    if (item.isOnline() && target.songName.equals(item.title)
                            && target.singers.equals(item.artist)) {
                        index = i;
                        break;
                    }
                }
                if (queue.isEmpty() || index < 0) {
                    Track online = new Track(-System.nanoTime(), 0L, target.songName,
                            target.singers, target.album, 0L, 0L, "", target.directUrl);
                    queue = new ArrayList<>();
                    queue.add(online);
                    index = 0;
                }
                long id = System.nanoTime();
                service.setQueue(queue, id);
                service.play(index, id);
                resultsView.setPreviewState(token, SearchResultsView.PREVIEW_PLAYING, null);
            });
        });
    }

    /** 搜索结果「下一首播放」：解析直链后插到当前曲目后面。 */
    private void enqueueNext(final OnlineTrack track) {
        if (track == null) return;
        final String token = track.token;
        if (!nexting.add(token)) return;
        Settings st = host.settings();
        if (st == null) st = new Settings(getContext());
        final Settings stRef = st;
        final OnlineSearch engine = new OnlineSearch(getContext());
        engine.setSettings(stRef);
        previewWorker.execute(() -> {
            OnlineTrack ready = track;
            if (!track.hasDirectUrl()) {
                try {
                    ready = engine.resolve(track, stRef.losslessFirst());
                } catch (final SourceException e) {
                    handler.post(() -> {
                        nexting.remove(token);
                        host.showToast(e.getMessage());
                    });
                    return;
                } catch (final Exception e) {
                    handler.post(() -> {
                        nexting.remove(token);
                        host.showToast("无法解析播放地址：网络请求失败");
                    });
                    return;
                }
            }
            if (!ready.hasDirectUrl()) {
                handler.post(() -> {
                    nexting.remove(token);
                    host.showToast("没有获取到可播放地址");
                });
                return;
            }
            final OnlineTrack target = ready;
            handler.post(() -> {
                nexting.remove(token);
                PlayerService service = host.player();
                if (service == null) {
                    host.showToast("播放服务未就绪");
                    return;
                }
                Track online = new Track(-System.nanoTime(), 0L, target.songName, target.singers,
                        target.album, 0L, 0L, "", target.directUrl);
                if (service.playNext(online)) {
                    host.showToast("已设为下一首：" + target.songName);
                } else {
                    host.showToast("当前歌曲已经在播放");
                }
            });
        });
    }

    private void download(final OnlineTrack track) {
        if (track == null) return;
        final String token = track.token;
        if (resultsView.isDone(token) || resultsView.isBusy(token) || !downloading.add(token)) return;
        resultsView.setDownloadState(token, SearchResultsView.DL_RESOLVING, 0, null);
        Settings st = host.settings();
        if (st == null) st = new Settings(getContext());
        final Settings stRef = st;
        final Downloader current = new Downloader();
        activeDownloads.add(current);
        current.setScanAfterDownload(stRef.scanAfterDownload());
        current.setOverwrite(stRef.overwriteExisting());
        final OnlineSearch engine = new OnlineSearch(getContext());
        engine.setSettings(stRef);

        worker.execute(() -> {
            if (current.isCancelled()) {
                handler.post(() -> activeDownloads.remove(current));
                return;
            }
            OnlineTrack ready = track;
            if (!track.hasDirectUrl()) {
                try {
                    ready = engine.resolve(track, stRef.losslessFirst());
                } catch (final SourceException e) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        downloading.remove(token);
                        if (!destroyed) resultsView.setDownloadState(token, SearchResultsView.DL_FAILED, 0, e.getMessage());
                    });
                    return;
                } catch (final Exception e) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        downloading.remove(token);
                        if (!destroyed) resultsView.setDownloadState(token, SearchResultsView.DL_FAILED, 0,
                                "无法解析播放地址：网络请求失败");
                    });
                    return;
                }
            }
            if (current.isCancelled()) {
                handler.post(() -> activeDownloads.remove(current));
                return;
            }
            if (!ready.hasDirectUrl()) {
                handler.post(() -> {
                    activeDownloads.remove(current);
                    downloading.remove(token);
                    if (!destroyed) resultsView.setDownloadState(token, SearchResultsView.DL_FAILED, 0, "没有获取到可播放地址");
                });
                return;
            }
            final OnlineTrack target = ready;
            current.download(getContext().getApplicationContext(), target, new Downloader.Callback() {
                @Override public void onProgress(final long done, final long total) {
                    final int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
                    handler.post(() -> {
                        if (!destroyed) resultsView.setDownloadState(token,
                                SearchResultsView.DL_DOWNLOADING, Math.max(0, pct), null);
                    });
                }
                @Override public void onDone(final File file, final String error) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        downloading.remove(token);
                        if (destroyed) return;
                        if (error != null && error.length() > 0) {
                            resultsView.setDownloadState(token, SearchResultsView.DL_FAILED, 0, error);
                        } else if (file != null) {
                            resultsView.setDownloadState(token, SearchResultsView.DL_DONE, 100, null);
                            host.onSearchDownloadDone();
                        } else {
                            resultsView.setDownloadState(token, SearchResultsView.DL_FAILED, 0, "下载已取消");
                        }
                    });
                }
            });
        });
    }

    public void destroy() {
        destroyed = true;
        searchGen++;
        if (search != null) search.cancel();
        for (Downloader d : new ArrayList<>(activeDownloads)) d.cancel();
        activeDownloads.clear();
        nexting.clear();
        worker.shutdownNow();
        previewWorker.shutdownNow();
        handler.removeCallbacksAndMessages(null);
    }

    // ------------------------------------------------------------------
    // Canvas 绘制：背景 + 顶栏 + 搜索框矩形/透明度/位移插值
    // ------------------------------------------------------------------
    private final class ChromeView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Typeface reg = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD);

        ChromeView(Context context) {
            super(context);
            setFocusable(false);
        }

        @Override protected void onDraw(Canvas c) {
            float prog = openAmount;
            if (prog <= 0.001f) return;
            int w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(BG);
            p.setAlpha(Math.min(255, Math.round(255f * prog)));
            c.drawRect(0, 0, w, h, p);
            p.setAlpha(255);

            float reveal = revealFor(prog);
            if (reveal > 0f) {
                int alpha = Math.min(255, Math.round(255f * reveal));
                float ty = (1f - reveal) * 10f * scale;
                c.save();
                c.translate(0f, ty);
                // 顶栏按钮：返回采用低调通透胶囊，搜索采用主色实心 CTA
                drawPill(c, backRect, alpha(TEXT, 0x0A), alpha(TEXT, 0x18), R_BTN * scale,
                        Math.max(1f, 1f * scale), alpha);
                drawCentered(c, "‹ 返回", (backRect.left + backRect.right) / 2f,
                        (backRect.top + backRect.bottom) / 2f + 9f * scale,
                        25f * scale, TEXT, reg, alpha);
                drawPill(c, searchRect, ACCENT, TRANSPARENT, R_BTN * scale,
                        0f, alpha);
                drawCentered(c, "搜索", (searchRect.left + searchRect.right) / 2f,
                        (searchRect.top + searchRect.bottom) / 2f + 9f * scale,
                        26f * scale, ACCENT_DK, bold, alpha);
                c.restore();
            }

            // 搜索框：从左上窄胶囊 Rect 平滑插值到全屏顶部宽输入框 Rect（展开后呈现青绿焦点环）
            float t = Math.max(0f, Math.min(1f, prog));
            float ol = morphOrigin.width() > 0 ? morphOrigin.left : inputRect.left;
            float ot = morphOrigin.height() > 0 ? morphOrigin.top : inputRect.top;
            float or = morphOrigin.width() > 0 ? morphOrigin.right : inputRect.right;
            float ob = morphOrigin.height() > 0 ? morphOrigin.bottom : inputRect.bottom;
            float bl = ol + (inputRect.left - ol) * t;
            float bt = ot + (inputRect.top - ot) * t;
            float br = or + (inputRect.right - or) * t;
            float bb = ob + (inputRect.bottom - ob) * t;
            float radius = Math.min((bb - bt) / 2f, (br - bl) / 2f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(SURFACE);
            c.drawRoundRect(bl, bt, br, bb, radius, radius, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, (prog > 0.7f ? 1.5f : 1.2f) * scale));
            p.setColor(prog > 0.7f ? alpha(ACCENT, 0x55) : alpha(TEXT, 0x1A));
            c.drawRoundRect(bl, bt, br, bb, radius, radius, p);
            p.setStyle(Paint.Style.FILL);
            float cy = (bt + bb) / 2f;

            // 窄胶囊内容（放大镜 + 搜索在线音乐）随展开淡出
            float capAlpha = 1f - smooth((prog - 0.05f) / 0.45f);
            if (capAlpha > 0.01f) {
                int a = Math.min(255, Math.round(255f * capAlpha));
                tp.setTextSize(23f * scale);
                tp.setTypeface(reg);
                float tw = tp.measureText("搜索在线音乐");
                float iconR = 13f * scale, gap = 10f * scale;
                float gw = iconR * 2f + gap + tw;
                float gl = (bl + br) / 2f - gw / 2f;
                drawSearchIcon(c, gl + iconR, cy, iconR, alpha(ACCENT, 0xCC), a);
                drawText(c, "搜索在线音乐", gl + iconR * 2f + gap, cy + 8f * scale,
                        23f * scale, MUTED, reg, a);
            }
            // 宽输入框占位文字「输入歌名 / 歌手」随展开淡入
            float hintAlpha = hasText ? 0f : smooth((prog - 0.35f) / 0.30f);
            if (hintAlpha > 0.01f) {
                int a = Math.min(255, Math.round(255f * hintAlpha));
                drawText(c, "输入歌名 / 歌手", inputRect.left + 24f * scale, cy + 10f * scale,
                        29f * scale, MUTED, reg, a);
            }
        }

        private void drawPill(Canvas c, RectF r, int fill, int stroke, float radius,
                              float strokeW, int alpha) {
            int fa = ((fill >>> 24) * alpha) / 255;
            if (fa > 0) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(fill);
                p.setAlpha(fa);
                c.drawRoundRect(r.left, r.top, r.right, r.bottom, radius, radius, p);
            }
            int sa = ((stroke >>> 24) * alpha) / 255;
            if (strokeW > 0f && sa > 0) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(strokeW);
                p.setColor(stroke);
                p.setAlpha(sa);
                c.drawRoundRect(r.left, r.top, r.right, r.bottom, radius, radius, p);
            }
            p.setAlpha(255);
        }

        private void drawSearchIcon(Canvas c, float cx, float cy, float r, int color, int alpha) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.4f * scale);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(color);
            p.setAlpha(alpha);
            c.drawCircle(cx - r * 0.15f, cy - r * 0.15f, r * 0.62f, p);
            c.drawLine(cx + r * 0.32f, cy + r * 0.32f, cx + r * 0.9f, cy + r * 0.9f, p);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setAlpha(255);
            p.setStyle(Paint.Style.FILL);
        }

        private void drawText(Canvas c, String value, float x, float baseline, float size,
                              int color, Typeface tf, int alpha) {
            tp.setTextSize(size);
            tp.setTypeface(tf);
            tp.setColor(color);
            tp.setAlpha(alpha);
            c.drawText(value, x, baseline, tp);
            tp.setAlpha(255);
        }

        private void drawCentered(Canvas c, String value, float cx, float baseline, float size,
                                  int color, Typeface tf, int alpha) {
            tp.setTextSize(size);
            tp.setTypeface(tf);
            float w = tp.measureText(value);
            drawText(c, value, cx - w / 2f, baseline, size, color, tf, alpha);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!interactive || openAmount < 0.999f) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                float x = event.getX(), y = event.getY();
                if (backRect.contains(x, y)) {
                    host.onSearchBackRequested();
                    return true;
                }
                if (searchRect.contains(x, y)) {
                    doSearch();
                    return true;
                }
            }
            return true;
        }
    }

    private static float smooth(float x) {
        float t = Math.max(0f, Math.min(1f, x));
        return t * t * (3f - 2f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
