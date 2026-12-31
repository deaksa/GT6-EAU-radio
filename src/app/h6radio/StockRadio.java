package app.h6radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The gateway starts whatever package its own setting names when it wants "the radio": for the
 * Mode button, and after a start of the car. This points that setting at us, and back.
 * Not root and not a replacement of the stock app, which stays installed and can still be opened.
 */
final class StockRadio {
    private static final String STOCK = "com.szchoiceway.radio";
    private static final String KEY = "Set_CustomizedRadioPackage";
    private static final Uri TABLE = Uri.parse("content://com.szchoiceway.eventcenter.SysVarProvider/SysVar");

    private StockRadio() { }

    private static SharedPreferences notes(Context c) { return c.getSharedPreferences("stock", Context.MODE_PRIVATE); }

    /** The settings that name a radio app. Null if the table can't be read. */
    private static Map<String, String> rows(Context c) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        Cursor q = null;
        try {
            q = c.getContentResolver().query(TABLE, null, null, null, null);
            if (q == null) return null;
            int k = q.getColumnIndex("keyname"), v = q.getColumnIndex("keyvalue");
            while (q.moveToNext()) {
                String key = q.getString(k), value = q.getString(v);
                if (key != null && key.matches("(?i).*customized.*radio.*")) out.put(key, value == null ? "" : value.trim());
            }
            return out;
        } catch (Exception e) {
            Log.w(TunerService.TAG, "radio settings", e);
            return null;
        } finally {
            if (q != null) q.close();
        }
    }

    static String describe(Context c) {
        Map<String, String> r = rows(c);
        return r == null ? "unreadable" : r.isEmpty() ? "none stored" : r.toString();
    }

    static boolean isOurs(Context c) {
        Map<String, String> r = rows(c);
        return r != null && c.getPackageName().equals(r.get(KEY));
    }

    /** Returns null when done, or what went wrong; then nothing is left changed. */
    static String enable(Context c, Gateway g) {
        Map<String, String> before = rows(c);
        if (before == null) return "the unit's settings can't be read";
        Map<String, String> want = new LinkedHashMap<String, String>();
        want.put(KEY, c.getPackageName());
        for (Map.Entry<String, String> e : before.entrySet()) {
            // Some firmware may name the screen as well; a stock screen in our package would open nothing.
            if (e.getKey().matches("(?i).*(class|cls|activity).*")) want.put(e.getKey(), MainActivity.class.getName());
        }
        SharedPreferences.Editor n = notes(c).edit().clear();
        for (String key : want.keySet()) {
            String old = before.get(key);
            n.putString(key, old == null || old.length() == 0 || old.startsWith(c.getPackageName())
                    ? (key.equals(KEY) ? STOCK : "") : old);
        }
        if (!n.commit()) return "the old setting can't be noted";
        try {
            for (Map.Entry<String, String> e : want.entrySet()) g.changeSetup(e.getKey(), e.getValue());
        } catch (Exception e) {
            disable(c, g);
            return "the unit refused the change";
        }
        Map<String, String> after = rows(c);
        if (after == null || !c.getPackageName().equals(after.get(KEY))) {
            disable(c, g);
            return "the unit didn't keep the change";
        }
        return null;
    }

    static void disable(Context c, Gateway g) {
        Map<String, ?> old = notes(c).getAll();
        try {
            if (old.isEmpty()) {
                if (isOurs(c)) g.changeSetup(KEY, STOCK);
                return;
            }
            for (Map.Entry<String, ?> e : old.entrySet()) g.changeSetup(e.getKey(), String.valueOf(e.getValue()));
            notes(c).edit().clear().apply();
        } catch (Exception e) { Log.e(TunerService.TAG, "stock radio setting", e); }
    }
}
