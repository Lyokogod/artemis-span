package com.limelight.span;

import android.content.Context;
import android.util.AttributeSet;

import androidx.preference.Preference;

import com.limelight.BuildConfig;
import com.limelight.R;

/** Dòng chỉ đọc trong cài đặt: kết quả lần chạy Span gần nhất, để chụp màn hình báo lỗi. */
public class SpanStatusPreference extends Preference {
    public SpanStatusPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public CharSequence getSummary() {
        String last = SpanGuard.state(getContext()).getString("last_result",
                getContext().getString(R.string.span_status_none));
        String summary = SpanGuard.state(getContext()).getString("last_summary", null);
        return "v" + BuildConfig.VERSION_NAME + " · " + last
                + (summary != null ? "\n" + getContext().getString(R.string.span_summary, summary) : "");
    }
}
