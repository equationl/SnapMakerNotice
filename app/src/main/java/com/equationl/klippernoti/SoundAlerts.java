package com.equationl.klippernoti;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.function.Consumer;

final class SoundAlerts {
    private static final String TAG = "KlipperNoti";
    private static final int STREAM = AudioManager.STREAM_MUSIC;
    private static final String PREVIOUS_LEVEL = "previous_level";
    private static final String PREVIOUS_MUTE = "previous_mute";
    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();
    private static SoundAlerts instance;

    private final Context context;
    private final Settings settings;
    private final AudioManager audio;
    private final SharedPreferences recovery;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Playback> queue = new ArrayDeque<>();
    private Playback active;
    private MediaPlayer player;
    private AudioFocusRequest focus;
    private final Runnable timeout = () -> finish("播放超时");

    static synchronized SoundAlerts get(Context context) {
        if (instance == null) instance = new SoundAlerts(context.getApplicationContext());
        return instance;
    }

    private SoundAlerts(Context context) {
        this.context = context;
        settings = new Settings(context);
        audio = context.getSystemService(AudioManager.class);
        recovery = context.getSharedPreferences("sound-volume-recovery", Context.MODE_PRIVATE);
        restoreVolume();
    }

    void playEvent(PrintEvents.Kind kind) {
        handler.post(() -> {
            if (settings.enabled() && settings.soundEnabled()) enqueue(new Playback(kind, null));
        });
    }

    void preview(PrintEvents.Kind kind, Consumer<String> finished) {
        enqueue(new Playback(kind, finished));
    }

    void stopEvents() {
        queue.removeIf(playback -> playback.feedback == null);
        if (active != null && active.feedback == null) finish("提示音已停止");
    }

    private void enqueue(Playback item) {
        queue.addLast(item);
        startNext();
    }

    private void startNext() {
        if (active != null || queue.isEmpty()) return;
        active = queue.removeFirst();
        if (!restoreVolume()) {
            finish("系统暂未恢复上次的媒体音量");
            return;
        }
        try {
            MediaPlayer next = MediaPlayer.create(context, resource(active.kind), ATTRIBUTES,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (next == null) throw new IllegalStateException("提示音加载失败");
            player = next;
            player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnCompletionListener(done -> {
                if (done == player) finish("");
            });
            player.setOnErrorListener((failed, what, extra) -> {
                if (failed == player) finish("提示音播放失败");
                return true;
            });
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(ATTRIBUTES)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change < 0 && player == next) finish("提示音播放被系统中断");
                    }, handler)
                    .build();
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                throw new IllegalStateException("系统当前未分配音频焦点");
            }
            raiseVolume();
            player.start();
            handler.postDelayed(timeout, 10_000);
            Log.i(TAG, "Sound started " + active.kind + " media=" + level());
        } catch (RuntimeException e) {
            String reason = e instanceof SecurityException ? "系统未允许调整媒体音量" : e.getMessage();
            finish(reason == null ? "提示音播放失败" : reason);
        }
    }

    private void raiseVolume() {
        int target = Math.max(1, Math.round(audio.getStreamMaxVolume(STREAM) * .8f));
        boolean muted = audio.isStreamMute(STREAM);
        int level = audio.getStreamVolume(STREAM);
        if (!muted && level == target) return;
        remember(muted ? -1 : level, muted);
        if (muted) {
            // A muted stream reports zero instead of the level stored under the mute.
            audio.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0);
            if (audio.isStreamMute(STREAM)) throw new IllegalStateException("系统未允许解除媒体静音");
            remember(audio.getStreamVolume(STREAM), true);
        }
        audio.setStreamVolume(STREAM, target, 0);
        if (audio.getStreamVolume(STREAM) != target || audio.isStreamMute(STREAM)) {
            throw new IllegalStateException("当前音频输出无法调到 80%");
        }
    }

    private void remember(int level, boolean muted) {
        // Persist before making a system-wide change so a restarted relay can restore it.
        if (!recovery.edit().putInt(PREVIOUS_LEVEL, level).putBoolean(PREVIOUS_MUTE, muted).commit()) {
            throw new IllegalStateException("无法保存原媒体音量");
        }
    }

    private boolean restoreVolume() {
        if (!recovery.contains(PREVIOUS_LEVEL)) return true;
        int level = recovery.getInt(PREVIOUS_LEVEL, -1);
        boolean muted = recovery.getBoolean(PREVIOUS_MUTE, false);
        try {
            if (level >= 0 && audio.getStreamVolume(STREAM) != level) audio.setStreamVolume(STREAM, level, 0);
            if (audio.isStreamMute(STREAM) != muted) {
                audio.adjustStreamVolume(STREAM, muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            }
            if (audio.isStreamMute(STREAM) != muted
                    || (!muted && level >= 0 && audio.getStreamVolume(STREAM) != level)) return false;
            return recovery.edit().remove(PREVIOUS_LEVEL).remove(PREVIOUS_MUTE).commit();
        } catch (RuntimeException e) {
            Log.w(TAG, "Media volume restoration deferred", e);
            return false;
        }
    }

    private void finish(String message) {
        if (active == null) return;
        Playback done = active;
        active = null;
        handler.removeCallbacks(timeout);
        if (player != null) {
            player.release();
            player = null;
        }
        boolean restored = restoreVolume();
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
        Log.i(TAG, "Sound finished " + done.kind + " media=" + level() + " restored=" + restored);
        if (done.feedback != null) done.feedback.accept(restored ? message : "系统暂未恢复原媒体音量");
        handler.post(this::startNext);
    }

    private String level() {
        return audio.getStreamVolume(STREAM) + "/" + audio.getStreamMaxVolume(STREAM)
                + " muted=" + audio.isStreamMute(STREAM);
    }

    private static int resource(PrintEvents.Kind kind) {
        return switch (kind) {
            case COMPLETED -> R.raw.sound_completed;
            case ERROR -> R.raw.sound_error;
            case PAUSED -> R.raw.sound_paused;
            case RESUMED, PRINTER_ONLINE -> R.raw.sound_resumed;
            case CANCELLED -> R.raw.sound_cancelled;
            case OFFLINE, PRINTER_OFFLINE -> R.raw.sound_offline;
        };
    }

    private record Playback(PrintEvents.Kind kind, Consumer<String> feedback) {}
}
