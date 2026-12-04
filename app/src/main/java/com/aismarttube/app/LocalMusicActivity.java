package com.aismarttube.app;

import android.Manifest;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Every song on the phone. A tap opens the normal player (the same one as for videos) with the
 * songs of this list as its playlist, starting at the tapped one.
 */
public class LocalMusicActivity extends AppCompatActivity {

    private static final int REQ_AUDIO = 77;
    /** an Intent can carry only about 1 MB, so the playlist is a window of songs around the tapped one */
    private static final int BEFORE = 100, AFTER = 300;

    private static final class Song {
        String title, artist, uri;
        long sec, added;
        int idx;
        String key;       // lower-case title + artist, for searching
    }

    private final List<Song> all = new ArrayList<>();
    private final List<Song> shown = new ArrayList<>();
    private RecyclerView.Adapter<RecyclerView.ViewHolder> adapter;
    private TextView status;
    private EditText search;
    private android.widget.Button bSort;
    private boolean newestFirst = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_simple_list);
        ((TextView) findViewById(R.id.barTitle)).setText("ফোনের গান");
        status = findViewById(R.id.status);

        try { newestFirst = getSharedPreferences("local_music", 0).getBoolean("newest", false); } catch (Throwable ignored) { }
        bSort = new android.widget.Button(this);
        bSort.setAllCaps(false);
        bSort.setTextSize(16);
        bSort.setOnClickListener(v -> {
            newestFirst = !newestFirst;
            try { getSharedPreferences("local_music", 0).edit().putBoolean("newest", newestFirst).apply(); } catch (Throwable ignored) { }
            applyFilter();
            status.announceForAccessibility(newestFirst ? "এখন সবচেয়ে নতুন গান আগে" : "এখন নামের বর্ণানুক্রমে");
        });
        bSort.setVisibility(android.view.View.GONE);

        search = new EditText(this);
        search.setHint("গান বা শিল্পীর নাম খুঁজুন");
        search.setContentDescription("গান খুঁজুন");
        search.setSingleLine(true);
        search.setTextColor(0xFFEAF5F3);
        search.setHintTextColor(0xFFA4BCC0);
        search.setTextSize(17);
        search.setPadding(dp(16), dp(10), dp(16), dp(10));
        search.setVisibility(android.view.View.GONE);
        ViewGroup root = (ViewGroup) status.getParent();
        root.addView(search, root.indexOfChild(status));
        root.addView(bSort, root.indexOfChild(search));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) { }
        });

        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override public int getItemCount() { return shown.size(); }

            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int t) {
                TextView v = new TextView(p.getContext());
                v.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                v.setMinHeight(dp(64));
                v.setGravity(Gravity.CENTER_VERTICAL);
                v.setPadding(dp(20), dp(12), dp(20), dp(12));
                v.setTextColor(0xFFEAF5F3);
                v.setTextSize(17);
                v.setClickable(true);
                v.setFocusable(true);
                v.setBackgroundResource(android.R.drawable.list_selector_background);
                return new RecyclerView.ViewHolder(v) { };
            }

            @Override
            public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) {
                final Song s = shown.get(pos);
                TextView v = (TextView) h.itemView;
                String sub = (s.artist.isEmpty() ? "" : s.artist + " · ") + clock(s.sec);
                v.setText(s.title + "\n" + sub);
                v.setContentDescription(s.title + ", " + sub);
                v.setOnClickListener(x -> play(s));
            }
        };
        list.setAdapter(adapter);
        load();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String bn(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '0' && c <= '9' ? (char) ('০' + (c - '0')) : c);
        }
        return b.toString();
    }

    private static String clock(long sec) {
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        return bn(h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s) : String.format(Locale.US, "%d:%02d", m, s));
    }

    private String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void load() {
        if (checkSelfPermission(permission()) != PackageManager.PERMISSION_GRANTED) {
            say("গান দেখাতে ফোনের অডিও ফাইল পড়ার অনুমতি লাগবে। অনুমতি চাওয়া হচ্ছে…");
            requestPermissions(new String[]{permission()}, REQ_AUDIO);
            return;
        }
        say("গান খোঁজা হচ্ছে…");
        new Thread(() -> {
            final List<Song> got = scan();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                all.clear();
                all.addAll(got);
                search.setVisibility(all.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
                bSort.setVisibility(all.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
                applyFilter();
            });
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_AUDIO) return;
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) load();
        else say("অনুমতি দেওয়া হয়নি, তাই গান দেখানো যাচ্ছে না। ফোনের সেটিংসে অ্যাপের অনুমতিতে অডিও চালু করুন।");
    }

    private List<Song> scan() {
        List<Song> out = new ArrayList<>();
        Cursor c = null;
        try {
            String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DATE_ADDED};
            // real songs: not ringtones, notifications or alarms, and not a few-second sound
            String sel = MediaStore.Audio.Media.DURATION + " >= 10000 AND " + MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND "
                    + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0 AND " + MediaStore.Audio.Media.IS_ALARM + " = 0";
            c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, sel, null,
                    MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC");
            if (c == null) return out;
            while (c.moveToNext()) {
                Song s = new Song();
                long id = c.getLong(0);
                String t = c.getString(1);
                String artist = c.getString(2);
                String name = c.getString(4);
                if (t == null || t.trim().isEmpty()) t = name == null ? "গান" : name.replaceAll("\\.[A-Za-z0-9]{2,4}$", "");
                s.title = t.trim();
                s.artist = artist == null || artist.contains("<unknown>") ? "" : artist.trim();
                s.sec = c.getLong(3) / 1000;
                s.added = c.getLong(5);
                s.idx = out.size();
                s.uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString();
                s.key = (s.title + " " + s.artist).toLowerCase(Locale.ROOT);
                out.add(s);
            }
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    private void applyFilter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Song s : all) if (q.isEmpty() || s.key.contains(q)) shown.add(s);
        final boolean nf = newestFirst;
        java.util.Collections.sort(shown, (a, b) -> nf ? Long.compare(b.added, a.added) : Integer.compare(a.idx, b.idx));
        bSort.setText(nf ? "ক্রম: সবচেয়ে নতুন আগে (বদলাতে চাপুন)" : "ক্রম: নামের বর্ণানুক্রমে (বদলাতে চাপুন)");
        bSort.setContentDescription(nf ? "ক্রম: সবচেয়ে নতুন গান আগে। নামের বর্ণানুক্রমে বদলাতে চাপুন" : "ক্রম: নামের বর্ণানুক্রমে। সবচেয়ে নতুন আগে বদলাতে চাপুন");
        adapter.notifyDataSetChanged();
        if (all.isEmpty()) say("ফোনে কোনো গান পাওয়া যায়নি।");
        else say(bn(String.valueOf(shown.size())) + "টি গান। চাপলে চলবে, সবগুলো একটা প্লেলিস্টের মতো পরপর বাজবে।");
    }

    private void say(String m) {
        status.setVisibility(android.view.View.VISIBLE);
        status.setText(m);
    }

    private void play(Song tapped) {
        int at = shown.indexOf(tapped);
        if (at < 0) return;
        int from = Math.max(0, at - BEFORE);
        int to = Math.min(shown.size(), at + AFTER);
        JSONArray a = new JSONArray();
        for (int i = from; i < to; i++) {
            Song s = shown.get(i);
            a.put(new VideoItem(s.title, s.uri, s.artist, "", s.sec, 0, "").toJson());
        }
        try {
            startActivity(new Intent(this, PlayerActivity.class)
                    .putExtra(PlayerActivity.EXTRA_QUEUE, a.toString())
                    .putExtra(PlayerActivity.EXTRA_INDEX, at - from)
                    .putExtra(PlayerActivity.EXTRA_ORDERED, true));
        } catch (Throwable t) {
            Toast.makeText(this, "প্লেয়ার খোলা যায়নি", Toast.LENGTH_SHORT).show();
        }
    }
}
