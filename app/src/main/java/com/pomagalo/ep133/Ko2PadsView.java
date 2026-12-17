package com.pomagalo.ep133;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseIntArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * 12 velocity-sensitive multi-touch pads in exact EP-133 K.O. II keypad layout:
 *   Row 0 (top):    7 (+9),  8 (+10), 9 (+11)
 *   Row 1:          4 (+6),  5 (+7),  6 (+8)
 *   Row 2:          1 (+3),  2 (+4),  3 (+5)
 *   Row 3 (bottom): . (+0),  0 (+1),  ENT (+2)
 * Group base notes: A=36, B=48, C=60, D=72 (verified EP-133 MIDI note map).
 *
 * Touch hits highlight in TE Orange (#FF5500); incoming hardware hits from the
 * physical EP-133 highlight in live green (#27C96F).
 */
public final class Ko2PadsView extends View {

    public interface PadListener {
        void onPadDown(int midiNote, int velocity);
        void onPadUp(int midiNote);
    }

    private static final String[] LABELS = {
            "7", "8", "9",
            "4", "5", "6",
            "1", "2", "3",
            ".", "0", "ENT"
    };

    private static final int[] OFFSETS = {
            9, 10, 11,
            6,  7,  8,
            3,  4,  5,
            0,  1,  2
    };

    private final RectF[] rects = new RectF[12];
    private final SparseIntArray pointerToPad = new SparseIntArray();
    private final boolean[] externalNotes = new boolean[128];

    private final Paint padPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint externalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint externalStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint notePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int groupIndex = 0; // 0=A, 1=B, 2=C, 3=D
    private PadListener listener;

    public Ko2PadsView(Context context) {
        super(context);
        for (int i = 0; i < 12; i++) rects[i] = new RectF();
        padPaint.setColor(Color.parseColor("#23252C"));
        activePaint.setColor(Color.parseColor("#FF5500"));
        externalPaint.setColor(Color.parseColor("#27C96F"));
        strokePaint.setColor(Color.parseColor("#383C47"));
        strokePaint.setStyle(Paint.Style.STROKE);
        externalStrokePaint.setColor(Color.parseColor("#B9FFD7"));
        externalStrokePaint.setStyle(Paint.Style.STROKE);
        labelPaint.setColor(Color.parseColor("#ECEAE4"));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setFakeBoldText(true);
        notePaint.setColor(Color.parseColor("#8A8D96"));
        notePaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setPadListener(PadListener listener) { this.listener = listener; }

    public int getGroupIndex() { return groupIndex; }

    public void setGroupIndex(int group) {
        releaseAll();
        this.groupIndex = Math.max(0, Math.min(3, group));
        invalidate();
    }

    public boolean isTouching() {
        return pointerToPad.size() > 0;
    }

    public void setExternalNoteState(int midiNote, boolean pressed) {
        if (midiNote < 0 || midiNote >= 128) return;
        if (externalNotes[midiNote] != pressed) {
            externalNotes[midiNote] = pressed;
            invalidate();
        }
    }

    public void clearExternalNotes() {
        boolean changed = false;
        for (int i = 0; i < 128; i++) {
            if (externalNotes[i]) {
                externalNotes[i] = false;
                changed = true;
            }
        }
        if (changed) invalidate();
    }

    public void releaseAll() {
        for (int i = 0; i < pointerToPad.size(); i++) {
            int padIdx = pointerToPad.valueAt(i);
            if (listener != null) listener.onPadUp(noteForPad(padIdx));
        }
        pointerToPad.clear();
        invalidate();
    }

    private int noteForPad(int padIdx) {
        return 36 + groupIndex * 12 + OFFSETS[padIdx];
    }

    private boolean isPadTouched(int padIdx) {
        for (int i = 0; i < pointerToPad.size(); i++) {
            if (pointerToPad.valueAt(i) == padIdx) return true;
        }
        return false;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float dp = getResources().getDisplayMetrics().density;
        float gap = 6 * dp;
        float cw = (w - gap * 4) / 3f;
        float ch = (h - gap * 5) / 4f;
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 3; c++) {
                int i = r * 3 + c;
                float l = gap + c * (cw + gap);
                float t = gap + r * (ch + gap);
                rects[i].set(l, t, l + cw, t + ch);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.parseColor("#111214"));
        float dp = getResources().getDisplayMetrics().density;
        strokePaint.setStrokeWidth(1.5f * dp);
        externalStrokePaint.setStrokeWidth(2.2f * dp);

        char grpChar = (char) ('A' + groupIndex);
        for (int i = 0; i < 12; i++) {
            int note = noteForPad(i);
            boolean touched = isPadTouched(i);
            boolean ext = externalNotes[note];
            Paint fill = touched ? activePaint : (ext ? externalPaint : padPaint);
            Paint stroke = ext ? externalStrokePaint : strokePaint;

            canvas.drawRoundRect(rects[i], 10 * dp, 10 * dp, fill);
            canvas.drawRoundRect(rects[i], 10 * dp, 10 * dp, stroke);

            boolean lit = touched || ext;
            labelPaint.setTextSize(18 * dp);
            labelPaint.setColor(lit ? Color.WHITE : Color.parseColor("#ECEAE4"));
            canvas.drawText(LABELS[i], rects[i].centerX(), rects[i].centerY() + 3 * dp, labelPaint);

            notePaint.setTextSize(10 * dp);
            notePaint.setColor(lit ? Color.parseColor("#F4FFF8") : Color.parseColor("#8A8D96"));
            canvas.drawText(grpChar + " · MIDI " + note, rects[i].centerX(), rects[i].bottom - 8 * dp, notePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        int pid = ev.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                for (int i = 0; i < 12; i++) {
                    if (rects[i].contains(x, y)) {
                        pointerToPad.put(pid, i);
                        float rel = 1f - ((y - rects[i].top) / Math.max(1f, rects[i].height()));
                        int vel = Math.max(45, Math.min(127, Math.round(55 + rel * 72)));
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        if (listener != null) listener.onPadDown(noteForPad(i), vel);
                        invalidate();
                        break;
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                int padIdx = pointerToPad.get(pid, -1);
                if (padIdx >= 0) {
                    pointerToPad.delete(pid);
                    if (listener != null) listener.onPadUp(noteForPad(padIdx));
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
        }
        return super.onTouchEvent(ev);
    }
}
