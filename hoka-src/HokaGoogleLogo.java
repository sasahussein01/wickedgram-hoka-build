package org.telegram.messenger.hoka;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.PathParser;

/**
 * The official multicolor Google "G" mark, drawn from Google's standard
 * 48x48 logo paths in the four brand colors, plus the official white
 * sign-in button styling (white surface, #DADCE0 border, dark text).
 */
public final class HokaGoogleLogo extends Drawable {

    // Official Google G paths (48x48 viewBox).
    private static final String[] PATHS = {
        // Blue
        "M43.611,20.083H42V20H24v8h11.303c-1.649,4.657-6.08,8-11.303,8c-6.627,0-12,-5.373-12,-12s5.373,-12,12,-12c3.059,0,5.842,1.154,7.961,3.039l5.657,-5.657C34.046,6.053,29.268,4,24,4C12.955,4,4,12.955,4,24s8.955,20,20,20s20,-8.955,20,-20C44,22.659,43.862,21.35,43.611,20.083z",
        // Green
        "M24,44c5.166,0,9.86,-1.977,13.409,-5.192l-6.19,-5.238C29.211,35.091,26.715,36,24,36c-5.202,0,-9.619,-3.317,-11.283,-7.946l-6.522,5.025C9.505,39.556,16.227,44,24,44z",
        // Yellow
        "M5.195,33.079C4.41,30.306,4,27.24,4,24c0,-3.24,0.41,-6.306,1.195,-9.079l6.522,5.025C11.381,21.683,11,22.797,11,24s0.381,2.317,0.717,3.054L5.195,33.079z",
        // Red
        "M24,12c3.059,0,5.842,1.154,7.961,3.039l5.657,-5.657C34.046,6.053,29.268,4,24,4C16.318,4,9.656,8.337,6.195,14.921l6.522,5.025C14.381,15.317,18.798,12,24,12z",
    };
    private static final int[] COLORS = {0xFF4285F4, 0xFF34A853, 0xFFFBBC05, 0xFFEA4335};

    private final Path[] paths = new Path[PATHS.length];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int sizePx;

    public HokaGoogleLogo(int sizePx) {
        this.sizePx = sizePx;
        for (int i = 0; i < PATHS.length; i++) {
            paths[i] = PathParser.createPathFromPathData(PATHS[i]);
        }
        setBounds(0, 0, sizePx, sizePx);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect b = getBounds();
        float scale = Math.min(b.width(), b.height()) / 48f;
        int save = canvas.save();
        canvas.translate(b.left, b.top);
        canvas.scale(scale, scale);
        for (int i = 0; i < paths.length; i++) {
            paint.setColor(COLORS[i]);
            canvas.drawPath(paths[i], paint);
        }
        canvas.restoreToCount(save);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public int getIntrinsicWidth() {
        return sizePx;
    }

    @Override
    public int getIntrinsicHeight() {
        return sizePx;
    }

    /**
     * Official Google sign-in button look: white background, light gray
     * border, soft shadow, dark text, colored G logo beside the label.
     */
    public static void styleButton(TextView button, float density) {
        int dp12 = Math.round(12 * density);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp12);
        bg.setColor(0xFFFFFFFF);
        bg.setStroke(Math.max(1, Math.round(density)), 0xFFDADCE0);
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x1F4285F4), bg, null);
        button.setBackground(ripple);
        button.setTextColor(0xFF1F1F1F);
        button.setElevation(2 * density);
        button.setStateListAnimator(null);
        int logoPx = Math.round(24 * density);
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(
                new HokaGoogleLogo(logoPx), null, null, null);
        button.setCompoundDrawablePadding(Math.round(12 * density));
        button.setPadding(Math.round(16 * density), 0, Math.round(16 * density), 0);
    }
}
