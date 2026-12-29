package com.duan.lynkmusic;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity implements MusicLibrary.Listener,
        PlayerService.Listener, ServiceConnection {
    private static final long SEARCH_ANIM_MS = 300L;
    private MusicLibrary library;
    private PlayerView view;
    private FrameLayout mainRoot;
    private SearchOverlay searchOverlay;
    private boolean searchOpen;
    private boolean searchAnimating;
    private boolean searchOpening;
    private long searchAnimStart;
    private PlayerService player;
    private boolean bound;
    private final Handler handler = new Handler();
    /** 在线搜索/下载统一用单线程执行器，避免并发打爆后端。 */
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "lynk-online");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
    /** 在线试听解析单独一条线程，避免被正在进行的下载任务堵住。 */
    private final java.util.concurrent.ExecutorService previewWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "lynk-preview");
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
    private final java.util.Set<Downloader> activeDownloads = new java.util.HashSet<>();
    private Settings settings;
    private Library favorites;
    private boolean disclaimerShowing;
    private boolean initialScanDone;
    private SettingsView settingsPage;
    private boolean settingsPageShown;
    private boolean resumedOnce;
    private int currentSafeTop = 112;
    private int currentSafeBottom = 160;
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            // 搜索页完全展开时底层主界面不可见，无需刷新（回到主界面时再同步一次）。
            if (player != null && player.isPlaying() && !searchOpen && !searchAnimating) view.tick();
            handler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 键盘弹出时不要让系统调整窗口，界面保持原位
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        library = new MusicLibrary(this);
        settings = new Settings(this);
        favorites = new Library(this);
        view = new PlayerView(this, library, favorites, new PlayerView.Actions() {
            @Override public PlayerService player() { return player; }
            @Override public void refresh() {
                if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, 9);
                } else library.refresh();
            }
            @Override public void select(List<Track> tracks, int index) {
                if (player == null) return;
                long id = System.nanoTime();
                player.setQueue(tracks, id);
                player.play(index, id);
            }
            @Override public void playNext(Track track) {
                if (player == null || track == null) return;
                if (player.playNext(track)) toast("已设为下一首：" + track.displayTitle());
            }
            @Override public void resetQueue() {
                if (player != null) player.useFullLibrary(library.getTracks());
            }
            @Override public void searchOnline(String keyword) { openSearchPage(); }
            @Override public void downloadOnline(OnlineTrack track) { startDownload(track); }
            @Override public void previewOnline(OnlineTrack track) { preview(track); }
            @Override public void cancelOnline() { cancelOnlineWork(); }
            @Override public void editServer() { showAbout(); }
            @Override public void clearTempCache() { Downloader.clearTemp(); }
            @Override public void uninstall() { uninstallSelf(); }
            @Override public void openSettings() { showSettings(); }
            @Override public void deleteLocal(Track track) { deleteLocalFile(track); }
        });
        mainRoot = new FrameLayout(this);
        mainRoot.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        searchOverlay = new SearchOverlay(this, new SearchOverlay.Host() {
            @Override public PlayerService player() { return player; }
            @Override public Settings settings() { return settings; }
            @Override public void onSearchBackRequested() { closeSearchPage(); }
            @Override public void onSearchDownloadDone() { if (library != null) library.refresh(); }
            @Override public void onOnlinePlayed(OnlineTrack track) {
                if (view != null) view.recordOnlineRecent(track);
            }
            @Override public List<Track> recentQueue() {
                return view == null ? new java.util.ArrayList<Track>() : view.recentTracks();
            }
            @Override public void showToast(String message) {
                if (!isFinishing() && !isDestroyed()) toast(message);
            }
        });
        mainRoot.addView(searchOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        library.addListener(this);
        view.applySettings(settings);
        attachInsetsListener();
        handler.post(clock);
        // 未同意当前版本协议：只显示协议页，不启动播放服务、不扫描曲库、不发起网络请求。
        if (settings.consentVersion() < Policies.CONSENT_VERSION) {
            showDisclaimer(false);
            return;
        }
        // 调试入口：adb shell am start -n com.duan.lynkmusic/.MainActivity -e open settings
        if (state == null && getIntent() != null
                && "settings".equals(getIntent().getStringExtra("open"))) {
            initialScanDone = true;
            showSettings();
            ensureServiceStarted();
            return;
        }
        setContentView(mainRoot);
        // 必须在 setContentView 之后：装饰视图还没挂上时 getInsetsController() 返回 null，
        // 直接调会 NPE 崩在 onCreate 里（已在真机上复现）。
        mainRoot.post(this::applyImmersive);
        startInitialScanIfNeeded();
    }

    private boolean hasConsent() {
        return settings != null && settings.consentVersion() >= Policies.CONSENT_VERSION;
    }

    private void startInitialScanIfNeeded() {
        if (initialScanDone || settings == null) return;
        initialScanDone = true;
        if (settings.autoScan()) view.refresh();
    }

    private void ensureServiceStarted() {
        // 先 startService 再 bindService：只 bind 的话 onStop 里 unbind 会直接销毁服务，
        // 退出界面就断播。startService 让服务独立存活，bind 只用来拿回引用。
        startService(new Intent(this, PlayerService.class));
        if (!bound) {
            bindService(new Intent(this, PlayerService.class), this, Context.BIND_AUTO_CREATE);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (hasConsent()) ensureServiceStarted();
    }

    @Override protected void onResume() {
        super.onResume();
        if (view != null) view.setKeepScreenOn(true);
        applyImmersive();
        boolean returnVisit = resumedOnce;
        resumedOnce = true;
        // 从搜索页下载或其它页面返回时自动刷新曲库，新歌立刻出现（同时兼顾 U 盘插拔）。
        if (returnVisit && hasConsent() && initialScanDone && settings != null
                && settings.autoScan()) {
            library.refresh();
        }
    }

    @Override public void onBackPressed() {
        if (searchAnimating) return; // 动画期间禁止重复触发
        if (searchOpen) {
            closeSearchPage();
            return;
        }
        // 已同意后从「关于」重读协议：返回键回到主界面，而不是直接退出 App。
        if (disclaimerShowing) {
            if (hasConsent()) {
                enterApp();
            } else {
                super.onBackPressed();
            }
            return;
        }
        // 设置页内返回键回到主界面。
        if (settingsPageShown) {
            enterApp();
            return;
        }
        super.onBackPressed();
    }

    /**
     * 系统栏占位处理。
     *
     * 这台车机有两个始终置顶的系统覆盖层（uid=10003，普通应用动不了）：
     *   com.geely.statusbar  顶部 Main_StatusBar 约 170px
     *   com.geely.dockbar    底部 csd-Dock      约 150px
     *
     * 之前的 FLAG_LAYOUT_NO_LIMITS 会把内容铺到物理屏幕边缘，
     * 结果被这两个系统栏压住，底部播放控件完全点不到。
     * 现在改为：不隐藏任何系统栏，内容只画在它们之间的安全区内。
     */
    private void applyImmersive() {
        Window window = getWindow();
        // 清掉会让内容顶到物理边缘的标志
        window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        // 让 DecorView 按系统栏真实占位来布局，而不是被内容覆盖
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(true);
        }
        // 状态栏/导航栏底色与界面一致，避免出现突兀的黑条
        window.setStatusBarColor(UiTheme.BG);
        window.setNavigationBarColor(UiTheme.BG);
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        bound = true;
        player = ((PlayerService.Binder) binder).service();
        player.attach(library, this);
        if (view != null) view.tick();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        bound = false;
        if (player != null) player.detach(this);
        player = null;
        if (view != null) view.invalidate();
    }

    @Override public void onLibraryChanged(List<Track> tracks, boolean loading, String error) {
        // 旧版本用 MediaStore id 做喜欢/最近/歌单 key，曲库刷新后 id 会变；
        // 这里统一迁移为「路径+大小+时长」稳定 key，并把旧数据搬过去。
        if (favorites != null && tracks != null && !tracks.isEmpty()) {
            favorites.migrateLocalKeys(tracks);
        }
        if (player != null) player.adopt(tracks);
        if (view != null) view.updateLibrary(tracks, loading, error);
    }

    @Override public void onPlayerChanged() { if (view != null) view.tick(); }

    // ------------------------------------------------------------------
    // 在线搜索 / 试听 / 下载
    // ------------------------------------------------------------------
    /** 打开全屏搜索页：300ms 缓出 Canvas 过渡动画（窄胶囊拉伸下移 + 主界面元素散开）。 */
    private void openSearchPage() {
        if (settings != null && !settings.onlineEnabled()) {
            toast("在线音乐已在设置中关闭");
            return;
        }
        if (searchOpen || searchAnimating || searchOverlay == null || view == null) return;
        RectF origin = new RectF();
        view.getHeaderSearchRect(origin);
        searchOverlay.prepareOpen(origin);
        searchOverlay.setOpenAmount(0f);
        searchOverlay.setVisibility(View.VISIBLE);
        view.setEnabled(false);
        searchOpen = true;
        searchAnimating = true;
        searchOpening = true;
        searchAnimStart = SystemClock.uptimeMillis();
        view.setSearchMorph(0f);
        mainRoot.postOnAnimation(searchAnimTick);
    }

    private void closeSearchPage() {
        if (searchAnimating || !searchOpen || searchOverlay == null) return;
        searchOpen = false;
        searchAnimating = true;
        searchOpening = false;
        searchAnimStart = SystemClock.uptimeMillis();
        searchOverlay.beginClose();
        mainRoot.postOnAnimation(searchAnimTick);
    }

    private final Runnable searchAnimTick = new Runnable() {
        @Override public void run() {
            if (!searchAnimating || mainRoot == null) return;
            long elapsed = SystemClock.uptimeMillis() - searchAnimStart;
            float raw = Math.max(0f, Math.min(1f, elapsed / (float) SEARCH_ANIM_MS));
            // 约 300ms 缓出曲线（easeOutCubic）：搜索框 Rect 位置/尺寸 + 透明度 + 位移 Canvas 插值
            float eased = 1f - (1f - raw) * (1f - raw) * (1f - raw);
            float p = searchOpening ? eased : 1f - eased;
            if (view != null) view.setSearchMorph(p);
            if (searchOverlay != null) searchOverlay.setOpenAmount(p);
            if (raw >= 1f) {
                searchAnimating = false;
                if (searchOpening) {
                    searchOpen = true;
                    searchOverlay.finishOpen();
                } else {
                    searchOpen = false;
                    searchOverlay.finishClose();
                    if (view != null) {
                        view.setSearchMorph(0f);
                        view.setEnabled(true);
                        view.tick();
                        view.invalidate();
                    }
                }
            } else {
                mainRoot.postOnAnimation(this);
            }
        }
    };

    /** 点行 = 流式试听。搜索阶段只拿到元数据，这里先解析直链（失败自动切源）再播。 */
    private void preview(final OnlineTrack track) {
        if (player == null || track == null) return;
        if (track.hasDirectUrl()) {
            playOnline(track);
            return;
        }
        final OnlineSearch engine = new OnlineSearch(this);
        engine.setSettings(settings);
        previewWorker.execute(() -> {
            try {
                final OnlineTrack ready = engine.resolve(track, settings.losslessFirst());
                handler.post(() -> playOnline(ready));
            } catch (final SourceException e) {
                handler.post(() -> toast(e.getMessage()));
            } catch (final Exception e) {
                handler.post(() -> toast("无法播放：网络请求失败"));
            }
        });
    }

    private void playOnline(OnlineTrack track) {
        if (player == null || track == null || !track.hasDirectUrl()) return;
        if (view != null) view.recordOnlineRecent(track);
        java.util.List<Track> queue = view == null
                ? new java.util.ArrayList<Track>() : view.recentTracks();
        int index = -1;
        for (int i = 0; i < queue.size(); i++) {
            Track item = queue.get(i);
            if (item.isOnline() && track.songName.equals(item.title)
                    && track.singers.equals(item.artist)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            Track online = new Track(-System.nanoTime(), 0L, track.songName, track.singers,
                    track.album, 0L, 0L, "", track.directUrl);
            queue = new java.util.ArrayList<>();
            queue.add(online);
            index = 0;
        }
        long id = System.nanoTime();
        player.setQueue(queue, id);
        player.play(index, id);
    }

    private void startDownload(final OnlineTrack track) {
        if (track == null) return;
        toast("开始下载：" + track.songName + " - " + track.singers);
        final Downloader current = new Downloader();
        activeDownloads.add(current);
        current.setScanAfterDownload(settings.scanAfterDownload());
        current.setOverwrite(settings.overwriteExisting());
        final OnlineSearch engine = new OnlineSearch(this);
        engine.setSettings(settings);
        worker.execute(() -> {
            if (current.isCancelled()) {
                handler.post(() -> activeDownloads.remove(current));
                return;
            }
            OnlineTrack ready = track;
            if (!track.hasDirectUrl()) {
                try {
                    ready = engine.resolve(track, settings.losslessFirst());
                } catch (final SourceException e) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        if (!isFinishing() && !isDestroyed()) toast("下载失败：" + e.getMessage());
                    });
                    return;
                } catch (final Exception e) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        if (!isFinishing() && !isDestroyed()) toast("下载失败：无法解析播放地址");
                    });
                    return;
                }
            }
            if (current.isCancelled()) {
                handler.post(() -> activeDownloads.remove(current));
                return;
            }
            final OnlineTrack target = ready;
            current.download(getApplicationContext(), target, new Downloader.Callback() {
                @Override public void onProgress(final long done, final long total) { }
                @Override public void onDone(final java.io.File file, final String error) {
                    handler.post(() -> {
                        activeDownloads.remove(current);
                        if (isFinishing() || isDestroyed()) return;
                        if (error.isEmpty()) {
                            toast("下载完成：" + (file == null ? track.songName : file.getName()));
                            // 下载成功后刷新本地曲库，新歌立刻出现在「本地」里。
                            library.refresh();
                            if (settingsPage != null) settingsPage.refreshStorageStats();
                        } else if (error.length() > 0) {
                            toast("下载失败：" + error);
                        }
                    });
                }
            });
        });
    }

    private void cancelOnlineWork() {
        for (Downloader d : new java.util.ArrayList<>(activeDownloads)) d.cancel();
        activeDownloads.clear();
    }

    /** 长按标题区 = 重新阅读免责声明与项目说明。 */
    void showAbout() {
        showDisclaimer(true);
    }

    /**
     * 首次启动的全屏免责声明。
     * 用自绘 View 覆盖整个界面，而不是系统 AlertDialog —— 车机 2560×1600 上
     * Dialog 只占中间一小块、字号也小，看不清。未点同意进不了主界面。
     */
    private void showDisclaimer(final boolean canDismiss) {
        if (isFinishing()) return;
        final DisclaimerView page = new DisclaimerView(this, new DisclaimerView.Actions() {
            @Override public void onAgree() {
                if (!canDismiss) {
                    settings.saveConsentVersion(Policies.CONSENT_VERSION);
                    enterApp();
                } else {
                    disclaimerShowing = false;
                    enterApp();
                }
            }
            @Override public void onDecline() {
                if (canDismiss) return;
                finish();
            }
            @Override public void openUrl(String url) {
                openExternalUrl(url);
            }
        }, canDismiss);
        if (canDismiss) {
            // 已同意后再查看：给一个返回手势
            page.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    enterApp();
                    return true;
                }
                return false;
            });
        }
        setContentView(page);
        disclaimerShowing = true;
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            toast("无法打开链接：" + url);
        }
    }

    /** 进入主界面。 */
    private void enterApp() {
        if (view == null) return;
        boolean firstEnter = disclaimerShowing;
        disclaimerShowing = false;
        settingsPageShown = false;
        if (firstEnter && settings != null) {
            // 依设置打开默认视图（只在首次进入时应用，避免从设置返回时跳视图）
            int dv = settings.defaultView();
            if (dv == 1) view.showLiked();
            else if (dv == 2) view.showPlaylists();
            else view.showLocal();
        }
        setContentView(mainRoot);
        mainRoot.post(this::applyImmersive);
        // 首次同意协议后才启动播放服务和自动扫描曲库
        if (hasConsent()) ensureServiceStarted();
        startInitialScanIfNeeded();
        // 主界面淡入，与设置页的退场衔接
        view.setAlpha(0f);
        view.animate().alpha(1f).setDuration(180).start();
        view.invalidate();
    }

    /**
     * 读取系统栏真实高度并下发给界面。
     *
     * 车机顶部 Main_StatusBar 与底部 csd-Dock 始终置顶且无法被应用隐藏，
     * 这里拿到它们的实际 inset，让自绘界面只在其间的安全区绘制。
     */
    private void attachInsetsListener() {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            // Android 11 以下用 getGlobalVisibleRect 估算，兜底交给 View 里的默认值
            return;
        }
        View decor = getWindow().getDecorView();
        decor.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars()
                            | android.view.WindowInsets.Type.displayCutout());
            int top = bars.top;
            int bottom = bars.bottom;
            // 若系统没报 dock 的高度（它在 WindowInsets 之外），用实测值兜底
            if (bottom < 60) bottom = 160;
            if (top < 60) top = 112;
            currentSafeTop = top;
            currentSafeBottom = bottom;
            if (view != null) view.setSafeInsets(top, bottom);
            settingsViewInsets(top, bottom);
            return insets;
        });
        decor.requestApplyInsets();
    }

    private void settingsViewInsets(int top, int bottom) {
        if (settingsPage != null) settingsPage.setSafeInsets(top, bottom);
    }

    // ------------------------------------------------------------------
    // 设置页
    // ------------------------------------------------------------------
    private void showSettings() {
        if (isFinishing()) return;
        final SettingsView page = new SettingsView(this, new SettingsView.Host() {
            @Override public Settings settings() { return settings; }
            @Override public void onCloseSettings() { enterApp(); }
            @Override public void onClearTemp() {
                int n = Downloader.clearTemp();
                toast("已清空缓存，共 " + n + " 个文件");
            }
            @Override public void onClearDownloads() {
                confirm("清空下载目录", "会删除 Download/Music 里全部歌曲，此操作不可恢复。", () -> {
                    int n = deleteContents(Downloader.targetDir());
                    toast("已删除 " + n + " 个文件");
                    library.refresh();
                    if (settingsPage != null) settingsPage.refreshStorageStats();
                });
            }
            @Override public void onUninstall() {
                confirm("卸载本软件",
                        "将先删除 Download/Music 里的歌曲、MusicTemp 里的缓存，以及喜欢与歌单记录，"
                                + "然后打开系统卸载界面。", () -> uninstallSelf());
            }
            @Override public void onOpenDownloadDir() {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(android.net.Uri.parse(
                            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FMusic"),
                            "resource/folder");
                    startActivity(i);
                } catch (Exception e) {
                    toast("系统没有可用的文件管理器，路径：" + Downloader.targetDir().getAbsolutePath());
                }
            }
            @Override public void onAbout() { showDisclaimer(true); }
            @Override public void openUrl(String url) { openExternalUrl(url); }
            @Override public void openSupport() {
                try {
                    startActivity(new Intent(MainActivity.this, SupportActivity.class));
                } catch (Exception e) {
                    toast("无法打开赞赏页");
                }
            }
            @Override public void onSettingsChanged() {
                // 设置改动后立刻生效：重新应用窗口标志 + 让主界面重算布局
                applyImmersive();
                if (view != null) {
                    view.applySettings(settings);
                    view.invalidate();
                }
            }
        });
        settingsPage = page;
        settingsPageShown = true;
        page.setSafeInsets(currentSafeTop, currentSafeBottom);
        setContentView(page);
        // 设置页入场动画：淡入 + 轻微上移，避免生硬切换
        page.setAlpha(0f);
        page.setTranslationY(24 * getResources().getDisplayMetrics().density);
        page.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
    }

    /**
     * 删除本地音乐文件。
     *
     * 删文件 + 从 MediaStore 移除记录 + 刷新曲库，
     * 三步都做才算干净，否则列表里还会残留条目。
     */
    private void deleteLocalFile(final Track track) {
        if (track == null) return;
        boolean ok = false;
        try {
            java.io.File f = new java.io.File(track.path);
            if (f.exists()) ok = f.delete();
        } catch (Exception ignored) { }

        // 从媒体库移除
        try {
            getContentResolver().delete(track.uri, null, null);
        } catch (Exception ignored) { }

        if (ok) {
            toast("已删除：" + track.displayTitle());
        } else {
            toast("删除失败，文件可能已被移除");
        }
        library.refresh();
    }

    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** 危险操作的二次确认。 */
    private void confirm(String title, String message, Runnable onYes) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("确定", (d, w) -> onYes.run())
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 卸载自己。
     *
     * 应用没有 root、也不是 Device Owner，普通应用无权静默卸载自身，
     * 所以流程是：先删掉自己产生的内容（下载的歌、缓存、喜欢与歌单记录），
     * 再拉起系统卸载界面由系统确认移除本体。
     * 这样用户点一次就能完成，且清理由本应用负责，系统的卸载不会留下孤儿文件。
     */
    private void uninstallSelf() {
        // 1) 停掉播放与在线任务，避免文件句柄占用导致删不掉
        cancelOnlineWork();
        try {
            if (player != null) player.pause();
        } catch (Exception ignored) { }

        // 2) 清理下载目录与缓存目录
        deleteContents(Downloader.targetDir());
        deleteContents(Downloader.tempDir());

        // 3) 清理喜欢 / 歌单等记录
        try {
            getSharedPreferences("library", MODE_PRIVATE).edit().clear().commit();
        } catch (Exception ignored) { }

        // 4) 拉起系统卸载界面
        boolean launched = false;
        try {
            Intent intent = new Intent(Intent.ACTION_DELETE);
            intent.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            launched = true;
        } catch (Exception ignored) { }

        if (!launched) {
            // 部分车机没有卸载界面，退回到应用详情页
            try {
                Intent fallback = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                fallback.setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(fallback);
            } catch (Exception ignored) { }
        }
    }

    /** 删除目录下的所有内容，保留目录本身。返回删除的文件数。 */
    private static int deleteContents(java.io.File dir) {
        if (dir == null || !dir.exists()) return 0;
        java.io.File[] files = dir.listFiles();
        if (files == null) return 0;
        int n = 0;
        for (java.io.File f : files) {
            if (f.isDirectory()) {
                n += deleteContents(f);
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            } else {
                if (f.delete()) n++;
            }
        }
        return n;
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == 9 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) library.refresh();
        else if (requestCode == 9) view.permissionDenied();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && player != null) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: player.toggle(); return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY: player.play(); return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE: player.pause(); return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT: player.next(); return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: player.previous(); return true;
                default: break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override protected void onStop() {
        if (bound) {
            if (player != null) player.detach(this);
            unbindService(this);
            bound = false;
            player = null;
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (mainRoot != null) mainRoot.removeCallbacks(searchAnimTick);
        searchAnimating = false;
        if (searchOverlay != null) searchOverlay.destroy();
        cancelOnlineWork();
        if (favorites != null) favorites.destroy();
        worker.shutdownNow();
        previewWorker.shutdownNow();
        library.removeListener(this);
        library.destroy();
        view.destroy();
        super.onDestroy();
    }
}
