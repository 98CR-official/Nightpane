package com.whitepoint.displayfilter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;

final class InversionPreview extends View {
    private static final float WIDTH = 360f;
    private static final float HEIGHT = 222f;
    private static final int[] COLORS = {
            0xFFEAE9FF, 0xFFF6E2D5, 0xFFFBCC83, 0xFFFFE4B6,
            0xFFAA9DE4, 0xFF776DBB, 0xFF4D466E, 0xFF5F5A80
    };
    private static final float[] STARS = {32, 52, 102, 70, 84, 29, 263, 37, 310, 91, 333, 54};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF orbit = new RectF(61, 81, 295, 140);
    private final Path landscape = new Path();
    private final Path foreground = new Path();
    private final Path clipping = new Path();
    private final int[] inverted = new int[COLORS.length];
    private final Shader originalSky;
    private final Shader invertedSky;
    private float divider = 0.52f;

    InversionPreview(Context context) {
        super(context);
        float opacity = LiveFilterSession.overlayOpacity(context);
        for (int index = 0; index < COLORS.length; index++) {
            inverted[index] = LiveFilterView.previewColor(COLORS[index], LiveFilterView.FULL_INVERSION, opacity);
        }
        originalSky = sky(COLORS);
        invertedSky = sky(inverted);
        landscape.moveTo(0, 177);
        landscape.cubicTo(55, 172, 100, 112, 146, 149);
        landscape.cubicTo(205, 193, 245, 135, 291, 132);
        landscape.cubicTo(311, 132, 340, 149, 360, 146);
        landscape.lineTo(WIDTH, HEIGHT);
        landscape.lineTo(0, HEIGHT);
        landscape.close();
        foreground.moveTo(0, 200);
        foreground.cubicTo(63, 220, 128, 154, 191, 178);
        foreground.cubicTo(257, 208, 300, 160, 360, 169);
        foreground.lineTo(WIDTH, HEIGHT);
        foreground.lineTo(0, HEIGHT);
        foreground.close();
        setFocusable(true);
        setContentDescription("Drag to compare the original and filtered preview");
    }

    private static Shader sky(int[] colors) {
        return new LinearGradient(0, 0, 75, HEIGHT, colors[0], colors[1], Shader.TileMode.CLAMP);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float radius = 24f * getResources().getDisplayMetrics().density;
        clipping.reset();
        clipping.addRoundRect(new RectF(0, 0, width, height), radius, radius, Path.Direction.CW);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float x = divider * getWidth();
        canvas.save();
        canvas.clipPath(clipping);
        canvas.save();
        canvas.clipRect(0, 0, x, getHeight());
        drawScene(canvas, COLORS, originalSky);
        canvas.restore();
        canvas.save();
        canvas.clipRect(x, 0, getWidth(), getHeight());
        drawScene(canvas, inverted, invertedSky);
        canvas.restore();

        float density = getResources().getDisplayMetrics().density;
        float y = getHeight() * 0.56f;
        paint.setColor(0xFFF0ECFF);
        paint.setStrokeWidth(density);
        canvas.drawLine(x, 0, x, getHeight(), paint);
        x = Math.max(19 * density, Math.min(getWidth() - 19 * density, x));
        paint.setColor(isFocused() ? 0xFFC6B8FF : 0xFFF0ECFF);
        canvas.drawRoundRect(x - 18 * density, y - 15 * density,
                x + 18 * density, y + 15 * density, 12 * density, 12 * density, paint);
        paint.setColor(0xFF33294D);
        paint.setStrokeWidth(1.45f * density);
        float inner = 4 * density;
        float outer = 8 * density;
        float offset = 3.5f * density;
        canvas.drawLine(x - outer, y, x - inner, y - offset, paint);
        canvas.drawLine(x - outer, y, x - inner, y + offset, paint);
        canvas.drawLine(x + outer, y, x + inner, y - offset, paint);
        canvas.drawLine(x + outer, y, x + inner, y + offset, paint);
        canvas.restore();
    }

    private void drawScene(Canvas canvas, int[] colors, Shader sky) {
        canvas.save();
        canvas.scale(getWidth() / WIDTH, getHeight() / HEIGHT);
        paint.setShader(sky);
        canvas.drawRect(0, 0, WIDTH, HEIGHT, paint);
        paint.setShader(null);
        paint.setColor(colors[2]);
        canvas.drawCircle(176, 93, 48, paint);
        paint.setColor(colors[3]);
        canvas.drawCircle(161, 80, 33, paint);
        paint.setColor(colors[7]);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.1f);
        canvas.save();
        canvas.rotate(-21, 178, 110);
        canvas.drawOval(orbit, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS.length; i += 2) canvas.drawCircle(STARS[i], STARS[i + 1], 1.7f, paint);
        paint.setColor(colors[4]);
        canvas.drawPath(landscape, paint);
        paint.setColor(colors[5]);
        canvas.drawPath(foreground, paint);
        paint.setColor(colors[6]);
        paint.setStrokeWidth(1f);
        canvas.drawLine(24, 207, 92, 207, paint);
        canvas.drawLine(268, 198, 333, 198, paint);
        canvas.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                float grabDistance = 27f * getResources().getDisplayMetrics().density;
                if (Math.abs(event.getX() - divider * getWidth()) > grabDistance
                        || Math.abs(event.getY() - getHeight() * 0.56f) > grabDistance) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                setDivider(event.getX() / getWidth());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, Rect previousFocus) {
        super.onFocusChanged(focused, direction, previousFocus);
        invalidate();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            setDivider(divider + (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -0.1f : 0.1f));
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(SeekBar.class.getName());
        info.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, divider));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId()) {
            if (args == null) return false;
            setDivider(args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, divider));
            return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            setDivider(divider + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 0.1f : -0.1f));
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }

    private void setDivider(float value) {
        divider = Math.max(0f, Math.min(1f, value));
        invalidate();
    }
}
