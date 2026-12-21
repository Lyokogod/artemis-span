package com.limelight.span;

import android.content.Intent;
import android.content.Context;
import android.os.SystemClock;

import com.limelight.LimeLog;
import com.limelight.preferences.PreferenceConfiguration;

/** Thông số một phiên Span, đi kèm Intent mở Game. Không có extra này thì Game chạy y như Artemis gốc. */
public final class SpanSession {
    static final String EXTRA_PRESET = "SpanPreset";
    static final int PRESET_ONE = 1;
    static final int PRESET_TWO = 2;
    /** Id màn hiện nửa phải (chỉ preset 2 màn). */
    static final String EXTRA_RIGHT_DISPLAY = "SpanRightDisplay";

    static final int HALF_WIDTH = 1920;
    static final int HEIGHT = 1080;

    /** Game đóng phiên trên máy chủ khoảng 1 giây sau khi thoát; mở lại sớm hơn sẽ bị lệnh đóng đó cắt ngang. */
    static final long QUIT_SETTLE_MS = 3500;
    static volatile long lastExitAt = -QUIT_SETTLE_MS;

    public final int preset;

    private SpanSession(int preset) {
        this.preset = preset;
    }

    public static SpanSession from(Intent intent) {
        int preset = intent.getIntExtra(EXTRA_PRESET, 0);
        return preset == 0 ? null : new SpanSession(preset);
    }

    public int streamWidth() {
        return HALF_WIDTH * preset;
    }

    /** Kích thước Surface của Game: luôn một màn 1920 (ở preset 2 màn, Game chỉ hiện nửa trái). */
    public int surfaceWidth() {
        return HALF_WIDTH;
    }

    public boolean isTwoScreens() {
        return preset == PRESET_TWO;
    }

    /** Ghi đè cài đặt stream cho phiên này (chỉ trong bộ nhớ, không lưu). */
    public void applyTo(PreferenceConfiguration config, Context context) {
        SpanPrefs prefs = SpanPrefs.read(context);
        config.width = streamWidth();
        config.height = HEIGHT;
        config.fps = prefs.fps;
        // Băng thông trong cài đặt tính cho mỗi màn
        config.bitrate = prefs.bitrateKbps * preset;
        config.meteredBitrate = config.bitrate;
        config.resolutionScaleFactor = 100;
        config.framePacingWarpFactor = 0;

        config.renderMode = 0;
        config.videoScaleMode = PreferenceConfiguration.ScaleMode.STRETCH;
        config.fullScreen = true;
        config.autoOrientation = false;
        config.autoInvertVideoResolution = false;
        config.rememberZoomPan = false;
        config.enforceDisplayMode = false;

        // Không chiếm màn tablet, không vẽ nút nổi lên màn ngoài
        config.enableFullExDisplay = false;
        config.enablePip = false;
        config.enableFloatingButton = false;
        config.showOverlayZoomToggleButton = false;
        config.onscreenController = false;
        config.enableKeyboard = false;

        // Chuột tương đối (giữ chuột): con trỏ do Windows vẽ trong hình nên đi liền qua 2 màn
        config.enableMouseLocalCursor = false;
        config.absoluteMouseMode = false;
        // Android giữ phím Win cho riêng nó; Alt phải gửi sang làm phím Win (Alt phải + mũi tên = Win + mũi tên)
        config.rightAltAsMeta = true;

        LimeLog.info("Span: preset " + preset + " -> " + config.width + "x" + config.height + "@" + config.fps
                + ", " + config.bitrate + " kbps");
    }

    static void markExit() {
        lastExitAt = SystemClock.elapsedRealtime();
    }
}
