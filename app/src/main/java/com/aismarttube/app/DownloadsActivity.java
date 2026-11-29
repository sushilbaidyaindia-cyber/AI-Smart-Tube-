package com.aismarttube.app;

import android.app.DownloadManager;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** What was downloaded (M4A / MP3): play here, skip 10 s, delete. */
public class DownloadsActivity extends AppCompatActivity {

    private static final class Row {
        int index;          // position in the saved list
        String title, type, uri;
        long dm;
        String state;       // "ready" | "running" | "failed"
        int percent;
    }

    private final List<Row> rows = new ArrayList<>();
    private RecyclerView.Adapter<RecyclerView.ViewHolder> adapter;
    private TextView status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_simple_list);
        ((TextView) findViewById(R.id.barTitle)).setText("ডাউনলোড");
        status = findViewById(R.id.status);
        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override public int getItemCount() { return rows.size(); }

            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int t) {
                android.widget.LinearLayout row = new android.widget.LinearLayout(p.getContext());
                row.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                TextView v = new TextView(p.getContext());
                v.setId(android.R.id.text1);
                v.setLayoutParams(new android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                v.setMinHeight(dp(64));
                v.setGravity(Gravity.CENTER_VERTICAL);
                v.setPadding(dp(20), dp(12), dp(8), dp(12));
                v.setTextColor(0xFFEAF5F3);
                v.setTextSize(17);
                v.setClickable(true);
                v.setFocusable(true);
                v.setBackgroundResource(android.R.drawable.list_selector_background);
                row.addView(v);
                android.widget.Button del = new android.widget.Button(p.getContext());
                del.setId(android.R.id.button1);
                del.setText("মুছুন");
                del.setAllCaps(false);
                del.setMinWidth(dp(72));
                del.setLayoutParams(new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
                ((android.widget.LinearLayout.LayoutParams) del.getLayoutParams()).setMargins(0, 0, dp(12), 0);
                row.addView(del);
                return new RecyclerView.ViewHolder(row) { };
            }

            @Override
            public void onBindViewHolder(RecyclerView.ViewHolder h, int pos) {
                final Row r = rows.get(pos);
                TextView v = h.itemView.findViewById(android.R.id.text1);
                android.widget.Button del = h.itemView.findViewById(android.R.id.button1);
                String st = "ready".equals(r.state)
                        ? "প্রস্তুত"
                        : "running".equals(r.state) ? "নামছে " + VideoItem.formatCountBn(r.percent) + "%" : "ব্যর্থ";
                String line = r.type.toUpperCase() + " · " + st;
                v.setText(r.title + "\n" + line);
                v.setContentDescription(r.title + ", " + line);
                v.setOnClickListener(x -> tap(pos));
                v.setOnLongClickListener(x -> { confirmDelete(r); return true; });
                del.setContentDescription("মুছুন: " + r.title);
                del.setOnClickListener(x -> confirmDelete(r));
            }
        };
        list.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void refresh() {
        rows.clear();
        JSONArray a = DownloadLog.all(this);
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Row r = new Row();
            r.index = i;
            r.title = o.optString("title", "অডিও");
            r.type = o.optString("type", "m4a");
            r.uri = o.optString("uri", "");
            r.dm = o.optLong("dm", 0);
            r.state = "ready";
            if (r.dm > 0 && dm != null) {
                r.state = "failed";
                Cursor c = null;
                try {
                    c = dm.query(new DownloadManager.Query().setFilterById(r.dm));
                    if (c != null && c.moveToFirst()) {
                        int st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                        if (st == DownloadManager.STATUS_SUCCESSFUL) {
                            Uri u = dm.getUriForDownloadedFile(r.dm);
                            r.uri = u == null ? "" : u.toString();
                            r.state = r.uri.isEmpty() ? "failed" : "ready";
                        } else if (st == DownloadManager.STATUS_FAILED) {
                            r.state = "failed";
                        } else {
                            r.state = "running";
                            long tot = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                            long got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                            r.percent = tot > 0 ? (int) (got * 100 / tot) : 0;
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) c.close();
                }
            }
            rows.add(r);
        }
        adapter.notifyDataSetChanged();
        status.setVisibility(View.VISIBLE);
        status.setText(rows.isEmpty()
                ? "এখনো কিছু ডাউনলোড করা হয়নি। প্লেয়ারে M4A বা MP3 ডাউনলোড বোতাম আছে।"
                : rows.size() + "টি ডাউনলোড। চাপলে চলবে। প্রতিটির পাশে মুছুন বোতাম আছে।");
    }

    private void tap(int pos) {
        if (pos < 0 || pos >= rows.size()) return;
        Row r = rows.get(pos);
        if ("running".equals(r.state)) { toast("এখনও নামছে, একটু অপেক্ষা করুন"); return; }
        if (!"ready".equals(r.state) || r.uri.isEmpty()) { toast("এই ডাউনলোডটি ব্যর্থ হয়েছে। মুছে আবার চেষ্টা করুন।"); return; }
        openPlayer(r);
    }

    /** the full audio player opens with every ready download as its playlist, starting at the tapped one */
    private void openPlayer(Row tapped) {
        ArrayList<String> t = new ArrayList<>();
        ArrayList<String> u = new ArrayList<>();
        int start = 0;
        for (Row x : rows) {
            if (!"ready".equals(x.state) || x.uri.isEmpty()) continue;
            if (x == tapped) start = t.size();
            t.add(x.title);
            u.add(x.uri);
        }
        android.content.Intent i = new android.content.Intent(this, AudioPlayerActivity.class)
                .putExtra(AudioPlayerActivity.EXTRA_TITLES, t.toArray(new String[0]))
                .putExtra(AudioPlayerActivity.EXTRA_URIS, u.toArray(new String[0]))
                .putExtra(AudioPlayerActivity.EXTRA_INDEX, start);
        startActivity(i);
    }

    private void confirmDelete(final Row r) {
        new AlertDialog.Builder(this)
                .setTitle(r.title)
                .setMessage("এই ডাউনলোড মুছবেন? ফাইলটিও ফোন থেকে মুছে যাবে।")
                .setPositiveButton("মুছুন", (d, w) -> deleteRow(r))
                .setNegativeButton("থাক", null)
                .show();
    }

    private static final int REQ_DEL = 91;
    private Row delRow;

    private void deleteRow(Row r) {
        boolean gone = true;
        try {
            if (r.dm > 0) {
                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) dm.remove(r.dm);
            } else if (!r.uri.isEmpty()) {
                Uri u = Uri.parse(r.uri);
                if (ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) {
                    try {
                        getContentResolver().delete(u, null, null);
                    } catch (SecurityException se) {
                        // the file is not owned by this install: ask the user to allow the delete
                        gone = false;
                        if (android.os.Build.VERSION.SDK_INT >= 30) {
                            delRow = r;
                            android.app.PendingIntent pi = android.provider.MediaStore.createDeleteRequest(
                                    getContentResolver(), java.util.Collections.singletonList(u));
                            startIntentSenderForResult(pi.getIntentSender(), REQ_DEL, null, 0, 0, 0);
                            return;
                        }
                    }
                } else if (u.getPath() != null) {
                    File f = new File(u.getPath());
                    if (f.exists()) gone = f.delete();
                }
            }
        } catch (Throwable e) {
            gone = false;
        }
        if (!gone) { toast("ফাইলটি মোছা যায়নি"); return; }
        DownloadLog.removeAt(this, r.index);
        refresh();
        status.announceForAccessibility("মুছে ফেলা হয়েছে");
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DEL && delRow != null) {
            if (res == RESULT_OK) {
                DownloadLog.removeAt(this, delRow.index);
                refresh();
                status.announceForAccessibility("মুছে ফেলা হয়েছে");
            } else {
                toast("মোছা হয়নি");
            }
            delRow = null;
        }
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }

}
