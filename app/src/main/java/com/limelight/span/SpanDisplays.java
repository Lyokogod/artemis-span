package com.limelight.span;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Tìm các màn ngoài. Id màn đổi sau mỗi lần cắm nên luôn đọc lại, không bao giờ lưu id. */
public final class SpanDisplays {
    private SpanDisplays() {}

    /** Các màn ngoài vật lý, xếp theo id tăng dần (màn trái trước, theo số đo P0: port 69 rồi 70). */
    public static List<Display> external(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        List<Display> result = new ArrayList<>();
        for (Display d : dm.getDisplays()) {
            boolean presentation = (d.getFlags() & Display.FLAG_PRESENTATION) != 0;
            boolean isPrivate = (d.getFlags() & Display.FLAG_PRIVATE) != 0;
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY && presentation && !isPrivate) {
                result.add(d);
            }
        }
        Collections.sort(result, (a, b) -> Integer.compare(a.getDisplayId(), b.getDisplayId()));
        return result;
    }

    /** Màn chính (giữ chuột) trong danh sách khác rỗng của external(). */
    public static Display main(List<Display> external, SpanPrefs prefs) {
        return external.get(prefs.mainOnRight ? external.size() - 1 : 0);
    }
}
