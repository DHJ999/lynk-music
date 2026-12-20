package com.duan.lynkmusic;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity implements MusicLibrary.Listener,
        PlayerService.Listener, ServiceConnection {
    private MusicLibrary library;
    private PlayerView view;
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
    private OnlineSearch search;
    private Downloader downloader;
    private Settings settings;
    private Library favorites;
    private boolean disclaimerShowing;
    private SettingsView settingsPage;
    private int currentSafeTop = 112;
    private int currentSafeBottom = 160;
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (player != null && player.isPlaying()) view.tick();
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
        library.addListener(this);
        // 依设置决定是否自动扫描
        if (settings.autoScan()) view.refresh();
        view.applySettings(settings);
        attachInsetsListener();
        handler.post(clock);
        // 调试入口：adb shell am start -n com.duan.lynkmusic/.MainActivity -e open settings
        if (state == null && getIntent() != null
                && "settings".equals(getIntent().getStringExtra("open"))) {
            showSettings();
            return;
        }
        // 未同意免责声明：直接铺全屏声明页，主界面根本不显示。
        if (!settings.agreed()) {
            showDisclaimer(false);
        } else {
            setContentView(view);
            // 必须在 setContentView 之后：装饰视图还没挂上时 getInsetsController() 返回 null，
            // 直接调会 NPE 崩在 onCreate 里（已在真机上复现）。
            view.post(this::applyImmersive);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        // 先 startService 再 bindService：只 bind 的话 onStop 里 unbind 会直接销毁服务，
        // 退出界面就断播。startService 让服务独立存活，bind 只用来拿回引用。
        startService(new Intent(this, PlayerService.class));
        bindService(new Intent(this, PlayerService.class), this, Context.BIND_AUTO_CREATE);
    }

    @Override protected void onResume() {
        super.onResume();
        if (view != null) view.setKeepScreenOn(true);
        applyImmersive();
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
        window.setStatusBarColor(0xFF0A0E14);
        window.setNavigationBarColor(0xFF0A0E14);
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        bound = true;
        player = ((PlayerService.Binder) binder).service();
        player.attach(library, this);
        if (view != null) view.invalidate();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        bound = false;
        if (player != null) player.detach(this);
        player = null;
        if (view != null) view.invalidate();
    }

    @Override public void onLibraryChanged(List<Track> tracks, boolean loading, String error) {
        if (player != null) player.adopt(tracks);
        if (view != null) view.updateLibrary(tracks, loading, error);
    }

    @Override public void onPlayerChanged() { if (view != null) view.invalidate(); }

    // ------------------------------------------------------------------
    // 在线搜索 / 试听 / 下载
    // ------------------------------------------------------------------
    /** 打开独立搜索页。 */
    private void openSearchPage() {
        try {
            startActivity(new android.content.Intent(this, SearchActivity.class));
        } catch (Exception e) {
            toast("无法打开搜索页");
        }
    }

    private void startOnlineSearch(final String keyword) {
        final String trimmed = keyword == null ? "" : keyword.trim();
        if (trimmed.length() == 0) return;
        cancelOnlineWork();
        view.onlineStart(trimmed);
        search = new OnlineSearch();
        search.setSettings(settings);
        final OnlineSearch current = search;
        worker.execute(() -> current.search(trimmed, new OnlineSearch.Callback() {
            @Override public void onItem(final OnlineTrack track) {
                handler.post(() -> view.onlineAppend(track));
            }
            @Override public void onDone(final int total, final String error) {
                handler.post(() -> view.onlineFinish(total, error));
            }
        }));
    }

    /** 点行 = 流式试听。车机直接播音频直链。 */
    private void preview(final OnlineTrack track) {
        if (player == null || !track.hasDirectUrl()) return;
        Track online = new Track(-System.nanoTime(), 0L, track.songName, track.singers,
                track.album, 0L, 0L, "", track.directUrl);
        java.util.List<Track> single = new java.util.ArrayList<>();
        single.add(online);
        long id = System.nanoTime();
        player.setQueue(single, id);
        player.play(0, id);
    }

    private void startDownload(final OnlineTrack track) {
        if (!track.hasDirectUrl()) return;
        final String key = track.token;
        view.downloadStart(key);
        downloader = new Downloader();
        final Downloader current = downloader;
        current.setScanAfterDownload(settings.scanAfterDownload());
        current.setOverwrite(settings.overwriteExisting());
        worker.execute(() -> current.download(getApplicationContext(), track, new Downloader.Callback() {
            @Override public void onProgress(final long done, final long total) {
                handler.post(() -> view.downloadProgress(key, done, total));
            }
            @Override public void onDone(final java.io.File file, final String error) {
                handler.post(() -> {
                    view.downloadFinish(key, error.isEmpty(), error);
                    if (error.isEmpty()) {
                        // 下载成功后刷新本地曲库，新歌立刻出现在「本地」里。
                        library.refresh();
                    }
                });
            }
        }));
    }

    private void cancelOnlineWork() {
        if (search != null) { search.cancel(); search = null; }
        if (downloader != null) { downloader.cancel(); downloader = null; }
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
                settings.saveAgreed(true);
                if (!canDismiss) enterApp();
            }
            @Override public void onDecline() {
                if (canDismiss) return;
                finish();
            }
        });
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

    /** 进入主界面。 */
    private void enterApp() {
        if (view == null) return;
        boolean firstEnter = disclaimerShowing;
        disclaimerShowing = false;
        if (firstEnter && settings != null) {
            // 依设置打开默认视图（只在首次进入时应用，避免从设置返回时跳视图）
            int dv = settings.defaultView();
            if (dv == 1) view.showLiked();
            else if (dv == 2) view.showPlaylists();
            else view.showLocal();
        }
        setContentView(view);
        view.post(this::applyImmersive);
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
        int removed = 0;
        removed += deleteContents(Downloader.targetDir());
        removed += deleteContents(Downloader.tempDir());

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
                case KeyEvent.KEYCODE_MEDIA_PLAY: player.toggle(); return true;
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
        cancelOnlineWork();
        worker.shutdownNow();
        library.removeListener(this);
        library.destroy();
        view.destroy();
        super.onDestroy();
    }
}
