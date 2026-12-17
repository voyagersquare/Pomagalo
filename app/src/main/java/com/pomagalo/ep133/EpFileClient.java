package com.pomagalo.ep133;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Serialized EP-133 K.O. II FILE-over-SysEx client.
 * Every operation is strictly synchronized behind a single lock to obey the
 * EP-133 single-threaded FILE subsystem invariant.
 */
public final class EpFileClient {

    public interface ProgressListener {
        void onProgress(int done, int total, String message);
    }

    public static final class SampleSlot {
        public final int slot;
        public final int flags;
        public final int byteSize;
        public String name;
        public int sampleRate = EpSysExProtocol.NATIVE_SAMPLE_RATE;
        public int channels = 1;

        public SampleSlot(int slot, int flags, int byteSize, String name) {
            this.slot = slot;
            this.flags = flags;
            this.byteSize = byteSize;
            this.name = name != null ? name : "";
        }
    }

    public static final class ProjectEntry {
        public final int projectNumber; // 1..9
        public final int fid;           // 3000..11000
        public final int byteSize;
        public final String name;

        public ProjectEntry(int projectNumber, int fid, int byteSize, String name) {
            this.projectNumber = projectNumber;
            this.fid = fid;
            this.byteSize = byteSize;
            this.name = name;
        }
    }

    private final EpMidiBridge bridge;
    private final Object fileLock = new Object();
    private final AtomicInteger nextReqId = new AtomicInteger(1);

    public EpFileClient(EpMidiBridge bridge) {
        this.bridge = bridge;
    }

    private byte[] request(byte[] rawPayload, long timeoutMs)
            throws IOException, EpSysExProtocol.SysExException {
        bridge.setClockPausedForSysEx(true);
        try {
            int reqId = nextReqId.getAndIncrement() & 0x0FFF;
            if (reqId == 0) reqId = nextReqId.getAndIncrement() & 0x0FFF;

            byte[] frame = EpSysExProtocol.buildFileRequest(
                    EpSysExProtocol.PRODUCT_EP133, reqId, rawPayload, EpSysExProtocol.CMD_FILE);
            bridge.sendRaw(frame);

            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) {
                    throw new EpSysExProtocol.SysExException("Isteklo vrijeme čekanja odgovora od EP-133.");
                }
                byte[] incoming;
                try {
                    incoming = bridge.pollSysEx(rem);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new EpSysExProtocol.SysExException("Prekinuto čekanje odgovora.");
                }
                if (incoming == null) {
                    throw new EpSysExProtocol.SysExException("EP-133 nije odgovorio na SysEx zahtjev.");
                }
                EpSysExProtocol.MatchedResponse resp =
                        EpSysExProtocol.matchResponse(incoming, reqId, EpSysExProtocol.CMD_FILE);
                if (resp == null) continue;
                if (resp.status != 0) {
                    throw new EpSysExProtocol.StatusRejectionException(
                            resp.status, EpSysExProtocol.decodeReason(resp.payload));
                }
                return resp.payload;
            }
        } finally {
            bridge.setClockPausedForSysEx(false);
        }
    }

    private int fileInit() throws IOException, EpSysExProtocol.SysExException {
        bridge.drainSysEx();
        int maxLen = 4 * 1024 * 1024;
        byte[] req = new byte[] {
                0x01, 0x01,
                (byte) ((maxLen >> 24) & 0xFF),
                (byte) ((maxLen >> 16) & 0xFF),
                (byte) ((maxLen >> 8) & 0xFF),
                (byte) (maxLen & 0xFF)
        };
        byte[] resp = request(req, 3500);
        if (resp.length >= 5) {
            int chunk = ((resp[1] & 0xFF) << 24) | ((resp[2] & 0xFF) << 16)
                    | ((resp[3] & 0xFF) << 8) | (resp[4] & 0xFF);
            if (chunk > 0) return chunk;
        }
        return 512;
    }

    private List<SampleSlot> listNodesRaw(int nodeId) throws IOException, EpSysExProtocol.SysExException {
        List<SampleSlot> nodes = new ArrayList<>();
        int page = 0;
        while (page < 200) {
            byte[] req = new byte[] {
                    0x04,
                    (byte) ((page >> 8) & 0xFF), (byte) (page & 0xFF),
                    (byte) ((nodeId >> 8) & 0xFF), (byte) (nodeId & 0xFF)
            };
            byte[] resp = request(req, 3500);
            if (resp.length <= 2) break;
            int echoed = ((resp[0] & 0xFF) << 8) | (resp[1] & 0xFF);
            if (echoed != page) {
                throw new EpSysExProtocol.SysExException("Neočekivana LIST stranica " + echoed);
            }
            int off = 2;
            while (off + 7 <= resp.length) {
                int id = ((resp[off] & 0xFF) << 8) | (resp[off + 1] & 0xFF);
                int flags = resp[off + 2] & 0xFF;
                int size = ((resp[off + 3] & 0xFF) << 24) | ((resp[off + 4] & 0xFF) << 16)
                        | ((resp[off + 5] & 0xFF) << 8) | (resp[off + 6] & 0xFF);
                int nameStart = off + 7;
                int nameEnd = nameStart;
                while (nameEnd < resp.length && resp[nameEnd] != 0) nameEnd++;
                String name = new String(resp, nameStart, nameEnd - nameStart, StandardCharsets.UTF_8);
                nodes.add(new SampleSlot(id, flags, size, name));
                off = nameEnd + 1;
            }
            page++;
        }
        return nodes;
    }

    private JSONObject getMetadataRaw(int fid, String key) throws IOException, EpSysExProtocol.SysExException {
        StringBuilder sb = new StringBuilder();
        int page = 0;
        while (page < 32) {
            ByteArrayOutputStream req = new ByteArrayOutputStream(32);
            req.write(0x07);
            req.write(0x02);
            req.write((fid >> 8) & 0xFF);
            req.write(fid & 0xFF);
            req.write((page >> 8) & 0xFF);
            req.write(page & 0xFF);
            if (key != null && !key.isEmpty()) {
                req.write(key.getBytes(StandardCharsets.UTF_8));
                req.write(0);
            }
            byte[] resp = request(req.toByteArray(), 3500);
            if (resp.length <= 2) break;
            int end = resp.length;
            for (int i = 2; i < resp.length; i++) {
                if (resp[i] == 0) { end = i; break; }
            }
            sb.append(new String(resp, 2, end - 2, StandardCharsets.UTF_8));
            if (resp[resp.length - 1] == 0) break;
            page++;
        }
        String text = sb.toString().trim();
        if (text.isEmpty()) return new JSONObject();
        try {
            return new JSONObject(text);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void setMetadataRaw(int fid, JSONObject json) throws IOException, EpSysExProtocol.SysExException {
        byte[] encoded = json.toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream req = new ByteArrayOutputStream(encoded.length + 6);
        req.write(0x07);
        req.write(0x01);
        req.write((fid >> 8) & 0xFF);
        req.write(fid & 0xFF);
        req.write(encoded);
        req.write(0);
        request(req.toByteArray(), 4000);
    }

    private byte[] readFileRaw(int fid, ProgressListener prog) throws IOException, EpSysExProtocol.SysExException {
        byte[] openReq = new byte[] {
                0x03, 0x00,
                (byte) ((fid >> 8) & 0xFF), (byte) (fid & 0xFF),
                0, 0, 0, 0
        };
        byte[] openResp = request(openReq, 4000);
        if (openResp.length < 7) {
            throw new EpSysExProtocol.SysExException("Neispravan GET open odgovor za fid " + fid);
        }
        int size = ((openResp[3] & 0xFF) << 24) | ((openResp[4] & 0xFF) << 16)
                | ((openResp[5] & 0xFF) << 8) | (openResp[6] & 0xFF);

        int pageCount = (size + EpSysExProtocol.GET_PAGE_BYTES - 1) / EpSysExProtocol.GET_PAGE_BYTES;
        ByteArrayOutputStream data = new ByteArrayOutputStream(Math.max(1024, size));
        for (int page = 0; page < pageCount; page++) {
            byte[] pageResp = request(new byte[] {
                    0x03, 0x01, (byte) ((page >> 8) & 0xFF), (byte) (page & 0xFF)
            }, 4000);
            if (pageResp.length < 2) {
                throw new EpSysExProtocol.SysExException("Kratka stranica " + page);
            }
            int echoed = ((pageResp[0] & 0xFF) << 8) | (pageResp[1] & 0xFF);
            if (echoed != page) {
                throw new EpSysExProtocol.SysExException("Pogrešna stranica " + echoed + " (očekivano " + page + ")");
            }
            data.write(pageResp, 2, pageResp.length - 2);
            if (prog != null && (page % 8 == 0 || page == pageCount - 1)) {
                prog.onProgress(Math.min(data.size(), size), size, "Preuzimanje...");
            }
            if (data.size() >= size) break;
            try { Thread.sleep(4); } catch (InterruptedException ignored) {}
        }

        byte[] full = data.toByteArray();
        if (full.length > size) {
            byte[] trimmed = new byte[size];
            System.arraycopy(full, 0, trimmed, 0, size);
            return trimmed;
        }
        return full;
    }

    private void writeFileRaw(int fid, byte[] data, int parentId, String name, int flags,
                              ProgressListener prog) throws IOException, EpSysExProtocol.SysExException {
        int chunkSize = fileInit();
        int payloadBytes = EpSysExProtocol.calculatePutPayloadBytes(chunkSize);

        ByteArrayOutputStream putInit = new ByteArrayOutputStream(64);
        putInit.write(0x02);
        putInit.write(0x00);
        putInit.write(flags & 0xFF);
        putInit.write((fid >> 8) & 0xFF);
        putInit.write(fid & 0xFF);
        putInit.write((parentId >> 8) & 0xFF);
        putInit.write(parentId & 0xFF);
        putInit.write((data.length >> 24) & 0xFF);
        putInit.write((data.length >> 16) & 0xFF);
        putInit.write((data.length >> 8) & 0xFF);
        putInit.write(data.length & 0xFF);
        putInit.write(name.getBytes(StandardCharsets.US_ASCII));
        putInit.write(0);
        request(putInit.toByteArray(), 15000);

        int page = 0;
        int off = 0;
        while (off < data.length) {
            int len = Math.min(payloadBytes, data.length - off);
            byte[] req = new byte[4 + len];
            req[0] = 0x02;
            req[1] = 0x01;
            req[2] = (byte) ((page >> 8) & 0xFF);
            req[3] = (byte) (page & 0xFF);
            System.arraycopy(data, off, req, 4, len);
            request(req, 15000);
            off += len;
            page++;
            if (prog != null && (page % 6 == 0 || off >= data.length)) {
                prog.onProgress(off, data.length, "Slanje na EP-133...");
            }
        }

        // Empty page signals EOF
        request(new byte[] { 0x02, 0x01, (byte) ((page >> 8) & 0xFF), (byte) (page & 0xFF) }, 15000);
        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
        fileInit();
    }

    // ---- Public synchronized high-level operations ----

    public List<SampleSlot> listSounds() throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            List<SampleSlot> raw = listNodesRaw(EpSysExProtocol.SOUNDS_NODE_ID);
            List<SampleSlot> filtered = new ArrayList<>();
            for (SampleSlot s : raw) {
                if (s.slot >= 1 && s.slot <= 999) filtered.add(s);
            }
            Collections.sort(filtered, Comparator.comparingInt(a -> a.slot));
            return filtered;
        }
    }

    public JSONObject getSampleMetadata(int slot) throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            return getMetadataRaw(slot, null);
        }
    }

    public void auditionSound(int slot) throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            request(new byte[] { 0x05, 0x01, (byte) ((slot >> 8) & 0xFF), (byte) (slot & 0xFF) }, 3500);
        }
    }

    public byte[] downloadSoundPcm(int slot, ProgressListener prog) throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            return readFileRaw(slot, prog);
        }
    }

    public void uploadSoundPcm(int slot, byte[] pcmS16Le, String displayName, int sampleRate, int channels,
                               ProgressListener prog) throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            String cleanName = sanitizeName(displayName, slot);
            String nodeName = String.format("%03d.pcm", slot);
            writeFileRaw(slot, pcmS16Le, EpSysExProtocol.SOUNDS_NODE_ID, nodeName,
                    EpSysExProtocol.SOUND_CREATE_FLAGS, prog);

            try {
                JSONObject meta = new JSONObject();
                meta.put("samplerate", sampleRate);
                meta.put("channels", channels);
                meta.put("format", "s16");
                meta.put("name", cleanName);
                setMetadataRaw(slot, meta);
            } catch (Exception e) {
                throw new EpSysExProtocol.SysExException("Greška pri upisu metapodataka: " + e.getMessage());
            }
        }
    }

    public void deleteSound(int slot) throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            // Verified 3-byte DELETE opcode: 0x06 <fid_hi> <fid_lo>
            request(new byte[] { 0x06, (byte) ((slot >> 8) & 0xFF), (byte) (slot & 0xFF) }, 10000);
        }
    }

    public List<ProjectEntry> listProjects() throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            List<SampleSlot> nodes = listNodesRaw(EpSysExProtocol.PROJECTS_NODE_ID);
            List<ProjectEntry> out = new ArrayList<>();
            for (SampleSlot n : nodes) {
                if (n.slot >= 3000 && ((n.slot - 3000) % 1000 == 0)) {
                    int pNum = ((n.slot - 3000) / 1000) + 1;
                    if (pNum >= 1 && pNum <= 9) {
                        out.add(new ProjectEntry(pNum, n.slot, n.byteSize, n.name));
                    }
                }
            }
            Collections.sort(out, Comparator.comparingInt(a -> a.projectNumber));
            return out;
        }
    }

    public byte[] readProjectTar(int projectNumber, ProgressListener prog)
            throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            fileInit();
            return readFileRaw(EpSysExProtocol.projectFid(projectNumber), prog);
        }
    }

    public void writeProjectTarAndReload(int projectNumber, byte[] tarBytes, ProgressListener prog)
            throws IOException, EpSysExProtocol.SysExException {
        synchronized (fileLock) {
            int fid = EpSysExProtocol.projectFid(projectNumber);
            String name = String.format("%02d", projectNumber);
            writeFileRaw(fid, tarBytes, EpSysExProtocol.PROJECTS_NODE_ID, name,
                    EpSysExProtocol.PROJECT_CREATE_FLAGS, prog);

            // Activation dance: cycle active project away and back so EP-133 reloads from flash
            int altFid = (projectNumber == 1) ? EpSysExProtocol.projectFid(2) : EpSysExProtocol.projectFid(1);
            try {
                JSONObject jAlt = new JSONObject();
                jAlt.put("active", altFid);
                setMetadataRaw(EpSysExProtocol.PROJECTS_NODE_ID, jAlt);
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}

                JSONObject jTarget = new JSONObject();
                jTarget.put("active", fid);
                setMetadataRaw(EpSysExProtocol.PROJECTS_NODE_ID, jTarget);
            } catch (Exception ignored) {
                // Non-fatal if alternate project slot is empty
            }
        }
    }

    private static String sanitizeName(String raw, int slot) {
        if (raw == null || raw.trim().isEmpty()) return String.format("SMP_%03d", slot);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < 20; i++) {
            char c = raw.charAt(i);
            if (c >= 32 && c <= 126 && c != '"' && c != '\\') sb.append(c);
        }
        String res = sb.toString().trim();
        return res.isEmpty() ? String.format("SMP_%03d", slot) : res;
    }
}
