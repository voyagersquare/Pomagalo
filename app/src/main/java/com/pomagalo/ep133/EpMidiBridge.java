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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native Android USB-MIDI bridge for Teenage Engineering EP-133 K.O. II.
 *  - Auto-connects via MidiManager when plugged into USB-C OTG (no root/drivers).
 *  - Reassembles multi-chunk SysEx messages cleanly (F0 ... F7).
 *  - Sends low-latency real-time MIDI notes, CCs, Transport (Start/Stop), and 24 PPQN Clock.
 */
public final class EpMidiBridge {

    public interface ConnectionListener {
        void onConnectionChanged(boolean connected, String deviceName);
    }

    private final MidiManager midiManager;
    private final ConnectionListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final BlockingQueue<byte[]> sysexInbox = new LinkedBlockingQueue<>();

    private MidiManager.DeviceCallback devCallback;
    private volatile MidiDevice midiDevice;
    private volatile MidiInputPort inputPort;   // Android sends TO EP-133
    private volatile MidiOutputPort outputPort; // Android receives FROM EP-133
    private volatile String connectedName = "";

    private final ByteArrayOutputStream sysexAcc = new ByteArrayOutputStream(1024);
    private boolean inSysEx = false;

    // Built-in 24 PPQN MIDI Clock generator
    private final AtomicBoolean clockRunning = new AtomicBoolean(false);
    private volatile int clockBpm = 120;
    private Thread clockThread;

    public EpMidiBridge(Context context, ConnectionListener listener) {
        this.midiManager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
        this.listener = listener;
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
        if (midiManager == null || isConnected()) return;
        //noinspection deprecation
        MidiDeviceInfo[] devices = midiManager.getDevices();
        if (devices == null) return;

        // First pass: prefer EP-133 / KO II / Teenage Engineering
        for (MidiDeviceInfo info : devices) {
            if (isPreferredEpDevice(info)) {
                tryConnect(info);
                return;
            }
        }
        // Second pass: fall back to any USB MIDI device with both in & out ports
        for (MidiDeviceInfo info : devices) {
            if (info.getType() == MidiDeviceInfo.TYPE_USB &&
                info.getInputPortCount() > 0 && info.getOutputPortCount() > 0) {
                tryConnect(info);
                return;
            }
        }
    }

    private static boolean isPreferredEpDevice(MidiDeviceInfo info) {
        String name = describeDevice(info).toLowerCase();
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
            outP.connect(new MidiReceiver() {
                @Override
                public void onSend(byte[] msg, int offset, int count, long timestamp) {
                    onIncomingBytes(msg, offset, count);
                }
            });
            midiDevice = device;
            inputPort = inP;
            outputPort = outP;
            connectedName = label;
            notifyConnection(true, label);
        }, mainHandler);
    }

    private void onIncomingBytes(byte[] data, int offset, int count) {
        synchronized (sysexAcc) {
            for (int i = 0; i < count; i++) {
                int b = data[offset + i] & 0xFF;
                if (b >= 0xF8) continue; // real-time bytes can interleave anywhere
                if (b == 0xF0) {
                    sysexAcc.reset();
                    sysexAcc.write(0xF0);
                    inSysEx = true;
                } else if (inSysEx) {
                    if (b == 0xF7) {
                        sysexAcc.write(0xF7);
                        inSysEx = false;
                        sysexInbox.offer(sysexAcc.toByteArray());
                        sysexAcc.reset();
                    } else if ((b & 0x80) != 0) {
                        // Interrupted by another status byte
                        inSysEx = false;
                        sysexAcc.reset();
                    } else {
                        sysexAcc.write(b);
                    }
                }
            }
        }
    }

    public void stop() {
        stopClock();
        if (midiManager != null && devCallback != null) {
            try { midiManager.unregisterDeviceCallback(devCallback); } catch (Exception ignored) {}
            devCallback = null;
        }
        disconnectInternal();
    }

    private void disconnectInternal() {
        stopClock();
        MidiInputPort inP = inputPort;
        MidiOutputPort outP = outputPort;
        MidiDevice dev = midiDevice;
        inputPort = null;
        outputPort = null;
        midiDevice = null;
        connectedName = "";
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

    public void drainSysEx() {
        sysexInbox.clear();
    }

    public byte[] pollSysEx(long timeoutMs) throws InterruptedException {
        return sysexInbox.poll(timeoutMs, TimeUnit.MILLISECONDS);
    }

    public synchronized void sendRaw(byte[] bytes) throws IOException {
        MidiInputPort port = inputPort;
        if (port == null) throw new IOException("EP-133 nije spojen putem USB-C.");
        // Send in safe chunks if large SysEx (Android MidiInputPort handles up to ~1024B reliably)
        int maxChunk = 256;
        if (bytes.length <= maxChunk) {
            port.send(bytes, 0, bytes.length);
        } else {
            for (int off = 0; off < bytes.length; off += maxChunk) {
                int len = Math.min(maxChunk, bytes.length - off);
                port.send(bytes, off, len);
            }
        }
    }

    public void sendNoteOn(int channel0to15, int note, int velocity) {
        sendShort((0x90 | (channel0to15 & 0x0F)), note & 0x7F, velocity & 0x7F);
    }

    public void sendNoteOff(int channel0to15, int note) {
        sendShort((0x80 | (channel0to15 & 0x0F)), note & 0x7F, 0);
    }

    public void sendCc(int channel0to15, int cc, int value) {
        sendShort((0xB0 | (channel0to15 & 0x0F)), cc & 0x7F, value & 0x7F);
    }

    public void sendTransportStart() {
        sendSingle(0xFA);
    }

    public void sendTransportStop() {
        sendSingle(0xFC);
    }

    private void sendShort(int st, int d1, int d2) {
        try {
            sendRaw(new byte[] { (byte) st, (byte) d1, (byte) d2 });
        } catch (Exception ignored) {}
    }

    private void sendSingle(int b) {
        try {
            sendRaw(new byte[] { (byte) b });
        } catch (Exception ignored) {}
    }

    public void setClockBpm(int bpm) {
        this.clockBpm = Math.max(40, Math.min(240, bpm));
    }

    public int getClockBpm() {
        return clockBpm;
    }

    public boolean isClockRunning() {
        return clockRunning.get();
    }

    public void startClockAndPlay() {
        sendTransportStart();
        if (clockRunning.compareAndSet(false, true)) {
            clockThread = new Thread(() -> {
                long nextNs = System.nanoTime();
                while (clockRunning.get() && isConnected()) {
                    sendSingle(0xF8);
                    long periodNs = Math.round(60_000_000_000.0 / (clockBpm * 24.0));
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
                }
            }, "ep133-clock");
            clockThread.setDaemon(true);
            clockThread.start();
        }
    }

    public void stopClock() {
        if (clockRunning.compareAndSet(true, false)) {
            if (clockThread != null) clockThread.interrupt();
        }
        if (isConnected()) sendTransportStop();
    }
}
