package com.cherwin.miremotecontrol.Standalone.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 空调温度转盘（纯 Canvas 自绘，无依赖）。
 * 270° 扫角：最小温度在左下（135°），最大温度在右下（45°），底部对称留空。
 * 画刻度环 / 彩色弧 / 温度数字 / 中心内凹圆（大温度 + 模式风速小字）。
 * 点按或拖动弧线可预览温度，松手回调 onTempPicked 由调用方发送。
 * 圆盘底色与阴影由调用方通过 setBackground(椭圆 drawable) + setElevation 提供。
 */
public class AcDialView extends View {

    public interface OnTempPickListener {
        /** 松手选定温度（已夹在 min~max 内）。 */
        void onTempPicked(int temperature);
    }

    private int minTemp = 16;
    private int maxTemp = 30;
    private int temperature = 26;
    private boolean powerOn = true;
    private boolean pickEnabled = true;
    private String centerMain = "26°";
    private String centerSub = "";

    private int arcStartColor = 0xFF0EA5C9;
    private int arcEndColor = 0xFF37C8E8;
    private int trackColor = 0xFFE4E6EA;
    private int tickColor = 0xFFC9CDD3;
    private int numberColor = 0xFF8A8F98;
    private int innerColor = 0xFFF4F5F7;
    private int innerStrokeColor = 0xFFE4E6EA;
    private int centerTextColor = 0xFF17181C;
    private int centerSubColor = 0xFF8A8F98;
    private int knobColor = 0xFFFFFFFF;

    private OnTempPickListener pickListener;
    private boolean previewing = false;
    private int previewTemp = 26;
    private int startTemp = 26;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    public AcDialView(Context c) {
        super(c);
    }

    public void setOnTempPickListener(OnTempPickListener l) { pickListener = l; }

    /** 温度范围与当前温度；pickEnabled=false 时弧线不可点（当前模式不支持调温）。 */
    public void setTemperatureRange(int min, int max, int temp, boolean canPick) {
        minTemp = min;
        maxTemp = Math.max(min + 1, max);
        temperature = temp;
        pickEnabled = canPick;
        invalidate();
    }

    public void setPowerOn(boolean on) {
        powerOn = on;
        invalidate();
    }

    /** 中心大字（如 "26°" / "已关机" / 模式名）与小字（如 "制冷 · 风速自动"）。 */
    public void setCenterText(String main, String sub) {
        centerMain = main == null ? "" : main;
        centerSub = sub == null ? "" : sub;
        setContentDescription(centerMain + " " + centerSub);
        invalidate();
    }

    public void setColors(int arcStart, int arcEnd, int track, int tick, int number,
                          int inner, int innerStroke, int centerText, int centerSub, int knob) {
        arcStartColor = arcStart;
        arcEndColor = arcEnd;
        trackColor = track;
        tickColor = tick;
        numberColor = number;
        innerColor = inner;
        innerStrokeColor = innerStroke;
        centerTextColor = centerText;
        centerSubColor = centerSub;
        knobColor = knob;
        invalidate();
    }

    private float dp(float v) { return Miuix.dp(getContext(), v); }

    private float fractionOf(int temp) {
        float f = (float) (temp - minTemp) / (float) (maxTemp - minTemp);
        return Math.max(0f, Math.min(1f, f));
    }

    /** 温度对应角度（Canvas 角度：0=正东，顺时针）。 */
    private float angleOf(int temp) {
        return 135f + fractionOf(temp) * 270f;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = MeasureSpec.getSize(hSpec);
        int size = Math.min(w, h);
        if (size <= 0) size = (int) dp(300);
        setMeasuredDimension(size, size);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = size / 2f;
        int shownTemp = previewing ? previewTemp : temperature;
        float frac = fractionOf(shownTemp);

        // ---- 弧线轨道 + 彩色弧 ----
        float arcR = r - dp(18);
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(10));
        paint.setShader(null);
        paint.setColor(trackColor);
        canvas.drawArc(arcRect, 135f, 270f, false, paint);

        if (frac > 0f) {
            // 扫角渐变固定铺满 270°，弧只画到当前温度，颜色随温度位置变化
            SweepGradient gradient = new SweepGradient(cx, cy,
                    new int[]{arcStartColor, arcEndColor, arcEndColor, arcStartColor},
                    new float[]{0f, 0.75f, 0.999f, 1f});
            Matrix m = new Matrix();
            m.setRotate(135f, cx, cy);
            gradient.setLocalMatrix(m);
            paint.setShader(gradient);
            if (!powerOn) paint.setAlpha(70);
            canvas.drawArc(arcRect, 135f, frac * 270f, false, paint);
            paint.setShader(null);
            paint.setAlpha(255);
        }

        // ---- 刻度环 + 温度数字 ----
        float tickOuter = r - dp(30);
        float tickInner = r - dp(38);
        float numR = r - dp(52);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int t = minTemp; t <= maxTemp; t++) {
            double rad = Math.toRadians(angleOf(t));
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            boolean active = powerOn && t <= shownTemp;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(t == shownTemp ? 2.6f : 1.8f));
            paint.setColor(active ? arcEndColor : tickColor);
            float inner = (t == shownTemp) ? tickInner - dp(3) : tickInner;
            canvas.drawLine(cx + cos * inner, cy + sin * inner,
                    cx + cos * tickOuter, cy + sin * tickOuter, paint);
            if (t % 2 == 0 || t == minTemp || t == maxTemp) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(t == shownTemp && powerOn ? centerTextColor : numberColor);
                paint.setTypeface(t == shownTemp ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                paint.setTextSize(dp(Miuix.isLargeText() ? 13 : 11.5f));
                paint.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = paint.getFontMetrics();
                float baseline = cy + sin * numR - (fm.ascent + fm.descent) / 2f;
                canvas.drawText(String.valueOf(t), cx + cos * numR, baseline, paint);
            }
        }

        // ---- 弧线端点圆钮 ----
        double knobRad = Math.toRadians(angleOf(shownTemp));
        float kx = cx + (float) Math.cos(knobRad) * arcR;
        float ky = cy + (float) Math.sin(knobRad) * arcR;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(knobColor);
        canvas.drawCircle(kx, ky, dp(9), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(3));
        paint.setColor(powerOn ? arcEndColor : tickColor);
        canvas.drawCircle(kx, ky, dp(9), paint);

        // ---- 中心内凹圆 ----
        float innerR = r - dp(68);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(innerColor);
        canvas.drawCircle(cx, cy, innerR, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(innerStrokeColor);
        canvas.drawCircle(cx, cy, innerR, paint);
        // 内凹感：顶部一道浅阴影弧
        paint.setStrokeWidth(dp(2.5f));
        paint.setColor(0x14000000);
        arcRect.set(cx - innerR + dp(1), cy - innerR + dp(1), cx + innerR - dp(1), cy + innerR - dp(1));
        canvas.drawArc(arcRect, 180f, 180f, false, paint);

        // ---- 中心文字 ----
        String main = previewing ? (previewTemp + "°") : centerMain;
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setColor(powerOn ? centerTextColor : centerSubColor);
        float sizeDp = size / getResources().getDisplayMetrics().density;
        boolean numeric = main.length() > 0 && Character.isDigit(main.charAt(0));
        float mainSp = numeric ? sizeDp * 0.175f
                : Math.min(sizeDp * 0.14f, main.length() <= 2 ? 40f : 32f);
        paint.setTextSize(dp(mainSp));
        Paint.FontMetrics fm = paint.getFontMetrics();
        float mainBaseline = cy - (fm.ascent + fm.descent) / 2f - dp(centerSub.isEmpty() ? 0 : 8);
        canvas.drawText(main, cx, mainBaseline, paint);
        if (!centerSub.isEmpty()) {
            paint.setTypeface(Typeface.DEFAULT);
            paint.setColor(centerSubColor);
            paint.setTextSize(dp(Miuix.isLargeText() ? 14.5f : 13f));
            canvas.drawText(centerSub, cx, mainBaseline + dp(mainSp * 0.62f), paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!pickEnabled || pickListener == null) return super.onTouchEvent(event);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float dx = event.getX() - cx;
        float dy = event.getY() - cy;
        float dist = (float) Math.hypot(dx, dy);
        float r = Math.min(getWidth(), getHeight()) / 2f;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // 只在弧线环带内接管触摸，中心区域留给页面滚动
                if (dist < r - dp(62) || dist > r + dp(6)) return false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                startTemp = temperature;
                previewing = true;
                previewTemp = tempAt(dx, dy);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!previewing) return false;
                previewTemp = tempAt(dx, dy);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (!previewing) return false;
                previewing = false;
                int picked = previewTemp;
                invalidate();
                performClick();
                if (picked != startTemp) pickListener.onTempPicked(picked);
                return true;
            case MotionEvent.ACTION_CANCEL:
                previewing = false;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private int tempAt(float dx, float dy) {
        double deg = Math.toDegrees(Math.atan2(dy, dx));
        double rel = (deg - 135.0 + 360.0) % 360.0;
        double frac;
        if (rel <= 270.0) {
            frac = rel / 270.0;
        } else {
            // 底部缺口：靠右下取最大、靠左下取最小
            frac = rel < 315.0 ? 1.0 : 0.0;
        }
        int t = minTemp + (int) Math.round(frac * (maxTemp - minTemp));
        return Math.max(minTemp, Math.min(maxTemp, t));
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}

/** 三叶风扇图标（Canvas 自绘，替代信号格字形）。 */
class FanIconView extends View {
    private int color = Color.BLACK;

    FanIconView(Context c, int color) {
        super(c);
        this.color = color;
    }

    void setColor(int c) {
        color = c;
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int fallback = Miuix.dp(getContext(), 24);
        int w = MeasureSpec.getSize(wSpec);
        int h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w > 0 ? w : fallback, h > 0 ? h : fallback);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(getWidth(), getHeight()) / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        // 三片扇叶：从中心向外弯曲的泪滴形，每片旋转 120°
        for (int i = 0; i < 3; i++) {
            canvas.save();
            canvas.rotate(i * 120f - 90f, cx, cy);
            Path blade = new Path();
            blade.moveTo(cx, cy);
            blade.cubicTo(cx + r * 0.95f, cy - r * 0.55f,
                    cx + r * 1.02f, cy + r * 0.42f,
                    cx + r * 0.30f, cy + r * 0.30f);
            blade.cubicTo(cx + r * 0.08f, cy + r * 0.16f, cx, cy + r * 0.10f, cx, cy);
            blade.close();
            canvas.drawPath(blade, p);
            canvas.restore();
        }
        canvas.drawCircle(cx, cy, r * 0.20f, p);
    }
}
