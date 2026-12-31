package app.h6radio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/** After a start of the unit: carry on if the radio was playing when it went off. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        SharedPreferences p = c.getSharedPreferences("radio", Context.MODE_PRIVATE);
        boolean on = p.getBoolean("autoResume", true), playing = p.getBoolean("wasPlaying", false);
        StartLog.add(c, "boot signal, carry on: " + on + ", was playing: " + playing);
        if (!on || !playing) return;
        Intent s = new Intent(c, TunerService.class).setAction(TunerService.ACTION_BOOT);
        try { // API 26
            Context.class.getMethod("startForegroundService", Intent.class).invoke(c, s);
        } catch (Exception e) { Log.e(TunerService.TAG, "boot", e); StartLog.add(c, "could not start: " + e); }
    }
}
