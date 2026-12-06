package com.aismarttube.app;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Talks to the Jio TV service directly (no separate server): OTP login, token refresh,
 * channel list and the playing link of a channel. Everything Jio-specific lives in this one file,
 * so if Jio changes something only this file needs an update.
 * Based on the open source project JioTV Go (the same requests, written for Android).
 */
final class JioClient {

    private JioClient() { }

    static final String SCHEME = "jio://";

    static final String API = "https://jiotvapi.media.jio.com";
    private static final String URL_REFRESH_AUTH = "https://auth.media.jio.com/tokenservice/apis/v1/refreshtoken?langId=6";
    private static final String URL_REFRESH_SSO = "https://tv.media.jio.com/apis/v2.0/loginotp/refresh?langId=6";
    private static final String URL_CH_AUTH = "https://jiotv.data.cdn.jio.com/apis/v3.1/getMobileChannelList/get/?os=android&devicetype=phone&usertype=tvYR7NSNn7rymo3F";
    private static final String URL_CH_DEFAULT = "https://jiotvapi.cdn.jio.com/apis/v3.1/getMobileChannelList/get/?langId=6&os=android&devicetype=phone&usertype=JIO&version=315&langId=6";
    private static final String URL_PLAY = API + "/playback/apis/v1.1/geturl?langId=6";

    static final String UA_OKHTTP = "okhttp/4.12.0";
    /** the player-like agent the Jio CDN expects for media files */
    static final String UA_PLAYER = "plaYtv/7.1.8 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7";
    private static final String APPKEY = "NzNiMDhlYzQyNjJm";
    private static final String USERGROUP = "tvYR7NSNn7rymo3F";
    static final String VERSION_CODE = "422";

    private static final String K_CRED = "jio_cred", K_CH = "jio_chans", K_CH_T = "jio_chans_t", K_DEV = "jio_dev";
    private static final long CH_STALE_MS = 12L * 3600 * 1000;

    private static final Object LOCK = new Object();

    // ------------------------------------------------------------ public types

    /** what the player needs to play one channel */
    static final class Play {
        String url = "";
        String hdnea = "";
        final Map<String, String> headers = new HashMap<>();
        final List<String> alts = new ArrayList<>();     // the other quality links: tried when the first one answers 404
        boolean drm = false;                              // DASH + Widevine channel
        Play drmFallback = null;                          // HLS came with a DRM version too: used when the HLS links answer 404
        String raw = "";                                  // the keys of Jio's answer (to find out what it sent)
        String nativeLink = "", webLink = "";             // some apps (ZEE5) only come as a link into their own app
        String info = "";                                 // short note on what Jio sent (shown with errors)
        String license = "";                              // Widevine licence server
        final Map<String, String> licenseHeaders = new HashMap<>();
    }

    // ------------------------------------------------------------ state

    static boolean isLoggedIn(Context c) {
        try {
            JSONObject o = cred(c);
            return !o.optString("auth", "").isEmpty() && !o.optString("sso", "").isEmpty() && !o.optString("crm", "").isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    static void logout(Context c) {
        synchronized (LOCK) {          // a token refresh running at the same time must not log the user back in
            Store.set(c, K_CRED, "");
            Store.set(c, K_CH, "");
            Store.set(c, K_CH_T, "");
        }
    }

    static JSONObject cred(Context c) {
        try {
            String s = Store.get(c, K_CRED);
            return s.isEmpty() ? new JSONObject() : new JSONObject(s);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static void saveCred(Context c, JSONObject o) {
        Store.set(c, K_CRED, o.toString());
    }

    private static String deviceId(Context c) {
        String d = Store.get(c, K_DEV);
        if (d.length() < 8) {
            byte[] b = new byte[8];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
            d = sb.toString();
            Store.set(c, K_DEV, d);
        }
        return d;
    }

    // ------------------------------------------------------------ http

    static final class Resp {
        int code;
        String body = "";
    }

    static Resp http(String method, String url, Map<String, String> headers, String body) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setRequestMethod(method);
            h.setConnectTimeout(15000);
            h.setReadTimeout(25000);
            h.setUseCaches(false);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getValue() != null) h.setRequestProperty(e.getKey(), e.getValue());
            }
            if (body != null) {
                h.setDoOutput(true);
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                h.getOutputStream().write(b);
            }
            Resp r = new Resp();
            r.code = h.getResponseCode();
            InputStream in = r.code >= 400 ? h.getErrorStream() : h.getInputStream();
            if (in != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 8 * 1024 * 1024) bo.write(buf, 0, n);
                in.close();
                r.body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
            return r;
        } finally {
            h.disconnect();
        }
    }

    private static Map<String, String> jsonHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("appname", "RJIL_JioTV");
        h.put("os", "android");
        h.put("devicetype", "phone");
        h.put("Content-Type", "application/json");
        h.put("User-Agent", UA_OKHTTP);
        return h;
    }

    private static String b64(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    // ------------------------------------------------------------ login

    /** number: the 10 digit Jio number */
    static void sendOtp(Context c, String number10) throws Exception {
        String num = number10.replaceAll("[^0-9]", "");
        if (num.length() != 10) throw new Exception("১০ অঙ্কের Jio নম্বর দিন");
        JSONObject body = new JSONObject().put("number", b64("+91" + num));
        Resp r = http("POST", API + "/userservice/apis/v1/loginotp/send", jsonHeaders(), body.toString());
        if (r.code != 204 && r.code != 200) throw new Exception("OTP পাঠানো যায়নি (কোড " + r.code + "). নম্বরটি Jio-র কিনা দেখুন। " + shortBody(r.body));
    }

    static void verifyOtp(Context c, String number10, String otp) throws Exception {
        String num = number10.replaceAll("[^0-9]", "");
        String dev = deviceId(c);
        JSONObject platform = new JSONObject().put("name", "SM-G930F").put("version", "");
        JSONObject info = new JSONObject().put("type", "android").put("platform", platform).put("androidId", dev);
        JSONObject device = new JSONObject().put("consumptionDeviceName", "SM-G930F").put("info", info);
        JSONObject body = new JSONObject().put("number", b64("+91" + num)).put("otp", otp.trim()).put("deviceInfo", device);
        Resp r = http("POST", API + "/userservice/apis/v1/loginotp/verify", jsonHeaders(), body.toString());
        if (r.code != 200) throw new Exception("লগইন হয়নি (কোড " + r.code + "). OTP ঠিক আছে কিনা দেখুন। " + shortBody(r.body));
        JSONObject j = new JSONObject(r.body);
        String auth = j.optString("authToken", "");
        if (auth.isEmpty()) throw new Exception("OTP ভুল হয়েছে");
        JSONObject user = j.optJSONObject("sessionAttributes") == null ? null : j.optJSONObject("sessionAttributes").optJSONObject("user");
        JSONObject o = new JSONObject();
        long now = System.currentTimeMillis() / 1000;
        o.put("auth", auth);
        o.put("refresh", j.optString("refreshToken", ""));
        o.put("sso", j.optString("ssoToken", ""));
        o.put("crm", user == null ? "" : user.optString("subscriberId", ""));
        o.put("uid", user == null ? "" : user.optString("unique", ""));
        o.put("tAuth", now);
        o.put("tSso", now);
        saveCred(c, o);
        if (!isLoggedIn(c)) throw new Exception("লগইনের তথ্য অসম্পূর্ণ এসেছে, আবার চেষ্টা করুন");
    }

    /** the keys of Jio's answer with short values (no links' query parts, no tokens), to find out what it sent */
    static String shape(JSONObject j) {
        StringBuilder b = new StringBuilder();
        shape(j, b, 0);
        String t = b.toString();
        return t.length() > 700 ? t.substring(0, 700) + "…" : t;
    }

    private static void shape(Object v, StringBuilder b, int depth) {
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            b.append('{');
            java.util.Iterator<String> it = o.keys();
            boolean first = true;
            while (it.hasNext()) {
                String k = it.next();
                if (!first) b.append(", ");
                first = false;
                b.append(k).append('=');
                if (depth >= 3) b.append("…"); else shape(o.opt(k), b, depth + 1);
            }
            b.append('}');
        } else if (v instanceof JSONArray) {
            b.append("[").append(((JSONArray) v).length()).append("]");
        } else if (v instanceof String) {
            String s = (String) v;
            int q = s.indexOf('?');
            if (q >= 0) s = s.substring(0, q) + "?…";
            b.append(s.isEmpty() ? "\"\"" : (s.length() > 60 ? s.substring(0, 60) + "…" : s));
        } else {
            b.append(String.valueOf(v));
        }
    }

    static String shortBody(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    // ------------------------------------------------------------ tokens

    private static long jwtExp(String token) {
        try {
            String[] p = token.split("\\.");
            if (p.length != 3) return 0;
            byte[] b = Base64.decode(p[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            return new JSONObject(new String(b, StandardCharsets.UTF_8)).optLong("exp", 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean needsRefresh(String token, long lastRefresh, long fallbackTtl, long fallbackLead) {
        if (token.isEmpty()) return true;
        long now = System.currentTimeMillis() / 1000;
        long exp = jwtExp(token);
        if (exp > 0) return exp <= now + 30;
        if (lastRefresh <= 0) return true;
        return lastRefresh + fallbackTtl - fallbackLead <= now;
    }

    /** refreshes the access token / SSO token when they are about to expire. Throws when login is needed again. */
    static void ensureFresh(Context c) throws Exception {
        synchronized (LOCK) {
            JSONObject o = cred(c);
            if (o.optString("auth", "").isEmpty()) throw new Exception("আগে Jio-তে লগইন করুন");
            String dev = deviceId(c);
            long now = System.currentTimeMillis() / 1000;

            if (!o.optString("refresh", "").isEmpty() && needsRefresh(o.optString("auth", ""), o.optLong("tAuth", 0), 7200, 600)) {
                Map<String, String> h = new LinkedHashMap<>();
                h.put("devicetype", "phone");
                h.put("versionCode", VERSION_CODE);
                h.put("os", "android");
                h.put("Content-Type", "application/json; charset=utf-8");
                h.put("User-Agent", UA_OKHTTP);
                h.put("accessToken", o.optString("auth", ""));
                JSONObject b = new JSONObject().put("appName", "RJIL_JioTV").put("deviceId", dev).put("refreshToken", o.optString("refresh", ""));
                Resp r = http("POST", URL_REFRESH_AUTH, h, b.toString());
                if (r.code != 200) {
                    if (r.code == 401 || r.code == 403) throw new Exception("Jio লগইনের মেয়াদ শেষ। আবার লগইন করুন");
                    throw new Exception("Jio টোকেন নতুন করা যায়নি (কোড " + r.code + ")");
                }
                String na = new JSONObject(r.body).optString("authToken", "");
                if (na.isEmpty()) throw new Exception("Jio টোকেন নতুন করা যায়নি");
                o.put("auth", na);
                o.put("tAuth", now);
                saveCred(c, o);
            }

            if (!o.optString("sso", "").isEmpty() && !o.optString("uid", "").isEmpty()
                    && needsRefresh(o.optString("sso", ""), o.optLong("tSso", 0), 86400, 3600)) {
                Map<String, String> h = new LinkedHashMap<>();
                h.put("devicetype", "phone");
                h.put("versionCode", VERSION_CODE);
                h.put("os", "android");
                h.put("User-Agent", UA_OKHTTP);
                h.put("ssoToken", o.optString("sso", ""));
                h.put("uniqueid", o.optString("uid", ""));
                h.put("deviceid", dev);
                Resp r = http("GET", URL_REFRESH_SSO, h, null);
                if (r.code != 200) {
                    if (r.code == 401 || r.code == 403) throw new Exception("Jio লগইনের মেয়াদ শেষ। আবার লগইন করুন");
                    throw new Exception("Jio SSO টোকেন নতুন করা যায়নি (কোড " + r.code + ")");
                }
                String ns = new JSONObject(r.body).optString("ssoToken", "");
                if (ns.isEmpty()) throw new Exception("Jio SSO টোকেন নতুন করা যায়নি");
                o.put("sso", ns);
                o.put("tSso", now);
                saveCred(c, o);
            }
        }
    }

    // ------------------------------------------------------------ channels

    static Map<String, String> listHeaders(JSONObject o, boolean authed) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA_OKHTTP);
        h.put("Accept", "application/json");
        h.put("devicetype", "phone");
        h.put("os", "android");
        h.put("appkey", APPKEY);
        h.put("lbcookie", "1");
        h.put("usertype", "JIO");
        if (authed) {
            h.put("versionCode", VERSION_CODE);
            h.put("usergroup", USERGROUP);
            h.put("languageId", "6");
            h.put("isott", "false");
            if (!o.optString("auth", "").isEmpty()) h.put("accessToken", o.optString("auth", ""));
            if (!o.optString("sso", "").isEmpty()) h.put("ssotoken", o.optString("sso", ""));
            if (!o.optString("crm", "").isEmpty()) {
                h.put("crmid", o.optString("crm", ""));
                h.put("subscriberId", o.optString("crm", ""));
                h.put("userId", o.optString("crm", ""));
            }
            if (!o.optString("uid", "").isEmpty()) h.put("uniqueId", o.optString("uid", ""));
        }
        return h;
    }

    private static JSONArray fetchList(String url, Map<String, String> h) throws Exception {
        Resp r = http("GET", url, h, null);
        if (r.code != 200) throw new Exception("কোড " + r.code);
        JSONObject j = new JSONObject(r.body);
        JSONArray a = j.optJSONArray("result");
        return a == null ? new JSONArray() : a;
    }

    /** downloads the channel list from Jio and keeps it for later (needs the network) */
    static void fetchChannels(Context c) throws Exception {
        ensureFresh(c);
        JSONObject o = cred(c);
        JSONArray main = new JSONArray();
        String err = null;
        try {
            main = fetchList(URL_CH_AUTH, listHeaders(o, true));
        } catch (Throwable t) {
            err = t.getMessage();
        }
        JSONArray def = new JSONArray();
        try {
            def = fetchList(URL_CH_DEFAULT, listHeaders(o, false));
        } catch (Throwable t) {
            if (err == null) err = t.getMessage();
        }
        // merge: the account list first, then whatever only the default list has
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < main.length(); i++) {
            JSONObject x = main.optJSONObject(i);
            if (x == null) continue;
            if (seen.add(x.optString("channel_id", ""))) out.put(x);
        }
        for (int i = 0; i < def.length(); i++) {
            JSONObject x = def.optJSONObject(i);
            if (x == null) continue;
            if (seen.add(x.optString("channel_id", ""))) out.put(x);
        }
        if (out.length() == 0) throw new Exception("Jio চ্যানেলের তালিকা আসেনি" + (err == null ? "" : " (" + err + ")"));
        // the account list failed and only the reduced default list came: keep the good saved list
        if (err != null && main.length() == 0 && !Store.get(c, K_CH).isEmpty()) return;
        // keep only the fields we use, so the saved list stays small
        JSONArray slim = new JSONArray();
        for (int i = 0; i < out.length(); i++) {
            JSONObject x = out.optJSONObject(i);
            slim.put(new JSONObject()
                    .put("id", x.optString("channel_id", ""))
                    .put("n", x.optString("channel_name", ""))
                    .put("cat", x.optInt("channelCategoryId", 0))
                    .put("lang", x.optInt("channelLanguageId", 0))
                    .put("prem", "premium".equalsIgnoreCase(x.optString("business_type", "").trim()))
                    .put("cu", x.optBoolean("isCatchupAvailable", false)));
        }
        Store.set(c, K_CH, slim.toString());
        Store.set(c, K_CH_T, String.valueOf(System.currentTimeMillis()));
    }

    static boolean channelsStale(Context c) {
        try {
            String t = Store.get(c, K_CH_T);
            if (t.isEmpty() || Store.get(c, K_CH).isEmpty()) return true;
            return System.currentTimeMillis() - Long.parseLong(t) > CH_STALE_MS;
        } catch (Throwable e) {
            return true;
        }
    }

    /** "bn" (default) = only Bengali channels, "all" = every language */
    static boolean allLanguages(Context c) {
        return "all".equals(Store.settingStr(c, "jioLang", "bn"));
    }

    private static String catKey(int id) {
        switch (id) {
            case 5: return "entertainment";
            case 6: return "movies";
            case 7: return "kids";
            case 8: return "sports";
            case 9: return "lifestyle";
            case 10: return "documentary";
            case 12: return "news";
            case 13: return "music";
            case 15: return "religious";
            case 16: return "business";
            case 17: return "education";
            case 18: return "shop";
            case 19: return "religious";
            default: return "";
        }
    }

    private static String langName(int id) {
        switch (id) {
            case 1: return "হিন্দি"; case 2: return "মারাঠি"; case 3: return "পাঞ্জাবি"; case 4: return "উর্দু";
            case 5: return "বাংলা"; case 6: return "ইংরেজি"; case 7: return "মালয়ালম"; case 8: return "তামিল";
            case 9: return "গুজরাটি"; case 10: return "ওড়িয়া"; case 11: return "তেলুগু"; case 12: return "ভোজপুরি";
            case 13: return "কন্নড়"; case 14: return "অসমিয়া"; case 15: return "নেপালি"; default: return "অন্য (" + id + ")";
        }
    }

    /** looks a name up in the whole saved Jio list, ignoring the language and premium filters, and says why it is hidden */
    static String findText(Context c, String q) {
        String s = Store.get(c, K_CH);
        if (s.isEmpty()) return "Jio-র তালিকা এখনও আনা হয়নি। আগে 'চ্যানেলের তালিকা নতুন করে আনুন' চাপুন।";
        try {
            JSONArray a = new JSONArray(s);
            String want = q.trim().toLowerCase(Locale.ROOT);
            boolean all = allLanguages(c);
            boolean premOn = Store.settingBool(c, "tvPrem", false);
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                String name = x.optString("n", "");
                if (!name.toLowerCase(Locale.ROOT).contains(want)) continue;
                n++;
                boolean prem = x.optBoolean("prem", false);
                int lang = x.optInt("lang", 0);
                sb.append("• ").append(name).append("\n   ভাষা: ").append(langName(lang))
                        .append(prem ? ", প্রিমিয়াম" : ", ফ্রি")
                        .append(x.optBoolean("cu", false) ? ", ক্যাচআপ আছে" : ", ক্যাচআপ নেই");
                if (prem && !premOn) sb.append("\n   → লুকানো: 'প্রিমিয়াম' টিক দেওয়া নেই");
                else if (!all && lang != 5) sb.append("\n   → লুকানো: ভাষা বাংলা নয়। 'Jio চ্যানেল: সব ভাষা দেখান' চালু করুন");
                else sb.append("\n   → তালিকায় দেখানো উচিত");
                sb.append("\n");
            }
            if (n == 0) return "'" + q + "' নামে কিছু Jio-র তালিকায় নেই (মোট " + a.length() + "টি চ্যানেলের মধ্যে)।\nঅর্থাৎ Jio নিজেই এই চ্যানেল আপনার অ্যাকাউন্টের তালিকায় পাঠাচ্ছে না।";
            return sb.toString();
        } catch (Throwable t) {
            return "তালিকা পড়া গেল না";
        }
    }

    /** the saved Jio channels as list entries (no network, safe on the main thread) */
    static List<TvChannels.Ch> cachedChannels(Context c) {
        List<TvChannels.Ch> out = new ArrayList<>();
        if (!isLoggedIn(c)) return out;
        try {
            String s = Store.get(c, K_CH);
            if (s.isEmpty()) return out;
            boolean all = allLanguages(c);
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                boolean prem = x.optBoolean("prem", false);
                if (prem && !Store.settingBool(c, "tvPrem", false)) continue;   // premium channels only when asked for
                if (!all && x.optInt("lang", 0) != 5) continue;     // 5 = Bengali
                String id = x.optString("id", "");
                String name = x.optString("n", "").trim();
                if (id.isEmpty() || name.isEmpty()) continue;
                TvChannels.Ch ch = new TvChannels.Ch();
                ch.name = name + (prem ? " (Jio প্রিমিয়াম)" : " (Jio)");
                ch.addCat("jio");
                ch.addCat(catKey(x.optInt("cat", 0)));
                ch.addStream(new TvChannels.Stream(SCHEME + id, "jio", ""));
                ch.cu = x.optBoolean("cu", false);
                ch.prem = prem;
                out.add(ch);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    // ------------------------------------------------------------ playing a channel

    private static String utcNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String utcDate() {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static boolean isHls(String u) {
        return u != null && u.toLowerCase(Locale.ROOT).contains(".m3u8");
    }

    private static boolean isAbs(String u) {
        String l = u == null ? "" : u.toLowerCase(Locale.ROOT);
        return l.startsWith("http://") || l.startsWith("https://");
    }

    private static String absolute(String u, String base) {
        if (u == null || u.isEmpty()) return "";
        if (isAbs(u)) return u;
        if (u.startsWith("//")) return "https:" + u;
        String first = u.split("/", 2)[0];
        if (first.contains(".") && !u.startsWith("/")) return "https://" + u;
        if (!u.startsWith("/")) u = "/" + u;
        return (base.isEmpty() ? "https://jiotvapi.cdn.jio.com" : base) + u;
    }

    private static String hdneaFrom(String u) {
        if (u == null) return "";
        int q = u.indexOf('?');
        if (q < 0) return "";
        String found = "";
        for (String p : u.substring(q + 1).split("&")) {
            if (p.startsWith("__hdnea__=")) { found = p.substring(10); break; }
            if (p.startsWith("hdnea=") && found.isEmpty()) found = p.substring(6);
        }
        if (found.contains("%")) {
            try { found = URLDecoder.decode(found, "UTF-8"); } catch (Throwable ignored) { }
        }
        return found;
    }

    /** asks Jio for the live playing link of a channel */
    static Play resolve(Context c, String channelId) throws Exception {
        String body = "channel_id=" + URLEncoder.encode(channelId, "UTF-8")
                + "&stream_type=Seek&begin=" + utcNow() + "&srno=" + utcDate();
        return fetchPlay(c, channelId, body, null);
    }

    /** the playing link of an OTT title that comes with the plan (same requests as JioTV Go's premium playback) */
    static Play premium(Context c, String providerId, String streamType, String channelId, String contentId, String sub) throws Exception {
        String body;
        String id;
        if ("vod".equals(streamType)) {
            id = contentId;
            body = "stream_type=vod&begin=" + utcNow() + "&srno=" + utcDate()
                    + "&provider_id=" + URLEncoder.encode(providerId, "UTF-8")
                    + "&sub_category_id=" + URLEncoder.encode(sub, "UTF-8")
                    + "&content_id=" + URLEncoder.encode(contentId, "UTF-8");
        } else {
            id = channelId;
            body = "stream_type=provider&begin=" + utcNow() + "&srno=" + utcDate()
                    + "&channel_id=" + URLEncoder.encode(channelId, "UTF-8");
        }
        return fetchPlay(c, id, body, null);
    }

    /** the playing link of an earlier programme (catch-up) */
    static Play catchup(Context c, String channelId, Prog p) throws Exception {
        String body = "stream_type=Catchup&channel_id=" + URLEncoder.encode(channelId, "UTF-8")
                + "&programId=" + URLEncoder.encode(p.srno, "UTF-8") + "&showtime=000000&srno=" + URLEncoder.encode(p.srno, "UTF-8")
                + "&begin=" + utcAt(p.start) + "&end=" + utcAt(p.end);
        return fetchPlay(c, channelId, body, p.srno);
    }

    static Play catchup(Context c, String channelId, String srno, long start, long end) throws Exception {
        Prog p = new Prog();
        p.srno = srno;
        p.start = start;
        p.end = end;
        return catchup(c, channelId, p);
    }

    private static String utcAt(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    /** one programme of a channel's schedule */
    static final class Prog {
        String title = "", desc = "", srno = "";
        long start, end;   // milliseconds
    }

    private static final long IST_MS = 5 * 3600000L + 30 * 60000L;
    private static final long DAY_MS = 24 * 3600000L;

    /**
     * Jio's schedule service sometimes answers with an older day than the one asked for (its "today" lags).
     * Its reply carries the day it really returned (serverDate); when that is older than the day asked for,
     * the same request is repeated for the right day, as JioTV Go does.
     */
    private static int dayLag(String body, int offset) {
        try {
            JSONArray a = new JSONObject(body).optJSONArray("epg");
            if (a == null || a.length() == 0) return 0;
            String sd = a.getJSONObject(0).optString("serverDate", "");
            if (sd.isEmpty()) return 0;
            long server = parseIso(sd);
            if (server <= 0) return 0;
            long serverDay = (server + IST_MS) / DAY_MS;
            long today = (System.currentTimeMillis() + IST_MS) / DAY_MS;
            long lag = (today + offset) - serverDay;
            return lag > 0 && lag < 5 ? (int) lag : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static long parseIso(String s) {
        String[] fmts = {"yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'"};
        for (String f : fmts) {
            try {
                SimpleDateFormat sf = new SimpleDateFormat(f, Locale.US);
                sf.setTimeZone(TimeZone.getTimeZone("UTC"));
                return sf.parse(s).getTime();
            } catch (Throwable ignored) { }
        }
        return 0;
    }

    private static Resp epgRequest(String channelId, int offset) throws Exception {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", "okhttp/4.12.13");
        return http("GET", "https://jiotvapi.cdn.jio.com/apis/v1.3/getepg/get?offset=" + offset
                + "&channel_id=" + URLEncoder.encode(channelId, "UTF-8") + "&langId=6", h, null);
    }

    /** the schedule of a channel. offset 0 = today, -1 = yesterday ... */
    static List<Prog> epg(Context c, String channelId, int offset) throws Exception {
        Resp r = epgRequest(channelId, offset);
        if (r.code != 200) throw new Exception("অনুষ্ঠানের তালিকা আসেনি (কোড " + r.code + ")");
        List<Prog> out = parseEpg(r.body);
        int used = offset;
        int lag = dayLag(r.body, offset);
        if (lag > 0) {                       // got an older day: ask again for the right one
            try {
                Resp r2 = epgRequest(channelId, offset + lag);
                if (r2.code == 200) {
                    List<Prog> o2 = parseEpg(r2.body);
                    if (!o2.isEmpty()) { out = o2; used = offset + lag; }
                }
            } catch (Throwable ignored) { }
        }
        // second check by the real programme times (does not depend on serverDate):
        // if most programmes fall on another day than the one wanted, ask again shifted by that many days
        int shift = dayShift(out, offset);
        if (shift != 0 && Math.abs(shift) <= 3) {
            try {
                Resp r3 = epgRequest(channelId, used + shift);
                if (r3.code == 200) {
                    List<Prog> o3 = parseEpg(r3.body);
                    if (!o3.isEmpty() && dayShift(o3, offset) == 0) out = o3;
                }
            } catch (Throwable ignored) { }
        }
        if (out.isEmpty()) throw new Exception("এই দিনের অনুষ্ঠানের তালিকা নেই");
        return out;
    }

    private static List<Prog> parseEpg(String body) {
        List<Prog> out = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(body).optJSONArray("epg");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (x == null) continue;
                Prog p = new Prog();
                p.title = x.optString("showname", "").trim();
                p.desc = x.optString("description", "").trim();
                p.start = ms(x.optDouble("startEpoch", 0));
                p.end = ms(x.optDouble("endEpoch", 0));
                Object sr = x.opt("srno");
                if (sr instanceof Number) p.srno = String.valueOf(((Number) sr).longValue());
                else p.srno = sr == null ? "" : String.valueOf(sr);
                if (p.title.isEmpty() || p.start <= 0) continue;
                out.add(p);
            }
        } catch (Throwable ignored) { }
        java.util.Collections.sort(out, (x, y) -> Long.compare(x.start, y.start));
        return out;
    }

    /** days to add to the request so the middle programme falls on the wanted (IST) day; 0 = already right */
    private static int dayShift(List<Prog> l, int offset) {
        if (l.isEmpty()) return 0;
        long mid = l.get(l.size() / 2).start;
        long gotDay = (mid + IST_MS) / DAY_MS;
        long wantDay = (System.currentTimeMillis() + IST_MS) / DAY_MS + offset;
        return (int) (wantDay - gotDay);
    }

    private static final Map<String, Object[]> EPG_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /** today's schedule of a channel, kept for 30 minutes (many channels are read when searching by programme name) */
    @SuppressWarnings("unchecked")
    static List<Prog> epgToday(Context c, String channelId) throws Exception {
        Object[] e = EPG_CACHE.get(channelId);
        if (e != null && System.currentTimeMillis() - (Long) e[0] < 30 * 60 * 1000L) return (List<Prog>) e[1];
        List<Prog> l = epg(c, channelId, 0);
        EPG_CACHE.put(channelId, new Object[]{System.currentTimeMillis(), l});
        return l;
    }

    private static long ms(double v) {
        long l = (long) v;
        return l > 0 && l < 100000000000L ? l * 1000 : l;
    }

    private static Play fetchPlay(Context c, String channelId, String body, String srno) throws Exception {
        ensureFresh(c);
        JSONObject o = cred(c);
        String dev = deviceId(c);

        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/x-www-form-urlencoded");
        h.put("appkey", APPKEY);
        h.put("channel_id", channelId);
        h.put("crmid", o.optString("crm", ""));
        h.put("userId", o.optString("crm", ""));
        h.put("deviceId", dev);
        h.put("devicetype", "phone");
        h.put("isott", "false");
        h.put("languageId", "6");
        h.put("lbcookie", "1");
        h.put("os", "android");
        h.put("osVersion", "13");
        h.put("subscriberId", o.optString("crm", ""));
        h.put("uniqueId", o.optString("uid", ""));
        h.put("User-Agent", UA_OKHTTP);
        h.put("usergroup", USERGROUP);
        h.put("versionCode", VERSION_CODE);
        h.put("accessToken", o.optString("auth", ""));

        if (srno != null) h.put("srno", srno);
        Resp r = http("POST", URL_PLAY, h, body);
        if (r.code != 200) {
            if (r.body.contains("No eligible plans") || r.body.contains("3012"))
                throw new Exception("আপনার Jio প্ল্যানে এই চ্যানেল ধরা নেই (Jio বলছে: যোগ্য প্ল্যান পাওয়া যায়নি)। 'আরও' মেনুর 'আমার Jio প্ল্যান দেখুন' চেপে দেখুন");
            if (r.code == 401 || r.code == 403) throw new Exception("Jio এই চ্যানেল দিতে রাজি হয়নি (কোড " + r.code + "). আবার লগইন করে দেখুন। " + shortBody(r.body));
            throw new Exception("Jio থেকে লিংক আসেনি (কোড " + r.code + "). " + shortBody(r.body));
        }
        JSONObject j = new JSONObject(r.body);
        JSONObject br = j.optJSONObject("bitrates");
        JSONObject m3 = j.optJSONObject("m3u8");
        JSONObject mpd = j.optJSONObject("mpd");

        String[] cand = {
                br == null ? "" : br.optString("auto", ""),
                br == null ? "" : br.optString("high", ""),
                br == null ? "" : br.optString("medium", ""),
                br == null ? "" : br.optString("low", ""),
                m3 == null ? "" : m3.optString("auto", ""),
                m3 == null ? "" : m3.optString("high", ""),
        };
        String url = "";
        for (String s : cand) if (s != null && !s.isEmpty()) { url = s; break; }
        if (url.isEmpty() && isHls(j.optString("result", ""))) url = j.optString("result", "");
        if (url.isEmpty() && mpd != null && isHls(mpd.optString("result", ""))) url = mpd.optString("result", "");

        if (j.optBoolean("isDRM", false) && drmEnabled(c)) {   // Jio says this one is DRM: use DASH even if an HLS link came along
            String mu = drmMpdUrl(j, mpd);
            String lc = j.optString("keyUrl", "").trim();
            if (lc.isEmpty() && mpd != null) lc = mpd.optString("key", "").trim();
            if (!mu.isEmpty() && !lc.isEmpty()) return withRaw(drmPlay(o, dev, channelId, mu, lc, h), j);
        }
        if (url.isEmpty()) {
            String msg = j.optString("message", "");
            String mpdUrl = drmMpdUrl(j, mpd);
            String lic = j.optString("keyUrl", "").trim();
            if (lic.isEmpty() && mpd != null) lic = mpd.optString("key", "").trim();
            if (!mpdUrl.isEmpty() && !lic.isEmpty() && drmEnabled(c)) {
                return withRaw(drmPlay(o, dev, channelId, mpdUrl, lic, h), j);
            }
            String nl = j.optString("nativeDeepLinkUrl", "").trim(), wl = j.optString("deepLinkUrl", "").trim();
            if ((!nl.isEmpty() || !wl.isEmpty()) && mpdUrl.isEmpty()) {
                Play dl = new Play();
                dl.nativeLink = nl;
                dl.webLink = wl;
                dl.info = "deeplink";
                return withRaw(dl, j);
            }
            if (mpd != null && !mpd.optString("result", "").isEmpty() || !mpdUrl.isEmpty() || j.optBoolean("isDRM", false))
                throw new Exception(drmEnabled(c)
                        ? "এই চ্যানেল কপিরাইট-সুরক্ষিত (DRM)। Jio লাইসেন্সের লিংক দেয়নি, তাই চালানো গেল না"
                        : "এই চ্যানেল কপিরাইট-সুরক্ষিত (DRM)। সেটিংসে 'Jio DRM চ্যানেল' চালু করে দেখুন");
            throw new Exception("Jio এই চ্যানেলের লিংক দেয়নি" + (msg.isEmpty() ? "" : ": " + msg) + "\nJio-র উত্তরের গঠন: " + shape(j));
        }

        String base = "";
        for (String s : new String[]{url, j.optString("result", "")}) {
            if (isAbs(s)) {
                try {
                    URL u = new URL(s);
                    base = u.getProtocol() + "://" + u.getHost();
                } catch (Throwable ignored) { }
                break;
            }
        }
        Play p = new Play();
        p.url = absolute(url, base);
        p.hdnea = hdneaFrom(p.url);
        java.util.List<String> more = new ArrayList<>(java.util.Arrays.asList(cand));
        more.add(j.optString("result", ""));
        for (String s : more) {
            if (s == null || s.isEmpty() || !isHls(s)) continue;
            String a = absolute(s, base);
            if (!a.equals(p.url) && !p.alts.contains(a)) p.alts.add(a);
        }

        try {
            String mu = drmMpdUrl(j, mpd);
            String lc = j.optString("keyUrl", "").trim();
            if (lc.isEmpty() && mpd != null) lc = mpd.optString("key", "").trim();
            if (!mu.isEmpty() && !lc.isEmpty() && drmEnabled(c)) p.drmFallback = drmPlay(o, dev, channelId, mu, lc, h);
            p.info = "isDRM=" + j.optBoolean("isDRM", false) + " mpd=" + (!mu.isEmpty()) + " key=" + (!lc.isEmpty()) + " hls=" + (!url.isEmpty());
        } catch (Throwable ignored) { }

        // headers for the playlist, keys and video pieces
        for (String k : new String[]{"appkey", "crmid", "userId", "deviceId", "devicetype", "isott", "languageId", "lbcookie", "os",
                "osVersion", "subscriberId", "uniqueId", "usergroup", "versionCode"}) {
            if (h.get(k) != null) p.headers.put(k, h.get(k));
        }
        p.headers.put("ssotoken", o.optString("sso", ""));
        p.headers.put("srno", "230203144000");
        p.headers.put("channelId", channelId);
        if (!p.hdnea.isEmpty()) p.headers.put("Cookie", "__hdnea__=" + p.hdnea);
        return withRaw(p, j);
    }

    private static Play withRaw(Play p, JSONObject j) {
        try { p.raw = shape(j); } catch (Throwable ignored) { }
        return p;
    }

    private static boolean drmEnabled(Context c) {
        try { return Store.settingBool(c, "jioDrm", true); } catch (Throwable t) { return true; }
    }

    /** the DASH (MPD) link of a DRM channel: live channels nest it under mpd.bitrates, premium content under mpd.auto */
    private static String drmMpdUrl(JSONObject j, JSONObject mpd) {
        if (mpd == null) return "";
        JSONObject b = mpd.optJSONObject("bitrates");
        String[] k = {"auto", "high", "medium", "low"};
        for (String n : k) {
            String s = b == null ? "" : b.optString(n, "");
            if (!s.isEmpty()) return s;
        }
        for (String n : k) {
            String s = mpd.optString(n, "");
            if (!s.isEmpty()) return s;
        }
        return mpd.optString("result", "");
    }

    private static String srnoNow() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return String.format(Locale.US, "%02d%02d%02d%02d%02d%03d", c.get(java.util.Calendar.YEAR) % 100,
                c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH),
                c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.MILLISECOND));
    }

    /** a DRM channel: the DASH link plus what the Widevine licence server wants (same as JioTV Go's key handler) */
    private static Play drmPlay(JSONObject o, String dev, String channelId, String mpdUrl, String license,
                                Map<String, String> h) {
        Play p = new Play();
        p.drm = true;
        p.info = "DRM";
        p.url = mpdUrl;
        p.license = license;
        p.hdnea = hdneaFrom(mpdUrl);
        for (String k : new String[]{"appkey", "crmid", "userId", "deviceId", "devicetype", "isott", "languageId", "lbcookie", "os",
                "osVersion", "subscriberId", "uniqueId", "usergroup", "versionCode"}) {
            if (h.get(k) != null) p.headers.put(k, h.get(k));
        }
        p.headers.put("ssotoken", o.optString("sso", ""));
        p.headers.put("srno", "230203144000");
        p.headers.put("channelId", channelId);
        if (!p.hdnea.isEmpty()) p.headers.put("Cookie", "__hdnea__=" + p.hdnea);   // video pieces carry this cookie
        Map<String, String> l = p.licenseHeaders;
        l.put("accesstoken", o.optString("auth", ""));
        l.put("Connection", "keep-alive");
        l.put("os", "android");
        l.put("appName", "RJIL_JioTV");
        l.put("subscriberId", o.optString("crm", ""));
        l.put("User-Agent", UA_PLAYER);
        l.put("ssotoken", o.optString("sso", ""));
        l.put("x-platform", "android");
        l.put("srno", srnoNow());
        l.put("crmid", o.optString("crm", ""));
        l.put("channelid", channelId);
        l.put("uniqueId", o.optString("uid", ""));
        l.put("versionCode", VERSION_CODE);
        l.put("usergroup", USERGROUP);
        l.put("devicetype", "phone");
        l.put("osVersion", "13");
        l.put("deviceId", dev);
        l.put("Content-Type", "application/octet-stream");
        return p;
    }

    /** lines for any start / end / validity field of a plan (the field names are not documented, so every likely one is shown) */
    private static String dateLines(JSONObject o) {
        if (o == null) return "";
        StringBuilder b = new StringBuilder();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            String l = k.toLowerCase(Locale.ROOT);
            boolean end = l.contains("end") || l.contains("expir") || l.contains("valid") || l.contains("till") || l.contains("exp");
            boolean start = l.contains("start") || l.contains("activat");
            if (!end && !start) continue;
            Object v = o.opt(k);
            if (v instanceof JSONObject || v instanceof JSONArray || v == null) continue;
            String t = fmtDate(v);
            if (t.isEmpty()) continue;
            b.append("   ").append(end ? "মেয়াদ/শেষ" : "শুরু").append(" (").append(k).append("): ").append(t).append('\n');
        }
        return b.toString();
    }

    private static String fmtDate(Object v) {
        try {
            long n = -1;
            if (v instanceof Number) n = ((Number) v).longValue();
            else {
                String s = String.valueOf(v).trim();
                if (s.matches("\\d{9,13}")) n = Long.parseLong(s);
                else return s.length() > 40 ? s.substring(0, 40) : s;
            }
            if (n < 1000000000L) return String.valueOf(n);          // a number of days or the like, not a date
            long ms = n < 100000000000L ? n * 1000 : n;
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("dd/MM/yyyy", Locale.US);
            long days = (ms - System.currentTimeMillis()) / 86400000L;
            return f.format(new java.util.Date(ms)) + (days >= 0 ? " (আর " + days + " দিন)" : " (মেয়াদ শেষ)");
        } catch (Throwable t) {
            return "";
        }
    }

    /** a readable list of the plans active on this Jio account (to see why a premium channel is refused) */
    static String plansText(Context c) throws Exception {
        ensureFresh(c);
        JSONObject o = cred(c);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA_OKHTTP);
        h.put("Accept", "application/json");
        h.put("devicetype", "phone");
        h.put("os", "android");
        h.put("versionCode", VERSION_CODE);
        h.put("Connection", "close");
        h.put("accessToken", o.optString("auth", ""));
        if (!o.optString("uid", "").isEmpty()) h.put("uniqueId", o.optString("uid", ""));
        Resp r = http("GET", API + "/userservice/apis/v1/plans", h, null);
        if (r.code != 200) throw new Exception("প্ল্যানের তথ্য আসেনি (কোড " + r.code + "). " + shortBody(r.body));
        JSONObject j = new JSONObject(r.body);
        JSONArray a = j.optJSONArray("PackageInfo");
        if (a == null || a.length() == 0) {
            return "এই নম্বরে Jio কোনো সক্রিয় প্ল্যান দেখাচ্ছে না।\n\n(Jio-র উত্তর: " + shortBody(r.body) + ")";
        }
        StringBuilder sb = new StringBuilder();
        boolean shapeShown = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x == null) continue;
            JSONObject d = x.optJSONObject("packageDetail");
            String name = d == null ? "" : d.optString("package_name", "");
            if (name.isEmpty()) name = "প্ল্যান " + x.optString("planid", "?");
            sb.append("• ").append(name);
            sb.append(x.optBoolean("isactive", true) ? " (সক্রিয়)" : " (সক্রিয় নয়)").append('\n');
            String dates = dateLines(x) + dateLines(d);
            if (!dates.isEmpty()) sb.append(dates);
            else if (!shapeShown) {
                shapeShown = true;
                sb.append("   মেয়াদের তারিখ Jio এই উত্তরে দেয়নি। (উত্তরের গঠন: ").append(shape(x)).append(")\n");
            }
            JSONArray ps = d == null ? null : d.optJSONArray("providers");
            if (ps != null && ps.length() > 0) {
                StringBuilder pn = new StringBuilder();
                for (int k = 0; k < ps.length(); k++) {
                    JSONObject pr = ps.optJSONObject(k);
                    if (pr == null) continue;
                    String n = pr.optString("name", pr.optString("providerName", pr.optString("provider", "")));
                    if (!n.isEmpty()) pn.append(pn.length() > 0 ? ", " : "").append(n);
                }
                if (pn.length() > 0) sb.append("   সঙ্গে: ").append(pn).append('\n');
            }
        }
        return sb.length() == 0 ? "প্ল্যানের তালিকা পড়া যায়নি: " + shortBody(r.body) : sb.toString().trim();
    }

    /** channel id inside a "jio://123" link, or "" */
    static String idOf(String url) {
        return url != null && url.startsWith(SCHEME) ? url.substring(SCHEME.length()) : "";
    }
}
