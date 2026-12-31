package app.h6radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The last things that happened around starting and stopping the car, for Settings. Kept on disk: the process may not survive. */
final class StartLog {
    private static final int LINES = 60;

    private StartLog() { }

    static synchronized void add(Context c, String what) {
        Log.i(TunerService.TAG, what);
        SharedPreferences p = c.getSharedPreferences("startlog", Context.MODE_PRIVATE);
        String[] old = p.getString("log", "").split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, old.length - LINES + 1); i < old.length; i++) {
            if (old[i].length() > 0) b.append(old[i]).append('\n');
        }
        b.append(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())).append("  ").append(what);
        p.edit().putString("log", b.toString()).commit(); // the power may go at any moment
    }

    static String read(Context c) {
        String s = c.getSharedPreferences("startlog", Context.MODE_PRIVATE).getString("log", "");
        return s.length() == 0 ? "Nothing noted yet" : s;
    }
}
