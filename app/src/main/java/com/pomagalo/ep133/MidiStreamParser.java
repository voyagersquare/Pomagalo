package com.pomagalo.ep133;

import java.io.ByteArrayOutputStream;

/**
 * Pure-Java MIDI 1.0 byte stream parser supporting:
 *  - System Real-Time messages (0xF8..0xFF) interleaved anywhere (even mid-SysEx or mid-Note)
 *  - Full Running Status for Channel Voice messages (0x80..0xEF)
 *  - System Common messages (0xF1..0xF6, including 0xF2 Song Position Pointer used by EP-133)
 *  - Multi-chunk SysEx reassembly (0xF0 .. 0xF7)
 */
public final class MidiStreamParser {

    public interface Callback {
        default void onNoteOn(int channel0to15, int note, int velocity) {}
        default void onNoteOff(int channel0to15, int note, int velocity) {}
        default void onControlChange(int channel0to15, int cc, int value) {}
        default void onProgramChange(int channel0to15, int program) {}
        default void onPitchBend(int channel0to15, int value14) {}
        default void onSongPosition(int position14) {}
        default void onClockTick(long timestampNs) {}
        default void onTransportStart() {}
        default void onTransportContinue() {}
        default void onTransportStop() {}
        default void onSysEx(byte[] sysexFrame) {}
    }

    private final Callback callback;
    private final ByteArrayOutputStream sysexAcc = new ByteArrayOutputStream(1024);
    private boolean inSysEx = false;

    private int runningStatus = 0; // 0x80..0xEF
    private int currentStatus = 0; // active message status
    private int expectedData = 0;
    private int dataIndex = 0;
    private int d1 = 0;

    public MidiStreamParser(Callback callback) {
        this.callback = callback;
    }

    public synchronized void reset() {
        sysexAcc.reset();
        inSysEx = false;
        runningStatus = 0;
        currentStatus = 0;
        expectedData = 0;
        dataIndex = 0;
        d1 = 0;
    }

    public synchronized void feed(byte[] data, int offset, int count, long timestampNs) {
        if (data == null || count <= 0) return;
        for (int i = 0; i < count; i++) {
            int b = data[offset + i] & 0xFF;

            // 1. System Real-Time (0xF8..0xFF): single-byte, can appear anywhere without
            // disturbing running status or in-progress SysEx/channel messages.
            if (b >= 0xF8) {
                switch (b) {
                    case 0xF8: callback.onClockTick(timestampNs); break;
                    case 0xFA: callback.onTransportStart(); break;
                    case 0xFB: callback.onTransportContinue(); break;
                    case 0xFC: callback.onTransportStop(); break;
                    default: break;
                }
                continue;
            }

            // 2. SysEx Start / End
            if (b == 0xF0) {
                sysexAcc.reset();
                sysexAcc.write(0xF0);
                inSysEx = true;
                runningStatus = 0;
                currentStatus = 0;
                expectedData = 0;
                dataIndex = 0;
                continue;
            }
            if (b == 0xF7) {
                if (inSysEx) {
                    sysexAcc.write(0xF7);
                    inSysEx = false;
                    byte[] frame = sysexAcc.toByteArray();
                    sysexAcc.reset();
                    callback.onSysEx(frame);
                }
                runningStatus = 0;
                currentStatus = 0;
                expectedData = 0;
                dataIndex = 0;
                continue;
            }

            // 3. Inside SysEx
            if (inSysEx) {
                if ((b & 0x80) == 0) {
                    sysexAcc.write(b);
                    continue;
                } else {
                    // Non-realtime status byte aborts incomplete SysEx and starts new message
                    inSysEx = false;
                    sysexAcc.reset();
                }
            }

            // 4. Status byte (0x80..0xF6)
            if ((b & 0x80) != 0) {
                if (b < 0xF0) {
                    runningStatus = b;
                    currentStatus = b;
                    expectedData = dataLengthForStatus(b);
                    dataIndex = 0;
                } else {
                    // System Common clears running status per MIDI 1.0 spec
                    runningStatus = 0;
                    currentStatus = b;
                    expectedData = dataLengthForStatus(b);
                    dataIndex = 0;
                    if (expectedData == 0) {
                        currentStatus = 0;
                    }
                }
                continue;
            }

            // 5. Data byte (0x00..0x7F)
            if (currentStatus == 0) {
                if (runningStatus != 0) {
                    currentStatus = runningStatus;
                    expectedData = dataLengthForStatus(runningStatus);
                    dataIndex = 0;
                } else {
                    continue; // Orphan data byte
                }
            }

            if (expectedData == 1) {
                dispatchOneByte(currentStatus, b);
                currentStatus = 0;
                dataIndex = 0;
            } else if (expectedData == 2) {
                if (dataIndex == 0) {
                    d1 = b;
                    dataIndex = 1;
                } else {
                    dispatchTwoBytes(currentStatus, d1, b);
                    currentStatus = 0;
                    dataIndex = 0;
                }
            }
        }
    }

    private static int dataLengthForStatus(int status) {
        if (status < 0xF0) {
            int type = status & 0xF0;
            if (type == 0xC0 || type == 0xD0) return 1;
            return 2;
        }
        switch (status) {
            case 0xF1:
            case 0xF3:
                return 1;
            case 0xF2:
                return 2;
            default:
                return 0;
        }
    }

    private void dispatchOneByte(int status, int b1) {
        int type = status & 0xF0;
        int ch = status & 0x0F;
        if (type == 0xC0) {
            callback.onProgramChange(ch, b1);
        }
    }

    private void dispatchTwoBytes(int status, int b1, int b2) {
        if (status == 0xF2) {
            int pos = (b1 & 0x7F) | ((b2 & 0x7F) << 7);
            callback.onSongPosition(pos);
            return;
        }
        int type = status & 0xF0;
        int ch = status & 0x0F;
        switch (type) {
            case 0x80:
                callback.onNoteOff(ch, b1, b2);
                break;
            case 0x90:
                if (b2 > 0) callback.onNoteOn(ch, b1, b2);
                else callback.onNoteOff(ch, b1, 0);
                break;
            case 0xB0:
                callback.onControlChange(ch, b1, b2);
                break;
            case 0xE0:
                callback.onPitchBend(ch, (b1 & 0x7F) | ((b2 & 0x7F) << 7));
                break;
            default:
                break;
        }
    }
}
