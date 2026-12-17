package com.pomagalo.ep133;

/**
 * Estimates live BPM from incoming 24 PPQN MIDI Clock (0xF8) timestamps
 * using a 24-tick (1 quarter note) sliding window.
 */
public final class MidiClockEstimator {

    private static final int WINDOW = 24;
    private static final long MIN_DELTA_NS = 5_000_000L;    // > 500 BPM
    private static final long MAX_DELTA_NS = 150_000_000L;  // < 16.6 BPM
    private static final long STALE_NS = 450_000_000L;      // clock lost after 450 ms

    private final long[] deltas = new long[WINDOW];
    private int count = 0;
    private int cursor = 0;
    private long sumNs = 0;
    private long lastTickNs = 0;
    private double lastBpm = 0.0;

    public synchronized void reset() {
        count = 0;
        cursor = 0;
        sumNs = 0;
        lastTickNs = 0;
        lastBpm = 0.0;
    }

    /**
     * Records a 0xF8 tick at timestampNs (monotonic nanoseconds) and returns
     * the updated BPM estimate (or 0 if not yet locked).
     */
    public synchronized double onTick(long timestampNs) {
        if (lastTickNs == 0) {
            lastTickNs = timestampNs;
            return lastBpm;
        }
        long dt = timestampNs - lastTickNs;
        lastTickNs = timestampNs;

        if (dt > STALE_NS) {
            count = 0;
            cursor = 0;
            sumNs = 0;
            return lastBpm;
        }
        if (dt < MIN_DELTA_NS || dt > MAX_DELTA_NS) {
            return lastBpm;
        }

        if (count < WINDOW) {
            deltas[cursor] = dt;
            sumNs += dt;
            count++;
        } else {
            sumNs -= deltas[cursor];
            deltas[cursor] = dt;
            sumNs += dt;
        }
        cursor = (cursor + 1) % WINDOW;

        if (count >= 6) {
            double avgTickNs = (double) sumNs / count;
            double bpm = 60_000_000_000.0 / (avgTickNs * 24.0);
            if (bpm >= 30.0 && bpm <= 300.0) {
                lastBpm = bpm;
            }
        }
        return lastBpm;
    }

    public synchronized boolean isActive(long nowNs) {
        return lastTickNs != 0 && (nowNs - lastTickNs) <= STALE_NS && count >= 6;
    }

    public synchronized double getBpm() {
        return lastBpm;
    }
}
