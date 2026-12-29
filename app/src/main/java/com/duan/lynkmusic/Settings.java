package com.duan.lynkmusic;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 用户可见设置 + 播放记忆。
 *
 * 分三类：
 *   1) 播放状态（上次曲目、位置、随机/循环）
 *   2) 用户偏好（音质、搜索条数、界面、Dock 留白等）
 *   3) 一次性状态（是否已同意免责声明）
 */
public final class Settings {
    private static final String FILE = "player";
    private final SharedPreferences prefs;

    public Settings(Context context) {
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---------------- 播放状态 ----------------
    public long lastTrack() { return prefs.getLong("track", -1); }
    public int lastPosition() { return prefs.getInt("position", 0); }
    /** 播放模式：0=顺序 1=列表循环 2=单曲循环 3=随机。 */
    public int playMode() { return prefs.getInt("play_mode", 0); }

    public void save(long track, int position, int playMode) {
        prefs.edit().putLong("track", track).putInt("position", position)
                .putInt("play_mode", playMode).apply();
    }

    // ---------------- 免责声明 / 协议版本 ----------------
    public boolean agreed() { return consentVersion() >= Policies.CONSENT_VERSION; }
    public void saveAgreed(boolean value) {
        if (value) saveConsentVersion(Policies.CONSENT_VERSION);
        else prefs.edit().remove("consent_version").putBoolean("agreed", false).apply();
    }
    /** 已同意的协议版本；0 表示未同意或旧版协议。 */
    public int consentVersion() { return prefs.getInt("consent_version", 0); }
    public void saveConsentVersion(int version) {
        prefs.edit().putInt("consent_version", version).putBoolean("agreed", version > 0).apply();
    }

    // ---------------- 搜索 ----------------
    /** 每个音源取多少条结果。条数越多越慢。 */
    public int searchCount() { return prefs.getInt("search_count", 8); }
    public void setSearchCount(int v) { prefs.edit().putInt("search_count", v).apply(); }

    /** 优先无损。关掉则优先较小的 mp3。 */
    public boolean losslessFirst() { return prefs.getBoolean("lossless", true); }
    public void setLosslessFirst(boolean v) { prefs.edit().putBoolean("lossless", v).apply(); }

    /** 在线音乐总开关（可选模块：关闭后不显示在线搜索入口）。 */
    public boolean onlineEnabled() { return prefs.getBoolean("online_enabled", true); }
    public void setOnlineEnabled(boolean v) { prefs.edit().putBoolean("online_enabled", v).apply(); }

    /** 网易云音源开关。 */
    public boolean sourceNetease() { return prefs.getBoolean("src_netease", true); }
    public void setSourceNetease(boolean v) { prefs.edit().putBoolean("src_netease", v).apply(); }

    /** 酷我音源开关。 */
    public boolean sourceKuwo() { return prefs.getBoolean("src_kuwo", true); }
    public void setSourceKuwo(boolean v) { prefs.edit().putBoolean("src_kuwo", v).apply(); }

    /** QQ 音乐音源开关。 */
    public boolean sourceQq() { return prefs.getBoolean("src_qq", true); }
    public void setSourceQq(boolean v) { prefs.edit().putBoolean("src_qq", v).apply(); }

    /** 酷狗音源开关。 */
    public boolean sourceKugou() { return prefs.getBoolean("src_kugou", true); }
    public void setSourceKugou(boolean v) { prefs.edit().putBoolean("src_kugou", v).apply(); }

    /** 咪咕音源开关。 */
    public boolean sourceMigu() { return prefs.getBoolean("src_migu", true); }
    public void setSourceMigu(boolean v) { prefs.edit().putBoolean("src_migu", v).apply(); }

    /** 保存搜索历史。 */
    public boolean saveHistory() { return prefs.getBoolean("save_history", true); }
    public void setSaveHistory(boolean v) { prefs.edit().putBoolean("save_history", v).apply(); }

    // ---------------- 下载 ----------------
    /** 下载完成后通知 MediaStore 入库。 */
    public boolean scanAfterDownload() { return prefs.getBoolean("scan_after_dl", true); }
    public void setScanAfterDownload(boolean v) { prefs.edit().putBoolean("scan_after_dl", v).apply(); }

    /** 同名文件已存在时覆盖。 */
    public boolean overwriteExisting() { return prefs.getBoolean("overwrite", true); }
    public void setOverwriteExisting(boolean v) { prefs.edit().putBoolean("overwrite", v).apply(); }

    // ---------------- 界面 ----------------
    /** 全屏隐藏车机 Dock 栏。默认关。 */
    public boolean hideDock() { return prefs.getBoolean("hide_dock", false); }
    public void setHideDock(boolean v) { prefs.edit().putBoolean("hide_dock", v).apply(); }

    /** 底部为车机 Dock 栏留白。默认开，避免遮挡。 */
    public boolean dockPadding() { return prefs.getBoolean("dock_padding", true); }
    public void setDockPadding(boolean v) { prefs.edit().putBoolean("dock_padding", v).apply(); }

    /** 字号缩放 0.85 ~ 1.30。 */
    public float fontScale() { return prefs.getFloat("font_scale", 1.0f); }
    public void setFontScale(float v) { prefs.edit().putFloat("font_scale", v).apply(); }

    /** 列表行高缩放。 */
    public float rowScale() { return prefs.getFloat("row_scale", 1.0f); }
    public void setRowScale(float v) { prefs.edit().putFloat("row_scale", v).apply(); }

    /** 默认打开的视图：0=本地歌单 1=喜欢 2=我的歌单。 */
    public int defaultView() { return prefs.getInt("default_view", 0); }
    public void setDefaultView(int v) { prefs.edit().putInt("default_view", v).apply(); }

    /** 长按行为：0=加入歌单 1=喜欢 2=下载。 */
    public int longPressAction() { return prefs.getInt("long_press", 0); }
    public void setLongPressAction(int v) { prefs.edit().putInt("long_press", v).apply(); }

    // ---------------- 播放 ----------------
    /** 导航播报时压低音量。 */
    public boolean duckOnFocusLoss() { return prefs.getBoolean("duck", true); }
    public void setDuckOnFocusLoss(boolean v) { prefs.edit().putBoolean("duck", v).apply(); }

    /** 启动时自动扫描曲库。 */
    public boolean autoScan() { return prefs.getBoolean("auto_scan", true); }
    public void setAutoScan(boolean v) { prefs.edit().putBoolean("auto_scan", v).apply(); }
}
