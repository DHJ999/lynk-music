package com.duan.lynkmusic;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 喜欢 / 歌单 的本地存储。
 *
 * 只存标识（本地曲目用 MediaStore id，在线曲目用 歌名|歌手 的组合键），
 * 不存文件本身，避免曲库刷新后引用失效。
 */
public final class Library {
    private static final String FILE = "library";

    public static final class Playlist {
        public final String name;
        public final List<String> keys;
        public Playlist(String name, List<String> keys) {
            this.name = name;
            this.keys = keys;
        }
    }

    private final SharedPreferences prefs;
    private final Context appContext;

    /** 用户数据目录：Download/MusicTemp/data。 */
    private static final String DATA_DIR = "data";

    public Library(Context context) {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 数据文件路径。 */
    public File dataFile() {
        File dir = new File(Downloader.tempDir(), DATA_DIR);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, "library.json");
    }

    /**
     * 把当前偏好看成一份 JSON 落盘。
     *
     * 用 JSON 而不是 SharedPreferences 的原因：
     *   1) 可读、可备份、可手工编辑；
     *   2) 结构随功能增长不会撑爆 prefs 的 key 数量；
     *   3) 放在 MusicTemp/data 下，卸载清理时可以一并删除。
     */
    public void exportJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 2);
            root.put("liked", new JSONArray(likedKeys()));
            root.put("recent", new JSONArray(recent()));
            root.put("playlists", new JSONArray(playlistNames()));

            JSONObject pl = new JSONObject();
            for (String name : playlistNames()) {
                pl.put(name, new JSONArray(playlistKeys(name)));
            }
            root.put("playlistItems", pl);

            JSONObject snaps = new JSONObject();
            for (String key : likedKeys()) {
                String[] snap = onlineSnapshot(key);
                if (snap == null) continue;
                JSONObject one = new JSONObject();
                one.put("name", snap[0]);
                one.put("singers", snap[1]);
                one.put("album", snap[2]);
                one.put("url", snap[3]);
                one.put("ext", snap[4]);
                snaps.put(key, one);
            }
            root.put("onlineSnapshots", snaps);

            FileOutputStream out = new FileOutputStream(dataFile());
            try {
                out.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
        } catch (Exception ignored) {
            // 落盘失败不影响内存中的使用
        }
    }

    /** 从 JSON 读回。文件不存在或损坏时静默跳过。 */
    public void importJson() {
        try {
            File f = dataFile();
            if (!f.exists()) return;
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            } finally {
                in.close();
            }
            JSONObject root = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            // 只在本地为空时回灌，避免覆盖用户刚做的修改
            if (likedKeys().isEmpty()) {
                JSONArray liked = root.optJSONArray("liked");
                if (liked != null) {
                    List<String> keys = new ArrayList<>();
                    for (int i = 0; i < liked.length(); i++) keys.add(liked.optString(i, ""));
                    prefs.edit().putString("liked", join(keys)).apply();
                }
            }
            JSONArray recent = root.optJSONArray("recent");
            if (recent != null) {
                List<String> keys = new ArrayList<>();
                for (int i = 0; i < recent.length(); i++) keys.add(recent.optString(i, ""));
                prefs.edit().putString("recent", join(keys)).apply();
            }
            JSONObject snaps = root.optJSONObject("onlineSnapshots");
            if (snaps != null) {
                java.util.Iterator<String> it = snaps.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    JSONObject one = snaps.optJSONObject(key);
                    if (one == null) continue;
                    saveOnlineSnapshot(key, one.optString("name", ""), one.optString("singers", ""),
                            one.optString("album", ""), one.optString("url", ""),
                            one.optString("ext", "mp3"));
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 稳定标识：本地用 id，在线用 歌名|歌手。 */
    public static String keyOf(Track track) {
        if (track == null) return "";
        return "L:" + track.id;
    }

    public static String keyOf(OnlineTrack track) {
        if (track == null) return "";
        return "O:" + track.songName + "|" + track.singers;
    }

    public static String keyOfGroup(String songName, String singers) {
        return "O:" + songName + "|" + singers;
    }

    // ---------------- 喜欢 ----------------
    public boolean isLiked(String key) {
        return likedKeys().contains(key);
    }

    public void toggleLike(String key, String label) {
        List<String> keys = likedKeys();
        if (keys.contains(key)) {
            keys.remove(key);
            prefs.edit().putString("liked", join(keys)).remove("liked_label:" + key).apply();
        } else {
            keys.add(key);
            prefs.edit().putString("liked", join(keys)).putString("liked_label:" + key, label).apply();
        }
        exportJson();
    }

    public List<String> likedKeys() {
        return split(prefs.getString("liked", ""));
    }

    /**
     * 收藏在线曲目时，把歌名/歌手/专辑/直链一起存下来。
     * 否则「喜欢」页只有 key，无法展示也无法播放。
     */
    public void saveOnlineSnapshot(String key, String name, String singers, String album,
                                   String directUrl, String ext) {
        prefs.edit()
                .putString("sn_a:" + key, name == null ? "" : name)
                .putString("sn_s:" + key, singers == null ? "" : singers)
                .putString("sn_b:" + key, album == null ? "" : album)
                .putString("sn_u:" + key, directUrl == null ? "" : directUrl)
                .putString("sn_e:" + key, ext == null ? "mp3" : ext)
                .apply();
    }

    public String[] onlineSnapshot(String key) {
        String url = prefs.getString("sn_u:" + key, "");
        if (url == null || url.length() == 0) return null;
        return new String[]{
                prefs.getString("sn_a:" + key, ""),
                prefs.getString("sn_s:" + key, ""),
                prefs.getString("sn_b:" + key, ""),
                url,
                prefs.getString("sn_e:" + key, "mp3")
        };
    }

    /** 清理没有直链的失效收藏（旧版本遗留）。 */
    public int pruneBrokenOnlineLikes() {
        List<String> keys = likedKeys();
        int removed = 0;
        for (int i = keys.size() - 1; i >= 0; i--) {
            String k = keys.get(i);
            if (k.startsWith("O:") && onlineSnapshot(k) == null) {
                keys.remove(i);
                removed++;
            }
        }
        if (removed > 0) prefs.edit().putString("liked", join(keys)).apply();
        return removed;
    }

    public int likedCount() {
        return likedKeys().size();
    }

    // ---------------- 最近播放 ----------------
    /** 最近播放 key 列表，最新在前，最多 500。 */
    public List<String> recent() {
        return split(prefs.getString("recent", ""));
    }

    public void setRecent(List<String> keys) {
        prefs.edit().putString("recent", join(keys)).apply();
        exportJson();
    }

    // ---------------- 歌单 ----------------
    public List<String> playlistNames() {
        return split(prefs.getString("playlists", ""));
    }

    /** 创建歌单，重名直接返回。 */
    public void createPlaylist(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() == 0) return;
        List<String> names = playlistNames();
        if (names.contains(trimmed)) return;
        names.add(trimmed);
        prefs.edit().putString("playlists", join(names)).apply();
    }

    public void deletePlaylist(String name) {
        List<String> names = playlistNames();
        if (!names.remove(name)) return;
        prefs.edit().putString("playlists", join(names)).remove("pl:" + name).apply();
    }

    public List<String> playlistKeys(String name) {
        return split(prefs.getString("pl:" + name, ""));
    }

    public void addToPlaylist(String name, String key, String label) {
        if (name == null || key == null) return;
        List<String> keys = playlistKeys(name);
        if (keys.contains(key)) return;
        keys.add(key);
        prefs.edit().putString("pl:" + name, join(keys))
                .putString("pl_label:" + name + ":" + key, label).apply();
    }

    public void removeFromPlaylist(String name, String key) {
        List<String> keys = playlistKeys(name);
        if (!keys.remove(key)) return;
        prefs.edit().putString("pl:" + name, join(keys))
                .remove("pl_label:" + name + ":" + key).apply();
    }

    public boolean inPlaylist(String name, String key) {
        return playlistKeys(name).contains(key);
    }

    public int playlistCount(String name) {
        return playlistKeys(name).size();
    }

    /** 该曲目所在的歌单数量，用于列表上显示收藏状态。 */
    public int containedIn(String key) {
        int n = 0;
        for (String name : playlistNames()) {
            if (playlistKeys(name).contains(key)) n++;
        }
        return n;
    }

    public String labelOf(String key) {
        String label = prefs.getString("liked_label:" + key, "");
        if (label != null && label.length() > 0) return label;
        return key;
    }

    // ---------------- 序列化 ----------------
    // 用 \u0001 分隔，避免歌名里的常见符号与服务分隔符冲突。
    private static String join(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append('\u0001');
            sb.append(values.get(i));
        }
        return sb.toString();
    }

    private static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.length() == 0) return out;
        for (String part : raw.split("\u0001")) {
            if (part.length() > 0) out.add(part);
        }
        return out;
    }

    public List<Playlist> allPlaylists() {
        List<Playlist> out = new ArrayList<>();
        for (String name : playlistNames()) {
            out.add(new Playlist(name, Collections.unmodifiableList(playlistKeys(name))));
        }
        return out;
    }
}
