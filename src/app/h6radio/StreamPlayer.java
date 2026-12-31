package app.h6radio;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.PowerManager;
import android.util.Log;

/**
 * Plays one internet stream and keeps at it: a car drops out of coverage all the time. Lives
 * on TunerService's worker thread, whose looper also delivers MediaPlayer's callbacks.
 */
final class StreamPlayer {
    private static final long PREPARE_MS = 20000, GIVE_UP_MS = 300000;

    interface Listener {
        /** connecting, playing, or failed (given up). */
        void onStream(String state);
    }

    private final Context context;
    private final Handler worker;
    private final Listener listener;
    private MediaPlayer player;
    private String url;
    private int run;           // changes with every start and stop, so late callbacks are ignored
    private int tries;
    private long downSince;
    private float volume = 1f;

    StreamPlayer(Context context, Handler worker, Listener listener) {
        this.context = context;
        this.worker = worker;
        this.listener = listener;
    }

    void start(String address) {
        stop();
        url = address;
        tries = 0;
        volume = 1f;
        downSince = android.os.SystemClock.elapsedRealtime();
        listener.onStream("connecting");
        connect();
    }

    void stop() {
        run++;
        url = null;
        drop();
    }

    /** 1 is normal, 0 silent. A live stream can't be paused, so interruptions just mute it. */
    void volume(float v) {
        volume = v;
        if (player != null) player.setVolume(v, v);
    }

    private void drop() {
        MediaPlayer p = player;
        player = null;
        if (p == null) return;
        p.setOnPreparedListener(null);
        p.setOnErrorListener(null);
        p.setOnCompletionListener(null);
        p.setOnInfoListener(null);
        p.release();
    }

    private void connect() {
        final int me = ++run;
        final String address = url;
        drop();
        new Thread() { @Override public void run() { // a playlist address has to be read first
            String real;
            try { real = Store.resolveStream(address); } catch (Exception e) {
                Log.w(TunerService.TAG, "stream address", e);
                real = null;
            }
            final String at = real;
            worker.post(new Runnable() { @Override public void run() {
                if (me != run) return;
                if (at == null) retry(me); else open(me, at);
            } });
        } }.start();
    }

    private void open(final int me, String address) {
        try {
            MediaPlayer p = new MediaPlayer();
            player = p;
            p.setAudioStreamType(AudioManager.STREAM_MUSIC);
            p.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer m) {
                    if (me != run) return;
                    m.setVolume(volume, volume);
                    m.start();
                    tries = 0;
                    downSince = 0;
                    listener.onStream("playing");
                }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer m, int what, int extra) {
                    Log.w(TunerService.TAG, "stream error " + what + "/" + extra);
                    retry(me);
                    return true;
                }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) { retry(me); } // live streams don't end
            });
            p.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override public boolean onInfo(MediaPlayer m, int what, int extra) {
                    if (me != run) return true;
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) listener.onStream("connecting");
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) listener.onStream("playing");
                    return true;
                }
            });
            p.setDataSource(address);
            p.prepareAsync();
            worker.postDelayed(new Runnable() { @Override public void run() {
                if (me == run && downSince > 0) retry(me);
            } }, PREPARE_MS);
        } catch (Exception e) {
            Log.w(TunerService.TAG, "stream", e);
            retry(me);
        }
    }

    private void retry(int me) {
        if (me != run || url == null) return;
        final int next = ++run;
        drop();
        long now = android.os.SystemClock.elapsedRealtime();
        if (downSince == 0) downSince = now;
        if (now - downSince > GIVE_UP_MS) {
            stop();
            listener.onStream("failed");
            return;
        }
        listener.onStream("connecting");
        worker.postDelayed(new Runnable() { @Override public void run() {
            if (next == run && url != null) connect();
        } }, Math.min(15000, 1000L << Math.min(4, tries++)));
    }
}
