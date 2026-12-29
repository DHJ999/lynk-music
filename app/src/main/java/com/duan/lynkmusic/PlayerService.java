package com.duan.lynkmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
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
import android.util.Log;
import android.view.KeyEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** 唯一播放状态持有者。Activity 只发命令，退出界面不会影响播放。 */
public final class PlayerService extends Service implements
        MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {
    public static final String ACTION_PLAY = "com.duan.lynkmusic.PLAY";
    public static final String ACTION_PAUSE = "com.duan.lynkmusic.PAUSE";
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
    private Bitmap appIcon;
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
    /** 用户通过「下一首播放」指定的曲目 key；下一次切歌/自动播完优先消费。 */
    private String queuedNextKey = "";
    /** 在线流 prepareAsync 超时保护：过期快照直链可能一直不返回，避免卡在 0:00。 */
    private static final long PREPARE_TIMEOUT_MS = 15000L;
    private int prepareSeq;
    /** 临时音频焦点丢失（导航播报）前正在播放：焦点恢复后自动续播。 */
    private boolean resumeOnFocusGain;
    /** 方向盘媒体键由系统 InputService 自定义分发，只有本应用当前在播/前台/刚暂停时接管。 */
    private boolean steeringOwner;
    private SteeringWheelInput steeringInput;
    /** 连续解码失败计数：整队列损坏时最多尝试一轮，避免无限切歌。 */
    private int consecutiveErrors;
    private boolean errorSkipPending;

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
            // onPlay 是明确的「播放」指令，必须播放/续播，不能按 toggle 语义把正在播的暂停
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onStop() { pause(); }
            @Override public void onSeekTo(long position) { seek((int) position); }

            // 兼容老式车机/蓝牙方控：部分系统不走向上派发的 onPlay/onNext，
            // 而是把 ACTION_MEDIA_BUTTON 的 KeyEvent 直接交给 onMediaButtonEvent。
            @Override public boolean onMediaButtonEvent(Intent intent) {
                if (intent != null) {
                    KeyEvent ev = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (ev != null && ev.getAction() == KeyEvent.ACTION_DOWN) {
                        switch (ev.getKeyCode()) {
                            case KeyEvent.KEYCODE_MEDIA_PLAY: play(); return true;
                            case KeyEvent.KEYCODE_MEDIA_PAUSE: pause(); return true;
                            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: toggle(); return true;
                            case KeyEvent.KEYCODE_HEADSETHOOK: toggle(); return true;
                            case KeyEvent.KEYCODE_MEDIA_NEXT: next(); return true;
                            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: previous(); return true;
                            default: break;
                        }
                    }
                }
                return super.onMediaButtonEvent(intent);
            }
        });
        // 服务存活期间保持 active：暂停时也不关闭，方控/车机媒体卡片才能随时唤起续播。
        session.setActive(true);
        steeringInput = new SteeringWheelInput(this, new SteeringWheelInput.Callback() {
            @Override public void onSteeringShortClick(int keyCode) {
                // onTransact 运行在 Binder 线程池，切回主线程避免并发改播放状态或非 UI 线程 invalidate 崩溃
                handler.post(() -> handleSteeringShortClick(keyCode));
            }
        });
        steeringInput.bind();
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
                if (queue.get(i).id == current.id) {
                    index = i;
                    current = queue.get(i); // 曲库刷新可能修正了标签/路径，同步更新当前对象
                    break;
                }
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
        queuedNextKey = "";
        index = selected;
        current = queue.get(index);
        error = "";
        pendingSeek = 0;
        consecutiveErrors = 0;
        errorSkipPending = false;
        startCurrent(true);
    }

    /** 播放/继续播放。方向盘 Play 键、MediaSession onPlay 都走这里。 */
    public void play() {
        resumeOnFocusGain = false;
        if (current == null) {
            if (!queue.isEmpty()) play(index >= 0 && index < queue.size() ? index : 0, listId);
            return;
        }
        if (isPlaying()) return;
        if (prepared && player != null) {
            if (requestFocus()) {
                playWhenPrepared = true;
                startInternal();
            }
        } else {
            startCurrent(true);
        }
    }

    public void setQueue(List<Track> tracks, long id) {
        queue = new ArrayList<>(tracks);
        listId = id;
        queuedNextKey = "";
        customQueue = !queue.isEmpty();
        index = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (current != null && queue.get(i).id == current.id) { index = i; break; }
        }
    }

    /** 回到全库队列，供「播放全部」或用户主动重置时使用。 */
    public void useFullLibrary(List<Track> tracks) {
        customQueue = false;
        queuedNextKey = "";
        queue = new ArrayList<>(tracks);
        index = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (current != null && queue.get(i).id == current.id) { index = i; break; }
        }
        notifyListeners();
    }

    private static String trackIdentity(Track track) {
        if (track == null) return "";
        if (track.isOnline()) return "O:" + track.title + "|" + track.artist;
        return Library.keyOf(track);
    }

    private int indexOfQueuedNext() {
        if (queuedNextKey.length() == 0) return -1;
        for (int i = 0; i < queue.size(); i++) {
            if (trackIdentity(queue.get(i)).equals(queuedNextKey)) return i;
        }
        queuedNextKey = "";
        return -1;
    }

    /**
     * 把曲目插到当前曲目后面，作为下一首播放。
     * 不立刻打断当前播放；空队列/无当前曲目时直接开始播放。
     * 顺序/列表循环/单曲循环/随机模式都优先消费这一首，之后再恢复设定顺序。
     */
    public boolean playNext(Track track) {
        if (track == null) return false;
        String targetKey = trackIdentity(track);
        if (targetKey.length() == 0) return false;
        if (queue.isEmpty() || current == null || index < 0 || index >= queue.size()) {
            queue = new ArrayList<>();
            queue.add(track);
            index = 0;
            current = track;
            customQueue = true;
            queuedNextKey = "";
            pendingSeek = 0;
            consecutiveErrors = 0;
            errorSkipPending = false;
            startCurrent(true);
            persist();
            notifyListeners();
            return true;
        }
        String currentKey = trackIdentity(current);
        if (targetKey.equals(currentKey)) return false;

        for (int i = queue.size() - 1; i >= 0; i--) {
            if (trackIdentity(queue.get(i)).equals(targetKey)) queue.remove(i);
        }
        int curIdx = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i) == current || trackIdentity(queue.get(i)).equals(currentKey)) {
                curIdx = i;
                break;
            }
        }
        if (curIdx < 0) {
            queue.add(0, current);
            curIdx = 0;
        }
        index = curIdx;
        queue.add(Math.min(queue.size(), curIdx + 1), track);
        queuedNextKey = targetKey;
        customQueue = true;
        persist();
        notifyListeners();
        return true;
    }

    public void toggle() {
        if (current == null) {
            if (!queue.isEmpty()) play(0, listId);
            return;
        }
        if (isPlaying()) pause();
        else play();
    }

    /** 用户主动暂停：临时焦点续播标记一并清掉。 */
    public void pause() {
        resumeOnFocusGain = false;
        pauseInternal();
    }

    /** 内部暂停：不改变「导航播报后是否续播」的标记。 */
    private void pauseInternal() {
        playWhenPrepared = false;
        if (player != null && prepared) {
            try { player.pause(); pendingSeek = player.getCurrentPosition(); } catch (Exception ignored) { }
        }
        // 暂停即释放 WakeLock，锁屏/息屏后不再白白耗电
        releaseWakeLock();
        persist();
        updateSession();
        // 暂停时不要把服务踢出前台：一旦 stopForeground，通知消失，
        // 系统会按普通后台进程处理，过一会儿就把播放器连同 MediaSession 一起回收。
        // 只把通知更新成"已暂停"即可，等真正空闲由 sweepIdle 收尾。
        updateNotification();
        notifyListeners();
    }

    public void next() {
        consecutiveErrors = 0;
        errorSkipPending = false;
        nextInternal();
    }

    private void nextInternal() {
        if (queue.isEmpty()) return;
        int target = indexOfQueuedNext();
        if (target >= 0) {
            queuedNextKey = "";
        } else if (playMode == MODE_SHUFFLE && queue.size() > 1) {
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
        queuedNextKey = "";
        // 播放超过 4 秒时，上一首 = 回到本曲开头（与主流播放器一致）
        if (position() > 4000 && player != null && prepared) { seek(0); return; }
        if (queue.isEmpty()) return;
        consecutiveErrors = 0;
        errorSkipPending = false;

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
                final int seq = ++prepareSeq;
                player.prepareAsync();
                handler.postDelayed(() -> {
                    if (seq == prepareSeq && !prepared && current != null) {
                        onPrepareTimeout();
                    }
                }, PREPARE_TIMEOUT_MS);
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
        prepareSeq++;
        prepared = true;
        error = "";
        consecutiveErrors = 0;
        errorSkipPending = false;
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
            steeringOwner = true;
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
        consecutiveErrors = 0;
        if (indexOfQueuedNext() >= 0) {
            nextInternal();
            return;
        }
        if (playMode == MODE_LOOP_ONE) { seek(0); startInternal(); return; }
        if (playMode == MODE_SEQUENTIAL && index == queue.size() - 1) {
            pendingSeek = 0;
            playWhenPrepared = false;
            pause();
            return;
        }
        nextInternal();
    }

    @Override public boolean onError(MediaPlayer ignored, int what, int extra) {
        prepareSeq++;
        consecutiveErrors++;
        prepared = false;
        playWhenPrepared = false;
        releasePlayer();
        updateSession();
        updateNotification();
        notifyListeners();
        // 单个损坏文件不阻断后续曲目；但整队列都坏时最多尝试一轮，避免无限切歌。
        if (queue.size() > 1 && consecutiveErrors < queue.size() && !errorSkipPending) {
            error = "解码失败 (" + what + "/" + extra + ")，已跳到下一首";
            errorSkipPending = true;
            handler.postDelayed(() -> {
                errorSkipPending = false;
                if (queue.isEmpty()) return;
                skipAfterError();
            }, 500);
        } else {
            fail("队列中的曲目均无法播放");
        }
        return true;
    }

    /** 在线地址超时未 prepare 完成：提示并跳到下一首，避免永远停在暂停 0:00。 */
    private void onPrepareTimeout() {
        if (prepared) return;
        prepared = false;
        playWhenPrepared = false;
        releasePlayer();
        consecutiveErrors++;
        updateSession();
        updateNotification();
        notifyListeners();
        if (queue.size() > 1 && consecutiveErrors < queue.size() && !errorSkipPending) {
            error = "加载超时，已跳到下一首";
            errorSkipPending = true;
            handler.postDelayed(() -> {
                errorSkipPending = false;
                if (queue.isEmpty()) return;
                skipAfterError();
            }, 500);
        } else {
            fail("在线曲目加载超时");
        }
    }

    /** 损坏曲目自动跳过：无论播放模式都推进到下一首（末尾回绕），避免卡在同一首。 */
    private void skipAfterError() {
        if (queue.isEmpty()) return;
        if (playMode == MODE_SHUFFLE && queue.size() > 1) {
            int target = random.nextInt(queue.size() - 1);
            if (target >= index) target++;
            index = target;
        } else {
            index = (Math.max(0, index) + 1) % queue.size();
        }
        current = queue.get(index);
        pendingSeek = 0;
        startCurrent(true);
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
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            // 永久失去焦点：不自动续播
            resumeOnFocusGain = false;
            steeringOwner = false;
            pauseInternal();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            // 导航播报等临时打断：记住打断前在播，焦点恢复后自动续播
            if (isPlaying()) {
                resumeOnFocusGain = true;
                pauseInternal();
            } else if (playWhenPrepared) {
                resumeOnFocusGain = true;
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            // 依设置决定：压低音量还是暂停（导航播报时尤其明显）
            boolean duck = settings == null || settings.duckOnFocusLoss();
            if (duck) {
                if (player != null) player.setVolume(0.22f, 0.22f);
            } else if (isPlaying()) {
                resumeOnFocusGain = true;
                pauseInternal();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (player != null) player.setVolume(1f, 1f);
            if (resumeOnFocusGain) {
                resumeOnFocusGain = false;
                if (prepared && player != null) {
                    playWhenPrepared = true;
                    startInternal();
                } else if (current != null) {
                    startCurrent(true);
                }
            }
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
                    .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, appIcon())
                    .build());
        } else {
            session.setMetadata(null);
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
        builder.setSmallIcon(R.drawable.ic_stat_lynk)
                .setLargeIcon(appIcon())
                .setContentTitle(title)
                .setContentText(current == null ? "" : current.artist)
                .setContentIntent(content)
                .setOngoing(isPlaying())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "上一首", action(ACTION_PREVIOUS))
                .addAction(isPlaying() ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        isPlaying() ? "暂停" : "播放",
                        action(isPlaying() ? ACTION_PAUSE : ACTION_PLAY))
                .addAction(android.R.drawable.ic_media_next, "下一首", action(ACTION_NEXT));
        if (session != null) {
            // 平台 MediaStyle 绑定 MediaSession：系统媒体卡片/控制中心能识别为媒体通知。
            builder.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        Notification notification = builder.build();
        startForeground(7, notification);
    }

    /** 自绘应用图标转 Bitmap，用于通知大图标与媒体会话显示图标。 */
    private Bitmap appIcon() {
        if (appIcon == null) {
            Drawable drawable = getDrawable(R.drawable.ic_launcher);
            int size = 192;
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(canvas);
            appIcon = bitmap;
        }
        return appIcon;
    }

    private PendingIntent action(String name) {
        return PendingIntent.getService(this, name.hashCode(), new Intent(this, PlayerService.class).setAction(name),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void persist() {
        if (settings != null) settings.save(current == null ? -1 : current.id, position(), playMode);
    }

    private void releasePlayer() {
        prepareSeq++;
        if (player != null) {
            try { player.reset(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
        prepared = false;
        releaseWakeLock();
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) { }
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_PLAY: play(); break;
                case ACTION_PAUSE: pause(); break;
                case ACTION_NEXT: next(); break;
                case ACTION_PREVIOUS: previous(); break;
                default: break;
            }
        }
        return START_NOT_STICKY;
    }

    /** OneOS InputService 的方控短按：200085 播放/暂停、200087 下一首、200088 上一首。 */
    private void handleSteeringShortClick(int keyCode) {
        boolean owns = isPlaying() || bindCount > 0 || steeringOwner;
        Log.i("LynkSteering", "handle key=" + keyCode + " owns=" + owns
                + " playing=" + isPlaying() + " bound=" + bindCount + " owner=" + steeringOwner);
        if (!owns) {
            Log.i("LynkSteering", "ignore key=" + keyCode + " (not our media owner)");
            return;
        }
        steeringOwner = true;
        switch (keyCode) {
            case SteeringWheelInput.KEY_R_MEDIA_PLAY_PAUSE:
            case 85:
                toggle();
                break;
            case SteeringWheelInput.KEY_R_MEDIA_NEXT:
            case 87:
                next();
                break;
            case SteeringWheelInput.KEY_R_MEDIA_PREVIOUS:
            case 88:
                previous();
                break;
            default:
                break;
        }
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
        if (steeringInput != null) {
            steeringInput.unbind();
            steeringInput = null;
        }
        if (session != null) {
            session.setActive(false);
            session.release();
        }
        if (audioManager != null) {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
            else audioManager.abandonAudioFocus(this); //noinspection deprecation
        }
        super.onDestroy();
    }
}
