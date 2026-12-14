package com.limelight.span;

import android.content.Context;
import android.content.SharedPreferences;

import com.limelight.profiles.ProfilesManager;

/** Cài đặt riêng của Artemis Span (nhóm "Artemis Span" trong màn hình cài đặt). */
public final class SpanPrefs {
    public final boolean enabled;
    public final boolean mainOnRight;
    public final int fps;
    public final int bitrateKbps;

    private SpanPrefs(SharedPreferences p) {
        enabled = p.getBoolean("checkbox_span_enable", true);
        mainOnRight = "right".equals(p.getString("list_span_main_side", "left"));
        fps = Integer.parseInt(p.getString("list_span_fps", "30"));
        bitrateKbps = Integer.parseInt(p.getString("list_span_bitrate_mbps", "20")) * 1000;
    }

    public static SpanPrefs read(Context context) {
        return new SpanPrefs(ProfilesManager.getInstance().getOverlayingSharedPreferences(context));
    }
}
