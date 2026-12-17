package com.pomagalo.ep133;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bidirectional Android USB-MIDI bridge for Teenage Engineering EP-133 K.O. II.
 *  - Auto-connects via MidiManager when plugged into USB-C OTG (no root/drivers).
 *  - Parses ALL incoming MIDI traffic (Notes, CCs, SPP, Start/Continue/Stop, 24 PPQN Clock, SysEx).
 *  - Continuous 24 PPQN MIDI Master Clock (App Master) + Auto-detect EP-133 Clock Out (102).
 *  - Pauses outgoing MIDI clock automatically during SysEx file transfers.
 */
public final class EpMidiBridge {

    public enum ClockMode {
        AUTO,       // Follows EP-133 clock (102) if arriving; otherwise sends App 24 PPQN clock (for 101)
        APP_MASTER, // Always sends continuous 24 PPQN clock from App (requires EP-133 code 101)
        KO2_SLAVE   // Never sends clock; displays live BPM & transport from EP-133 (requires EP-133 code 102)
    }

    public interface Listener {
        void onConnectionChanged(boolean connected, String deviceName);
        void onIncomingNote(int channel0to15, int note, int velocity, boolean pressed);
        void onIncomingCc(int channel0to15, int cc, int value);
        void onTransportChanged(boolean playing, String source);
        void onClockStateChanged(double liveBpm, boolean fromKo2);
        void onMidiMonitor(String direction, String summary);
    }

    private final MidiManager midiManager;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final BlockingQueue<byte[]> sysexInbox = new LinkedBlockingQueue<>();

    private MidiManager.DeviceCallback devCallback;
    private volatile MidiDevice midiDevice;
    private volatile MidiInputPort inputPort;   // Android sends TO EP-133
    private volatile MidiOutputPort outputPort; // Android receives FROM EP-133
    private volatile String connectedName = "";
    private volatile String connectedPortInfo = "";

    private final MidiClockEstimator clockEstimator = new MidiClockEstimator();
    private final MidiStreamParser parser;

    // Clock & Transport state
    private volatile ClockMode clockMode = ClockMode.AUTO;
    private volatile int appBpm = 120;
    private volatile boolean playing = false;
    private volatile boolean ko2ClockDetected = false;
    private final AtomicInteger sysexPauseDepth = new AtomicInteger(0);
    private final AtomicBoolean clockThreadAlive = new AtomicBoolean(false);
    private Thread clockThread;
    private volatile long lastUiBpmNotifyMs = 0;

    // Diagnostics & activity log
    private final AtomicLong rxPackets = new AtomicLong(0);
    private final AtomicLong rxBytes = new AtomicLong(0);
    private final AtomicLong txPackets = new AtomicLong(0);
    private final AtomicLong rxClockTicks = new AtomicLong(0);
    private final Deque<String> recentLog = new ArrayDeque<>(20);
    private volatile String lastError = "";

    public EpMidiBridge(Context context, Listener listener) {
        this.midiManager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
        this.listener = listener;
        this.parser = new MidiStreamParser(new MidiStreamParser.Callback() {
            @Override
            public void onNoteOn(int ch, int note, int vel) {
                String msg = String.format(Locale.US, "Ch%d Note %d (%s) v%d",
                        ch + 1, note, formatKo2Note(note), vel);
                recordLog("IN ", msg);
                if (listener != null) {
                    mainHandler.post(() -> {
                        listener.onIncomingNote(ch, note, vel, true);
                        listener.onMidiMonitor("IN", msg);
                    });
                }
            }

            @Override
            public void onNoteOff(int ch, int note, int vel) {
                if (listener != null) {
                    mainHandler.post(() -> listener.onIncomingNote(ch, note, 0, false));
                }
            }

            @Override
            public void onControlChange(int ch, int cc, int val) {
                // EP-133 sends CC 120 (All Sound Off) on Ch 1..12 right after Stop; keep log clean
                if (cc != 120 || ch == 0) {
                    String msg = String.format(Locale.US, "Ch%d CC%d=%d", ch + 1, cc, val);
                    recordLog("IN ", msg);
                    if (listener != null) {
                        mainHandler.post(() -> {
                            listener.onIncomingCc(ch, cc, val);
                            listener.onMidiMonitor("IN", msg);
                        });
                    }
                } else if (listener != null) {
                    mainHandler.post(() -> listener.onIncomingCc(ch, cc, val));
                }
            }

            @Override
            public void onSongPosition(int pos14) {
                recordLog("IN ", "SPP " + pos14);
            }

            @Override
            public void onClockTick(long timestampNs) {
                rxClockTicks.incrementAndGet();
                double bpm = clockEstimator.onTick(timestampNs);
                ko2ClockDetected = true;
                long nowMs = System.currentTimeMillis();
                if (bpm > 0 && (nowMs - lastUiBpmNotifyMs) >= 180) {
                    lastUiBpmNotifyMs = nowMs;
                    if (listener != null) {
                        mainHandler.post(() -> listener.onClockStateChanged(bpm, true));
                    }
                }
            }

            @Override
            public void onTransportStart() {
                playing = true;
                recordLog("IN ", "START (FA)");
                if (listener != null) {
                    mainHandler.post(() -> {
                        listener.onTransportChanged(true, "KO2");
                        listener.onMidiMonitor("IN", "PLAY (Start FA)");
                    });
                }
            }

            @Override
            public void onTransportContinue() {
                // Measured on EP-133 OS 2.5.1: hardware PLAY sends SPP 0 + Continue (0xFB)!
                playing = true;
                recordLog("IN ", "PLAY / CONTINUE (FB)");
                if (listener != null) {
                    mainHandler.post(() -> {
                        listener.onTransportChanged(true, "KO2");
                        listener.onMidiMonitor("IN", "PLAY (KO2 FB)");
                    });
                }
            }

            @Override
            public void onTransportStop() {
                playing = false;
                recordLog("IN ", "STOP (FC)");
                if (listener != null) {
                    mainHandler.post(() -> {
                        listener.onTransportChanged(false, "KO2");
                        listener.onMidiMonitor("IN", "STOP (KO2 FC)");
                    });
                }
            }

            @Override
            public void onSysEx(byte[] frame) {
                sysexInbox.offer(frame);
                recordLog("IN ", "SysEx (" + frame.length + " B)");
            }
        });
    }

    public static String formatKo2Note(int note) {
        if (note >= 36 && note <= 83) {
            char grp = (char) ('A' + (note - 36) / 12);
            String[] pads = { ".", "0", "ENT", "1", "2", "3", "4", "5", "6", "7", "8", "9" };
            return grp + " " + pads[(note - 36) % 12];
        }
        String[] names = { "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B" };
        return names[note % 12] + (note / 12 - 1);
    }

    public void start() {
        if (midiManager == null) return;
        if (devCallback == null) {
            devCallback = new MidiManager.DeviceCallback() {
                @Override
                public void onDeviceAdded(MidiDeviceInfo device) {
                    if (!isConnected()) tryConnect(device);
                }

                @Override
                public void onDeviceRemoved(MidiDeviceInfo device) {
                    MidiDevice cur = midiDevice;
                    if (cur != null && cur.getInfo().getId() == device.getId()) {
                        disconnectInternal();
                    }
                }
            };
            midiManager.registerDeviceCallback(devCallback, mainHandler);
        }
        scanAndConnect();
    }

    public void scanAndConnect() {
        if (midiManager == null) return;
        if (isConnected()) return;
        //noinspection deprecation
        MidiDeviceInfo[] devices = midiManager.getDevices();
        if (devices == null) return;

        for (MidiDeviceInfo info : devices) {
            if (isPreferredEpDevice(info)) {
                tryConnect(info);
                return;
            }
        }
        for (MidiDeviceInfo info : devices) {
            if (info.getType() == MidiDeviceInfo.TYPE_USB &&
                info.getInputPortCount() > 0 && info.getOutputPortCount() > 0) {
                tryConnect(info);
                return;
            }
        }
    }

    private static boolean isPreferredEpDevice(MidiDeviceInfo info) {
        String name = describeDevice(info).toLowerCase(Locale.US);
        return name.contains("ep-133") || name.contains("ko ii") || name.contains("k.o")
                || name.contains("teenage") || name.contains("ep-40");
    }

    private static String describeDevice(MidiDeviceInfo info) {
        Bundle props = info.getProperties();
        String name = props.getString(MidiDeviceInfo.PROPERTY_NAME);
        String prod = props.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
        String mfg = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER);
        StringBuilder sb = new StringBuilder();
        if (mfg != null && !mfg.isEmpty()) sb.append(mfg).append(" ");
        if (prod != null && !prod.isEmpty()) sb.append(prod);
        else if (name != null && !name.isEmpty()) sb.append(name);
        String s = sb.toString().trim();
        return s.isEmpty() ? ("USB MIDI #" + info.getId()) : s;
    }

    private void tryConnect(MidiDeviceInfo info) {
        if (midiManager == null) return;
        String label = describeDevice(info);
        String pInfo = String.format(Locale.US, "In:%d Out:%d",
                info.getInputPortCount(), info.getOutputPortCount());
        midiManager.openDevice(info, device -> {
            if (device == null) return;
            MidiInputPort inP = device.openInputPort(0);
            MidiOutputPort outP = device.openOutputPort(0);
            if (inP == null || outP == null) {
                try { if (inP != null) inP.close(); } catch (Exception ignored) {}
                try { if (outP != null) outP.close(); } catch (Exception ignored) {}
                try { device.close(); } catch (Exception ignored) {}
                return;
            }
            parser.reset();
            clockEstimator.reset();
            ko2ClockDetected = false;
            playing = false;

            outP.connect(new MidiReceiver() {
                @Override
                public void onSend(byte[] msg, int offset, int count, long timestamp) {
                    rxPackets.incrementAndGet();
                    rxBytes.addAndGet(count);
                    // Use monotonic System.nanoTime() so BPM estimation works reliably
                    // across Android USB-MIDI drivers that report timestamp=0.
                    parser.feed(msg, offset, count, System.nanoTime());
                }
            });
            midiDevice = device;
            inputPort = inP;
            outputPort = outP;
            connectedName = label;
            connectedPortInfo = pInfo;
            recordLog("SYS", "Spojeno: " + label + " (" + pInfo + ")");
            startMasterClockLoop();
            notifyConnection(true, label);
        }, mainHandler);
    }

    public void stop() {
        if (midiManager != null && devCallback != null) {
            try { midiManager.unregisterDeviceCallback(devCallback); } catch (Exception ignored) {}
            devCallback = null;
        }
        disconnectInternal();
    }

    private void disconnectInternal() {
        if (isConnected() && playing) {
            try { sendRaw(new byte[] { (byte) 0xFC }); } catch (Exception ignored) {}
        }
        stopMasterClockLoop();
        MidiInputPort inP = inputPort;
        MidiOutputPort outP = outputPort;
        MidiDevice dev = midiDevice;
        inputPort = null;
        outputPort = null;
        midiDevice = null;
        connectedName = "";
        connectedPortInfo = "";
        playing = false;
        ko2ClockDetected = false;
        parser.reset();
        clockEstimator.reset();
        try { if (inP != null) inP.close(); } catch (Exception ignored) {}
        try { if (outP != null) outP.close(); } catch (Exception ignored) {}
        try { if (dev != null) dev.close(); } catch (Exception ignored) {}
        sysexInbox.clear();
        notifyConnection(false, "");
    }

    private void notifyConnection(boolean connected, String name) {
        if (listener != null) {
            mainHandler.post(() -> listener.onConnectionChanged(connected, name));
        }
    }

    public boolean isConnected() {
        return inputPort != null && outputPort != null;
    }

    public String getDeviceName() {
        return connectedName;
    }

    public boolean isPlaying() {
        return playing;
    }

    public boolean isKo2ClockActive() {
        return clockEstimator.isActive(System.nanoTime());
    }

    public ClockMode getClockMode() {
        return clockMode;
    }

    public void setClockMode(ClockMode mode) {
        this.clockMode = mode;
        recordLog("SYS", "Clock mod: " + mode.name());
        if (listener != null) {
            boolean fromKo2 = (mode == ClockMode.KO2_SLAVE)
                    || (mode == ClockMode.AUTO && isKo2ClockActive());
            double bpm = fromKo2 && clockEstimator.getBpm() > 0 ? clockEstimator.getBpm() : appBpm;
            mainHandler.post(() -> listener.onClockStateChanged(bpm, fromKo2));
        }
    }

    public void setClockBpm(int bpm) {
        this.appBpm = Math.max(40, Math.min(240, bpm));
        // If user manually changes BPM in AUTO mode while no KO2 clock is active,
        // continuous clock loop immediately adopts the new period on the next tick.
        if (listener != null && !shouldFollowKo2Clock()) {
            double b = this.appBpm;
            mainHandler.post(() -> listener.onClockStateChanged(b, false));
        }
    }

    public int getClockBpm() {
        return appBpm;
    }

    public double getEffectiveBpm() {
        if (shouldFollowKo2Clock() && clockEstimator.getBpm() > 0) {
            return clockEstimator.getBpm();
        }
        return appBpm;
    }

    private boolean shouldSendAppClock() {
        if (!isConnected()) return false;
        if (sysexPauseDepth.get() > 0) return false;
        if (clockMode == ClockMode.KO2_SLAVE) return false;
        if (clockMode == ClockMode.APP_MASTER) return true;
        // AUTO mode: send continuous App clock UNLESS EP-133 is actively sending us clock (102)
        return !isKo2ClockActive();
    }

    private boolean shouldFollowKo2Clock() {
        return clockMode == ClockMode.KO2_SLAVE
                || (clockMode == ClockMode.AUTO && isKo2ClockActive());
    }

    /**
     * Temporarily pauses outgoing 0xF8 MIDI Clock ticks during SysEx file operations
     * so clock pulses never stall or interleave with EP-133's SysEx buffer.
     */
    public void setClockPausedForSysEx(boolean paused) {
        if (paused) {
            sysexPauseDepth.incrementAndGet();
        } else {
            int v = sysexPauseDepth.decrementAndGet();
            if (v < 0) sysexPauseDepth.set(0);
        }
    }

    private void startMasterClockLoop() {
        if (!clockThreadAlive.compareAndSet(false, true)) return;
        clockThread = new Thread(() -> {
            // Brief 350 ms listen window on connect so AUTO mode detects EP-133 Clock Out (102)
            // before sending any 0xF8 of our own.
            try { Thread.sleep(350); } catch (InterruptedException e) { return; }

            long nextNs = System.nanoTime();
            boolean prevKo2Active = false;
            while (clockThreadAlive.get() && isConnected()) {
                boolean ko2Now = isKo2ClockActive();
                if (ko2Now != prevKo2Active) {
                    prevKo2Active = ko2Now;
                    if (!ko2Now && listener != null && clockMode == ClockMode.AUTO) {
                        double b = appBpm;
                        mainHandler.post(() -> listener.onClockStateChanged(b, false));
                    }
                }

                if (shouldSendAppClock()) {
                    try {
                        sendRawQuiet(new byte[] { (byte) 0xF8 });
                    } catch (Exception ignored) {}
                    long periodNs = Math.round(60_000_000_000.0 / (appBpm * 24.0));
                    nextNs += periodNs;
                    long waitNs = nextNs - System.nanoTime();
                    if (waitNs > 1_000_000L) {
                        try {
                            Thread.sleep(waitNs / 1_000_000L, (int) (waitNs % 1_000_000L));
                        } catch (InterruptedException e) {
                            break;
                        }
                    } else if (waitNs < -50_000_000L) {
                        nextNs = System.nanoTime();
                    }
                } else {
                    nextNs = System.nanoTime();
                    try {
                        Thread.sleep(40);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
        }, "ep133-master-clock");
        clockThread.setDaemon(true);
        clockThread.start();
    }

    private void stopMasterClockLoop() {
        if (clockThreadAlive.compareAndSet(true, false)) {
            Thread t = clockThread;
            clockThread = null;
            if (t != null) {
                t.interrupt();
                try { t.join(200); } catch (InterruptedException ignored) {}
            }
        }
    }

    public void drainSysEx() {
        sysexInbox.clear();
    }

    public byte[] pollSysEx(long timeoutMs) throws InterruptedException {
        return sysexInbox.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public synchronized void sendRaw(byte[] bytes) throws IOException {
        sendRawInternal(bytes, true);
    }

    private synchronized void sendRawQuiet(byte[] bytes) throws IOException {
        sendRawInternal(bytes, false);
    }

    private void sendRawInternal(byte[] bytes, boolean countPacket) throws IOException {
        MidiInputPort port = inputPort;
        if (port == null) throw new IOException("EP-133 nije spojen putem USB-C.");
        try {
            // Android MidiInputPort reliably handles single buffers up to ~1000 bytes;
            // avoid splitting typical EP-133 SysEx frames (<= 512 bytes) mid-message.
            int maxChunk = 1000;
            if (bytes.length <= maxChunk) {
                port.send(bytes, 0, bytes.length);
            } else {
                for (int off = 0; off < bytes.length; off += maxChunk) {
                    int len = Math.min(maxChunk, bytes.length - off);
                    port.send(bytes, off, len);
                }
            }
            if (countPacket) txPackets.incrementAndGet();
        } catch (IOException e) {
            lastError = e.getMessage() != null ? e.getMessage() : e.toString();
            recordLog("ERR", lastError);
            throw e;
        }
    }

    public void sendNoteOn(int channel0to15, int note, int velocity) {
        int ch = channel0to15 & 0x0F;
        int n = note & 0x7F;
        int v = velocity & 0x7F;
        sendShort(0x90 | ch, n, v);
        String msg = String.format(Locale.US, "Ch%d Note %d (%s) v%d", ch + 1, n, formatKo2Note(n), v);
        recordLog("OUT", msg);
        if (listener != null) {
            mainHandler.post(() -> listener.onMidiMonitor("OUT", msg));
        }
    }

    public void sendNoteOff(int channel0to15, int note) {
        sendShort(0x80 | (channel0to15 & 0x0F), note & 0x7F, 0);
    }

    public void sendCc(int channel0to15, int cc, int value) {
        int ch = channel0to15 & 0x0F;
        int c = cc & 0x7F;
        int v = value & 0x7F;
        sendShort(0xB0 | ch, c, v);
        if (listener != null) {
            String msg = String.format(Locale.US, "Ch%d CC%d=%d", ch + 1, c, v);
            mainHandler.post(() -> listener.onMidiMonitor("OUT", msg));
        }
    }

    /**
     * Starts EP-133 playback cleanly: sends Song Position Pointer 0 (F2 00 00) + MIDI Start (FA).
     * Continuous 24 PPQN clock ticks keep running smoothly before and after.
     */
    public synchronized void sendPlay() {
        try {
            // Send SPP 0 + Start cleanly under send lock (no 0xF8 can interleave)
            sendRawInternal(new byte[] { (byte) 0xF2, 0x00, 0x00 }, true);
            sendRawInternal(new byte[] { (byte) 0xFA }, true);
            playing = true;
            recordLog("OUT", "PLAY (F2 00 00 + FA)");
            if (listener != null) {
                mainHandler.post(() -> {
                    listener.onTransportChanged(true, "App");
                    listener.onMidiMonitor("OUT", "PLAY (FA)");
                });
            }
        } catch (Exception e) {
            notifySendError(e);
        }
    }

    /**
     * Always sends MIDI Stop (0xFC) unconditionally — regardless of internal playing state.
     * When sendAllSoundOff is true (e.g. second tap on STOP), also sends CC 120 (All Sound Off)
     * and CC 123 (All Notes Off) to silence any held/ringing voices.
     */
    public synchronized void sendStop(int activeChannel, boolean sendAllSoundOff) {
        try {
            sendRawInternal(new byte[] { (byte) 0xFC }, true);
            // Reset held notes on active channel; on double-stop panic silence all channels
            if (sendAllSoundOff) {
                for (int ch = 0; ch < 16; ch++) {
                    sendRawInternal(new byte[] { (byte) (0xB0 | ch), 120, 0 }, false);
                    sendRawInternal(new byte[] { (byte) (0xB0 | ch), 123, 0 }, false);
                }
            } else {
                int ch = activeChannel & 0x0F;
                sendRawInternal(new byte[] { (byte) (0xB0 | ch), 123, 0 }, false);
            }
            playing = false;
            String label = sendAllSoundOff ? "STOP + PANIC (FC + CC120)" : "STOP (FC)";
            recordLog("OUT", label);
            if (listener != null) {
                mainHandler.post(() -> {
                    listener.onTransportChanged(false, "App");
                    listener.onMidiMonitor("OUT", label);
                });
            }
        } catch (Exception e) {
            notifySendError(e);
        }
    }

    private void sendShort(int st, int d1, int d2) {
        try {
            sendRaw(new byte[] { (byte) st, (byte) d1, (byte) d2 });
        } catch (Exception e) {
            notifySendError(e);
        }
    }

    private void notifySendError(Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : "MIDI greška";
        if (listener != null) {
            mainHandler.post(() -> listener.onMidiMonitor("ERR", msg));
        }
    }

    /**
     * Sends Universal MIDI Device Identity Request (F0 7E 7F 06 01 F7) to verify bidirectional
     * SysEx communication with the EP-133 and read its firmware version.
     */
    public String queryDeviceIdentity(long timeoutMs) throws IOException {
        if (!isConnected()) throw new IOException("EP-133 nije spojen putem USB-C.");
        setClockPausedForSysEx(true);
        try {
            drainSysEx();
            sendRaw(new byte[] { (byte) 0xF0, 0x7E, 0x7F, 0x06, 0x01, (byte) 0xF7 });
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                long rem = deadline - System.currentTimeMillis();
                byte[] frame;
                try {
                    frame = pollSysEx(rem);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (frame == null) break;
                if (frame.length >= 15
                        && (frame[1] & 0xFF) == 0x7E
                        && (frame[3] & 0xFF) == 0x06
                        && (frame[4] & 0xFF) == 0x02) {
                    boolean isTe = (frame[5] == 0x00 && frame[6] == 0x20 && frame[7] == 0x76);
                    int fam = (frame[8] & 0x7F) | ((frame[9] & 0x7F) << 7);
                    int mem = (frame[10] & 0x7F) | ((frame[11] & 0x7F) << 7);
                    int v1 = frame[12] & 0x7F;
                    int v2 = frame[13] & 0x7F;
                    int v3 = frame.length > 15 ? (frame[14] & 0x7F) : 0;
                    int v4 = frame.length > 16 ? (frame[15] & 0x7F) : 0;
                    String mfg = isTe ? "Teenage Engineering" : "MIDI uređaj";
                    return String.format(Locale.US, "%s (fam 0x%X, model 0x%X) · FW %d.%d.%d.%d",
                            mfg, fam, mem, v1, v2, v3, v4);
                }
            }
            return "Nema SysEx odgovora (provjeri kabel i zatvori druge MIDI aplikacije).";
        } finally {
            setClockPausedForSysEx(false);
        }
    }

    private void recordLog(String dir, String msg) {
        synchronized (recentLog) {
            if (recentLog.size() >= 14) recentLog.removeFirst();
            recentLog.addLast(dir + " · " + msg);
        }
    }

    public String getDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Uređaj: ").append(isConnected() ? (connectedName + " (" + connectedPortInfo + ")") : "Nije spojen").append("\n");
        sb.append("Clock mod: ").append(clockMode.name());
        if (isKo2ClockActive()) {
            sb.append(String.format(Locale.US, " · Primam KO2 clock (%.1f BPM)", clockEstimator.getBpm()));
        } else {
            sb.append(" · App šalje ").append(appBpm).append(" BPM");
        }
        sb.append("\n");
        sb.append(String.format(Locale.US, "Promet: RX %d paketa (%d B, %d clock) · TX %d paketa\n",
                rxPackets.get(), rxBytes.get(), rxClockTicks.get(), txPackets.get()));
        if (!lastError.isEmpty()) {
            sb.append("Zadnja greška: ").append(lastError).append("\n");
        }

        if (midiManager != null) {
            //noinspection deprecation
            MidiDeviceInfo[] devs = midiManager.getDevices();
            if (devs != null && devs.length > 0) {
                sb.append("\nUSB MIDI uređaji:\n");
                for (MidiDeviceInfo d : devs) {
                    sb.append(" • ").append(describeDevice(d))
                      .append(" [in:").append(d.getInputPortCount())
                      .append(" out:").append(d.getOutputPortCount()).append("]\n");
                }
            }
        }

        List<String> copy;
        synchronized (recentLog) {
            copy = new ArrayList<>(recentLog);
        }
        if (!copy.isEmpty()) {
            sb.append("\nZadnje MIDI poruke:\n");
            for (int i = copy.size() - 1; i >= 0; i--) {
                sb.append("  ").append(copy.get(i)).append("\n");
            }
        }
        return sb.toString().trim();
    }
}
