package com.aismarttube.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The OTT providers (ZEE5, hoichoi, SonyLIV …) that come with the Jio plan, and what each one offers.
 * Written after the open source JioTV Go ("premium providers"): the same Jio servers and requests,
 * for the logged-in Jio number. Everything here only reads lists; it does not play anything yet.
 */
final class JioOtt {

    private JioOtt() { }

    private static final String ACTIVE_PLANS = JioClient.API + "/userservice/apis/v1/plans";
    private static final String PACKS = "https://tv.media.jio.com/apis/v2.1/plans/get?langId=6";
    private static final String CONFIG = "https://api-jiotv.media.jio.com";
    private static final String CONTENT = "https://content-jiotv.media.jio.com";
    private static final String IMAGES = "https://img.media.jio.com/";

    static final class Provider {
        String id = "";          // the plan's identifier, e.g. "Z0177"
        String contentId = "";   // the number the catalog uses, e.g. "200169"
        String name = "";
        String taxonomy = "";
    }

    static final class Filter {
        String name = "";
        final List<String[]> values = new ArrayList<>();   // {key, label}
    }

    static final class Item {
        String id = "", title = "", subtitle = "", description = "", image = "";
        String streamType = "", channelId = "", contentId = "", subCategoryId = "";
    }

    static final class Catalog {
        final List<Item> items = new ArrayList<>();
        int code;
        String message = "";
        String note = "";        // what Jio answered when nothing could be listed (to find out why)
    }

    // ------------------------------------------------------------------ headers

    private static Map<String, String> authHeaders(Context c) {
        return JioClient.listHeaders(JioClient.cred(c), true);
    }

    private static Map<String, String> configHeaders(Context c) {
        Map<String, String> h = authHeaders(c);
        String tok = JioClient.cred(c).optString("auth", "");
        if (!tok.isEmpty()) h.put("X-AccessToken", tok);
        h.put("X-VersionCode", "4.0");
        h.put("X-Platform", "android");
        return h;
    }

    private static Map<String, String> plansHeaders(Context c, boolean active) {
        if (!active) {
            Map<String, String> h = authHeaders(c);
            h.put("X-Platform", "android_mobile");
            return h;
        }
        JSONObject o = JioClient.cred(c);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", JioClient.UA_OKHTTP);
        h.put("Accept", "application/json");
        h.put("devicetype", "phone");
        h.put("os", "android");
        h.put("versionCode", JioClient.VERSION_CODE);
        h.put("Connection", "close");
        h.put("accessToken", o.optString("auth", ""));
        if (!o.optString("uid", "").isEmpty()) h.put("uniqueId", o.optString("uid", ""));
        return h;
    }

    // ------------------------------------------------------------------ providers

    private static String norm(String s) {
        String l = s == null ? "" : s.trim().toLowerCase(Locale.ROOT).replace("+", "plus");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.length(); i++) {
            char ch = l.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) b.append(ch);
        }
        return b.toString();
    }

    private static List<String> candidates(String name) {
        List<String> out = new ArrayList<>();
        if (name == null || name.trim().isEmpty()) return out;
        List<String> v = new ArrayList<>();
        v.add(name.trim());
        int p = name.indexOf('(');
        if (p > 0 && !name.substring(0, p).trim().isEmpty()) v.add(name.substring(0, p).trim());
        for (String x : v) {
            String n = norm(x);
            if (!n.isEmpty() && !out.contains(n)) out.add(n);
        }
        return out;
    }

    private static void collect(JSONArray ps, List<Provider> out, Set<String> seen) {
        if (ps == null) return;
        for (int i = 0; i < ps.length(); i++) {
            JSONObject p = ps.optJSONObject(i);
            if (p == null) continue;
            String id = p.optString("id", "").trim();
            if (id.isEmpty()) id = p.optString("providerId", "").trim();
            String name = p.optString("name", "").trim();
            if (name.isEmpty()) name = p.optString("providerName", "").trim();
            String key = id.toUpperCase(Locale.ROOT);
            if (key.isEmpty()) key = name.toLowerCase(Locale.ROOT);
            if (key.isEmpty() || !seen.add(key)) continue;
            Provider r = new Provider();
            r.id = id;
            r.name = name.isEmpty() ? id : name;
            r.taxonomy = p.optString("provider", "").trim();
            r.contentId = id;
            out.add(r);
        }
    }

    private static List<Provider> parseProviders(String body) throws Exception {
        JSONObject j = new JSONObject(body);
        List<Provider> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        JSONArray pk = j.optJSONArray("PackageInfo");
        if (pk != null) {
            for (int i = 0; i < pk.length(); i++) {
                JSONObject x = pk.optJSONObject(i);
                if (x == null || !x.optBoolean("isactive", false)) continue;
                JSONObject d = x.optJSONObject("packageDetail");
                if (d != null) collect(d.optJSONArray("providers"), out, seen);
            }
            if (out.isEmpty()) {            // some answers leave out "isactive"
                for (int i = 0; i < pk.length(); i++) {
                    JSONObject x = pk.optJSONObject(i);
                    JSONObject d = x == null ? null : x.optJSONObject("packageDetail");
                    if (d != null) collect(d.optJSONArray("providers"), out, seen);
                }
            }
        }
        if (out.isEmpty()) {
            JSONObject r = j.optJSONObject("result");
            JSONArray plans = r == null ? null : r.optJSONArray("plans");
            if (plans != null) {
                for (int i = 0; i < plans.length(); i++) {
                    JSONObject x = plans.optJSONObject(i);
                    if (x != null) collect(x.optJSONArray("providers"), out, seen);
                }
            }
        }
        return out;
    }

    private static Map<String, String> directory;
    private static long directoryAt;

    private static synchronized Map<String, String> directory(Context c) throws Exception {
        if (directory != null && System.currentTimeMillis() - directoryAt < 5 * 60 * 1000L) return directory;
        JioClient.Resp r = JioClient.http("GET", CONFIG + "/cnf/provider", configHeaders(c), null);
        if (r.code != 200) throw new Exception("প্রোভাইডারের তালিকা আসেনি (কোড " + r.code + "). " + JioClient.shortBody(r.body));
        Map<String, String> m = new HashMap<>();
        JSONObject data = new JSONObject(r.body).optJSONObject("data");
        JSONArray a = data == null ? null : data.optJSONArray("provider");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                String n = norm(x.optString("provider", ""));
                String id = x.optString("providerId", "").trim();
                if (n.isEmpty() || id.isEmpty() || m.containsKey(n)) continue;
                m.put(n, id);
            }
        }
        directory = m;
        directoryAt = System.currentTimeMillis();
        return m;
    }

    private static String lookup(List<String> names, Map<String, String> dir) {
        List<String> cands = new ArrayList<>();
        for (String n : names) cands.addAll(candidates(n));
        for (String c : cands) if (dir.containsKey(c)) return dir.get(c);
        for (String c : cands) {
            if (c.length() < 4) continue;
            String bestName = "", best = "";
            for (Map.Entry<String, String> e : dir.entrySet()) {
                String dn = e.getKey();
                if (dn.length() < 4) continue;
                if (!c.contains(dn) && !dn.contains(c)) continue;
                if (dn.length() > bestName.length() || (dn.length() == bestName.length() && dn.compareTo(bestName) < 0)) {
                    bestName = dn;
                    best = e.getValue();
                }
            }
            if (!best.isEmpty()) return best;
        }
        return "";
    }

    /** the providers of this Jio number's plans, each with the number the catalog needs */
    static List<Provider> providers(Context c) throws Exception {
        JioClient.ensureFresh(c);
        List<Provider> found = new ArrayList<>();
        String lastNote = "";
        for (int attempt = 0; attempt < 2 && found.isEmpty(); attempt++) {
            boolean active = attempt == 0;
            JioClient.Resp r = JioClient.http("GET", active ? ACTIVE_PLANS : PACKS, plansHeaders(c, active), null);
            if (r.code != 200) {
                lastNote = "কোড " + r.code + ". " + JioClient.shortBody(r.body);
                continue;
            }
            try {
                found = parseProviders(r.body);
            } catch (Throwable t) {
                lastNote = "উত্তর পড়া যায়নি: " + JioClient.shortBody(r.body);
            }
            if (found.isEmpty() && lastNote.isEmpty()) lastNote = "প্ল্যানে কোনো ওটিটি প্রোভাইডার নেই: " + JioClient.shortBody(r.body);
        }
        if (found.isEmpty()) throw new Exception(lastNote.isEmpty() ? "কোনো ওটিটি প্রোভাইডার পাওয়া যায়নি" : lastNote);
        try {
            Map<String, String> dir = directory(c);
            for (Provider p : found) {
                List<String> names = new ArrayList<>();
                if (!p.taxonomy.isEmpty()) names.add(p.taxonomy);
                names.add(p.name);
                String id = lookup(names, dir);
                if (!id.isEmpty()) p.contentId = id;
            }
        } catch (Throwable t) {
            // the entitlement id stays: the catalog may refuse it, and the screen then says so
        }
        return found;
    }

    // ------------------------------------------------------------------ filters (language, type, genre)

    static List<Filter> filters(Context c, String contentProviderId) {
        List<Filter> out = new ArrayList<>();
        try {
            JioClient.Resp r = JioClient.http("GET", CONFIG + "/cnf/provider?providerId=" + URLEncoder.encode(contentProviderId, "UTF-8"),
                    configHeaders(c), null);
            if (r.code != 200) return out;
            JSONObject data = new JSONObject(r.body).optJSONObject("data");
            JSONArray a = data == null ? null : data.optJSONArray("provider");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject pr = a.optJSONObject(i);
                if (pr == null) continue;
                String pid = pr.optString("providerId", "").trim();
                if (!pid.isEmpty() && !pid.equalsIgnoreCase(contentProviderId)) continue;
                JSONArray fs = pr.optJSONArray("filters");
                if (fs == null) continue;
                for (int k = 0; k < fs.length(); k++) {
                    JSONObject f = fs.optJSONObject(k);
                    if (f == null) continue;
                    String nm = f.optString("filterName", "").trim();
                    String low = nm.toLowerCase(Locale.ROOT);
                    if (nm.isEmpty() || !(low.contains("genre") || low.contains("type") || low.contains("language"))) continue;
                    boolean dup = false;
                    for (Filter x : out) if (x.name.equals(nm)) dup = true;
                    if (dup) continue;
                    Filter fl = new Filter();
                    fl.name = nm;
                    JSONArray vs = f.optJSONArray("values");
                    if (vs != null) {
                        for (int v = 0; v < vs.length(); v++) {
                            JSONObject vo = vs.optJSONObject(v);
                            if (vo == null) continue;
                            String key = vo.optString("key", "").trim();
                            if (key.isEmpty() || key.equalsIgnoreCase("all")) continue;   // "All" is only a button: Jio refuses it as a value
                            String label = vo.optString("value", key).trim();
                            fl.values.add(new String[]{key, label.isEmpty() ? key : label});
                        }
                    }
                    if (!fl.values.isEmpty()) out.add(fl);
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    static boolean isLanguage(Filter f) {
        return f.name.toLowerCase(Locale.ROOT).contains("language");
    }

    /** the key of the Bengali value of a language filter, or "" */
    static String bengaliKey(Filter f) {
        for (String[] v : f.values) {
            String k = v[0].toLowerCase(Locale.ROOT), l = v[1].toLowerCase(Locale.ROOT);
            if (k.contains("beng") || l.contains("beng") || k.contains("bangla") || l.contains("bangla")
                    || k.equals("bn") || k.equals("ben") || l.contains("বাংলা")) return v[0];
        }
        return "";
    }

    // ------------------------------------------------------------------ catalog

    private static String str(Object v) {
        if (v == null || v == JSONObject.NULL) return "";
        if (v instanceof String) return ((String) v).trim();
        if (v instanceof Double) {
            double d = (Double) v;
            return d == (long) d ? String.valueOf((long) d) : String.valueOf(d);
        }
        if (v instanceof JSONObject || v instanceof JSONArray) return "";
        return String.valueOf(v).trim();
    }

    private static String path(JSONObject o, String path) {
        Object cur = o;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof JSONObject)) return "";
            cur = ((JSONObject) cur).opt(part);
            if (cur == null) return "";
        }
        return str(cur);
    }

    private static String first(JSONObject o, String... paths) {
        for (String p : paths) {
            String v = path(o, p);
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    private static String image(String p) {
        String t = p == null ? "" : p.trim();
        if (t.isEmpty()) return "";
        if (!t.startsWith("http://") && !t.startsWith("https://")) t = IMAGES + (t.startsWith("/") ? t.substring(1) : t);
        return t.replace("optimize=low", "optimize=high");
    }

    private static List<Item> mapItems(JSONArray raw, String providerId) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String pid = providerId.trim().toUpperCase(Locale.ROOT);
        for (int i = 0; raw != null && i < raw.length(); i++) {
            JSONObject o = raw.optJSONObject(i);
            if (o == null) continue;
            String channelId = first(o, "channel_id", "channelId", "metadata.channel.channel_id", "metadata.channel.channelId");
            String contentId = first(o, "content_id", "contentId", "metadata.content.content_id", "metadata.content.contentId");
            String sub = first(o, "sub_category_id", "subCategoryId", "metadata.content.sub_category_id", "metadata.content.subCategoryId");
            String type = first(o, "stream_type", "streamType").toLowerCase(Locale.ROOT);
            String biz = first(o, "business_type", "businessType").toLowerCase(Locale.ROOT);
            boolean scoped = !channelId.isEmpty() && !pid.isEmpty() && channelId.equalsIgnoreCase(pid);
            if (!contentId.isEmpty() && sub.isEmpty() && (biz.equals("svod") || biz.equals("avod") || scoped)) {
                channelId = contentId;
                type = "provider";
            }
            if (type.isEmpty()) type = !channelId.isEmpty() ? "provider" : (!contentId.isEmpty() ? "vod" : "");
            if (channelId.isEmpty() && contentId.isEmpty()) continue;
            if (!type.equals("provider") && !type.equals("vod")) continue;
            String id = first(o, "id", "ID", "content_id", "contentId", "channel_id", "channelId",
                    "metadata.content.content_id", "metadata.channel.channel_id");
            if (id.isEmpty()) id = type.equals("provider") ? channelId : contentId;
            if (id.isEmpty() || !seen.add(type + ":" + id)) continue;
            Item it = new Item();
            it.id = id;
            it.title = first(o, "content_title", "name", "title", "display_name", "show_name", "metadata.parent.show_name",
                    "metadata.content.name", "metadata.content.title", "channel_name", "metadata.channel.channel_name");
            if (it.title.isEmpty()) it.title = "নামহীন";
            it.subtitle = first(o, "genre", "category", "language", "type", "metadata.content.genre", "metadata.channel.language");
            it.description = first(o, "content_description", "description", "short_description", "metadata.content.description");
            it.image = image(first(o, "logoUrl", "image.portrait", "image.list", "image.square", "image.cover", "logo", "thumbnail",
                    "poster", "poster_url", "metadata.channel.logo.portrait", "metadata.channel.logoUrl", "metadata.content.thumbnail",
                    "metadata.content.poster"));
            it.streamType = type;
            it.channelId = channelId;
            it.contentId = contentId;
            it.subCategoryId = sub;
            out.add(it);
        }
        return out;
    }

    private static String url(String providerId, int page, int limit, Map<String, String> q) throws Exception {
        StringBuilder b = new StringBuilder(CONTENT + "/apis/browse/provider/" + URLEncoder.encode(providerId, "UTF-8").replace("+", "%20")
                + "?page=" + page + "&limit=" + limit);
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (e.getKey().trim().isEmpty() || e.getValue().trim().isEmpty()) continue;
            b.append('&').append(URLEncoder.encode(e.getKey().trim(), "UTF-8")).append('=').append(URLEncoder.encode(e.getValue().trim(), "UTF-8"));
        }
        return b.toString();
    }

    /** one page of a provider's titles; q = the chosen filters (filter name → key) */
    static Catalog catalog(Context c, String providerId, int page, int limit, Map<String, String> q, List<Filter> filters) throws Exception {
        JioClient.ensureFresh(c);
        Catalog out = new Catalog();
        List<Map<String, String>> tries = new ArrayList<>();
        tries.add(q);
        if (q.isEmpty() && filters != null) {          // Jio refuses some providers without any filter: try the first real value
            Map<String, String> def = new LinkedHashMap<>();
            for (Filter f : filters) if (!f.values.isEmpty()) def.put(f.name, f.values.get(0)[0]);
            if (!def.isEmpty()) tries.add(def);
        }
        String firstError = "";
        for (Map<String, String> m : tries) {
            JioClient.Resp r = JioClient.http("GET", url(providerId, page, limit, m), authHeaders(c), null);
            JSONObject j;
            try {
                j = new JSONObject(r.body);
            } catch (Throwable t) {
                if (firstError.isEmpty()) firstError = "কোড " + r.code + ". " + JioClient.shortBody(r.body);
                continue;
            }
            JSONArray data = j.optJSONArray("Data");
            if (data == null) data = j.optJSONArray("data");
            out.code = j.has("Code") ? j.optInt("Code") : j.optInt("code");
            out.message = j.optString("Message", j.optString("message", ""));
            List<Item> items = mapItems(data, providerId);
            if (!items.isEmpty()) {
                out.items.addAll(items);
                return out;
            }
            out.note = "কোড " + r.code + ", " + JioClient.shortBody(r.body);
        }
        String low = (out.note + " " + out.message + " " + firstError).toLowerCase(Locale.ROOT);
        if (low.contains("page out of bounds")) {
            out.note = "";
            return out;
        }
        if (out.items.isEmpty() && out.note.isEmpty() && !firstError.isEmpty()) out.note = firstError;
        return out;
    }
}
