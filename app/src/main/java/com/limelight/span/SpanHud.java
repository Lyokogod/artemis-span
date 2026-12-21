package com.limelight.span;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.limelight.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lớp chữ nổi trên mỗi màn ngoài: dòng nhắc khi chuột/bàn phím không ở Windows, và dòng số đo (chẩn đoán).
 * Mỗi màn một bản; trạng thái chung nên đổi một lần là cả hai màn cùng đổi.
 */
final class SpanHud {
    private static final List<SpanHud> all = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static String hintText;
    private static boolean diagEnabled;
    private static long lastTickIn, lastTickAt;
    private static final long[] lastTickSwaps = new long[2];
    private static final long[] lastTickNanos = new long[2];

    private final int slot;
    private final TextView hint;
    private final TextView diag;

    private SpanHud(Activity activity, int slot) {
        this.slot = slot;
        FrameLayout layer = new FrameLayout(activity);
        layer.setClickable(false);

        hint = makeLabel(activity, 16, 0xE6C0392B);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hp.topMargin = dp(activity, 16);
        layer.addView(hint, hp);

        diag = makeLabel(activity, 12, 0xB3000000);
        FrameLayout.LayoutParams dpm = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        dpm.bottomMargin = dp(activity, 8);
        dpm.rightMargin = dp(activity, 8);
        layer.addView(diag, dpm);

        activity.addContentView(layer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refresh();
    }

    static SpanHud attach(Activity activity, int slot) {
        SpanHud hud = new SpanHud(activity, slot);
        all.add(hud);
        return hud;
    }

    void detach() {
        all.remove(this);
    }

    /** null = ẩn dòng nhắc. */
    static void setHint(String text) {
        hintText = text;
        for (SpanHud h : all) {
            h.refresh();
        }
    }

    static void startDiagnostics(boolean enabled) {
        diagEnabled = enabled;
        main.removeCallbacks(TICK);
        lastTickAt = 0;
        if (enabled) {
            main.postDelayed(TICK, 1000);
        }
        for (SpanHud h : all) {
            h.refresh();
        }
    }

    static void stopDiagnostics() {
        main.removeCallbacks(TICK);
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            SpanRenderer r = SpanRenderer.current();
            long now = SystemClock.elapsedRealtime();
            if (r != null) {
                SpanRenderer.Stats s = r.stats();
                if (lastTickAt != 0) {
                    float sec = (now - lastTickAt) / 1000f;
                    float inFps = (s.framesIn - lastTickIn) / sec;
                    for (SpanHud h : all) {
                        int k = h.slot;
                        long swaps = s.swaps[k] - lastTickSwaps[k];
                        float ms = swaps > 0 ? (s.drawNanos[k] - lastTickNanos[k]) / 1e6f / swaps : 0;
                        h.diag.setText(String.format(Locale.US, "%s %.1f fps · vẽ %.1f ms (max %.1f) · vào %.1f fps · bỏ %.1f%%",
                                k == SpanRenderer.LEFT ? "Trái" : "Phải", swaps / sec, ms,
                                s.maxDrawNanos[k] / 1e6f, inFps, percentSkipped(s)));
                    }
                }
                lastTickAt = now;
                lastTickIn = s.framesIn;
                for (int k = 0; k < 2; k++) {
                    lastTickSwaps[k] = s.swaps[k];
                    lastTickNanos[k] = s.drawNanos[k];
                }
            }
            if (diagEnabled) {
                main.postDelayed(this, 1000);
            }
        }
    };

    static float percentSkipped(SpanRenderer.Stats s) {
        return s.framesIn > 0 ? 100f * s.framesSkipped / s.framesIn : 0f;
    }

    /** Tóm tắt cả phiên, để lưu vào "Lần chạy gần nhất" khi thoát. */
    static String summary(SpanRenderer r) {
        SpanRenderer.Stats s = r.stats();
        float sec = Math.max(1, SystemClock.elapsedRealtime() - s.startedAt) / 1000f;
        StringBuilder b = new StringBuilder(String.format(Locale.US, "%.0f phút, vào %d khung, bỏ %.2f%%",
                sec / 60f, s.framesIn, percentSkipped(s)));
        for (int k = 0; k < 2; k++) {
            if (s.swaps[k] > 0) {
                b.append(String.format(Locale.US, "; %s %.1f fps, vẽ TB %.2f ms, max %.1f ms",
                        k == SpanRenderer.LEFT ? "trái" : "phải", s.swaps[k] / sec,
                        s.drawNanos[k] / 1e6f / s.swaps[k], s.maxDrawNanos[k] / 1e6f));
            }
        }
        return b.toString();
    }

    private void refresh() {
        hint.setText(hintText);
        hint.setVisibility(hintText != null ? View.VISIBLE : View.GONE);
        diag.setVisibility(diagEnabled ? View.VISIBLE : View.GONE);
        if (diagEnabled && diag.getText().length() == 0) {
            diag.setText(diag.getContext().getString(R.string.span_diag_waiting));
        }
    }

    private static TextView makeLabel(Activity activity, int sp, int background) {
        TextView t = new TextView(activity);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        int pad = dp(activity, 8);
        t.setPadding(pad * 2, pad, pad * 2, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(background);
        bg.setCornerRadius(dp(activity, 8));
        t.setBackground(bg);
        t.setClickable(false);
        t.setFocusable(false);
        return t;
    }

    private static int dp(Activity activity, int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                activity.getResources().getDisplayMetrics()));
    }
}
