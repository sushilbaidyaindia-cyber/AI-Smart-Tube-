package com.aismarttube.app;

import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * The full player for downloaded audio (M4A / MP3), made like the YouTube player:
 * seek bar, 10 s back / forward, previous / next, speed, repeat, sleep timer, and the lock-screen
 * notification. It owns a media session, so TalkBack's two-finger double tap (play / pause),
 * headset buttons and the notification buttons all work.
 */
public class AudioPlayerActivity extends AppCompatActivity {

    static final String EXTRA_TITLES = "titles";
    static final String EXTRA_URIS = "uris";
    static final String EXTRA_INDEX = "index";

    private static final int BG = 0xFF09161A;
    private static final int INK = 0xFFEAF5F3;
    private static final int MUTED = 0xFFA4BCC0;
    private static final int PANEL = 0xFF173238;
    private static final int ACCENT = 0xFFFFB84A;

    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final int[] SLEEP_MIN = {0, 15, 30, 60};

    static volatile AudioPlayerActivity current;
    /** true while this player is the one the notification and headset buttons control */
    static volatile boolean owner = false;
    private static boolean ignoreYield = false;
    private static float lastSpeed = 1f;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private MediaSession session;
    private String[] titles = new String[0];
    private String[] uris = new String[0];

    private TextView tvTitle, tvTrack, tvTime;
    private SeekBar seek;
    private Button bPlay, bSpeed, bRepeat, bSleep;
    private int speedIdx = 1;
    private int sleepIdx = 0;
    private boolean dragging = false;
    private long lastSpokenSec = -1;

    /** notification / headset / TalkBack two-finger tap. false = this player is not the active one. */
    static boolean handleRemote(String cmd) {
        final AudioPlayerActivity a = current;
        if (a == null || !owner || cmd == null) return false;
        a.ui.post(() -> a.exec(cmd));
        return true;
    }

    /** the web player started: this one must be quiet */
    static void pauseForOthers() {
        final AudioPlayerActivity a = current;
        if (a == null || ignoreYield) return;
        owner = false;
        a.ui.post(() -> {
            try { if (a.player != null) a.player.pause(); } catch (Throwable ignored) { }
        });
    }

    // ------------------------------------------------------------------ life

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        titles = in.getStringArrayExtra(EXTRA_TITLES);
        uris = in.getStringArrayExtra(EXTRA_URIS);
        if (titles == null) titles = new String[0];
        if (uris == null) uris = new String[0];
        int start = Math.max(0, Math.min(in.getIntExtra(EXTRA_INDEX, 0), Math.max(0, uris.length - 1)));
        if (uris.length == 0) {
            Toast.makeText(this, "চালানোর মতো কিছু নেই", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        current = this;
        buildUi();
        setupPlayer(start);
        setupSession();
        ui.post(ticker);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        savePos();
        if (current == this) {
            current = null;
            if (owner) {
                owner = false;
                try { stopService(new Intent(this, PlaybackService.class)); } catch (Throwable ignored) { }
            }
        }
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) { }
        session = null;
        if (player != null) {
            try { player.release(); } catch (Throwable ignored) { }
            player = null;
        }
        super.onDestroy();
    }

    // -------------------------------------------------------------------- ui

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView label(String t, int sp, boolean bold, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(v.getTypeface(), android.graphics.Typeface.BOLD);
        return v;
    }

    private Button button(String text, String desc, View.OnClickListener l) {
        Button x = new Button(this);
        x.setText(text);
        x.setAllCaps(false);
        x.setTextSize(17);
        x.setTextColor(INK);
        x.setMinHeight(dp(56));
        x.setContentDescription(desc);
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        g.setCornerRadius(dp(14));
        x.setBackground(g);
        x.setOnClickListener(l);
        return x;
    }

    private LinearLayout row(Button... bs) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        for (Button x : bs) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            r.addView(x, lp);
        }
        return r;
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(20), dp(16), dp(24));
        sv.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView head = label("অডিও প্লেয়ার", 15, false, MUTED);
        box.addView(head);
        tvTitle = label("", 24, true, INK);
        tvTitle.setPadding(0, dp(6), 0, dp(4));
        ViewCompat.setAccessibilityHeading(tvTitle, true);
        box.addView(tvTitle);
        tvTrack = label("", 15, false, MUTED);
        box.addView(tvTrack);

        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setPadding(dp(8), dp(20), dp(8), dp(8));
        seek.setContentDescription("অডিওর অবস্থান");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) tvTime.setText(timeText(p, (int) dur()));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (player != null) player.seekTo(s.getProgress());
            }
        });
        ViewCompat.addAccessibilityAction(seek, "১০ সেকেন্ড সামনে", (v, a) -> { skip(10000); return true; });
        ViewCompat.addAccessibilityAction(seek, "১০ সেকেন্ড পিছনে", (v, a) -> { skip(-10000); return true; });
        box.addView(seek, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tvTime = label("০:০০ / ০:০০", 16, false, INK);
        tvTime.setGravity(Gravity.CENTER);
        box.addView(tvTime, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button rew = button("⏪ ১০", "১০ সেকেন্ড পিছনে", v -> skip(-10000));
        bPlay = button("▶ চালান", "চালান", v -> exec("toggle"));
        GradientDrawable g = new GradientDrawable();
        g.setColor(ACCENT);
        g.setCornerRadius(dp(14));
        bPlay.setBackground(g);
        bPlay.setTextColor(0xFF1A1200);
        Button ff = button("১০ ⏩", "১০ সেকেন্ড সামনে", v -> skip(10000));
        LinearLayout main = row(rew, bPlay, ff);
        main.setPadding(0, dp(12), 0, 0);
        box.addView(main);

        box.addView(row(
                button("⏮ আগের", "আগের অডিও", v -> exec("prev")),
                button("পরের ⏭", "পরের অডিও", v -> exec("next"))));

        bSpeed = button("", "", v -> cycleSpeed());
        bRepeat = button("", "", v -> cycleRepeat());
        bSleep = button("", "", v -> cycleSleep());
        box.addView(row(bSpeed, bRepeat));
        box.addView(row(bSleep, button("✖ বন্ধ করুন", "প্লেয়ার বন্ধ করুন", v -> finish())));

        setContentView(sv);
    }

    // ---------------------------------------------------------------- player

    private void setupPlayer(int start) {
        player = new ExoPlayer.Builder(this)
                .setHandleAudioBecomingNoisy(true)
                .setSeekBackIncrementMs(10000)
                .setSeekForwardIncrementMs(10000)
                .build();
        player.setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true);
        List<MediaItem> items = new ArrayList<>();
        for (int i = 0; i < uris.length; i++) {
            String t = i < titles.length ? titles[i] : "অডিও";
            items.add(new MediaItem.Builder()
                    .setUri(Uri.parse(uris[i]))
                    .setMediaMetadata(new androidx.media3.common.MediaMetadata.Builder().setTitle(t).build())
                    .build());
        }
        long resume = Math.max(0, Store.getPos(this, uris[start])) * 1000L;
        player.setMediaItems(items, start, resume > 3000 ? resume : 0);
        speedIdx = 1;
        for (int i = 0; i < SPEEDS.length; i++) if (SPEEDS[i] == lastSpeed) speedIdx = i;
        player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIdx]));
        player.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean p) {
                paintPlay();
                applyState();
                updateService(p);
                if (!p) savePos();
            }
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                paintTitle();
                applyMeta();
            }
            @Override public void onPlaybackStateChanged(int st) {
                paintPlay();
                applyState();
            }
            @Override public void onPlayerError(PlaybackException e) {
                say("এই অডিওটা চালানো যায়নি (" + e.getErrorCodeName() + ")");
                if (player != null && player.hasNextMediaItem()) {
                    player.seekToNextMediaItem();
                    player.prepare();
                    player.play();
                }
            }
        });
        player.prepare();
        paintTitle();
        paintSpeed();
        paintRepeat();
        paintSleep();
        paintPlay();
        startPlayback();
    }

    private void startPlayback() {
        ignoreYield = true;
        try {
            try { PlayerActivity.yieldToOthers(); } catch (Throwable ignored) { }
            try { RadioHub.stopForOther(); } catch (Throwable ignored) { }
        } finally {
            ignoreYield = false;
        }
        owner = true;
        player.play();
    }

    private long dur() {
        long d = player == null ? C.TIME_UNSET : player.getDuration();
        return d == C.TIME_UNSET || d < 0 ? 0 : d;
    }

    private void exec(String cmd) {
        if (player == null) return;
        switch (cmd) {
            case "play":
                owner = true;
                if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
                player.play();
                break;
            case "pause":
                player.pause();
                break;
            case "toggle":
                if (player.isPlaying()) player.pause(); else exec("play");
                break;
            case "next":
                if (player.hasNextMediaItem()) player.seekToNextMediaItem();
                else say("এটাই শেষ অডিও");
                break;
            case "prev":
                player.seekToPrevious();      // restarts this one first when it has played a while
                break;
            case "ff":
                skip(10000);
                break;
            case "rew":
                skip(-10000);
                break;
            default:
                break;
        }
    }

    private void skip(long deltaMs) {
        if (player == null) return;
        long t = Math.max(0, player.getCurrentPosition() + deltaMs);
        long d = dur();
        if (d > 0 && t > d) t = d;
        player.seekTo(t);
        say((deltaMs > 0 ? "১০ সেকেন্ড সামনে" : "১০ সেকেন্ড পিছনে"));
    }

    private void cycleSpeed() {
        speedIdx = (speedIdx + 1) % SPEEDS.length;
        lastSpeed = SPEEDS[speedIdx];
        if (player != null) player.setPlaybackParameters(new PlaybackParameters(lastSpeed));
        paintSpeed();
    }

    private void cycleRepeat() {
        if (player == null) return;
        int m = player.getRepeatMode();
        player.setRepeatMode(m == Player.REPEAT_MODE_OFF ? Player.REPEAT_MODE_ALL
                : m == Player.REPEAT_MODE_ALL ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        paintRepeat();
    }

    private final Runnable sleepRun = new Runnable() {
        @Override public void run() {
            if (player != null) player.pause();
            sleepIdx = 0;
            paintSleep();
            say("টাইমার শেষ, অডিও থামানো হয়েছে");
        }
    };

    private void cycleSleep() {
        sleepIdx = (sleepIdx + 1) % SLEEP_MIN.length;
        ui.removeCallbacks(sleepRun);
        if (SLEEP_MIN[sleepIdx] > 0) ui.postDelayed(sleepRun, SLEEP_MIN[sleepIdx] * 60_000L);
        paintSleep();
    }

    // ---------------------------------------------------------------- paint

    private static String bn(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '0' && c <= '9' ? (char) ('০' + (c - '0')) : c);
        }
        return b.toString();
    }

    private static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return bn(h > 0 ? String.format("%d:%02d:%02d", h, m, sec) : String.format("%d:%02d", m, sec));
    }

    private static String spoken(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        String r = "";
        if (h > 0) r += bn(String.valueOf(h)) + " ঘণ্টা ";
        if (m > 0) r += bn(String.valueOf(m)) + " মিনিট ";
        r += bn(String.valueOf(sec)) + " সেকেন্ড";
        return r;
    }

    private String timeText(long pos, long dur) {
        return clock(pos) + " / " + clock(dur);
    }

    private void paintTitle() {
        if (player == null) return;
        int i = Math.max(0, player.getCurrentMediaItemIndex());
        String t = i < titles.length ? titles[i] : "অডিও";
        tvTitle.setText(t);
        tvTrack.setText(bn((i + 1) + " / " + uris.length));
        tvTrack.setContentDescription("তালিকার " + bn(String.valueOf(i + 1)) + " নম্বর, মোট " + bn(String.valueOf(uris.length)) + "টি");
    }

    private void paintPlay() {
        if (player == null) return;
        boolean p = player.isPlaying();
        boolean ended = player.getPlaybackState() == Player.STATE_ENDED;
        bPlay.setText(p ? "⏸ থামান" : ended ? "↺ আবার" : "▶ চালান");
        bPlay.setContentDescription(p ? "থামান" : ended ? "আবার শুরু থেকে চালান" : "চালান");
    }

    private void paintSpeed() {
        String s = bn(String.valueOf(SPEEDS[speedIdx]).replace(".0", ""));
        bSpeed.setText("গতি " + s + "x");
        bSpeed.setContentDescription("গতি " + s + " গুণ। বদলাতে চাপুন");
    }

    private void paintRepeat() {
        int m = player == null ? Player.REPEAT_MODE_OFF : player.getRepeatMode();
        String t = m == Player.REPEAT_MODE_ALL ? "সব আবার" : m == Player.REPEAT_MODE_ONE ? "এটা আবার" : "রিপিট বন্ধ";
        bRepeat.setText("🔁 " + t);
        bRepeat.setContentDescription("রিপিট: " + t + "। বদলাতে চাপুন");
    }

    private void paintSleep() {
        int m = SLEEP_MIN[sleepIdx];
        String t = m == 0 ? "টাইমার বন্ধ" : bn(String.valueOf(m)) + " মিনিট পরে বন্ধ";
        bSleep.setText("⏲ " + t);
        bSleep.setContentDescription("ঘুমের টাইমার: " + t + "। বদলাতে চাপুন");
    }

    /** twice a second: bar, clock, and the TalkBack description (only when the second changes) */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try {
                if (player != null && !dragging) {
                    long d = dur();
                    long p = player.getCurrentPosition();
                    if (seek.getMax() != (int) Math.max(1, d)) seek.setMax((int) Math.max(1, d));
                    seek.setProgress((int) Math.min(p, Math.max(1, d)));
                    tvTime.setText(timeText(p, d));
                    long sec = p / 1000;
                    if (sec != lastSpokenSec) {
                        lastSpokenSec = sec;
                        ViewCompat.setStateDescription(seek, spoken(p) + (d > 0 ? ", মোট " + spoken(d) : ""));
                    }
                }
            } catch (Throwable ignored) { }
            ui.postDelayed(this, 500);
        }
    };

    private void say(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }

    private void savePos() {
        try {
            if (player == null) return;
            int i = player.getCurrentMediaItemIndex();
            if (i < 0 || i >= uris.length) return;
            long d = dur();
            long p = player.getCurrentPosition();
            Store.putPos(this, uris[i], d > 0 && p < d - 5000 ? p / 1000 : 0);
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------- media session / service

    private void setupSession() {
        try {
            session = new MediaSession(this, "AISmartTubeAudio");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { exec("play"); }
                @Override public void onPause() { exec("pause"); }
                @Override public void onStop() { exec("pause"); }
                @Override public void onSkipToNext() { exec("next"); }
                @Override public void onSkipToPrevious() { exec("prev"); }
                @Override public void onFastForward() { exec("ff"); }
                @Override public void onRewind() { exec("rew"); }
                @Override public void onSeekTo(long pos) { if (player != null) player.seekTo(pos); }
            });
            applyMeta();
            applyState();
            session.setActive(true);
            PlaybackService.sessionToken = session.getSessionToken();
        } catch (Throwable t) {
            t.printStackTrace();
            session = null;
        }
    }

    private void applyMeta() {
        if (session == null || player == null) return;
        try {
            int i = Math.max(0, player.getCurrentMediaItemIndex());
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, i < titles.length ? titles[i] : "অডিও")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, "AI Smart Tube")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, dur())
                    .build());
        } catch (Throwable ignored) { }
    }

    private void applyState() {
        if (session == null || player == null) return;
        try {
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                    | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_SEEK_TO;
            boolean p = player.isPlaying();
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(p ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            player.getCurrentPosition(), p ? SPEEDS[speedIdx] : 0f)
                    .build());
            if (!session.isActive()) session.setActive(true);
            if (p) PlaybackService.sessionToken = session.getSessionToken();
        } catch (Throwable ignored) { }
    }

    private void updateService(boolean playing) {
        if (!owner) return;
        try {
            if (!Store.settingBool(this, "bgPlay", true)) {
                stopService(new Intent(this, PlaybackService.class));
                return;
            }
            int i = player == null ? 0 : Math.max(0, player.getCurrentMediaItemIndex());
            Intent s = new Intent(this, PlaybackService.class)
                    .setAction(PlaybackService.ACTION_UPDATE)
                    .putExtra(PlaybackService.EXTRA_TITLE, i < titles.length ? titles[i] : "অডিও")
                    .putExtra(PlaybackService.EXTRA_PLAYING, playing);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }
}
