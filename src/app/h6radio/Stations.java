package app.h6radio;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What makes two frequencies one station. The tuner doesn't pass on the RDS station code, so
 * the RDS name has to do. A preset is {id, name, freq, band, logo, alts: [freq], rds: "NAME"}.
 * assets/app.js has the same rules for the screen (stationKey, current).
 */
final class Stations {
    private static final int MAX_ALTS = 20;

    private Stations() { }

    /** Letters and digits only, without case or accents. */
    static String key(String s) {
        return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("[^\\p{L}\\p{N}]", "").toUpperCase(Locale.ROOT);
    }

    static boolean same(String a, String b) {
        String k = key(a);
        return k.length() >= 2 && k.equals(key(b));
    }

    static boolean has(JSONObject p, int freq, boolean fm) {
        if (p == null || "FM".equals(p.optString("band")) != fm) return false;
        if (p.optInt("freq") == freq) return true;
        JSONArray alts = p.optJSONArray("alts");
        for (int i = 0; alts != null && i < alts.length(); i++) if (alts.optInt(i) == freq) return true;
        return false;
    }

    /**
     * The preset on air. Its frequency decides, unless the name on air belongs to another preset:
     * in another region the same frequency can be a different station.
     */
    static int current(JSONArray list, int freq, boolean fm, String name) {
        int byFreq = -1, byName = -1;
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p == null) continue;
            boolean named = fm && "FM".equals(p.optString("band")) && same(p.optString("rds"), name);
            if (has(p, freq, fm)) {
                if (named) return i;
                if (byFreq < 0) byFreq = i;
            } else if (named && byName < 0) {
                byName = i;
            }
        }
        if (byFreq >= 0 && (byName < 0 || list.optJSONObject(byFreq).optString("rds").length() == 0)) return byFreq;
        return byName >= 0 ? byName : byFreq;
    }

    /** Every frequency of the preset, starting with the one last heard. */
    static int[] frequencies(JSONObject p, int lastHeard) {
        List<Integer> all = new ArrayList<Integer>();
        boolean fm = "FM".equals(p.optString("band"));
        if (has(p, lastHeard, fm)) all.add(lastHeard);
        if (!all.contains(p.optInt("freq"))) all.add(p.optInt("freq"));
        JSONArray alts = p.optJSONArray("alts");
        for (int i = 0; alts != null && i < alts.length(); i++) {
            if (!all.contains(alts.optInt(i))) all.add(alts.optInt(i));
        }
        int[] out = new int[all.size()];
        for (int i = 0; i < out.length; i++) out[i] = all.get(i);
        return out;
    }

    /** Take in a steady name heard on an FM frequency. Returns the changed preset's index, or -1. */
    static int learn(JSONArray list, int freq, String name) throws JSONException {
        if (key(name).length() < 2) return -1;
        int named = -1;
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (has(p, freq, true)) {
                if (p.optString("rds").length() > 0) return -1; // known here; a passing text changes nothing
                p.put("rds", name);
                return i;
            }
            if (named < 0 && p != null && "FM".equals(p.optString("band")) && same(p.optString("rds"), name)) named = i;
        }
        if (named < 0) return -1;
        JSONObject p = list.optJSONObject(named);
        JSONArray alts = p.optJSONArray("alts");
        if (alts == null) p.put("alts", alts = new JSONArray());
        if (alts.length() >= MAX_ALTS) return -1;
        alts.put(freq);
        return named;
    }

    /** The part that tells stations apart: "Retro Rádió", "RETRO" and "Retro FM" all give RETRO. */
    private static String core(String key) {
        return key.replaceAll("^(RADIO|FM)+|(RADIO|FM)+$", "");
    }

    /** How sure we are that a directory entry is this station, by either of its names. */
    static int confidence(String name, String rds, String candidate) {
        int best = 0;
        for (String n : new String[]{name, rds}) {
            int l = likeness(n == null ? "" : n, candidate);
            if (l == 60 && key(n).length() < 6) l = 0; // a short name turns up inside unrelated ones
            best = Math.max(best, l);
        }
        return best >= 60 ? best : 0;
    }

    /** 0 = unrelated; higher = closer. Words like "Rádió" and "FM" don't count on their own. */
    static int likeness(String wanted, String candidate) {
        String w = key(wanted), c = key(candidate);
        if (w.length() < 2 || c.length() == 0) return 0;
        if (w.equals(c)) return 100;
        if (core(w).length() >= 3 && core(w).equals(core(c))) return 95;
        if (c.startsWith(w)) return 80;
        if (c.length() >= 6 && w.startsWith(c)) return 70;
        if (w.length() >= 3 && c.contains(w)) return 60;
        int score = 0;
        for (String word : wanted.split("[^\\p{L}\\p{N}\\p{M}]+")) {
            String k = key(word);
            if (k.length() < 3 || k.equals("RADIO") || k.equals("MAGYAR")) continue;
            if (c.contains(k)) score += 20;
        }
        return Math.min(score, 50);
    }
}
