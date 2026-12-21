package com.limelight.span;

import android.content.Context;
import android.content.SharedPreferences;

import com.limelight.profiles.ProfilesManager;

/** Cài đặt riêng của Artemis Span (nhóm "Artemis Span" trong màn hình cài đặt). */
public final class SpanPrefs {
    public final boolean enabled;
    public final boolean mainOnRight;
    public final int fps;
    /** Băng thông cho mỗi màn; phiên 2 màn dùng gấp đôi. */
    public final int bitrateKbps;
    public final boolean twoScreens;
    public final boolean diagnostics;

    private SpanPrefs(SharedPreferences p) {
        enabled = p.getBoolean("checkbox_span_enable", true);
        mainOnRight = "right".equals(p.getString("list_span_main_side", "left"));
        fps = Integer.parseInt(p.getString("list_span_fps", "30"));
        bitrateKbps = Integer.parseInt(p.getString("list_span_bitrate_per_screen", "15")) * 1000;
        twoScreens = p.getBoolean("checkbox_span_two_screens", true);
        diagnostics = p.getBoolean("checkbox_span_diag", true);
    }

    public static SpanPrefs read(Context context) {
        return new SpanPrefs(ProfilesManager.getInstance().getOverlayingSharedPreferences(context));
    }
}
