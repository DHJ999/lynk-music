package com.duan.lynkmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** 唯一播放状态持有者。Activity 只发命令，退出界面不会影响播放。 */
public final class PlayerService extends Service implements
        MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {
    public static final String ACTION_PLAY = "com.duan.lynkmusic.PLAY";
    public static final String ACTION_NEXT = "com.duan.lynkmusic.NEXT";
    public static final String ACTION_PREVIOUS = "com.duan.lynkmusic.PREVIOUS";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_LIST_ID = "list";

    public interface Listener {
        void onPlayerChanged();
    }

    private final List<Listener> listeners = new ArrayList<>();
    private final Handler handler = new Handler();
    private final Random random = new Random();
    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private PowerManager.WakeLock wakeLock;
    private MusicLibrary library;
    private Settings settings;
    private List<Track> queue = new ArrayList<>();
    private Track current;
    private int index = -1;
    private int pendingSeek;
    private boolean prepared;
    private boolean playWhenPrepared;
    /** 播放模式：0=顺序 1=列表循环 2=单曲循环 3=随机。 */
    public static final int MODE_SEQUENTIAL = 0;
    public static final int MODE_LOOP_ALL = 1;
    public static final int MODE_LOOP_ONE = 2;
    public static final int MODE_SHUFFLE = 3;
    private int playMode;
    private int focus = AudioManager.AUDIOFOCUS_LOSS;
    private String error = "";
    private int lastSavedPosition;
    private long listId;
    private int bindCount;
    private boolean customQueue;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (player != null && prepared) {
                try { pendingSeek = player.getCurrentPosition(); } catch (Exception ignored) { }
                if (pendingSeek - lastSavedPosition > 10000 || pendingSeek < lastSavedPosition) {
                    lastSavedPosition = pendingSeek;
                    persist();
                }
                // 车机原厂媒体卡片、下拉控制中心的进度条都读 MediaSession 的 position。
                // 只在状态变化时上报一次的话，外部看到的进度会永远停在起始值，
                // 所以播放期间每秒推一次带真实时间戳的状态。
                if (isPlaying()) updateSession();
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        settings = new Settings(this);
        playMode = settings.playMode();
        session = new MediaSession(this, "lynk-music");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { toggle(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onStop() { pause(); }
            @Override public void onSeekTo(long position) { seek((int) position); }
        });
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lynk-music:playback");
        wakeLock.setReferenceCounted(false);
        handler.post(ticker);
    }

    public void attach(MusicLibrary value, Listener listener) {
        library = value;
        synchronized (listeners) { if (!listeners.contains(listener)) listeners.add(listener); }
        adopt(value.getTracks());
        notifyListeners();
    }

    public void detach(Listener listener) {
        synchronized (listeners) { listeners.remove(listener); }
    }

    public void adopt(List<Track> tracks) {
        long wanted = current != null ? current.id : settings.lastTrack();
        // 用户点开的是搜索结果这类子列表时，队列不能被全库刷新覆盖，
        // 否则「下一首」会从搜索命中跳到全库下一首。只有队列本来就是全库
        // （或还是空的）时才跟着刷新。
        boolean replaceQueue = !customQueue || queue.isEmpty() || current == null;
        if (replaceQueue) queue = new ArrayList<>(tracks);
        if (current == null && wanted >= 0) {
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).id == wanted) {
                    index = i;
                    current = queue.get(i);
                    pendingSeek = settings.lastPosition();
                    break;
                }
            }
        } else if (current != null) {
            index = -1;
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).id == current.id) { index = i; break; }
            }
            if (index < 0 && player != null && prepared) {
                // 拔 U 盘或曲目被删：立即释放失效 fd，避免一直播到 I/O 错误。
                releasePlayer();
                current = null;
            }
        }
        updateSession();
        notifyListeners();
    }

    private void notifyListeners() {
        List<Listener> copy;
        synchronized (listeners) { copy = new ArrayList<>(listeners); }
        for (Listener listener : copy) listener.onPlayerChanged();
    }

    public Track current() { return current; }
    public List<Track> queue() { return queue; }
    /** 当前播放模式。 */
    public int playMode() { return playMode; }
    public boolean shuffle() { return playMode == MODE_SHUFFLE; }
    public int repeat() { return playMode == MODE_LOOP_ONE ? 1 : (playMode == MODE_LOOP_ALL ? 2 : 0); }
    public String error() { return error; }
    public int position() { return prepared && player != null ? player.getCurrentPosition() : pendingSeek; }
    public int duration() {
        if (prepared && player != null) return player.getDuration();
        return current == null ? 0 : (int) current.duration;
    }
    public boolean isPlaying() {
        try { return player != null && prepared && player.isPlaying(); }
        catch (IllegalStateException e) { return false; }
    }

    public void play(int selected, long sourceListId) {
        // 点击搜索子列表时，Activity 已先把该过滤列表设为 queue。
        if (sourceListId != 0 && listId != sourceListId) return;
        if (selected < 0 || selected >= queue.size()) return;
        index = selected;
        current = queue.get(index);
        error = "";
        pendingSeek = 0;
        startCurrent(true);
    }

    public void setQueue(List<Track> tracks, long id) {
        queue = new ArrayList<>(tracks);
        listId = id;
        customQueue = !queue.isEmpty();
        index = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (current != null && queue.get(i).id == current.id) { index = i; break; }
        }
    }

    /** 回到全库队列，供「播放全部」或用户主动重置时使用。 */
    public void useFullLibrary(List<Track> tracks) {
        customQueue = false;
        queue = new ArrayList<>(tracks);
        index = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (current != null && queue.get(i).id == current.id) { index = i; break; }
        }
        notifyListeners();
    }

    public void toggle() {
        if (current == null) {
            if (!queue.isEmpty()) play(0, listId);
            return;
        }
        if (isPlaying()) pause();
        else if (prepared && player != null) {
            if (requestFocus()) startInternal();
        } else startCurrent(true);
    }

    public void pause() {
        playWhenPrepared = false;
        if (player != null && prepared) {
            try { player.pause(); pendingSeek = player.getCurrentPosition(); } catch (Exception ignored) { }
        }
        persist();
        updateSession();
        // 暂停时不要把服务踢出前台：一旦 stopForeground，通知消失，
        // 系统会按普通后台进程处理，过一会儿就把播放器连同 MediaSession 一起回收。
        // 只把通知更新成"已暂停"即可，等真正空闲由 sweepIdle 收尾。
        updateNotification();
        notifyListeners();
    }

    public void next() {
        if (queue.isEmpty()) return;
        int target;
        if (playMode == MODE_SHUFFLE && queue.size() > 1) {
            target = random.nextInt(queue.size() - 1);
            if (target >= index) target++;
        } else if (playMode == MODE_LOOP_ONE) {
            // 单曲循环：手动点下一首仍要切歌（否则用户会以为按钮坏了），
            // 只把到达末尾时的行为改成回绕
            target = index + 1;
            if (target >= queue.size()) target = 0;
        } else {
            target = index + 1;
            if (target >= queue.size()) {
                target = (playMode == MODE_LOOP_ALL || isPlaying()) ? 0 : queue.size() - 1;
            }
        }
        index = target;
        current = queue.get(index);
        pendingSeek = 0;
        startCurrent(true);
    }

    public void previous() {
        // 播放超过 4 秒时，上一首 = 回到本曲开头（与主流播放器一致）
        if (position() > 4000 && player != null && prepared) { seek(0); return; }
        if (queue.isEmpty()) return;

        if (playMode == MODE_SHUFFLE && queue.size() > 1) {
            // 随机模式也随机取，不能线性后退
            int target = random.nextInt(queue.size() - 1);
            if (target >= index) target++;
            index = target;
        } else {
            index = index <= 0 ? queue.size() - 1 : index - 1;
        }
        current = queue.get(index);
        pendingSeek = 0;
        startCurrent(true);
    }

    public void seek(int position) {
        pendingSeek = Math.max(0, position);
        if (player != null && prepared) {
            player.seekTo(pendingSeek);
            updateSession();
            notifyListeners();
        }
    }

    /** 顺序 -> 列表循环 -> 单曲循环 -> 随机 -> 顺序。 */
    public void cyclePlayMode() {
        playMode = (playMode + 1) % 4;
        persist();
        notifyListeners();
    }

    private void startCurrent(boolean autoplay) {
        playWhenPrepared = autoplay;
        if (!autoplay || requestFocus()) {
            prepared = false;
            releasePlayer();
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnPreparedListener(this);
            player.setOnCompletionListener(this);
            player.setOnErrorListener(this);
            try {
                // 在线条目走 http 直链，本地条目走 MediaStore 的 content:// 。
                if (current.isOnline()) {
                    player.setDataSource(current.streamUrl);
                } else {
                    player.setDataSource(this, current.uri);
                }
                player.prepareAsync();
            } catch (IOException | RuntimeException e) {
                fail("无法读取曲目");
                return;
            }
            updateSession();
            updateNotification();
            notifyListeners();
        }
    }

    @Override public void onPrepared(MediaPlayer ignored) {
        prepared = true;
        error = "";
        if (pendingSeek > 0 && pendingSeek < player.getDuration() - 1000) player.seekTo(pendingSeek);
        // 焦点在 prepare 期间可能已被别处以 GAIN 之外的等级回传；这里必须补请求一次，
        // 否则会出现「prepared 完成了但永远不 start」的静默卡死。
        if (playWhenPrepared) {
            if (requestFocus()) startInternal();
            else updateSession();
        } else {
            updateSession();
        }
        notifyListeners();
    }

    private void startInternal() {
        if (player == null || !prepared) return;
        try {
            player.start();
            if (!wakeLock.isHeld()) wakeLock.acquire(4 * 60 * 60 * 1000L);
            session.setActive(true);
            updateSession();
            updateNotification();
            notifyListeners();
        } catch (IllegalStateException e) {
            fail("播放器状态异常");
        }
    }

    @Override public void onCompletion(MediaPlayer ignored) {
        if (playMode == MODE_LOOP_ONE) { seek(0); startInternal(); return; }
        if (playMode == MODE_SEQUENTIAL && index == queue.size() - 1) {
            pendingSeek = 0;
            playWhenPrepared = false;
            pause();
            return;
        }
        next();
    }

    @Override public boolean onError(MediaPlayer ignored, int what, int extra) {
        fail("解码失败 (" + what + "/" + extra + ")");
        // 单个损坏文件不阻断后续曲目，连续错误最多尝试当前队列一次。
        if (queue.size() > 1) handler.postDelayed(this::next, 500);
        return true;
    }

    private void fail(String message) {
        error = message;
        playWhenPrepared = false;
        prepared = false;
        releasePlayer();
        updateSession();
        updateNotification();
        notifyListeners();
    }

    private boolean requestFocus() {
        if (focus == AudioManager.AUDIOFOCUS_GAIN) return true;
        int result;
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setOnAudioFocusChangeListener(this, handler)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setWillPauseWhenDucked(false).build();
            }
            result = audioManager.requestAudioFocus(focusRequest);
        } else {
            //noinspection deprecation
            result = audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        focus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ? AudioManager.AUDIOFOCUS_GAIN : AudioManager.AUDIOFOCUS_LOSS;
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    @Override public void onAudioFocusChange(int change) {
        focus = change;
        if (change == AudioManager.AUDIOFOCUS_LOSS) pause();
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            // 依设置决定：压低音量还是直接暂停（导航播报时尤其明显）
            boolean duck = settings == null || settings.duckOnFocusLoss();
            if (duck) {
                if (player != null) player.setVolume(0.22f, 0.22f);
            } else {
                pause();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (player != null) player.setVolume(1f, 1f);
            if (playWhenPrepared && prepared) startInternal();
        }
    }

    private void updateSession() {
        if (session == null) return;
        if (current != null) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, current.displayTitle())
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, current.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, current.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration())
                    .build());
        }
        int state = isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_STOP)
                .setState(state, position(), 1f, SystemClock.elapsedRealtime()).build());
    }

    private void updateNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel("playback", "音乐播放", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            channel.setSound(null, null);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
        if (current == null) {
            // 没有任何曲目时不占前台、不留通知。
            stopForeground(true);
            return;
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "playback") : new Notification.Builder(this);
        String title = current == null ? "lynk-music" : current.displayTitle();
        Notification notification = builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(current == null ? "" : current.artist)
                .setContentIntent(content)
                .setOngoing(isPlaying())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "上一首", action(ACTION_PREVIOUS))
                .addAction(isPlaying() ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        isPlaying() ? "暂停" : "播放", action(ACTION_PLAY))
                .addAction(android.R.drawable.ic_media_next, "下一首", action(ACTION_NEXT))
                .build();
        startForeground(7, notification);
    }

    private PendingIntent action(String name) {
        return PendingIntent.getService(this, name.hashCode(), new Intent(this, PlayerService.class).setAction(name),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void persist() {
        if (settings != null) settings.save(current == null ? -1 : current.id, position(), playMode);
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.reset(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
        prepared = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_PLAY: toggle(); break;
                case ACTION_NEXT: next(); break;
                case ACTION_PREVIOUS: previous(); break;
                default: break;
            }
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        bindCount++;
        return new Binder();
    }

    @Override public boolean onUnbind(Intent intent) {
        bindCount--;
        sweepIdle();
        return super.onUnbind(intent);
    }

    /** 没有界面绑定、也没在播，就把自己停掉，避免常驻占内存。 */
    private void sweepIdle() {
        if (bindCount <= 0 && !isPlaying()) {
            handler.postDelayed(() -> {
                if (bindCount <= 0 && !isPlaying()) {
                    stopForeground(true);
                    stopSelf();
                }
            }, 30000);
        }
    }
    public final class Binder extends android.os.Binder {
        public PlayerService service() { return PlayerService.this; }
    }

    @Override public void onDestroy() {
        persist();
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        if (session != null) session.release();
        if (audioManager != null) {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
            else audioManager.abandonAudioFocus(this); //noinspection deprecation
        }
        super.onDestroy();
    }
}
