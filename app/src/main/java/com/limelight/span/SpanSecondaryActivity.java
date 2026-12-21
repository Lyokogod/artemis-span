package com.limelight.span;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.limelight.LimeLog;

/**
 * Màn phụ của phiên 2 màn: chỉ có một SurfaceView nhận nửa phải từ {@link SpanRenderer}.
 * Không bao giờ nhận focus, để chuột và bàn phím luôn ở Game (màn chính). Bấm vào màn này khi đã nhả chuột
 * thì đưa Game lên trước và giữ chuột lại.
 */
@TargetApi(Build.VERSION_CODES.R)
public class SpanSecondaryActivity extends Activity implements SurfaceHolder.Callback {
    private static SpanSecondaryActivity current;

    private SpanHud hud;

    static void finishCurrent() {
        if (current != null && !current.isFinishing()) {
            current.finish();
        }
    }

    /** null nếu chưa mở; dùng cho kiểm tra sau khi mở. */
    static SpanSecondaryActivity current() {
        return current;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            // Bị hệ thống dựng lại (đổi cấu hình, cắm lại màn): phiên đó đã hết
            finish();
            return;
        }
        current = this;

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            getWindow().setDecorFitsSystemWindows(false);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        SurfaceView view = new SurfaceView(this);
        view.getHolder().setFixedSize(SpanSession.HALF_WIDTH, SpanSession.HEIGHT);
        view.getHolder().addCallback(this);
        root.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                SpanGuard.requestRegrab();
            }
            return true;
        });
        setContentView(root);
        hud = SpanHud.attach(this, SpanRenderer.RIGHT);
        hideSystemBars();
        LimeLog.info("Span: secondary created on display " + (getDisplay() != null ? getDisplay().getDisplayId() : -1));
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        hideSystemBars();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS) {
            SpanGuard.requestRegrab();
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    protected void onDestroy() {
        if (hud != null) {
            hud.detach();
        }
        if (current == this) {
            current = null;
            SpanRenderer.publish(SpanRenderer.RIGHT, null);
        }
        super.onDestroy();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {}

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (current == this && width > 0 && height > 0) {
            SpanRenderer.publish(SpanRenderer.RIGHT, holder.getSurface());
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        // Bản cũ đang đóng thì không được gỡ Surface của bản mới
        if (current == this) {
            SpanRenderer.publish(SpanRenderer.RIGHT, null);
        }
    }
}
