package com.aismarttube.app;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import android.os.Bundle;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The OTT apps that come with the Jio plan: first the list of them, then what one of them has,
 * with language / type / genre filters. Lists only: nothing plays from here yet.
 */
public class OttActivity extends AppCompatActivity {

    private static final int PAGE = 30;

    private static final class Row {
        String title, sub;
        Runnable onTap;
    }

    private final List<Row> rows = new ArrayList<>();
    private RecyclerView.Adapter<RecyclerView.ViewHolder> adapter;
    private TextView status, bar;
    private LinearLayout filterBox;
    private int token;                       // drops answers of an older request

    private List<JioOtt.Provider> providers;
    private JioOtt.Provider current;         // null = the provider list is showing
    private List<JioOtt.Filter> filters = new ArrayList<>();
    private final Map<String, String> chosen = new LinkedHashMap<>();
    private int page = 1;
    private boolean more, loading;
    private final List<JioOtt.Item> items = new ArrayList<>();
    private String query = "";               // search over the titles loaded so far
    private boolean dubOnly;                 // only titles that say "dub" somewhere
    private Button bSearch, bDub;
    private static final int MAX_PAGES = 20;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_simple_list);
        bar = findViewById(R.id.barTitle);
        status = findViewById(R.id.status);
        ViewGroup root = (ViewGroup) status.getParent();
        filterBox = new LinearLayout(this);
        filterBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(filterBox, root.indexOfChild(status));

        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override public int getItemCount() { return rows.size(); }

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
                final Row r = rows.get(pos);
                TextView v = (TextView) h.itemView;
                v.setText(r.sub.isEmpty() ? r.title : r.title + "\n" + r.sub);
                v.setContentDescription(r.sub.isEmpty() ? r.title : r.title + ", " + r.sub);
                v.setOnClickListener(x -> { if (r.onTap != null) r.onTap.run(); });
            }
        };
        list.setAdapter(adapter);
        showProviders();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String bn(int n) {
        StringBuilder b = new StringBuilder();
        for (char c : String.valueOf(n).toCharArray()) b.append(c >= '0' && c <= '9' ? (char) ('\u09E6' + (c - '0')) : c);
        return b.toString();
    }

    private void say(String m) {
        status.setVisibility(View.VISIBLE);
        status.setText(m);
    }

    private Row row(String title, String sub, Runnable tap) {
        Row r = new Row();
        r.title = title;
        r.sub = sub == null ? "" : sub;
        r.onTap = tap;
        return r;
    }

    @Override
    public void onBackPressed() {
        if (current != null) showProviders();
        else super.onBackPressed();
    }

    // ------------------------------------------------------------------ providers

    private void showProviders() {
        current = null;
        token++;
        filterBox.removeAllViews();
        bar.setText("ওটিটি");
        rows.clear();
        adapter.notifyDataSetChanged();
        if (providers != null) { fillProviders(); return; }
        if (!JioClient.isLoggedIn(this)) {
            say("আগে লাইভ টিভির অংশে Jio নম্বর দিয়ে লগইন করুন, তারপর এখানে আসুন।");
            return;
        }
        say("আপনার প্ল্যানের ওটিটি তালিকা আনা হচ্ছে…");
        final int my = token;
        new Thread(() -> {
            List<JioOtt.Provider> got = null;
            String err = "";
            try { got = JioOtt.providers(this); } catch (Throwable t) { err = String.valueOf(t.getMessage()); }
            final List<JioOtt.Provider> g = got;
            final String e = err;
            runOnUiThread(() -> {
                if (isFinishing() || my != token) return;
                if (g == null) { say("তালিকা আসেনি: " + e); return; }
                providers = g;
                fillProviders();
            });
        }).start();
    }

    private void fillProviders() {
        rows.clear();
        for (final JioOtt.Provider p : providers) {
            rows.add(row(p.name, "ক্যাটালগ দেখতে চাপুন", () -> openProvider(p)));
        }
        adapter.notifyDataSetChanged();
        say(bn(providers.size()) + "টি ওটিটি আপনার প্ল্যানে আছে।");
    }

    // ------------------------------------------------------------------ one provider

    private void openProvider(JioOtt.Provider p) {
        current = p;
        token++;
        bar.setText(p.name);
        rows.clear();
        items.clear();
        chosen.clear();
        query = "";
        dubOnly = false;
        filters = new ArrayList<>();
        filterBox.removeAllViews();
        adapter.notifyDataSetChanged();
        say("ফিল্টার আনা হচ্ছে…");
        final int my = token;
        new Thread(() -> {
            final List<JioOtt.Filter> f = JioOtt.filters(this, p.contentId);
            runOnUiThread(() -> {
                if (isFinishing() || my != token) return;
                filters = f;
                for (JioOtt.Filter x : f) {                 // Bengali is chosen to begin with, when this provider has it
                    if (JioOtt.isLanguage(x)) {
                        String k = JioOtt.bengaliKey(x);
                        if (!k.isEmpty()) chosen.put(x.name, k);
                    }
                }
                buildFilterButtons();
                reload();
            });
        }).start();
    }

    private String label(JioOtt.Filter f) {
        String key = chosen.get(f.name);
        if (key == null) return "সব";
        for (String[] v : f.values) if (v[0].equals(key)) return v[1];
        return key;
    }

    private String kind(JioOtt.Filter f) {
        String l = f.name.toLowerCase();
        if (l.contains("language")) return "ভাষা";
        if (l.contains("genre")) return "ঘরানা";
        return "ধরন";
    }

    private void buildFilterButtons() {
        filterBox.removeAllViews();
        bSearch = new Button(this);
        bSearch.setAllCaps(false);
        bSearch.setTextSize(16);
        bSearch.setOnClickListener(v -> askSearch());
        filterBox.addView(bSearch);
        bDub = new Button(this);
        bDub.setAllCaps(false);
        bDub.setTextSize(16);
        bDub.setOnClickListener(v -> {
            dubOnly = !dubOnly;
            if (dubOnly) loadMoreForFilter();
            render(new JioOtt.Catalog());
            bar.announceForAccessibility(dubOnly ? "শুধু ডাবিং চালু" : "ডাবিং ফিল্টার বন্ধ");
        });
        filterBox.addView(bDub);
        updateExtraButtons();
        for (final JioOtt.Filter f : filters) {
            Button bt = new Button(this);
            bt.setAllCaps(false);
            bt.setTextSize(16);
            String t = kind(f) + ": " + label(f);
            bt.setText(t + " (বদলাতে চাপুন)");
            bt.setContentDescription(t + ". বদলাতে চাপুন");
            bt.setOnClickListener(v -> pick(f));
            filterBox.addView(bt);
        }
    }

    private void updateExtraButtons() {
        String a = query.isEmpty() ? "খুঁজুন" : "খোঁজা: " + query;
        bSearch.setText(a + " (চাপুন)");
        bSearch.setContentDescription(query.isEmpty() ? "নাম দিয়ে খুঁজুন" : "খোঁজা হচ্ছে " + query + ". বদলাতে চাপুন");
        String d = dubOnly ? "শুধু ডাবিং: চালু" : "শুধু ডাবিং: বন্ধ";
        bDub.setText(d + " (বদলাতে চাপুন)");
        bDub.setContentDescription(d + ". বদলাতে চাপুন");
    }

    private void askSearch() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setText(query);
        et.setHint("সিনেমা বা সিরিজের নাম");
        new AlertDialog.Builder(this)
                .setTitle("খুঁজুন")
                .setMessage("Jio-র কোনো সার্চ নেই। তাই এই ওটিটির যতগুলো নাম আনা যায় (সর্বোচ্চ " + bn(MAX_PAGES * PAGE) + "টি) তার মধ্যে খোঁজা হবে।")
                .setView(et)
                .setPositiveButton("খুঁজুন", (d, w) -> {
                    query = et.getText().toString().trim();
                    updateExtraButtons();
                    if (!query.isEmpty()) loadMoreForFilter();
                    render(new JioOtt.Catalog());
                })
                .setNegativeButton("মুছুন", (d, w) -> {
                    query = "";
                    updateExtraButtons();
                    render(new JioOtt.Catalog());
                })
                .show();
    }

    private void loadMoreForFilter() {
        if (more && !loading && page < MAX_PAGES) { page++; fetch(); }
    }

    private boolean matches(JioOtt.Item it) {
        if (!query.isEmpty() && !it.title.toLowerCase().contains(query.toLowerCase())) return false;
        if (dubOnly) {
            String all = (it.title + " " + it.subtitle + " " + it.description).toLowerCase();
            if (!(all.contains("dub") || all.contains("ডাব"))) return false;
        }
        return true;
    }

    private void pick(final JioOtt.Filter f) {
        final List<String> names = new ArrayList<>();
        names.add("সব");
        for (String[] v : f.values) names.add(v[1]);
        new AlertDialog.Builder(this)
                .setTitle(kind(f))
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    if (which == 0) chosen.remove(f.name);
                    else chosen.put(f.name, f.values.get(which - 1)[0]);
                    buildFilterButtons();
                    reload();
                })
                .show();
    }

    private void reload() {
        token++;
        page = 1;
        items.clear();
        rows.clear();
        adapter.notifyDataSetChanged();
        fetch();
    }

    private void fetch() {
        if (current == null || loading) return;
        loading = true;
        say(page == 1 ? "তালিকা আনা হচ্ছে…" : "আরও আনা হচ্ছে…");
        final int my = token;
        final JioOtt.Provider p = current;
        final int pg = page;
        final Map<String, String> q = new LinkedHashMap<>(chosen);
        final List<JioOtt.Filter> fl = filters;
        new Thread(() -> {
            JioOtt.Catalog c = null;
            String err = "";
            try { c = JioOtt.catalog(this, p.contentId, pg, PAGE, q, fl); } catch (Throwable t) { err = String.valueOf(t.getMessage()); }
            final JioOtt.Catalog cc = c;
            final String e = err;
            runOnUiThread(() -> {
                if (my != token) return;
                loading = false;
                if (isFinishing()) return;
                if (cc == null) { say("ক্যাটালগ আসেনি: " + e); return; }
                items.addAll(cc.items);
                more = cc.items.size() >= PAGE / 2;
                render(cc);
                if ((!query.isEmpty() || dubOnly) && more && page < MAX_PAGES && shownCount() < 5) { page++; fetch(); }
            });
        }).start();
    }

    private int shownCount() {
        int n = 0;
        for (JioOtt.Item it : items) if (matches(it)) n++;
        return n;
    }

    private void render(JioOtt.Catalog last) {
        rows.clear();
        int n = 0;
        for (final JioOtt.Item it : items) {
            if (!matches(it)) continue;
            n++;
            rows.add(row(it.title, it.subtitle, () -> details(it)));
        }
        if (more && !items.isEmpty() && page < MAX_PAGES) {
            rows.add(row("আরও দেখান", "পরের পাতা আনতে চাপুন", () -> { page++; fetch(); }));
        }
        adapter.notifyDataSetChanged();
        boolean filtering = !query.isEmpty() || dubOnly;
        if (n == 0) {
            String m = filtering ? "এখন পর্যন্ত আনা " + bn(items.size()) + "টির মধ্যে মেলেনি।" + (more && page < MAX_PAGES ? " আরও আনা হচ্ছে বা “আরও দেখান” চাপুন।" : "")
                    : "এই ফিল্টারে কিছু পাওয়া যায়নি।";
            if (!filtering && !last.note.isEmpty()) m += " Jio-র উত্তর: " + last.note;
            else if (!filtering && !chosen.isEmpty()) m += " ফিল্টার বদলে বা “সব” করে দেখুন।";
            say(m);
        } else {
            say(bn(n) + "টি দেখানো হচ্ছে। চাপলে বিবরণ আসবে, সেখান থেকে চালানো যাবে।");
        }
    }

    private void details(final JioOtt.Item it) {
        String m = (it.subtitle.isEmpty() ? "" : it.subtitle + "\n\n") + (it.description.isEmpty() ? "বিবরণ নেই।" : it.description);
        new AlertDialog.Builder(this).setTitle(it.title).setMessage(m)
                .setPositiveButton("চালান", (d, w) -> play(it))
                .setNegativeButton("বন্ধ", null).show();
    }

    private void play(JioOtt.Item it) {
        if (current == null) return;
        if (it.streamType.equals("vod") && (it.contentId.isEmpty() || it.subCategoryId.isEmpty())) {
            say("এই নামের জন্য চালানোর তথ্য পাওয়া যায়নি।");
            return;
        }
        startActivity(new android.content.Intent(this, OttPlayerActivity.class)
                .putExtra(OttPlayerActivity.X_PROVIDER, current.contentId)
                .putExtra(OttPlayerActivity.X_TYPE, it.streamType)
                .putExtra(OttPlayerActivity.X_CHANNEL, it.channelId)
                .putExtra(OttPlayerActivity.X_CONTENT, it.contentId)
                .putExtra(OttPlayerActivity.X_SUB, it.subCategoryId)
                .putExtra(OttPlayerActivity.X_TITLE, it.title));
    }
}
