package com.pomagalo.ep133;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Capture-verified Teenage Engineering EP-133 K.O. II SysEx wire framing.
 *
 * Request frame:
 *   F0 00 20 76 33 40 <0x60|reqid_hi5> <reqid_lo7> <cmd> <packed7...> F7
 *
 * Response frame:
 *   F0 00 20 76 33 40 <0x20|reqid_hi5> <reqid_lo7> <cmd> <status> <packed7...> F7
 *
 * Note: The raw status byte sits OUTSIDE packed7 encoding.
 * A frame with byte[5] == 0x33 instead of 0x40 is a firmware debug/error frame
 * and immediately aborts the active FILE session.
 */
public final class EpSysExProtocol {

    public static final int PRODUCT_EP133 = 0x33;
    public static final int MARKER_PROTO = 0x40;
    public static final int MARKER_DEBUG = 0x33;

    public static final int CMD_GREET = 0x01;
    public static final int CMD_FILE = 0x05;

    public static final int BIT_IS_REQUEST = 0x40;
    public static final int BIT_REQID_AVAIL = 0x20;

    public static final int SOUNDS_NODE_ID = 1000;
    public static final int PROJECTS_NODE_ID = 2000;
    public static final int SOUND_CREATE_FLAGS = 0x05;   // READ | FILE
    public static final int PROJECT_CREATE_FLAGS = 0x06; // READ | DIR
    public static final int GET_PAGE_BYTES = 324;
    public static final int PUT_CHUNK_FALLBACK = 433;
    public static final int NATIVE_SAMPLE_RATE = 46875;

    public static class SysExException extends Exception {
        public SysExException(String message) { super(message); }
    }

    public static final class DebugFrameException extends SysExException {
        public DebugFrameException(String text) {
            super("EP-133 debug greška (ugasi i ponovno upali uređaj): " + text);
        }
    }

    public static final class StatusRejectionException extends SysExException {
        public final int status;
        public final String reason;
        public StatusRejectionException(int status, String reason) {
            super("EP-133 odbio zahtjev (status " + status + "): " + reason);
            this.status = status;
            this.reason = reason;
        }
    }

    public static final class MatchedResponse {
        public final int status;
        public final byte[] payload;
        public MatchedResponse(int status, byte[] payload) {
            this.status = status;
            this.payload = payload;
        }
    }

    public static int projectFid(int projectNumber) {
        return 3000 + (projectNumber - 1) * 1000;
    }

    public static int groupRootFid(int projectNumber) {
        return projectFid(projectNumber) + 100;
    }

    public static int calculatePutPayloadBytes(int deviceChunkSize) {
        int maxPackedBody = Math.max(0, deviceChunkSize - 6);
        int framingOverhead = 8 + 2 + 1;
        if (maxPackedBody <= framingOverhead) return PUT_CHUNK_FALLBACK;
        int available = maxPackedBody - 1 - framingOverhead;
        return Math.max(1, available - (available / 8));
    }

    public static byte[] pack7(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream((raw.length * 8) / 7 + 2);
        for (int off = 0; off < raw.length; off += 7) {
            int count = Math.min(7, raw.length - off);
            int flags = 0;
            for (int bit = 0; bit < count; bit++) {
                if ((raw[off + bit] & 0x80) != 0) {
                    flags |= (1 << bit);
                }
            }
            out.write(flags & 0x7F);
            for (int bit = 0; bit < count; bit++) {
                out.write(raw[off + bit] & 0x7F);
            }
        }
        return out.toByteArray();
    }

    public static byte[] unpack7(byte[] encoded, int start, int length) {
        ByteArrayOutputStream out = new ByteArrayOutputStream((length * 7) / 8 + 1);
        int end = start + length;
        int idx = start;
        while (idx < end) {
            int flags = encoded[idx++] & 0x7F;
            for (int bit = 0; bit < 7 && idx < end; bit++) {
                int b = encoded[idx++] & 0x7F;
                if ((flags & (1 << bit)) != 0) b |= 0x80;
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    /**
     * Builds complete SysEx message including F0 and F7.
     */
    public static byte[] buildFileRequest(int productByte, int requestId, byte[] rawPayload, int command) {
        int reqId = requestId & 0x0FFF;
        int hi = (reqId >> 7) & 0x1F;
        int lo = reqId & 0x7F;
        byte[] packed = pack7(rawPayload);

        byte[] frame = new byte[10 + packed.length];
        frame[0] = (byte) 0xF0;
        frame[1] = 0x00;
        frame[2] = 0x20;
        frame[3] = 0x76;
        frame[4] = (byte) (productByte & 0x7F);
        frame[5] = (byte) MARKER_PROTO;
        frame[6] = (byte) ((BIT_IS_REQUEST | BIT_REQID_AVAIL | hi) & 0x7F);
        frame[7] = (byte) lo;
        frame[8] = (byte) (command & 0x7F);
        System.arraycopy(packed, 0, frame, 9, packed.length);
        frame[9 + packed.length] = (byte) 0xF7;
        return frame;
    }

    /**
     * Matches a full SysEx frame (with F0 ... F7) against requestId & command.
     * Returns null if unrelated; throws DebugFrameException on firmware debug frames.
     */
    public static MatchedResponse matchResponse(byte[] sysexFrame, int requestId, int command)
            throws DebugFrameException {
        if (sysexFrame == null || sysexFrame.length < 7) return null;
        if ((sysexFrame[0] & 0xFF) != 0xF0 || (sysexFrame[sysexFrame.length - 1] & 0xFF) != 0xF7)
            return null;

        // Strip F0/F7 indices: data[i] == sysexFrame[i + 1]
        int dataLen = sysexFrame.length - 2;
        if (dataLen < 5) return null;
        if (sysexFrame[1] != 0x00 || sysexFrame[2] != 0x20 || sysexFrame[3] != 0x76) return null;

        int marker = sysexFrame[5] & 0xFF;
        if (marker == MARKER_DEBUG) {
            String txt = new String(sysexFrame, 6, Math.max(0, dataLen - 5), StandardCharsets.UTF_8).trim();
            throw new DebugFrameException(txt);
        }
        if (dataLen < 9 || marker != MARKER_PROTO) return null;

        int reqId = requestId & 0x0FFF;
        int expHi = BIT_REQID_AVAIL | ((reqId >> 7) & 0x1F);
        int expLo = reqId & 0x7F;
        if ((sysexFrame[6] & 0xFF) != expHi ||
            (sysexFrame[7] & 0xFF) != expLo ||
            (sysexFrame[8] & 0xFF) != (command & 0xFF)) {
            return null;
        }

        int status = sysexFrame[9] & 0xFF;
        byte[] payload = unpack7(sysexFrame, 10, dataLen - 9);
        return new MatchedResponse(status, payload);
    }

    public static String decodeReason(byte[] payload) {
        if (payload == null || payload.length == 0) return "";
        int end = payload.length;
        while (end > 0 && (payload[end - 1] == 0 || payload[end - 1] == ' ')) end--;
        return new String(payload, 0, end, StandardCharsets.UTF_8).trim();
    }
}
