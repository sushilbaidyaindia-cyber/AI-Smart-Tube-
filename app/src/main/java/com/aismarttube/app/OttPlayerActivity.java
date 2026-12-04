package com.aismarttube.app;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;

/** Plays one OTT title of the Jio plan (HLS, or DASH with Widevine). No queue, no download. */
public class OttPlayerActivity extends AppCompatActivity {

    static final String X_PROVIDER = "provider", X_TYPE = "type", X_CHANNEL = "channel", X_CONTENT = "content", X_SUB = "sub", X_TITLE = "title";

    private ExoPlayer player;
    private DefaultHttpDataSource.Factory http;
    private PlayerView pv;
    private TextView note;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private JioClient.Play drmFb;
    private boolean fbUsed;
    private boolean released;
    private String kind = "";
    private String lastInfo = "";

    /** which link answered with what HTTP code (without the query part, it carries tokens) */
    private String detail(Throwable e) {
        StringBuilder b = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException h =
                        (androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) t;
                String u = String.valueOf(h.dataSpec.uri);
                int q = u.indexOf('?');
                if (q >= 0) u = u.substring(0, q);
                b.append("\nHTTP ").append(h.responseCode).append(" এসেছে এই লিংক থেকে: ").append(u);
                try {
                    String body = new String(h.responseBody, "UTF-8").trim();
                    if (!body.isEmpty()) b.append("\nউত্তর: ").append(body.length() > 120 ? body.substring(0, 120) : body);
                } catch (Throwable ignored) { }
                break;
            }
        }
        if (b.length() == 0 && e.getMessage() != null) b.append(" — ").append(e.getMessage());
        if (!lastInfo.isEmpty()) b.append("\n[").append(lastInfo).append("]");
        return b.toString();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        pv = new PlayerView(this);
        pv.setUseController(true);
        pv.setControllerShowTimeoutMs(4000);
        root.addView(pv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        note = new TextView(this);
        note.setTextColor(0xFFEAF5F3);
        note.setTextSize(16);
        note.setPadding(32, 32, 32, 32);
        note.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(note, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        http = new DefaultHttpDataSource.Factory().setUserAgent(JioClient.UA_PLAYER).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000).setReadTimeoutMs(20000);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http)))
                .build();
        pv.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override public void onPlayerError(PlaybackException e) {
                if (drmFb != null && !fbUsed) {
                    fbUsed = true;
                    start(drmFb);
                    return;
                }
                say("চালানো গেল না (" + kind + "): " + e.getErrorCodeName() + detail(e));
            }
            @Override public void onPlaybackStateChanged(int st) {
                if (st == Player.STATE_READY) note.setVisibility(android.view.View.GONE);
            }
        });
        setTitle(getIntent().getStringExtra(X_TITLE));
        say("Jio থেকে লিংক আনা হচ্ছে…");
        resolve();
    }

    private void say(String m) {
        note.setVisibility(android.view.View.VISIBLE);
        note.setText(m);
    }

    private void resolve() {
        final String prov = str(X_PROVIDER), type = str(X_TYPE), ch = str(X_CHANNEL), co = str(X_CONTENT), sub = str(X_SUB);
        new Thread(() -> {
            JioClient.Play p = null;
            String err = "";
            try { p = JioClient.premium(getApplicationContext(), prov, type, ch, co, sub); }
            catch (Throwable t) { err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(); }
            final JioClient.Play fp = p;
            final String fe = err;
            ui.post(() -> {
                if (released || isFinishing()) return;
                if (fp == null) { say(fe); return; }
                drmFb = fp.drmFallback;
                start(fp);
            });
        }, "ott-resolve").start();
    }

    private String str(String k) {
        String v = getIntent().getStringExtra(k);
        return v == null ? "" : v;
    }

    private void start(JioClient.Play p) {
        http.setDefaultRequestProperties(p.headers);
        kind = p.drm ? "DRM" : "HLS";
        lastInfo = p.info;
        MediaItem mi;
        if (p.drm) {
            mi = new MediaItem.Builder().setUri(p.url).setMimeType(MimeTypes.APPLICATION_MPD)
                    .setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                            .setLicenseUri(p.license).setLicenseRequestHeaders(p.licenseHeaders).setMultiSession(true).build())
                    .build();
        } else {
            mi = new MediaItem.Builder().setUri(p.url).setMimeType(MimeTypes.APPLICATION_M3U8).build();
        }
        say("চালু হচ্ছে… (" + (p.drm ? "DRM" : "HLS") + ")");
        player.setMediaItem(mi);
        player.prepare();
        player.play();
    }

    @Override protected void onStop() {
        super.onStop();
        if (player != null) player.pause();
    }

    @Override protected void onDestroy() {
        released = true;
        if (player != null) { player.release(); player = null; }
        super.onDestroy();
    }
}
