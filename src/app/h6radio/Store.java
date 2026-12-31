package app.h6radio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Presets (one JSON file) and station logos (PNG files), all in the app's private storage. */
final class Store {
    private static final int LOGO_PX = 320;
    private static final int MAX_DOWNLOAD = 5 * 1024 * 1024;
    private static final String AGENT = "GT6EAURadio/0.1";

    private final AtomicFile file;
    final File logos;
    private final File cache;

    Store(Context c) {
        file = new AtomicFile(new File(c.getFilesDir(), "presets.json"));
        logos = new File(c.getFilesDir(), "logos");
        logos.mkdirs();
        cache = c.getCacheDir();
    }

    synchronized String load() {
        try {
            String s = new String(file.readFully(), "UTF-8");
            new JSONArray(s);
            return s;
        } catch (Exception e) {
            return "[]";
        }
    }

    synchronized JSONArray presets() {
        try {
            return new JSONArray(load());
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    synchronized boolean save(String json) {
        FileOutputStream out = null;
        try {
            JSONArray list = new JSONArray(json);
            out = file.startWrite();
            out.write(json.getBytes("UTF-8"));
            file.finishWrite(out);
            prune(list);
            return true;
        } catch (Exception e) {
            if (out != null) file.failWrite(out);
            return false;
        }
    }

    /** Drop logos no preset uses. A fresh one may still be open in the editor, so spare an hour. */
    private void prune(JSONArray list) {
        Set<String> used = new HashSet<String>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p != null) used.add(p.optString("logo"));
        }
        File[] files = logos.listFiles();
        if (files == null) return;
        long old = System.currentTimeMillis() - 3600000L;
        for (File f : files) {
            if (!used.contains(f.getName()) && f.lastModified() < old) f.delete();
        }
    }

    File logo(String name) {
        if (name == null || !name.matches("[a-z0-9]+\\.png")) return null;
        File f = new File(logos, name);
        return f.isFile() ? f : null;
    }

    /** Decode any bitmap, shrink it, store it. Returns the file name. */
    String importLogo(InputStream in) throws IOException {
        byte[] bytes = readAll(in, 25 * 1024 * 1024);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        if (o.outWidth <= 0) throw new IOException("That file isn't a picture this unit can read.");
        int big = Math.max(o.outWidth, o.outHeight);
        BitmapFactory.Options d = new BitmapFactory.Options();
        d.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, big / LOGO_PX)));
        Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, d);
        if (b == null) throw new IOException("That file isn't a picture this unit can read.");
        big = Math.max(b.getWidth(), b.getHeight());
        if (big > LOGO_PX) {
            b = Bitmap.createScaledBitmap(b, Math.max(1, b.getWidth() * LOGO_PX / big),
                    Math.max(1, b.getHeight() * LOGO_PX / big), true);
        }
        String name;
        synchronized (Store.class) { // the editor and the background picker can save at once
            lastLogo = Math.max(System.currentTimeMillis(), lastLogo + 1);
            name = "l" + Long.toString(lastLogo, 36) + ".png";
        }
        FileOutputStream out = new FileOutputStream(new File(logos, name));
        try {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            out.close();
        }
        return name;
    }

    String downloadLogo(String url) throws IOException {
        InputStream in = open(url);
        try {
            return importLogo(in);
        } finally {
            in.close();
        }
    }

    /**
     * radio-browser.info: a free community directory. RDS names have no accents ("PETOFI") while the
     * directory has them, so the local stations are fetched as a list and compared here; the
     * worldwide search by name follows for everything else.
     */
    String search(String name, String country, boolean streams) throws Exception {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<String>();
        Exception failed = null;
        try {
            if (country.length() == 2) {
                for (JSONObject s : closest(name, stationsOf(country), 1)) add(out, seen, s, streams);
            }
        } catch (Exception e) { failed = e; }
        try {
            JSONArray world = directory("limit=60&name=" + URLEncoder.encode(name, "UTF-8").replace("+", "%20"));
            for (JSONObject s : closest(name, world, 0)) add(out, seen, s, streams);
        } catch (Exception e) { failed = e; }
        if (out.length() == 0 && failed != null) throw failed;
        return new JSONObject().put("country", country).put("list", out).toString();
    }

    /** One country's stations, kept for a week: the list can be a megabyte of mobile data. */
    private JSONArray stationsOf(String country) throws Exception {
        synchronized (Store.class) {
            if (country.equals(localCountry)) return local;
            File f = new File(cache, "stations-" + country + ".json");
            JSONArray list = null;
            if (f.isFile() && System.currentTimeMillis() - f.lastModified() < 7 * 86400000L) {
                try {
                    InputStream in = new java.io.FileInputStream(f);
                    try { list = new JSONArray(new String(readAll(in, MAX_DOWNLOAD), "UTF-8")); } finally { in.close(); }
                } catch (Exception e) { list = null; }
            }
            if (list == null) {
                list = directory("limit=1500&countrycode=" + country);
                FileOutputStream out = new FileOutputStream(f);
                try { out.write(list.toString().getBytes("UTF-8")); } finally { out.close(); }
            }
            local = list;
            localCountry = country;
            return list;
        }
    }

    /**
     * The most probable logo for a station, or null when nothing fits well enough. Names are compared
     * on the unit against the country's list. Of the likeliest few, the first sharp picture wins.
     */
    String autoLogo(final String name, final String rds, String country) throws Exception {
        if (country.length() != 2) return null;
        JSONArray all = stationsOf(country);
        List<JSONObject> hits = new ArrayList<JSONObject>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject s = all.getJSONObject(i);
            if (s.optString("favicon").trim().startsWith("http")
                    && Stations.confidence(name, rds, s.optString("name")) > 0) hits.add(s);
        }
        Collections.sort(hits, new Comparator<JSONObject>() { // stable: listener votes break ties
            @Override public int compare(JSONObject a, JSONObject b) {
                return Stations.confidence(name, rds, b.optString("name")) - Stations.confidence(name, rds, a.optString("name"));
            }
        });
        String small = null;
        int top = hits.isEmpty() ? 0 : Stations.confidence(name, rds, hits.get(0).optString("name"));
        Set<String> tried = new HashSet<String>();
        for (JSONObject s : hits) {
            String icon = s.optString("favicon").trim();
            // A sharper picture isn't worth a less likely station.
            if (tried.size() >= 5 || (small != null && Stations.confidence(name, rds, s.optString("name")) < top)) break;
            if (!tried.add(icon)) continue;
            try {
                String file = downloadLogo(icon);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(new File(logos, file).getPath(), o);
                if (Math.max(o.outWidth, o.outHeight) >= 72) return file;
                if (small == null) small = file;
            } catch (Exception e) { android.util.Log.i("GT6EAURadio", "logo " + icon + ": " + e); }
        }
        return small;
    }

    /** Best name match first. The sort is stable, so listener votes break ties. */
    private static List<JSONObject> closest(final String want, JSONArray all, int least) throws Exception {
        List<JSONObject> hits = new ArrayList<JSONObject>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject s = all.getJSONObject(i);
            if (Stations.likeness(want, s.optString("name")) >= least) hits.add(s);
        }
        Collections.sort(hits, new Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) {
                return Stations.likeness(want, b.optString("name")) - Stations.likeness(want, a.optString("name"));
            }
        });
        return hits;
    }

    private static long lastLogo;
    private static volatile JSONArray local;
    private static volatile String localCountry = "";

    private static void add(JSONArray out, Set<String> seen, JSONObject s, boolean streams) throws Exception {
        String icon = s.optString("favicon").trim();
        String stream = s.optString("url_resolved").trim();
        if (!stream.startsWith("http")) stream = s.optString("url").trim();
        String key = streams ? stream : icon;
        if (out.length() >= 24 || !key.startsWith("http") || !seen.add(key)) return;
        out.put(new JSONObject().put("name", s.optString("name").trim())
                .put("country", s.optString("countrycode")).put("url", icon.startsWith("http") ? icon : "")
                .put("stream", stream).put("codec", s.optString("codec")).put("bitrate", s.optInt("bitrate")));
    }

    /** MediaPlayer can't read .pls and .m3u playlists; take the first address inside. */
    static String resolveStream(String url) throws IOException {
        String path = new URL(url).getPath().toLowerCase(java.util.Locale.ROOT);
        if (!path.endsWith(".pls") && !path.endsWith(".m3u")) return url;
        InputStream in = open(url);
        try {
            for (String line : new String(readAll(in, 256 * 1024), "UTF-8").split("[\\r\\n]+")) {
                String l = line.trim();
                if (l.toLowerCase(java.util.Locale.ROOT).startsWith("file")) l = l.substring(l.indexOf('=') + 1).trim();
                if (l.startsWith("http://") || l.startsWith("https://")) return l;
            }
        } finally {
            in.close();
        }
        throw new IOException("No address in that playlist");
    }

    private static JSONArray directory(String query) throws Exception {
        String q = "/json/stations/search?hidebroken=true&order=votes&reverse=true&" + query;
        Exception last = null;
        for (String h : new String[]{"de1", "de2", "all"}) {
            try {
                InputStream in = open("https://" + h + ".api.radio-browser.info" + q);
                try {
                    return new JSONArray(new String(readAll(in, MAX_DOWNLOAD), "UTF-8"));
                } finally {
                    in.close();
                }
            } catch (Exception e) { last = e; }
        }
        throw last;
    }

    /**
     * Where the unit is: by its last GPS position if it may and can be looked up, else by its time
     * zone. Its language says little, car units often keep the factory one.
     */
    static String country(Context c) {
        try {
            if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                android.location.Location at = ((android.location.LocationManager)
                        c.getSystemService(Context.LOCATION_SERVICE)).getLastKnownLocation("gps");
                List<android.location.Address> found = at == null ? null : new android.location.Geocoder(c)
                        .getFromLocation(at.getLatitude(), at.getLongitude(), 1);
                String code = found == null || found.isEmpty() ? null : found.get(0).getCountryCode();
                if (code != null && code.length() == 2) return code;
            }
        } catch (Exception e) { android.util.Log.w("GT6EAURadio", "country by GPS", e); }
        try { // API 24
            Object r = Class.forName("android.icu.util.TimeZone").getMethod("getRegion", String.class)
                    .invoke(null, java.util.TimeZone.getDefault().getID());
            if (String.valueOf(r).matches("[A-Z]{2}")) return (String) r;
        } catch (Exception e) { android.util.Log.w("GT6EAURadio", "region", e); }
        return java.util.Locale.getDefault().getCountry();
    }

    private static InputStream open(String url) throws IOException {
        for (int hop = 0; hop < 5; hop++) {
            URL u = new URL(url);
            if (!u.getProtocol().startsWith("http")) throw new IOException("Unsupported link");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", AGENT);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                url = new URL(u, c.getHeaderField("Location")).toString();
                c.disconnect();
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new IOException("The server answered " + code);
            }
            return c.getInputStream();
        }
        throw new IOException("Too many redirects");
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new IOException("That picture is too large.");
        }
        return out.toByteArray();
    }
}
