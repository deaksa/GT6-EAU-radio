package app.h6radio;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * Owns the tuner while the app plays. Everything that touches the gateway, and all
 * mutable state, runs on one worker thread: sendMode() waits for the car's
 * microcontroller and must never block the screen.
 */
public final class TunerService extends Service {
    static final String TAG = "GT6EAURadio";
    private static final String CHANNEL = "radio";
    private static final String ACTION_PREV = "app.h6radio.PREV";
    private static final String ACTION_NEXT = "app.h6radio.NEXT";
    private static final String ACTION_TOGGLE = "app.h6radio.TOGGLE";
    private static final String ACC_SLEEP = "com.szchoiceway.eventcenter.EventUtils.ACTION_ACC_SLEEP_STATUS_EVT";
    private static final String ACC_CONTACT = "com.szchoiceway.eventcenter.EventUtils.ACTION_ACC_OPEN_CLOSE_EVT";
    private static final String MCU_CMD = "com.szchoiceway.eventcenter.EventUtils.ACTION_MCU_CMD_EVENT";
    private static final String MCU_DATA = "EventUtils.MCU_CMD_DATA";
    private static final String ZONE_KEY = "COM.SZCHOICEWAY_RADIO_ZONE_SETTINGS";

    // Tuner events, then mode events, as the gateway numbers them.
    private static final int EVT_BAND = 1, EVT_FREQ = 3, EVT_NAME = 6;
    private static final int EVT_MODE_CHANGE = 4097, EVT_KEY = 4098,
            EVT_REVERSE_ON = 4099, EVT_REVERSE_OFF = 4100;
    private static final int MODE_NONE = 99, LAST_SOURCE = 40; // above that: screens and states, not sound
    private static final int KEY_NEXT = 2, KEY_PREV = 3, KEY_NUM1 = 37, KEY_NUM6 = 42;

    interface Listener {
        void onState(String json);
        void onPresets(String json);
    }

    final class Local extends Binder {
        TunerService service() { return TunerService.this; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler worker;
    private Store store;
    private AudioManager audio;
    private MediaSession session;
    private volatile Listener listener;
    private volatile String lastJson = "{}";

    // Worker-thread state.
    private Gateway gateway;
    private boolean bound;
    private boolean playing;
    private boolean wantPlay;

    // Carrying on after the car was off, against a stock radio that starts by itself.
    static final String ACTION_BOOT = "app.h6radio.BOOT";
    private static final long SETTLE_MS = 6000, WAKE_MS = 15000, CLOSE_MS = 15000;
    private boolean autoResume;         // the setting
    private boolean wasPlaying;         // as noted on disk
    private final CarPower power = new CarPower();
    private long claimedAt, wokeAt;
    private int retakes;
    private String stock = "";          // replacing the stock radio: on, off, testing, or why it failed
    private int freq;
    private int band;
    private String name = "";
    private String staleName = "";
    private boolean stereo;
    private boolean rds;
    private int zone = -1;
    private String error = "";
    private long lastSkip;
    private String shownMeta = "";
    private boolean dead;
    private boolean af, ta, tp, traffic;
    private int genre;

    // One station, several frequencies. See Stations for how a station is recognised.
    private static final long NAME_STEADY_MS = 8000, HUNT_MS = 4500, COMMAND_MS = 15000;
    private SharedPreferences prefs;
    private boolean follow;
    private long commandAt;
    private String steadyName = "";
    private int steadyFreq;
    private long steadySince;
    private int huntToken;
    private boolean hunting;
    private boolean genreSet;

    // Internet fallback. While online the tuner is let go and only the player sounds.
    private static final long FM_MISSING_MS = 600000;
    private StreamPlayer player;
    private StationCard card;
    private boolean cards;              // the setting: name the station when it changes in the background
    private boolean reversing;
    private int carText;                // the setting: how the station name goes to the car, see CarText
    private boolean toyota;             // Hiworld box in a Toyota: we know what its display takes
    private String carTitle = "";
    private String carName = "";
    private String sentToCar = "";
    private boolean streams;            // the setting
    private boolean online;
    private String onlineId = "";       // the preset being streamed; empty for a test
    private String onlineUrl = "";
    private String streamState = "";
    private boolean started;
    private final java.util.Map<String, Long> fmMissing = new java.util.HashMap<String, Long>();
    private final java.util.Set<String> keepFm = new java.util.HashSet<String>();

    private final Gateway.Callback callback = new Gateway.Callback(new Gateway.Events() {
        @Override public void onEvent(final int what, int arg1, final int arg2, final String text) {
            post(new Runnable() { @Override public void run() { handleEvent(what, arg2, text); } });
        }
    });

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, final IBinder b) {
            post(new Runnable() { @Override public void run() {
                gateway = new Gateway(b);
                error = "";
                handOver();
                zone = readZone();
                toyota = "6".equals(sysVar("Sys_camry_air_Supplier_id")) && "1".equals(sysVar("Sys_Vehicle_deries"));
                stock = StockRadio.isOurs(TunerService.this) ? "on" : "off";
                if (wantPlay && !online) begin(); else refresh();
            } });
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            // The gateway restarted; Android re-delivers onServiceConnected and we claim again.
            post(new Runnable() { @Override public void run() {
                gateway = null;
                sentToCar = "";
                carTitle = "";
                if (!online) playing = false;
                publish();
            } });
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focus = new AudioManager.OnAudioFocusChangeListener() {
        @Override public void onAudioFocusChange(final int change) {
            post(new Runnable() { @Override public void run() {
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    lost();
                    if (autoResume && SystemClock.elapsedRealtime() - wokeAt < WAKE_MS) {
                        // Just after a start this is the stock radio pushing in. Once, take it back.
                        wokeAt = 0;
                        worker.postDelayed(takeBack, 1500);
                    }
                } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    if (online) player.volume(0f);
                    else if (playing) duck(true);
                } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                    if (online) {
                        player.volume(1f);
                    } else {
                        duck(false);
                        if (wantPlay) claim();
                    }
                }
            } });
        }
    };

    private final BroadcastReceiver carPower = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            final int on = i.getIntExtra("ACC_Status", -1);
            final boolean sleep = ACC_SLEEP.equals(i.getAction());
            post(new Runnable() { @Override public void run() {
                if (on == 0) carIsOff(sleep);
                else if (on == 1) carIsOn(sleep ? "awake" : "contact on");
            } });
        }
    };

    private void carIsOff(boolean sleep) {
        boolean first = power.off(sleep, wantPlay || wasPlaying);
        if (first) {
            worker.removeCallbacks(forget);
            worker.removeCallbacks(close);
            worker.removeCallbacks(showIfHidden);
            prefs.edit().putBoolean("carOff", true).commit(); // the power may go at any moment
        }
        log((sleep ? "going to sleep" : "contact off") + (first ? ", was playing: " + (wantPlay || wasPlaying) : ""));
        if (sleep && online) { // no streaming into an empty car
            player.stop();
            online = false;
            playing = false;
            streamState = "";
            publish();
        }
    }

    private void carIsOn(String how) {
        CarPower.Wake wake = power.on();
        if (wake == null) return;
        prefs.edit().putBoolean("carOff", false).apply();
        boolean go = wake.carryOn || wasPlaying;
        log(how + ", carry on: " + (go && autoResume) + ", was away: " + wake.away + ", " + source());
        if (!go) return;
        if (!autoResume) {
            if (!wake.away) return;
            wantPlay = false;
            release();
            note(false);
            return;
        }
        wantPlay = true;
        if (!wake.away) { resume(); return; }
        wokeAt = SystemClock.elapsedRealtime();
        worker.removeCallbacks(showIfHidden);
        worker.postDelayed(showIfHidden, 6000);
        if (!online) playing = false; // whatever we held before the sleep has to be claimed afresh
        JSONObject p = preset(onlineId);
        if (p != null) tunePreset(p); else resume(); // FM may be back in reach
    }

    private void log(String what) { StartLog.add(this, what); }

    private String source() {
        String mode = "?";
        try { if (gateway != null) mode = String.valueOf(gateway.mode()); } catch (Exception e) { Log.w(TAG, "mode", e); }
        return "source " + mode + ", last source " + sysVar("Sys_Last_Mode");
    }

    /** Our screen was closed and the car stayed on, so that was the listener. */
    private final Runnable close = new Runnable() {
        @Override public void run() {
            power.settled();
            log("closed by the listener");
            note(false);
            stopSelf();
        }
    };

    /** Something else plays now. If the car goes off within moments, that was only the shutdown. */
    private final Runnable forget = new Runnable() {
        @Override public void run() { note(false); }
    };

    private final Runnable takeOver = new Runnable() {
        @Override public void run() {
            if (dead) return;
            showApp();
            wantPlay = true;
            if (started) resume(); else begin();
        }
    };

    /** Only from the stock radio: Bluetooth or CarPlay starting by itself keeps the sound. */
    private final Runnable takeBack = new Runnable() {
        @Override public void run() {
            try {
                int mode = gateway == null ? -1 : gateway.mode();
                if (mode == Gateway.SRC_RADIO || mode == MODE_NONE) takeOver.run();
            } catch (Exception e) { Log.w(TAG, "take back", e); }
        }
    };

    private final Runnable showIfHidden = new Runnable() {
        @Override public void run() {
            if (dead || !wantPlay || listener != null) return;
            showApp();
            if (!online) claim();
        }
    };

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (dead) return;
            if (gateway != null && (playing || listener != null)) refresh();
            worker.postDelayed(this, 2000);
        }
    };

    // ---- lifecycle ------------------------------------------------------------------------

    @Override public void onCreate() {
        super.onCreate();
        store = new Store(this);
        prefs = getSharedPreferences("radio", MODE_PRIVATE);
        follow = prefs.getBoolean("follow", true);
        streams = prefs.getBoolean("streams", true);
        autoResume = prefs.getBoolean("autoResume", true);
        wasPlaying = prefs.getBoolean("wasPlaying", false);
        if (prefs.getBoolean("carOff", false)) power.restore(wasPlaying);
        carText = prefs.getInt("carWay", prefs.getBoolean("carText", false) ? CarText.LINE : CarText.OFF);
        cards = prefs.getBoolean("cards", true);
        card = new StationCard(this);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        thread = new HandlerThread("tuner");
        thread.start();
        worker = new Handler(thread.getLooper());
        player = new StreamPlayer(this, worker, new StreamPlayer.Listener() {
            @Override public void onStream(String state) {
                streamState = state;
                if ("failed".equals(state)) {
                    wantPlay = false;
                    release();
                    error = "stream";
                }
                publish();
            }
        });

        session = new MediaSession(this, "GT6-EAU Radio");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            @Override public void onSkipToNext() { skip(1); }
            @Override public void onSkipToPrevious() { skip(-1); }
        });
        session.setSessionActivity(openApp());
        makeChannel();
        IntentFilter signals = new IntentFilter(ACC_SLEEP);
        signals.addAction(ACC_CONTACT);
        registerReceiver(carPower, signals);

        Intent i = new Intent(Gateway.ACTION).setPackage(Gateway.PACKAGE);
        try {
            bound = bindService(i, connection, BIND_AUTO_CREATE);
        } catch (RuntimeException e) {
            Log.e(TAG, "bind", e);
        }
        if (!bound) error = "no-gateway";
        worker.post(poll);
        publishLater();
    }

    @Override public int onStartCommand(final Intent i, int flags, final int id) {
        // startForegroundService() obliges us to show the notification straight away.
        startForeground(1, notification("GT6-EAU Radio", "", null, true));
        String a = i == null ? null : i.getAction();
        post(new Runnable() { @Override public void run() {
            if (i != null) {
                worker.removeCallbacks(close);
                power.settled();
            } else {
                // Android brought us back after ending the process. Only worth staying to wait for the car.
                log("restarted by Android, car off: " + power.isOff());
                if (!power.isOff()) stopSelf(id);
            }
        } });
        if (ACTION_PREV.equals(a)) skip(-1);
        else if (ACTION_NEXT.equals(a)) skip(1);
        else if (ACTION_TOGGLE.equals(a)) toggle();
        else if (ACTION_BOOT.equals(a)) post(new Runnable() { @Override public void run() {
            power.on(); // the checks below do the carrying on
            prefs.edit().putBoolean("carOff", false).apply();
            log("unit started, " + source());
            afterBoot(0);
        } });
        post(new Runnable() { @Override public void run() { shownMeta = ""; publish(); } });
        return START_STICKY; // the car's signals only reach a running app
    }

    @Override public IBinder onBind(Intent i) { return new Local(); }

    @Override public void onTaskRemoved(Intent i) {
        post(new Runnable() { @Override public void run() {
            // The unit may clear apps when the car goes off; that isn't the listener. Stay, or nothing hears the car start.
            if (autoResume && power.screenClosed()) {
                log("screen closed with the car off, staying");
                return;
            }
            wantPlay = false;
            release();
            if (power.isOff()) { stopSelf(); return; }
            log("screen closed");
            power.screenClosed();
            worker.removeCallbacks(close);
            worker.postDelayed(close, CLOSE_MS); // the car's signal may be right behind
        } });
    }

    @Override public void onDestroy() {
        listener = null;
        unregisterReceiver(carPower);
        worker.removeCallbacks(poll);
        worker.post(new Runnable() { @Override public void run() {
            wantPlay = false;
            dead = true; // no notification may outlive the service
            card.hide();
            log("app ended, car off: " + power.isOff());
            letGo(power.isOff());
            main.post(new Runnable() { @Override public void run() {
                if (bound) unbindService(connection);
                session.release();
                thread.quitSafely();
            } });
        } });
        super.onDestroy();
    }

    // ---- commands (any thread) --------------------------------------------------------------

    void setListener(Listener l) {
        listener = l;
        if (l != null) post(new Runnable() { @Override public void run() {
            Listener now = listener;
            if (now != null) {
                card.hide(); // the app itself is on screen now
                publish();   // the overlay permission may have changed meanwhile
                now.onPresets(store.load());
                now.onState(lastJson);
                carIsOn("app on screen"); // if the signal was missed
            }
        } });
    }

    /** Names and logos changed under the station that is on air. */
    void presetsChanged() { publishLater(); }

    Store store() { return store; }

    void play() {
        post(new Runnable() { @Override public void run() {
            wantPlay = true;
            if (started) resume(); else begin();
        } });
    }

    void pause() {
        post(new Runnable() { @Override public void run() { wantPlay = false; release(); note(false); } });
    }

    void toggle() {
        post(new Runnable() { @Override public void run() {
            wantPlay = !playing;
            if (wantPlay) {
                resume();
            } else {
                release();
                note(false);
            }
        } });
    }

    /** The tuner is ours again after another app (or the stock radio) had the screen. */
    void reclaimIfPlaying() {
        post(new Runnable() { @Override public void run() { if (wantPlay && !online) claim(); } });
    }

    void tune(final int f, final boolean fm) {
        post(new Runnable() { @Override public void run() { command(); doTune(f, fm); } });
    }

    void tunePreset(final String id) {
        post(new Runnable() { @Override public void run() {
            wantPlay = true;
            tunePreset(preset(id));
        } });
    }

    void listenOnline(final String id) {
        post(new Runnable() { @Override public void run() {
            JSONObject p = preset(id);
            if (p == null || p.optString("stream").length() == 0) return;
            command();
            keepFm.remove(id);
            goOnline(id, p.optString("stream"));
        } });
    }

    /** The listener prefers FM for this station, so don't switch it over again until a restart. */
    void backToFm() {
        post(new Runnable() { @Override public void run() {
            JSONObject p = preset(onlineId);
            wantPlay = true;
            if (p == null) { claim(); return; }
            keepFm.add(onlineId);
            fmMissing.remove(onlineId);
            tunePreset(p);
        } });
    }

    /** Plays an address from the editor; an empty one goes back to the tuner. */
    void testStream(final String url) {
        post(new Runnable() { @Override public void run() {
            command();
            if (url.length() > 0) { wantPlay = true; goOnline("", url); }
            else if (online && onlineId.length() == 0) claim();
        } });
    }

    void setCards(final boolean on) {
        post(new Runnable() { @Override public void run() {
            cards = on;
            prefs.edit().putBoolean("cards", on).apply();
            publish();
        } });
    }

    void showSampleCard() {
        post(new Runnable() { @Override public void run() {
            JSONArray list = store.presets();
            int at = onAir(list);
            draw(at < 0 ? null : list.optJSONObject(at));
        } });
    }

    void setCarText(final int way) {
        post(new Runnable() { @Override public void run() {
            if (way != carText) tellCar("", ""); // put back what the last way changed
            carText = way;
            shownMeta = "";
            prefs.edit().putInt("carWay", way).apply();
            publish();
        } });
    }

    /** Which car and CAN box the unit is set up for: decides what its display can be sent. */
    String carReport() {
        Gateway g = gateway;
        String can;
        try { can = g == null ? "not connected" : g.canVersion(); } catch (Exception e) { can = "unreadable"; }
        return "CAN box version: " + can
                + "\nCAN box vendor: " + sysVar("Sys_camry_air_Supplier_id")
                + "\nCar make: " + sysVar("Sys_Vehicle_deries")
                + "\nCar model: " + sysVar("Sys_CarType")
                + "\nCar year: " + sysVar("Sys_CarInfor_ID")
                + "\nCustomer type: " + sysVar("Sys_CustomerType")
                + "\nMCU version: " + sysVar("Sys_McuVersion")
                + "\nRadio app settings: " + StockRadio.describe(this) + " (" + stock + ")"
                + "\nSending the name: " + (carText == CarText.OFF ? "off" : !toyota ? "on" : carText == CarText.LINE ? "as a text line" : "in place of the frequency")
                + "\nLast sent: " + (sentToCar.length() == 0 ? "nothing" : sentToCar);
    }

    String startReport() {
        return "Carry on: " + autoResume + ", over other apps: " + android.provider.Settings.canDrawOverlays(this)
                + "\nRadio app settings: " + StockRadio.describe(this) + " (" + stock + ")"
                + "\nLast source: " + sysVar("Sys_Last_Mode")
                + "\nSleep time: " + sysVar("SYS_SLEEP_TIME") + ", sound manager: " + sysVar("Sys_SoundManager_Type")
                + "\n\n" + StartLog.read(this);
    }

    void setAutoResume(final boolean on) {
        post(new Runnable() { @Override public void run() {
            autoResume = on;
            prefs.edit().putBoolean("autoResume", on).apply();
            publish();
        } });
    }

    /**
     * Point the car's radio setting at us, then try it: go to the home screen and have the gateway
     * open the radio. If we don't come up, the old setting goes back.
     */
    void replaceStock(final boolean on) {
        post(new Runnable() { @Override public void run() {
            if (gateway == null || "testing".equals(stock)) return;
            if (!on) {
                StockRadio.disable(TunerService.this, gateway);
                stock = StockRadio.isOurs(TunerService.this) ? "on" : "off";
                publish();
                return;
            }
            String wrong = StockRadio.enable(TunerService.this, gateway);
            stock = wrong == null ? "testing" : "failed: " + wrong;
            publish();
            if (wrong != null) return;
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            worker.postDelayed(new Runnable() { @Override public void run() {
                boolean hidden = listener == null;
                try { if (hidden && gateway != null) gateway.openSource(Gateway.SRC_RADIO); } catch (Exception e) { Log.w(TAG, "open radio", e); }
                final boolean tried = hidden;
                worker.postDelayed(new Runnable() { @Override public void run() {
                    if (tried && listener != null) {
                        stock = "on";
                    } else {
                        if (gateway != null) StockRadio.disable(TunerService.this, gateway);
                        // Still ours means the undo failed: show it as on, so it can be switched off again.
                        stock = StockRadio.isOurs(TunerService.this) ? "on"
                                : "failed: " + (tried ? "the car didn't open GT6-EAU Radio" : "it couldn't be tested");
                        takeOver.run();
                    }
                    publish();
                } }, 6000);
            } }, 2000);
        } });
    }

    void setStreams(final boolean on) {
        post(new Runnable() { @Override public void run() {
            streams = on;
            prefs.edit().putBoolean("streams", on).apply();
            publish();
        } });
    }

    /** AF and TA are switched by the tuner itself; the key only toggles, so re-read afterwards. */
    void rdsKey(final boolean trafficKey) {
        post(new Runnable() { @Override public void run() {
            if (!ready()) return;
            try {
                gateway.key(trafficKey ? Gateway.KEY_TA : Gateway.KEY_AF);
                worker.postDelayed(new Runnable() { @Override public void run() { refresh(); } }, 300);
            } catch (Exception e) { fail(e); }
        } });
    }

    void genreSeek(final int g) {
        post(new Runnable() { @Override public void run() {
            if (!ready()) return;
            try {
                command();
                forgetName();
                genreSet = true;
                gateway.genreSeek(g);
            } catch (Exception e) { fail(e); }
        } });
    }

    void setFollow(final boolean on) {
        post(new Runnable() { @Override public void run() {
            follow = on;
            prefs.edit().putBoolean("follow", on).apply();
            publish();
        } });
    }

    void seek(final boolean up) {
        post(new Runnable() { @Override public void run() {
            if (!ready()) return;
            try {
                command();
                forgetName();
                if (genreSet) { gateway.clearGenre(); genreSet = false; }
                gateway.key(up ? Gateway.KEY_SEEK_UP : Gateway.KEY_SEEK_DOWN);
            } catch (Exception e) { fail(e); }
        } });
    }

    void band(final boolean fm) {
        post(new Runnable() { @Override public void run() {
            if (!ready()) return;
            try {
                command();
                forgetName();
                gateway.key(fm ? Gateway.KEY_FM : Gateway.KEY_AM);
                worker.postDelayed(new Runnable() { @Override public void run() { refresh(); } }, 300);
            } catch (Exception e) { fail(e); }
        } });
    }

    void setZone(final int z) {
        post(new Runnable() { @Override public void run() {
            if (gateway == null || z < 0 || z > 4) return;
            try {
                gateway.changeSetup(ZONE_KEY, String.valueOf(z));
                zone = z;
                publish();
            } catch (Exception e) { fail(e); }
        } });
    }

    /** FM slots 0..17 and AM slots 18..29 of the tuner's own memory, without repeats. */
    String stockPresets() {
        Gateway g = gateway;
        JSONArray out = new JSONArray();
        if (g == null) return "[]";
        try {
            int[] list = g.stockPresets();
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            for (int i = 0; list != null && i < Math.min(30, list.length); i++) {
                String b = i < 18 ? "FM" : "AM";
                if (list[i] <= 0 || !seen.add(b + list[i])) continue;
                out.put(new JSONObject().put("freq", list[i]).put("band", b));
            }
        } catch (Exception e) { Log.w(TAG, "stock presets", e); }
        return out.toString();
    }

    /** Next or previous preset; with none saved, seek. One press can arrive by two routes. */
    void skip(final int dir) {
        post(new Runnable() { @Override public void run() {
            long now = SystemClock.elapsedRealtime();
            if (now - lastSkip < 250) return;
            lastSkip = now;
            JSONArray list = store.presets();
            if (list.length() == 0) {
                seek(dir > 0);
                worker.postDelayed(new Runnable() { @Override public void run() { announce(null); } }, 1500);
                return;
            }
            int at = onAir(list);
            int next = at < 0 ? (dir > 0 ? 0 : list.length() - 1)
                    : (at + dir + list.length()) % list.length();
            tunePreset(list.optJSONObject(next));
            announce(list.optJSONObject(next));
        } });
    }

    // ---- worker thread ------------------------------------------------------------------------

    private void post(Runnable r) { worker.post(r); }

    private void publishLater() {
        post(new Runnable() { @Override public void run() { publish(); } });
    }

    private boolean fm() { return band <= 2; }

    private boolean ready() {
        if (gateway == null) return false;
        if (!playing || online) { wantPlay = true; claim(); }
        return playing && !online;
    }

    private void claim() {
        if (gateway == null) return;
        boolean fresh = !playing || online;
        try {
            if (audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                    != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                error = "focus";
                publish();
                return;
            }
            offline();
            gateway.claim(callback);
            started = true;
            reversing = false; // the end of it may have been missed while we weren't listening
            duck(false);
            playing = true;
            error = "";
            if (fresh) {
                claimedAt = SystemClock.elapsedRealtime();
                retakes = 0;
                worker.removeCallbacks(settle);
                worker.postDelayed(settle, 1500);
                worker.postDelayed(settle, 4000);
            }
            refresh();
        } catch (Exception e) { fail(e); }
    }

    /**
     * A stock radio that was playing gives the mode up when it loses the sound to us, and by then the
     * mode is ours. So shortly after taking over, "no source" means: claim it again.
     */
    private final Runnable settle = new Runnable() {
        @Override public void run() {
            if (dead || !wantPlay || !playing || online || gateway == null || retakes >= 3) return;
            try {
                if (gateway.mode() != MODE_NONE) return;
                retakes++;
                claim();
            } catch (Exception e) { Log.w(TAG, "settle", e); }
        }
    };

    /** Another source has the sound. */
    private void lost() {
        wantPlay = false;
        log("sound lost, car off: " + power.isOff());
        letGo(power.isOff());
        worker.removeCallbacks(forget);
        if (!power.isOff()) worker.postDelayed(forget, 15000);
    }

    /** Whether to carry on after the car was off. */
    private void note(boolean on) {
        worker.removeCallbacks(forget);
        if (on) {
            worker.removeCallbacks(close);
            power.settled();
        } else {
            power.stopped();
        }
        if (on == wasPlaying) return;
        wasPlaying = on;
        prefs.edit().putBoolean("wasPlaying", on).commit(); // the power may go at any moment
    }

    /**
     * The gateway reopens the last source by itself. If that is the stock radio, wait for it: taking
     * over before it has started would only have it take over from us.
     */
    private void afterBoot(final int second) {
        if (dead || listener != null || wantPlay || power.isOff()) return; // the car opened us itself, or the listener did
        int mode = MODE_NONE;
        try { if (gateway != null) mode = gateway.mode(); } catch (Exception e) { Log.w(TAG, "mode", e); }
        if (gateway != null && mode == Gateway.SRC_RADIO) {
            wokeAt = SystemClock.elapsedRealtime();
            log("the stock radio started, taking over");
            worker.postDelayed(takeOver, 1500);
        } else if (mode > 0 && mode <= LAST_SOURCE) {
            log("something else plays, source " + mode);
            note(false); // Bluetooth, CarPlay or the like: that is what the listener hears now
            stopSelf();
        } else if (second >= 12 && gateway != null) {
            wokeAt = SystemClock.elapsedRealtime();
            log("nothing plays, starting the radio, source " + mode);
            takeOver.run();
        } else if (second < 60) {
            worker.postDelayed(new Runnable() { @Override public void run() { afterBoot(second + 1); } }, 1000);
        } else {
            log("the tuner service didn't answer");
            stopSelf();
        }
    }

    /** Android lets an app come forward by itself only with the "over other apps" permission. */
    private void showApp() {
        if (listener != null || !android.provider.Settings.canDrawOverlays(this)) return;
        try { startActivity(MainActivity.own(this)); } catch (Exception e) { Log.w(TAG, "show", e); }
    }

    private void release() { letGo(false); }

    /**
     * Leaving the mode also makes the gateway note "no source" as the last one, so with the car going
     * off the mode is kept: that note is what it may start from.
     */
    private void letGo(boolean keepSource) {
        audio.abandonAudioFocus(focus);
        if (online) {
            player.stop(); // onlineId stays, so Play picks the stream up again
            online = false;
            streamState = "";
        } else if (playing && gateway != null) {
            try {
                duck(false);
                if (!keepSource) gateway.release();
            } catch (Exception e) { Log.w(TAG, "release", e); }
        }
        playing = false;
        publish();
    }

    /** The vendor radio's own dip under a voice prompt: raw frame {0x42, on}. */
    private void duck(boolean on) {
        try {
            sendBroadcast(new Intent(MCU_CMD).putExtra(MCU_DATA, new byte[]{66, (byte) (on ? 1 : 0)}));
        } catch (RuntimeException e) { Log.w(TAG, "duck", e); }
    }

    private void doTune(int f, boolean toFm) {
        if (!ready()) return;
        try {
            forgetName();
            if (toFm != fm()) {
                gateway.key(toFm ? Gateway.KEY_FM : Gateway.KEY_AM);
                SystemClock.sleep(150);
                band = toFm ? 0 : 3;
            }
            gateway.tune(f, toFm);
            freq = f;
            publish();
        } catch (Exception e) { fail(e); }
    }

    /** The listener asked for something: drop any hunt, and expect the frequency to move. */
    private void command() {
        huntToken++;
        hunting = false;
        commandAt = SystemClock.elapsedRealtime();
    }

    private JSONObject preset(String id) {
        JSONArray list = store.presets();
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p != null && id.length() > 0 && id.equals(p.optString("id"))) return p;
        }
        return null;
    }

    private int onAir(JSONArray list) {
        if (onlineId.length() == 0 && !online) return Stations.current(list, freq, fm(), name);
        for (int i = 0; i < list.length(); i++) {
            JSONObject p = list.optJSONObject(i);
            if (p != null && onlineId.length() > 0 && onlineId.equals(p.optString("id"))) return i;
        }
        return -1;
    }

    /** First play since the app started: the last station may be out of reach by now. */
    private void begin() {
        claim();
        if (!playing) return;
        JSONArray list = store.presets();
        int at = Stations.current(list, freq, fm(), "");
        if (at >= 0 && canStream(list.optJSONObject(at))) tunePreset(list.optJSONObject(at));
    }

    private void resume() {
        if (online) return;
        if (onlineUrl.length() > 0) goOnline(onlineId, onlineUrl); else claim();
    }

    private boolean canStream(JSONObject p) {
        if (!streams || p.optString("stream").length() == 0 || keepFm.contains(p.optString("id"))) return false;
        android.net.NetworkInfo n = ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                .getActiveNetworkInfo();
        return n != null && n.isConnected();
    }

    private void goOnline(String id, String url) {
        if (audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            error = "focus";
            publish();
            return;
        }
        if (playing && !online && gateway != null) {
            // Leaving radio mode hands the amplifier back to Android's own sound.
            try { gateway.release(); } catch (Exception e) { Log.w(TAG, "release", e); }
        }
        online = true;
        started = true;
        reversing = false;
        playing = true;
        wantPlay = true;
        hunting = false;
        error = "";
        onlineId = id;
        onlineUrl = url;
        player.start(url);
        publish();
    }

    /** The tuner takes over again. */
    private void offline() {
        if (online) player.stop();
        online = false;
        onlineId = "";
        onlineUrl = "";
        streamState = "";
    }

    /** Start where this station was last heard. If it isn't there, try its other frequencies once. */
    private void tunePreset(JSONObject p) {
        if (p == null) return;
        command();
        boolean toFm = "FM".equals(p.optString("band"));
        int[] all = Stations.frequencies(p, prefs.getInt("good-" + p.optString("id"), 0));
        String rdsName = p.optString("rds");
        String id = p.optString("id");
        if (!follow || rdsName.length() == 0) all = new int[]{all[0]};
        Long gone = fmMissing.get(id);
        if (toFm && canStream(p) && gone != null && SystemClock.elapsedRealtime() - gone < FM_MISSING_MS) {
            goOnline(id, p.optString("stream")); // looked a moment ago; spare the listener the noise
            return;
        }
        hunting = toFm && (all.length > 1 || canStream(p));
        doTune(all[0], toFm);
        if (hunting) hunt(p, all, 0, huntToken);
    }

    private void hunt(final JSONObject p, final int[] all, final int at, final int token) {
        worker.postDelayed(new Runnable() { @Override public void run() {
            if (token != huntToken || !playing || online || dead) return;
            String rdsName = p.optString("rds");
            refresh();
            // Stereo without a name yet means a usable signal: better kept than skipped.
            boolean here = name.length() == 0 ? stereo : rdsName.length() == 0 || Stations.same(name, rdsName);
            boolean last = at + 1 >= all.length;
            commandAt = SystemClock.elapsedRealtime();
            if (here || last) {
                hunting = false;
                if (!here && canStream(p)) {
                    fmMissing.put(p.optString("id"), SystemClock.elapsedRealtime());
                    goOnline(p.optString("id"), p.optString("stream"));
                    announce(p);
                } else if (!here && all.length > 1) {
                    doTune(all[0], true);
                } else {
                    if (here) fmMissing.remove(p.optString("id"));
                    publish();
                }
                return;
            }
            doTune(all[at + 1], true);
            hunt(p, all, at + 1, token);
        } }, HUNT_MS);
    }

    /**
     * A name that stays put for a while is the station's own (some stations scroll adverts through
     * it). Remember it with the preset, and add this frequency if the preset lacks it.
     */
    private void learn() {
        long now = SystemClock.elapsedRealtime();
        if (!name.equals(steadyName) || freq != steadyFreq) {
            steadyName = name;
            steadyFreq = freq;
            steadySince = now;
            return;
        }
        if (!follow || !playing || !fm() || name.length() == 0 || now - steadySince < NAME_STEADY_MS) return;
        steadySince = now + 60000; // once a minute is plenty for the same station
        try {
            JSONArray list = store.presets();
            int changed = Stations.learn(list, freq, name);
            int at = Stations.current(list, freq, true, name);
            JSONObject p = at < 0 ? null : list.optJSONObject(at);
            if (p != null && Stations.same(p.optString("rds"), name)) {
                prefs.edit().putInt("good-" + p.optString("id"), freq).apply();
            }
            if (changed >= 0 && store.save(list.toString())) {
                Listener l = listener;
                if (l != null) l.onPresets(list.toString());
            }
        } catch (Exception e) { Log.w(TAG, "learn", e); }
    }

    /** The gateway keeps the old station's name until the next one arrives; don't show it. */
    private void forgetName() {
        try { staleName = clean(gateway.stationName()); } catch (Exception e) { staleName = name; }
        name = "";
    }

    /** The frequency changed. With AF on and nobody asking, that is the same station elsewhere. */
    private void moved() {
        boolean asked = SystemClock.elapsedRealtime() - commandAt < COMMAND_MS;
        if (af && !asked) return;
        if (gateway != null) forgetName();
    }

    private void handleEvent(int what, int arg2, String text) {
        if (online && what < EVT_KEY) return; // the tuner is not what's playing
        switch (what) {
            case EVT_BAND:
                refresh();
                break;
            case EVT_FREQ:
                if (arg2 > 0 && arg2 != freq) {
                    moved();
                    freq = arg2;
                    publish();
                }
                break;
            case EVT_NAME:
                staleName = "";
                name = clean(text);
                publish();
                break;
            case EVT_MODE_CHANGE:
                // Another source took the amplifier. CarPlay is the one the vendor radio tolerates.
                if (playing && arg2 == MODE_NONE && SystemClock.elapsedRealtime() - claimedAt < SETTLE_MS) {
                    worker.postDelayed(settle, 400);
                } else if (playing && arg2 != Gateway.SRC_RADIO && arg2 != Gateway.SRC_CARPLAY) {
                    lost();
                }
                break;
            case EVT_KEY:
                if (arg2 == KEY_NEXT) skip(1);
                else if (arg2 == KEY_PREV) skip(-1);
                else if (arg2 >= KEY_NUM1 && arg2 <= KEY_NUM6) {
                    JSONObject p = store.presets().optJSONObject(arg2 - KEY_NUM1);
                    tunePreset(p);
                    if (p != null) announce(p);
                }
                break;
            case EVT_REVERSE_ON:
                reversing = true;
                card.hide(); // nothing over the camera picture
                break;
            case EVT_REVERSE_OFF:
                reversing = false;
                break;
            default:
                refresh();
        }
    }

    private void refresh() {
        if (gateway == null || online) { publish(); return; }
        try {
            band = gateway.band();
            int f = gateway.freq();
            if (f != freq) {
                if (freq != 0) moved();
                freq = f;
            }
            stereo = gateway.stereo();
            rds = gateway.rds();
            af = gateway.af();
            ta = gateway.ta();
            tp = gateway.tp();
            traffic = gateway.traffic();
            genre = gateway.genre();
            String n = clean(gateway.stationName());
            if (!n.equals(staleName)) { name = n; staleName = ""; }
        } catch (Exception e) { fail(e); return; }
        learn();
        publish();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\p{Cntrl}\\uFFFD]", "").replaceAll("\\s+", " ").trim();
    }

    private void fail(Exception e) {
        Log.e(TAG, "gateway", e);
        error = "call: " + e.getClass().getSimpleName() + " " + e.getMessage();
        publish();
    }

    /** Name the new station, unless the app is on screen and shows it anyway. */
    private void announce(JSONObject p) {
        if (cards && listener == null && playing && !reversing && !dead) draw(p);
    }

    private void draw(JSONObject p) {
        String own = p == null ? "" : p.optString("name");
        if (own.length() == 0 && p != null) own = p.optString("rds");
        if (own.length() == 0) own = name;
        String where = online ? "Online" : frequencyText();
        File f = p == null ? null : store.logo(p.optString("logo"));
        card.show(own.length() > 0 ? own : where, own.length() > 0 ? where : "",
                f == null ? null : BitmapFactory.decodeFile(f.getPath()));
    }

    private String frequencyText() {
        if (!fm()) return freq + " kHz";
        return String.format(java.util.Locale.US, freq % 10 == 0 ? "%.1f MHz" : "%.2f MHz", freq / 100.0);
    }

    /**
     * The stock CAN app sends the frequency whenever the station changes, so ours has to come after
     * it. Twice, in case it was slow; then nothing until something changes.
     */
    private void tellToyota(String title) {
        String key = title.length() == 0 ? "" : carText + title + freq + band + online;
        if (key.equals(carTitle)) return;
        carTitle = key;
        worker.removeCallbacks(toCar);
        if (title.length() == 0) {
            if (carText == CarText.FREQUENCY && !online && playing) toToyota(CarText.frequency(freq, fm()));
            return;
        }
        carName = title;
        worker.postDelayed(toCar, 700);
        worker.postDelayed(toCar, 2500);
    }

    private final Runnable toCar = new Runnable() {
        @Override public void run() {
            if (!dead && playing && gateway != null) toToyota(carName);
        }
    };

    private void toToyota(String text) {
        try {
            byte[] frame;
            if (carText == CarText.LINE) frame = CarText.title(text);
            else if (carText == CarText.FREQUENCY && !online) frame = CarText.station(band, gateway.presetNumber(), text);
            else return;
            sendBroadcast(new Intent(MCU_CMD).putExtra(MCU_DATA, frame));
            sentToCar = text + "\n" + CarText.hex(frame);
        } catch (Exception e) { Log.w(TAG, "car text", e); }
    }

    /** Car displays rarely have accented letters, so "Petőfi" goes out as "Petofi". */
    private void tellCar(String title, String detail) {
        String t = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD).replaceAll("[^ -~]", "");
        String all = t.length() == 0 ? "" : t + " / " + detail;
        if (gateway == null) return;
        if (toyota) {
            tellToyota(t);
            return;
        }
        if (all.equals(sentToCar)) return;
        try {
            gateway.nowPlaying(t, detail, t.length() > 0);
            sentToCar = all;
        } catch (Exception e) { Log.w(TAG, "car text", e); }
    }

    /**
     * Early builds of this app also adjusted the volume; Volume Doctor does that now. Put back, once,
     * whatever the old part had left turned down.
     */
    private void handOver() {
        SharedPreferences volume = getSharedPreferences("volume", MODE_PRIVATE);
        SharedPreferences lab = getSharedPreferences("lab", MODE_PRIVATE);
        try {
            for (java.util.Map.Entry<String, ?> e : lab.getAll().entrySet()) {
                if (!e.getKey().equals("dsp")) gateway.changeSetup(e.getKey(), String.valueOf(e.getValue()));
            }
            if (!volume.getAll().isEmpty() || !lab.getAll().isEmpty()) {
                sendBroadcast(new Intent(MCU_CMD).putExtra(MCU_DATA, new byte[]{0x4F, 0x13, 0, 0, 0, 0, 0, 0}));
            }
            volume.edit().clear().apply();
            lab.edit().clear().apply();
        } catch (Exception e) { Log.w(TAG, "hand over", e); }
    }

    private int readZone() {
        try { return Integer.parseInt(sysVar(ZONE_KEY)); } catch (NumberFormatException e) { return -1; }
    }

    /** One of the unit's own settings; "?" if it isn't there or can't be read. */
    private String sysVar(String key) {
        Cursor c = null;
        try {
            c = getContentResolver().query(
                    Uri.parse("content://com.szchoiceway.eventcenter.SysVarProvider/SysVar"),
                    null, "keyname=?", new String[]{key}, null);
            if (c != null && c.moveToFirst()) {
                String v = c.getString(c.getColumnIndex("keyvalue"));
                if (v != null) return v.trim();
            }
        } catch (Exception e) {
            Log.w(TAG, key, e);
        } finally {
            if (c != null) c.close();
        }
        return "?";
    }

    private void publish() {
        if (playing) note(true);
        try {
            String j = new JSONObject().put("ready", gateway != null).put("playing", playing)
                    .put("freq", freq).put("band", fm() ? "FM" : "AM").put("name", online ? "" : name)
                    .put("online", online).put("onId", onlineId).put("stream", streamState).put("streams", streams).put("carText", carText).put("toyota", toyota)
                    .put("autoResume", autoResume).put("stock", stock)
                    .put("cards", cards).put("overlay", android.provider.Settings.canDrawOverlays(this))
                    .put("stereo", stereo).put("rds", rds).put("af", af).put("ta", ta).put("tp", tp).put("traffic", traffic)
                    .put("genre", genre).put("follow", follow).put("hunting", hunting).put("zone", zone).put("error", error)
                    .toString();
            boolean changed = !j.equals(lastJson);
            lastJson = j;
            Listener l = listener;
            if (l != null && changed) l.onState(j);
        } catch (Exception e) { Log.w(TAG, "publish", e); }
        updateMedia();
    }

    private void updateMedia() {
        if (dead) return;
        JSONArray list = store.presets();
        int at = onAir(list);
        JSONObject p = at < 0 ? null : list.optJSONObject(at);
        String fq = frequencyText();
        if (online) fq = "Online";
        String own = p == null ? "" : p.optString("name");
        String title = own.length() > 0 ? own : name.length() > 0 ? name : fq;
        String logo = p == null ? "" : p.optString("logo");
        if (carText != CarText.OFF) tellCar(playing ? title : "", playing ? fq : "");
        String key = title + "|" + fq + "|" + logo + "|" + playing;
        if (key.equals(shownMeta)) return;
        shownMeta = key;

        File f = store.logo(logo);
        Bitmap art = f == null ? null : BitmapFactory.decodeFile(f.getPath());
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, title.equals(fq) ? "Radio" : fq)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, fq);
        if (art != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(m.build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                .build());
        session.setActive(true);
        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                .notify(1, notification(title, fq, art, playing));
    }

    // ---- notification -----------------------------------------------------------------------

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, MainActivity.own(this),
                PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action action(int icon, String label, String act) {
        PendingIntent pi = PendingIntent.getService(this, 0,
                new Intent(this, TunerService.class).setAction(act), PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Action.Builder(icon, label, pi).build();
    }

    private Notification notification(String title, String text, Bitmap art, boolean on) {
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
                .setContentIntent(openApp()).setOngoing(on).setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(android.R.drawable.ic_media_previous, "Previous", ACTION_PREV))
                .addAction(action(on ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        on ? "Stop" : "Play", ACTION_TOGGLE))
                .addAction(action(android.R.drawable.ic_media_next, "Next", ACTION_NEXT))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (art != null) b.setLargeIcon(art);
        try { // API 26, newer than the platform jar this is compiled against
            Notification.Builder.class.getMethod("setChannelId", String.class).invoke(b, CHANNEL);
        } catch (Exception e) { Log.w(TAG, "channel id", e); }
        return b.build();
    }

    private void makeChannel() {
        try {
            Class<?> c = Class.forName("android.app.NotificationChannel");
            Object ch = c.getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "Radio playing", 2 /* IMPORTANCE_LOW: silent */);
            NotificationManager.class.getMethod("createNotificationChannel", c)
                    .invoke(getSystemService(NOTIFICATION_SERVICE), ch);
        } catch (Exception e) { Log.w(TAG, "channel", e); }
    }
}
