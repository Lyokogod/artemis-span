package com.limelight.span;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.OutcomeReceiver;
import android.view.Display;
import android.view.View;
import android.widget.Toast;

import com.limelight.Game;
import com.limelight.LimeLog;
import com.limelight.R;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Đi theo một Game đang chạy Span: kiểm đúng màn + toàn màn sau khi mở, dừng gọn khi rút màn. */
@TargetApi(Build.VERSION_CODES.R)
public final class SpanGuard implements DisplayManager.DisplayListener {
    private static final long CHECK_DELAY_MS = 1500;

    private final Activity activity;
    private final int displayId;
    private final DisplayManager displayManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean askedFullscreen = false;

    private SpanGuard(Activity activity) {
        this.activity = activity;
        this.displayId = activity.getIntent().getIntExtra(Game.EXTRA_DISPLAY_ID, Display.DEFAULT_DISPLAY);
        this.displayManager = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
    }

    public static SpanGuard attach(Activity activity) {
        SpanGuard guard = new SpanGuard(activity);
        guard.displayManager.registerDisplayListener(guard, guard.handler);
        guard.handler.postDelayed(guard::check, CHECK_DELAY_MS);
        return guard;
    }

    public void detach() {
        displayManager.unregisterDisplayListener(this);
        handler.removeCallbacksAndMessages(null);
        SpanSession.markExit();
    }

    private void check() {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        Display actual = activity.getDisplay();
        int actualId = actual != null ? actual.getDisplayId() : Display.INVALID_DISPLAY;
        View decor = activity.getWindow().getDecorView();
        String size = decor.getWidth() + "×" + decor.getHeight();

        if (actualId != displayId) {
            stop(activity.getString(R.string.span_wrong_display, displayId, actualId));
            return;
        }

        if (activity.isInMultiWindowMode()) {
            if (!askedFullscreen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                askedFullscreen = true;
                requestFullscreen();
                handler.postDelayed(this::check, CHECK_DELAY_MS);
            } else {
                stop(activity.getString(R.string.span_not_fullscreen, actualId, size));
            }
            return;
        }

        // Giữ chuột và bàn phím chỉ chạy khi cửa sổ này có focus
        boolean focused = activity.hasWindowFocus();
        if (!focused) {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            am.moveTaskToFront(activity.getTaskId(), 0);
        }
        report(activity, activity.getString(R.string.span_ok, actualId, size)
                + (askedFullscreen ? " [F2]" : "") + (focused ? "" : " [F0]"));
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private void requestFullscreen() {
        LimeLog.info("Span: window is freeform, requesting fullscreen");
        try {
            activity.requestFullscreenMode(Activity.FULLSCREEN_MODE_REQUEST_ENTER, new OutcomeReceiver<Void, Throwable>() {
                @Override
                public void onResult(Void result) {
                    LimeLog.info("Span: fullscreen request approved");
                }

                @Override
                public void onError(Throwable error) {
                    LimeLog.warning("Span: fullscreen request rejected: " + error);
                }
            });
        } catch (RuntimeException e) {
            LimeLog.warning("Span: fullscreen request failed: " + e);
        }
    }

    private void stop(String message) {
        report(activity, message);
        activity.finish();
    }

    /** Báo trên màn tablet và lưu lại để xem ở mục "Lần chạy gần nhất" trong cài đặt. */
    static void report(Context context, String message) {
        LimeLog.info("Span: " + message);
        Context app = context.getApplicationContext();
        String time = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(new Date());
        state(app).edit().putString("last_result", time + " — " + message).apply();
        Toast.makeText(app, message, Toast.LENGTH_LONG).show();
    }

    static SharedPreferences state(Context context) {
        return context.getSharedPreferences("span_state", Context.MODE_PRIVATE);
    }

    @Override
    public void onDisplayRemoved(int removedId) {
        if (removedId == displayId && !activity.isFinishing()) {
            stop(activity.getString(R.string.span_display_removed));
        }
    }

    @Override
    public void onDisplayAdded(int addedId) {}

    @Override
    public void onDisplayChanged(int changedId) {}
}
