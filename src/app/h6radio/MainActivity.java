package app.h6radio;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/** The screen: a local page in a WebView, talking to TunerService through the "Native" bridge. */
public final class MainActivity extends Activity {
    private static final String ORIGIN = "https://radio.local/";
    private static final int PICK = 7;

    /** An intent of our own. One without the mark is the car's or the home screen's "open the radio". */
    static Intent own(Context c) {
        return new Intent(c, MainActivity.class).putExtra("own", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private WebView web;
    private volatile TunerService service;
    private boolean started;
    private boolean pageReady;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            service = ((TunerService.Local) b).service();
            attach();
        }
        @Override public void onServiceDisconnected(ComponentName n) { service = null; }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        web = new WebView(this);
        web.setBackgroundColor(0xFF10262E);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setTextZoom(100);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        // Logo search results may be plain-http pictures; they are only ever drawn as images.
        web.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        web.setHapticFeedbackEnabled(false);
        web.setWebViewClient(new Pages());
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl(ORIGIN + "index.html");

        Intent i = new Intent(this, TunerService.class);
        try { // API 26
            Context.class.getMethod("startForegroundService", Intent.class).invoke(this, i);
        } catch (Exception e) {
            startService(i);
        }
        bindService(new Intent(this, TunerService.class), connection, BIND_AUTO_CREATE);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        TunerService s = service;
        // The Mode button brought us up: play, as the stock radio would.
        if (s != null && !i.getBooleanExtra("own", false)) s.play();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        attach();
    }

    @Override protected void onStop() {
        started = false;
        if (service != null) service.setListener(null);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (service != null) service.setListener(null);
        unbindService(connection);
        web.destroy();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("window.goBack?goBack():false", new android.webkit.ValueCallback<String>() {
            @Override public void onReceiveValue(String handled) {
                if (!"true".equals(handled)) moveTaskToBack(true);
            }
        });
    }

    private boolean opened;

    private void attach() {
        final TunerService s = service;
        if (s == null || !pageReady || !started) return;
        s.setListener(new TunerService.Listener() {
            @Override public void onState(String json) { js("onState", json); }
            @Override public void onPresets(String json) { js("onPresets", json); }
        });
        if (!opened) {
            opened = true;
            s.play(); // opening the radio plays it, as the stock app does
        } else {
            s.reclaimIfPlaying();
        }
    }

    /** Call a page function with one JSON value. */
    private void js(final String fn, final String json) {
        runOnUiThread(new Runnable() { @Override public void run() {
            if (isDestroyed()) return;
            String safe = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
            web.evaluateJavascript(fn + "(" + safe + ")", null);
        } });
    }

    private void logoResult(String file, String error) {
        try {
            js("onLogo", new JSONObject().put("file", file).put("error", error).toString());
        } catch (Exception e) { Log.w(TunerService.TAG, "logo", e); }
    }

    @Override protected void onActivityResult(int code, int result, final Intent data) {
        if (code != PICK || result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final TunerService s = service;
        if (s == null) return;
        new Thread() { @Override public void run() {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                try { logoResult(s.store().importLogo(in), null); } finally { in.close(); }
            } catch (Exception e) { logoResult(null, "That picture couldn't be opened. Try a PNG or JPG."); }
        } }.start();
    }

    /** Serves the bundled page and the saved logos from one private origin. */
    private final class Pages extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            String url = r.getUrl().toString();
            if (!url.startsWith(ORIGIN)) return null;
            String path = r.getUrl().getPath().substring(1);
            try {
                if (path.startsWith("logos/")) {
                    TunerService s = service;
                    File f = s == null ? null : s.store().logo(path.substring(6));
                    if (f != null) return new WebResourceResponse("image/png", null, new FileInputStream(f));
                } else {
                    String type = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript"
                            : path.endsWith(".css") ? "text/css" : path.endsWith(".woff2") ? "font/woff2"
                            : "application/octet-stream";
                    return new WebResourceResponse(type, "UTF-8", getAssets().open(path));
                }
            } catch (Exception e) { Log.w(TunerService.TAG, path, e); }
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not found", null,
                    new java.io.ByteArrayInputStream(new byte[0]));
        }

        @Override public boolean shouldOverrideUrlLoading(WebView v, String url) {
            return !url.startsWith(ORIGIN); // the bridge must never be exposed to another site
        }
    }

    /** Called by the page, on a WebView thread. */
    private final class Bridge {
        /** The page is loaded and its functions exist. */
        @JavascriptInterface public void pageReady() {
            runOnUiThread(new Runnable() { @Override public void run() { pageReady = true; attach(); } });
        }
        @JavascriptInterface public String loadPresets() { return new Store(MainActivity.this).load(); }
        @JavascriptInterface public boolean savePresets(String json) {
            TunerService s = service;
            if (s == null || !s.store().save(json)) return false;
            s.presetsChanged();
            return true;
        }
        @JavascriptInterface public String stockPresets() {
            TunerService s = service;
            return s == null ? "[]" : s.stockPresets();
        }
        @JavascriptInterface public void tune(int freq, boolean fm) { TunerService s = service; if (s != null) s.tune(freq, fm); }
        @JavascriptInterface public void tunePreset(String id) { TunerService s = service; if (s != null) s.tunePreset(id); }
        @JavascriptInterface public void listenOnline(String id) { TunerService s = service; if (s != null) s.listenOnline(id); }
        @JavascriptInterface public void backToFm() { TunerService s = service; if (s != null) s.backToFm(); }
        @JavascriptInterface public void testStream(String url) { TunerService s = service; if (s != null) s.testStream(url); }
        @JavascriptInterface public void setAutoResume(boolean on) { TunerService s = service; if (s != null) s.setAutoResume(on); }
        @JavascriptInterface public void replaceStock(boolean on) { TunerService s = service; if (s != null) s.replaceStock(on); }
        @JavascriptInterface public void setCards(boolean on) { TunerService s = service; if (s != null) s.setCards(on); }
        @JavascriptInterface public void showSampleCard() { TunerService s = service; if (s != null) s.showSampleCard(); }
        @JavascriptInterface public void askOverlay() {
            runOnUiThread(new Runnable() { @Override public void run() {
                String a = android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION;
                try {
                    startActivity(new Intent(a, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    try { startActivity(new Intent(a)); } catch (Exception e2) {
                        Log.w(TunerService.TAG, "overlay settings", e2);
                        js("toast", JSONObject.quote("This unit has no settings page for it. Toasts will be used."));
                    }
                }
            } });
        }
        @JavascriptInterface public void setCarText(int way) { TunerService s = service; if (s != null) s.setCarText(way); }
        @JavascriptInterface public String carReport() { TunerService s = service; return s == null ? "Not connected" : s.carReport(); }
        @JavascriptInterface public String startReport() { TunerService s = service; return s == null ? "Not connected" : s.startReport(); }
        @JavascriptInterface public void setStreams(boolean on) { TunerService s = service; if (s != null) s.setStreams(on); }
        @JavascriptInterface public void rdsKey(boolean traffic) { TunerService s = service; if (s != null) s.rdsKey(traffic); }
        @JavascriptInterface public void genreSeek(int g) { TunerService s = service; if (s != null) s.genreSeek(g); }
        @JavascriptInterface public void setFollow(boolean on) { TunerService s = service; if (s != null) s.setFollow(on); }
        @JavascriptInterface public void seek(boolean up) { TunerService s = service; if (s != null) s.seek(up); }
        @JavascriptInterface public void band(boolean fm) { TunerService s = service; if (s != null) s.band(fm); }
        @JavascriptInterface public void toggle() { TunerService s = service; if (s != null) s.toggle(); }
        @JavascriptInterface public void askLocation() {
            runOnUiThread(new Runnable() { @Override public void run() {
                requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION}, 8);
            } });
        }
        @JavascriptInterface public boolean hasLocation() {
            return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        @JavascriptInterface public void share(final String text) {
            runOnUiThread(new Runnable() { @Override public void run() {
                try {
                    startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, text), "Send the report"));
                } catch (Exception e) { Log.w(TunerService.TAG, "share", e); }
            } });
        }
        @JavascriptInterface public void setZone(int z) { TunerService s = service; if (s != null) s.setZone(z); }

        @JavascriptInterface public void pickLogo() {
            runOnUiThread(new Runnable() { @Override public void run() {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                        .addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(i, PICK);
                } catch (Exception e) {
                    logoResult(null, "This unit has no file picker installed.");
                }
            } });
        }

        @JavascriptInterface public void searchStations(final String name, final String country, final boolean streams) {
            new Thread() { @Override public void run() {
                try {
                    js("onSearch", new Store(MainActivity.this).search(name,
                            country.length() == 2 ? country : Store.country(MainActivity.this), streams));
                } catch (Exception e) {
                    Log.w(TunerService.TAG, "search", e);
                    js("onSearch", "null");
                }
            } }.start();
        }

        /** The country picked for logo searches; empty means find it out. */
        @JavascriptInterface public String logoCountry() {
            return getSharedPreferences("radio", MODE_PRIVATE).getString("logoCountry", "");
        }
        @JavascriptInterface public void setLogoCountry(String code) {
            getSharedPreferences("radio", MODE_PRIVATE).edit().putString("logoCountry", code).apply();
        }

        @JavascriptInterface public boolean autoLogos() {
            return getSharedPreferences("radio", MODE_PRIVATE).getBoolean("autoLogos", true);
        }
        @JavascriptInterface public void setAutoLogos(boolean on) {
            getSharedPreferences("radio", MODE_PRIVATE).edit().putBoolean("autoLogos", on).apply();
        }
        /** Answers onAutoLogo({id, file, offline}); file is null when nothing fits. */
        @JavascriptInterface public void autoLogo(final String id, final String name, final String rds) {
            new Thread() { @Override public void run() {
                String file = null;
                boolean offline = false;
                try {
                    String c = logoCountry();
                    file = new Store(MainActivity.this).autoLogo(name, rds,
                            c.length() == 2 ? c : Store.country(MainActivity.this));
                } catch (Exception e) {
                    Log.w(TunerService.TAG, "auto logo", e);
                    offline = true;
                }
                try {
                    js("onAutoLogo", new JSONObject().put("id", id).put("file", file == null ? "" : file)
                            .put("offline", offline).toString());
                } catch (Exception e) { Log.w(TunerService.TAG, "auto logo", e); }
            } }.start();
        }

        @JavascriptInterface public void downloadLogo(final String url) {
            final TunerService s = service;
            if (s == null) return;
            new Thread() { @Override public void run() {
                try {
                    logoResult(s.store().downloadLogo(url), null);
                } catch (Exception e) {
                    logoResult(null, "That logo couldn't be downloaded. Try another one.");
                }
            } }.start();
        }
    }
}
