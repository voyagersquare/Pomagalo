package com.pomagalo.ep133;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-touch MIDI keyboard & scale-chord controller for EP-133 KEYS mode
 * (and direct Group A/B pad triggering from C2=36).
 * Touch keys highlight in TE Orange (#FF5500); incoming notes from the hardware
 * EP-133 highlight in live green (#27C96F).
 */
public final class MidiKeyboardView extends View {

    public interface NoteListener {
        void onNoteOn(int note, int velocity);
        void onNoteOff(int note);
    }

    public static final String[] NOTE_NAMES = { "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B" };
    public static final String[] SCALE_NAMES = { "Kromatska", "Dur", "Mol", "Pentatonika", "Bluz", "Dorijska" };
    public static final int[][] SCALE_INTERVALS = {
            { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11 }, // Chromatic
            { 0, 2, 4, 5, 7, 9, 11 },                 // Major
            { 0, 2, 3, 5, 7, 8, 10 },                 // Natural Minor
            { 0, 3, 5, 7, 10 },                       // Minor Pentatonic
            { 0, 3, 5, 6, 7, 10 },                    // Blues
            { 0, 2, 3, 5, 7, 9, 10 }                  // Dorian
    };

    private static final class KeyBox {
        final RectF rect = new RectF();
        final int midiNote;
        final boolean isBlack;
        final String label;
        KeyBox(int note, boolean isBlack, String label) {
            this.midiNote = note;
            this.isBlack = isBlack;
            this.label = label;
        }
    }

    private final List<KeyBox> whiteKeys = new ArrayList<>();
    private final List<KeyBox> blackKeys = new ArrayList<>();
    private final SparseArray<int[]> activePointerNotes = new SparseArray<>();
    private final boolean[] externalNotes = new boolean[128];

    private final Paint whitePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint externalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int octave = 2;      // C2 = MIDI 36 (matches EP-133 Group A start!)
    private int rootPc = 0;      // 0..11 (C..B)
    private int scaleIndex = 0;  // 0 = Chromatic piano, 1..5 = Scale pads
    private int chordMode = 0;   // 0 = Single note, 1 = Triad, 2 = 7th chord
    private NoteListener listener;

    public MidiKeyboardView(Context context) {
        super(context);
        whitePaint.setColor(Color.parseColor("#ECEAE4"));
        blackPaint.setColor(Color.parseColor("#1C1E24"));
        activePaint.setColor(Color.parseColor("#FF5500"));
        externalPaint.setColor(Color.parseColor("#27C96F"));
        strokePaint.setColor(Color.parseColor("#111214"));
        strokePaint.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
    }

    public void setNoteListener(NoteListener listener) { this.listener = listener; }

    public void setOctave(int oct) {
        releaseAll();
        this.octave = Math.max(1, Math.min(6, oct));
        rebuildLayout();
        invalidate();
    }

    public int getOctave() { return octave; }

    public void setRootPc(int pc) {
        releaseAll();
        this.rootPc = ((pc % 12) + 12) % 12;
        rebuildLayout();
        invalidate();
    }

    public void setScaleIndex(int idx) {
        releaseAll();
        this.scaleIndex = Math.max(0, Math.min(SCALE_NAMES.length - 1, idx));
        rebuildLayout();
        invalidate();
    }

    public void setChordMode(int mode) {
        releaseAll();
        this.chordMode = Math.max(0, Math.min(2, mode));
        invalidate();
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
        for (int i = 0; i < activePointerNotes.size(); i++) {
            int[] notes = activePointerNotes.valueAt(i);
            if (notes != null && listener != null) {
                for (int n : notes) listener.onNoteOff(n);
            }
        }
        activePointerNotes.clear();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildLayout();
    }

    private void rebuildLayout() {
        whiteKeys.clear();
        blackKeys.clear();
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float dp = getResources().getDisplayMetrics().density;

        int baseMidi = (octave + 1) * 12;

        if (scaleIndex == 0) {
            int[] whiteOffsets = { 0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23, 24 };
            float kw = (float) w / whiteOffsets.length;
            for (int i = 0; i < whiteOffsets.length; i++) {
                int note = Math.min(127, baseMidi + whiteOffsets[i]);
                String lbl = (whiteOffsets[i] % 12 == 0) ? ("C" + (note / 12 - 1)) : NOTE_NAMES[note % 12];
                KeyBox kb = new KeyBox(note, false, lbl);
                kb.rect.set(i * kw + dp, dp, (i + 1) * kw - dp, h - dp);
                whiteKeys.add(kb);
            }
            int[] blackSlots = { 0, 1, 3, 4, 5, 7, 8, 10, 11, 12 };
            int[] blackOffsets = { 1, 3, 6, 8, 10, 13, 15, 18, 20, 22 };
            float bw = kw * 0.64f;
            float bh = h * 0.58f;
            for (int i = 0; i < blackSlots.length; i++) {
                int note = Math.min(127, baseMidi + blackOffsets[i]);
                float cx = (blackSlots[i] + 1) * kw;
                KeyBox kb = new KeyBox(note, true, NOTE_NAMES[note % 12]);
                kb.rect.set(cx - bw * 0.5f, dp, cx + bw * 0.5f, bh);
                blackKeys.add(kb);
            }
        } else {
            int[] intervals = SCALE_INTERVALS[scaleIndex];
            int cols = Math.max(5, Math.min(8, intervals.length));
            int rows = 2;
            float cw = (float) w / cols;
            float ch = (float) h / rows;
            int idx = 0;
            for (int r = rows - 1; r >= 0; r--) {
                for (int c = 0; c < cols; c++) {
                    int deg = idx++;
                    int octShift = deg / intervals.length;
                    int iv = intervals[deg % intervals.length];
                    int note = Math.min(127, baseMidi + rootPc + octShift * 12 + iv);
                    boolean isRoot = (note % 12) == rootPc;
                    String lbl = NOTE_NAMES[note % 12] + (note / 12 - 1);
                    KeyBox kb = new KeyBox(note, !isRoot, lbl);
                    kb.rect.set(c * cw + 3 * dp, r * ch + 3 * dp, (c + 1) * cw - 3 * dp, (r + 1) * ch - 3 * dp);
                    whiteKeys.add(kb);
                }
            }
        }
    }

    private boolean isNoteTouched(int note) {
        for (int i = 0; i < activePointerNotes.size(); i++) {
            int[] arr = activePointerNotes.valueAt(i);
            if (arr != null) {
                for (int n : arr) if (n == note) return true;
            }
        }
        return false;
    }

    private boolean isNoteExternal(int note) {
        return note >= 0 && note < 128 && externalNotes[note];
    }

    private int[] expandChord(int rootNote) {
        if (chordMode == 0) return new int[] { rootNote };
        if (scaleIndex == 0) {
            return (chordMode == 1)
                    ? new int[] { rootNote, Math.min(127, rootNote + 4), Math.min(127, rootNote + 7) }
                    : new int[] { rootNote, Math.min(127, rootNote + 4), Math.min(127, rootNote + 7), Math.min(127, rootNote + 11) };
        }
        int[] iv = SCALE_INTERVALS[scaleIndex];
        int rel = ((rootNote - rootPc) % 12 + 12) % 12;
        int deg = 0;
        for (int i = 0; i < iv.length; i++) {
            if (iv[i] == rel) { deg = i; break; }
        }
        int baseOct = rootNote - iv[deg];
        int n3 = scaleNote(baseOct, iv, deg + 2);
        int n5 = scaleNote(baseOct, iv, deg + 4);
        if (chordMode == 1) return new int[] { rootNote, n3, n5 };
        int n7 = scaleNote(baseOct, iv, deg + 6);
        return new int[] { rootNote, n3, n5, n7 };
    }

    private static int scaleNote(int baseOct, int[] iv, int deg) {
        int oct = deg / iv.length;
        int idx = deg % iv.length;
        return Math.min(127, baseOct + oct * 12 + iv[idx]);
    }

    private KeyBox hitTest(float x, float y) {
        for (KeyBox kb : blackKeys) {
            if (kb.rect.contains(x, y)) return kb;
        }
        for (KeyBox kb : whiteKeys) {
            if (kb.rect.contains(x, y)) return kb;
        }
        return null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.parseColor("#111214"));
        float dp = getResources().getDisplayMetrics().density;
        strokePaint.setStrokeWidth(1.5f * dp);

        if (scaleIndex == 0) {
            strokePaint.setColor(Color.parseColor("#111214"));
            for (KeyBox kb : whiteKeys) {
                boolean touched = isNoteTouched(kb.midiNote);
                boolean ext = isNoteExternal(kb.midiNote);
                Paint p = touched ? activePaint : (ext ? externalPaint : whitePaint);
                canvas.drawRoundRect(kb.rect, 5 * dp, 5 * dp, p);
                canvas.drawRoundRect(kb.rect, 5 * dp, 5 * dp, strokePaint);
                textPaint.setTextSize(10 * dp);
                textPaint.setColor((touched || ext) ? Color.WHITE : Color.parseColor("#444852"));
                canvas.drawText(kb.label, kb.rect.centerX(), kb.rect.bottom - 10 * dp, textPaint);
            }
            for (KeyBox kb : blackKeys) {
                boolean touched = isNoteTouched(kb.midiNote);
                boolean ext = isNoteExternal(kb.midiNote);
                Paint p = touched ? activePaint : (ext ? externalPaint : blackPaint);
                canvas.drawRoundRect(kb.rect, 4 * dp, 4 * dp, p);
                canvas.drawRoundRect(kb.rect, 4 * dp, 4 * dp, strokePaint);
            }
        } else {
            strokePaint.setColor(Color.parseColor("#353944"));
            for (KeyBox kb : whiteKeys) {
                boolean touched = isNoteTouched(kb.midiNote);
                boolean ext = isNoteExternal(kb.midiNote);
                Paint p = touched ? activePaint : (ext ? externalPaint : (kb.isBlack ? blackPaint : whitePaint));
                canvas.drawRoundRect(kb.rect, 10 * dp, 10 * dp, p);
                canvas.drawRoundRect(kb.rect, 10 * dp, 10 * dp, strokePaint);
                textPaint.setTextSize(14 * dp);
                textPaint.setColor((touched || ext) ? Color.WHITE : (kb.isBlack ? Color.parseColor("#ECEAE4") : Color.parseColor("#111214")));
                canvas.drawText(kb.label, kb.rect.centerX(), kb.rect.centerY() + 5 * dp, textPaint);
            }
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
                triggerPointer(pid, ev.getX(idx), ev.getY(idx));
                return true;

            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < ev.getPointerCount(); i++) {
                    int id = ev.getPointerId(i);
                    KeyBox kb = hitTest(ev.getX(i), ev.getY(i));
                    int[] cur = activePointerNotes.get(id);
                    int curRoot = (cur != null && cur.length > 0) ? cur[0] : -1;
                    if (kb != null && kb.midiNote != curRoot) {
                        releasePointer(id);
                        triggerPointer(id, ev.getX(i), ev.getY(i));
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                releasePointer(pid);
                return true;

            case MotionEvent.ACTION_CANCEL:
                releaseAll();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    private void triggerPointer(int pid, float x, float y) {
        KeyBox kb = hitTest(x, y);
        if (kb == null) return;
        float relY = (y - kb.rect.top) / Math.max(1f, kb.rect.height());
        int vel = Math.max(45, Math.min(127, Math.round(65 + relY * 62)));
        int[] notes = expandChord(kb.midiNote);
        activePointerNotes.put(pid, notes);
        if (listener != null) {
            for (int n : notes) listener.onNoteOn(n, vel);
        }
        invalidate();
    }

    private void releasePointer(int pid) {
        int[] notes = activePointerNotes.get(pid);
        if (notes != null) {
            activePointerNotes.remove(pid);
            if (listener != null) {
                for (int n : notes) listener.onNoteOff(n);
            }
            invalidate();
        }
    }
}
