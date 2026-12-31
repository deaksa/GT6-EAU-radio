package app.h6radio;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * A few seconds of "this is what you just switched to", over whatever app is on screen. With the
 * "display over other apps" permission it is a window of our own; without it, a system toast,
 * which Android may drop when they come quickly or when the app's notifications are off.
 */
final class StationCard {
    private static final long SHOW_MS = 3000;
    private static final int TYPE_APPLICATION_OVERLAY = 2038; // API 26
    private static final int[] HUES = { // as in assets/app.js, so the initials keep their colour
            0xFFA8482F, 0xFF2F7A68, 0xFF8A5A1E, 0xFF3C669C, 0xFF8B3F63, 0xFF5C7030, 0xFF6A549B, 0xFF2D7486};

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager windows;
    private View shown;
    private Toast toast;

    StationCard(Context context) {
        this.context = context;
        windows = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
    }

    private final Runnable hide = new Runnable() {
        @Override public void run() { remove(); }
    };

    /** Any thread. A new card replaces the one on screen. */
    void show(final String name, final String detail, final Bitmap logo) {
        main.post(new Runnable() { @Override public void run() {
            remove();
            try {
                View card = build(name, detail, logo);
                if (Settings.canDrawOverlays(context)) overlay(card); else toast(card);
            } catch (RuntimeException e) { Log.w(TunerService.TAG, "card", e); }
        } });
    }

    void hide() { main.post(hide); }

    private void overlay(View card) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = dp(20);
        p.windowAnimations = android.R.style.Animation_Toast;
        p.setTitle("GT6 EAU Radio station");
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                remove();
                context.startActivity(MainActivity.own(context));
            }
        });
        windows.addView(card, p);
        shown = card;
        main.postDelayed(hide, SHOW_MS);
    }

    private void toast(View card) {
        toast = new Toast(context);
        toast.setView(card);
        toast.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(20));
        toast.setDuration(Toast.LENGTH_LONG);
        toast.show();
    }

    private void remove() {
        main.removeCallbacks(hide);
        if (shown != null) {
            try { windows.removeView(shown); } catch (RuntimeException e) { Log.w(TunerService.TAG, "card", e); }
            shown = null;
        }
        if (toast != null) {
            toast.cancel();
            toast = null;
        }
    }

    private int dp(float v) { return Math.round(v * context.getResources().getDisplayMetrics().density); }

    private static GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private View build(String name, String detail, Bitmap logo) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(14), dp(28), dp(14));
        GradientDrawable ground = rounded(0xFF10262E, dp(20));
        ground.setStroke(dp(2), 0xFF28505C);
        row.setBackground(ground);

        FrameLayout tile = new FrameLayout(context);
        if (logo != null) {
            tile.setBackground(rounded(Color.WHITE, dp(12)));
            ImageView pic = new ImageView(context);
            pic.setImageBitmap(logo);
            pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
            pic.setPadding(dp(6), dp(6), dp(6), dp(6));
            tile.addView(pic);
        } else {
            String two = initials(name);
            long hash = 7;
            for (int i = 0; i < two.length(); i++) hash = (hash * 31 + two.charAt(i)) & 0xFFFFFFFFL;
            tile.setBackground(rounded(HUES[(int) (hash % HUES.length)], dp(12)));
            TextView t = text(two, 30, 0xFFF5ECD9, true);
            t.setGravity(Gravity.CENTER);
            tile.addView(t, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }
        row.addView(tile, new LinearLayout.LayoutParams(dp(80), dp(80)));

        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(name, 28, 0xFFF5ECD9, true);
        title.setMaxWidth(dp(420));
        words.addView(title);
        if (detail.length() > 0) words.addView(text(detail, 19, 0xFFA5BCBF, false));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wp.setMarginStart(dp(18));
        row.addView(words, wp);
        return row;
    }

    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static String initials(String name) {
        String[] w = name.replaceAll("[^\\p{L}\\p{N} ]", " ").trim().split("\\s+");
        if (w[0].length() == 0) return "";
        String s = w.length == 1 ? w[0].substring(0, Math.min(2, w[0].length())) : w[0].substring(0, 1) + w[1].substring(0, 1);
        return s.toUpperCase(Locale.ROOT);
    }
}
