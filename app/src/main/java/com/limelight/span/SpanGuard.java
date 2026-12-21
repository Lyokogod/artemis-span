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
import com.limelight.ui.StreamContainer;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Đi theo một Game đang chạy Span: kiểm đúng màn + toàn màn sau khi mở, dừng gọn khi rút màn.
 * Ở preset 2 màn còn giữ bộ vẽ {@link SpanRenderer}, màn phụ, dòng nhắc giữ/nhả chuột và số đo.
 */
@TargetApi(Build.VERSION_CODES.R)
public final class SpanGuard implements DisplayManager.DisplayListener {
    private static final long CHECK_DELAY_MS = 1500;

    private static SpanGuard active;

    private final Activity activity;
    private final SpanSession session;
    private final int displayId;
    private final int rightDisplayId;
    private final DisplayManager displayManager;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean askedFullscreen = false;

    private SpanRenderer renderer;
    private SpanHud hud;
    private Runnable regrabAction;
    private boolean grabbed = true;
    private boolean focused = true;

    private SpanGuard(Activity activity, SpanSession session) {
        this.activity = activity;
        this.session = session;
        this.displayId = activity.getIntent().getIntExtra(Game.EXTRA_DISPLAY_ID, Display.DEFAULT_DISPLAY);
        this.rightDisplayId = activity.getIntent().getIntExtra(SpanSession.EXTRA_RIGHT_DISPLAY, Display.INVALID_DISPLAY);
        this.displayManager = (DisplayManager) activity.getSystemService(Context.DISPLAY_SERVICE);
    }

    /** Gọi trong Game.onCreate, sau khi đọc cài đặt. */
    public static SpanGuard attach(Activity activity, SpanSession session) {
        SpanGuard guard = new SpanGuard(activity, session);
        active = guard;
        if (session.isTwoScreens()) {
            guard.renderer = SpanRenderer.start(session.streamWidth(), SpanSession.HEIGHT);
            if (guard.renderer.inputSurface() == null) {
                // Không dựng được GL: báo rõ thay vì chạy ra màn đen
                guard.renderer.release();
                guard.renderer = null;
                guard.handler.post(() -> guard.stop(activity.getString(R.string.span_gl_failed)));
            }
        }
        guard.displayManager.registerDisplayListener(guard, guard.handler);
        guard.handler.postDelayed(guard::check, CHECK_DELAY_MS);
        return guard;
    }

    /** Gọi ngay sau StreamContainer.init. regrab: hàm giữ lại chuột + bàn phím của Game. */
    public void bindStream(StreamContainer container, Runnable regrab) {
        this.regrabAction = regrab;
        if (renderer != null) {
            container.setSpanRenderer(renderer, SpanRenderer.LEFT);
        }
        hud = SpanHud.attach(activity, SpanRenderer.LEFT);
        SpanHud.startDiagnostics(session.isTwoScreens() && SpanPrefs.read(activity).diagnostics);
        updateHint();
    }

    public void detach() {
        displayManager.unregisterDisplayListener(this);
        handler.removeCallbacksAndMessages(null);
        SpanHud.stopDiagnostics();
        SpanHud.setHint(null);
        if (hud != null) {
            hud.detach();
        }
        if (renderer != null) {
            String summary = SpanHud.summary(renderer);
            LimeLog.info("Span: session summary: " + summary);
            saveResult(activity, "last_summary", summary);
            renderer.release();
            renderer = null;
        }
        SpanSecondaryActivity.finishCurrent();
        if (active == this) {
            active = null;
        }
        SpanSession.markExit();
    }

    /** Game báo mỗi khi giữ/nhả chuột hoặc được/mất focus. */
    public void onInputState(boolean grabbed, boolean focused) {
        this.grabbed = grabbed;
        this.focused = focused;
        updateHint();
    }

    private void updateHint() {
        if (!grabbed) {
            SpanHud.setHint(activity.getString(R.string.span_hint_released));
        } else if (!focused) {
            SpanHud.setHint(activity.getString(R.string.span_hint_unfocused));
        } else {
            SpanHud.setHint(null);
        }
    }

    /** Bấm vào màn phụ: đưa Game lên trước và giữ lại chuột, bàn phím. */
    static void requestRegrab() {
        SpanGuard g = active;
        if (g == null || g.activity.isFinishing()) {
            return;
        }
        if (!g.activity.hasWindowFocus()) {
            ActivityManager am = (ActivityManager) g.activity.getSystemService(Context.ACTIVITY_SERVICE);
            am.moveTaskToFront(g.activity.getTaskId(), 0);
        }
        if (!g.grabbed && g.regrabAction != null) {
            g.regrabAction.run();
        }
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
        boolean hasFocus = activity.hasWindowFocus();
        if (!hasFocus) {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            am.moveTaskToFront(activity.getTaskId(), 0);
        }
        String message = activity.getString(R.string.span_ok, actualId, size)
                + (askedFullscreen ? " [F2]" : "") + (hasFocus ? "" : " [F0]");
        if (session.isTwoScreens()) {
            message = activity.getString(R.string.span_left_prefix) + " " + message + "; " + checkSecondary();
        }
        report(activity, message);
    }

    /** Màn phụ: có mở không, đúng màn không, có toàn màn không. Chỉ báo, không dừng phiên. */
    private String checkSecondary() {
        SpanSecondaryActivity s = SpanSecondaryActivity.current();
        if (s == null || s.isFinishing()) {
            return activity.getString(R.string.span_right_missing);
        }
        Display d = s.getDisplay();
        int id = d != null ? d.getDisplayId() : Display.INVALID_DISPLAY;
        View decor = s.getWindow().getDecorView();
        String text = activity.getString(R.string.span_right_prefix) + " "
                + activity.getString(R.string.span_ok, id, decor.getWidth() + "×" + decor.getHeight());
        if (id != rightDisplayId) {
            text += " [R" + rightDisplayId + "]";
        }
        if (s.isInMultiWindowMode()) {
            text += " [RW]";
        }
        return text;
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
        saveResult(context, "last_result", message);
        Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_LONG).show();
    }

    private static void saveResult(Context context, String key, String message) {
        LimeLog.info("Span: " + message);
        String time = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(new Date());
        state(context.getApplicationContext()).edit().putString(key, time + " — " + message).apply();
    }

    static SharedPreferences state(Context context) {
        return context.getSharedPreferences("span_state", Context.MODE_PRIVATE);
    }

    @Override
    public void onDisplayRemoved(int removedId) {
        if ((removedId == displayId || removedId == rightDisplayId) && !activity.isFinishing()) {
            stop(activity.getString(R.string.span_display_removed));
        }
    }

    @Override
    public void onDisplayAdded(int addedId) {}

    @Override
    public void onDisplayChanged(int changedId) {}
}
