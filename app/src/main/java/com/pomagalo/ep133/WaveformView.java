package com.pomagalo.ep133;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Interactive waveform display with draggable Start / End trim handles.
 */
public final class WaveformView extends View {

    public interface TrimListener {
        void onTrimChanged(float startRatio, float endRatio);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float[] peaks = new float[0];
    private float startRatio = 0f;
    private float endRatio = 1f;
    private boolean trimEnabled = false;
    private String emptyText = "Odaberi sample za prikaz valnog oblika";
    private int dragging = 0; // 0 = none, 1 = start, 2 = end
    private TrimListener listener;

    public WaveformView(Context context) {
        super(context);
        bgPaint.setColor(Color.parseColor("#181A1F"));
        wavePaint.setColor(Color.parseColor("#FF5500"));
        dimPaint.setColor(Color.parseColor("#990B0C0E"));
        handlePaint.setColor(Color.parseColor("#ECEAE4"));
        textPaint.setColor(Color.parseColor("#8A8D96"));
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTrimListener(TrimListener listener) {
        this.listener = listener;
    }

    public void setAudio(WavAudioUtil.DecodedAudio audio, boolean enableTrim) {
        this.trimEnabled = enableTrim;
        this.startRatio = 0f;
        this.endRatio = 1f;
        if (audio != null && audio.frameCount() > 0) {
            this.peaks = WavAudioUtil.computePeaks(audio, 220);
        } else {
            this.peaks = new float[0];
        }
        invalidate();
    }

    public void clear(String message) {
        this.peaks = new float[0];
        this.trimEnabled = false;
        this.startRatio = 0f;
        this.endRatio = 1f;
        this.emptyText = message != null ? message : "";
        invalidate();
    }

    public float getStartRatio() { return startRatio; }
    public float getEndRatio() { return endRatio; }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        float dp = getResources().getDisplayMetrics().density;

        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, 10 * dp, 10 * dp, bgPaint);

        if (peaks.length == 0) {
            textPaint.setTextSize(12 * dp);
            canvas.drawText(emptyText, w * 0.5f, h * 0.5f + 4 * dp, textPaint);
            return;
        }

        float padX = 10 * dp;
        float usableW = Math.max(1f, w - 2 * padX);
        float midY = h * 0.5f;
        float maxAmp = (h * 0.44f);
        float barW = usableW / peaks.length;

        wavePaint.setStrokeWidth(Math.max(1.5f, barW * 0.75f));
        for (int i = 0; i < peaks.length; i++) {
            float x = padX + (i + 0.5f) * barW;
            float amp = Math.max(1.5f, peaks[i] * maxAmp);
            canvas.drawLine(x, midY - amp, x, midY + amp, wavePaint);
        }

        if (trimEnabled) {
            float sx = padX + startRatio * usableW;
            float ex = padX + endRatio * usableW;

            canvas.drawRect(padX, 0, sx, h, dimPaint);
            canvas.drawRect(ex, 0, w - padX, h, dimPaint);

            handlePaint.setStrokeWidth(2.5f * dp);
            canvas.drawLine(sx, 0, sx, h, handlePaint);
            canvas.drawLine(ex, 0, ex, h, handlePaint);

            rect.set(sx - 9 * dp, 2 * dp, sx + 9 * dp, 20 * dp);
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, handlePaint);
            rect.set(ex - 9 * dp, h - 20 * dp, ex + 9 * dp, h - 2 * dp);
            canvas.drawRoundRect(rect, 4 * dp, 4 * dp, handlePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!trimEnabled || peaks.length == 0) return false;
        float dp = getResources().getDisplayMetrics().density;
        float padX = 10 * dp;
        float usableW = Math.max(1f, getWidth() - 2 * padX);
        float x = ev.getX();

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                float sx = padX + startRatio * usableW;
                float ex = padX + endRatio * usableW;
                dragging = (Math.abs(x - sx) <= Math.abs(x - ex)) ? 1 : 2;
                updateHandle(x, padX, usableW);
                return true;

            case MotionEvent.ACTION_MOVE:
                if (dragging != 0) updateHandle(x, padX, usableW);
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = 0;
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private void updateHandle(float x, float padX, float usableW) {
        float ratio = Math.max(0f, Math.min(1f, (x - padX) / usableW));
        if (dragging == 1) {
            startRatio = Math.min(ratio, endRatio - 0.02f);
        } else if (dragging == 2) {
            endRatio = Math.max(ratio, startRatio + 0.02f);
        }
        invalidate();
        if (listener != null) listener.onTrimChanged(startRatio, endRatio);
    }
}
