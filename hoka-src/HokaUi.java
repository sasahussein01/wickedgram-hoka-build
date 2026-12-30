package org.telegram.messenger.hoka;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small shared styling helpers: Telegram-like blue, calm white surfaces, Arabic RTL. */
final class HokaUi {
    static final int BLUE = 0xFF229ED9;
    static final int BLUE_DARK = 0xFF1B7FB8;
    static final int TEXT = 0xFF1A1A1A;
    static final int MUTED = 0xFF707579;
    static final int BUBBLE_OUT = 0xFFEFFDDE;
    static final int BUBBLE_IN = 0xFFFFFFFF;
    static final int CHAT_BG = 0xFF0E1621;

    private HokaUi() {}

    static int dp(Activity a, float v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(int color, float radiusDp, Activity a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(a, radiusDp));
        return d;
    }

    static GradientDrawable roundedStroke(int color, int strokeColor, float radiusDp, Activity a) {
        GradientDrawable d = rounded(color, radiusDp, a);
        d.setStroke(dp(a, 1), strokeColor);
        return d;
    }

    static TextView text(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static void center(TextView t) {
        t.setGravity(Gravity.CENTER);
    }

    static String initials(String name) {
        if (name == null || name.trim().isEmpty()) return "?";
        String[] parts = name.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(2, parts.length); i++) {
            if (!parts[i].isEmpty()) sb.append(parts[i].charAt(0));
        }
        return sb.toString().toUpperCase();
    }

    static int avatarColor(String seed) {
        int[] colors = {0xFFE17076, 0xFF7BC862, 0xFFE5CA77, 0xFF65AADD, 0xFFA695E7, 0xFFEE7AAE, 0xFF6EC9CB};
        int h = seed == null ? 0 : Math.abs(seed.hashCode());
        return colors[h % colors.length];
    }

    static TextView avatar(Activity a, String name, String seed, int sizeDp) {
        TextView t = text(a, initials(name), sizeDp * 0.38f, Color.WHITE, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(avatarColor(seed));
        t.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(a, sizeDp), dp(a, sizeDp));
        t.setLayoutParams(lp);
        return t;
    }
}
