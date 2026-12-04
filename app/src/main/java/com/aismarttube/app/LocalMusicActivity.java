package com.aismarttube.app;

import android.content.ContentResolver;
import android.content.Intent;
import android.provider.DocumentsContract;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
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

    private static final int REQ_TREE = 78;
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
    private android.widget.Button bSort, bPick;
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
        bPick = new android.widget.Button(this);
        bPick.setAllCaps(false);
        bPick.setTextSize(16);
        bPick.setOnClickListener(v -> pickFolder());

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
        root.addView(bPick, root.indexOfChild(bSort));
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
                String sub = (s.artist.isEmpty() ? "" : s.artist + " · ") + (s.sec > 0 ? clock(s.sec) : "");
                v.setText(sub.isEmpty() ? s.title : s.title + "\n" + sub);
                v.setContentDescription(sub.isEmpty() ? s.title : s.title + ", " + sub);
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

    private Uri tree() {
        try {
            String t = getSharedPreferences("local_music", 0).getString("tree", "");
            return t.isEmpty() ? null : Uri.parse(t);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) {
            Toast.makeText(this, "ফোল্ডার বাছাই খোলা যায়নি", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) { }
        try { getSharedPreferences("local_music", 0).edit().putString("tree", u.toString()).apply(); } catch (Throwable ignored) { }
        load();
    }

    private void load() {
        bPick.setVisibility(android.view.View.VISIBLE);
        final Uri tree = tree();
        if (tree == null) {
            bPick.setText("গানের ফোল্ডার বেছে নিন");
            bPick.setContentDescription("গানের ফোল্ডার বেছে নিন। ফোনের গান যে ফোল্ডারে আছে সেটা দিন");
            say("গানের ফোল্ডারটা একবার বেছে নিন, যেমন Music বা Download। অ্যাপ শুধু ওই ফোল্ডারের গান দেখবে, ফোনের বাকি কিছু নয়।");
            return;
        }
        bPick.setText("ফোল্ডার বদলান");
        bPick.setContentDescription("গানের ফোল্ডার বদলান");
        say("গান খোঁজা হচ্ছে…");
        new Thread(() -> {
            final List<Song> got = scan(tree);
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

    private static boolean isAudio(String mime, String name) {
        if (mime != null && mime.startsWith("audio/")) return true;
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".aac") || n.endsWith(".wav")
                || n.endsWith(".ogg") || n.endsWith(".opus") || n.endsWith(".flac") || n.endsWith(".amr");
    }

    private List<Song> scan(Uri tree) {
        List<Song> found = new ArrayList<>();
        try {
            walk(tree, DocumentsContract.getTreeDocumentId(tree), found, 0);
        } catch (Throwable t) {
            t.printStackTrace();
        }
        java.util.Collections.sort(found, (a, b) -> a.title.compareToIgnoreCase(b.title));
        for (int i = 0; i < found.size(); i++) found.get(i).idx = i;
        return found;
    }

    private void walk(Uri tree, String docId, List<Song> out, int depth) {
        if (depth > 8 || out.size() > 8000) return;
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        android.database.Cursor c = null;
        List<String> dirs = new ArrayList<>();
        try {
            c = getContentResolver().query(kids, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null);
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) { dirs.add(id); continue; }
                if (!isAudio(mime, name)) continue;
                Song s = new Song();
                String t = name == null ? "গান" : name.replaceAll("\\.[A-Za-z0-9]{2,4}$", "");
                s.title = t.trim().isEmpty() ? "গান" : t.trim();
                s.artist = "";
                s.sec = 0;
                s.added = c.getLong(3);
                s.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                s.key = s.title.toLowerCase(Locale.ROOT);
                out.add(s);
            }
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            if (c != null) c.close();
        }
        for (String d : dirs) walk(tree, d, out, depth + 1);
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
        if (all.isEmpty()) say("এই ফোল্ডারে কোনো গান পাওয়া যায়নি। অন্য ফোল্ডার বেছে দেখুন।");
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
