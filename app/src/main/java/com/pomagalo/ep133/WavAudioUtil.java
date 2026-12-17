package com.pomagalo.ep133;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Pure-Java WAV/PCM audio utilities for Teenage Engineering EP-133 K.O. II:
 *  - Reads 8/16/24-bit PCM WAV files (mono or stereo)
 *  - Converts stereo->mono, trims [start..end], resamples linearly to 46,875 Hz s16 LE
 *  - Encodes EP-133 raw s16 LE PCM back into a standard playable WAV file
 *  - Computes compact waveform peak arrays for fast touch UI rendering
 */
public final class WavAudioUtil {

    public static final class DecodedAudio {
        public final short[] samples; // interleaved
        public final int sampleRate;
        public final int channels;

        public DecodedAudio(short[] samples, int sampleRate, int channels) {
            this.samples = samples;
            this.sampleRate = sampleRate;
            this.channels = channels;
        }

        public int frameCount() {
            return channels > 0 ? samples.length / channels : 0;
        }

        public float durationSec() {
            return sampleRate > 0 ? (float) frameCount() / sampleRate : 0f;
        }
    }

    public static DecodedAudio parseWav(byte[] wav) throws IOException {
        if (wav == null || wav.length < 44) throw new IOException("Neispravna WAV datoteka (prekratka).");
        if (wav[0] != 'R' || wav[1] != 'I' || wav[2] != 'F' || wav[3] != 'F' ||
            wav[8] != 'W' || wav[9] != 'A' || wav[10] != 'V' || wav[11] != 'E') {
            throw new IOException("Datoteka nije valjani RIFF/WAVE format.");
        }

        int audioFmt = 0, channels = 0, sampleRate = 0, bitsPerSample = 0;
        int dataOff = -1, dataLen = 0;

        int pos = 12;
        while (pos + 8 <= wav.length) {
            int id = readBe32(wav, pos);
            int chunkLen = readLe32(wav, pos + 4);
            pos += 8;
            if (chunkLen < 0 || pos + chunkLen > wav.length) {
                chunkLen = Math.max(0, Math.min(chunkLen, wav.length - pos));
            }
            if (id == 0x666D7420) { // "fmt "
                if (chunkLen < 16) throw new IOException("Neispravan fmt chunk.");
                audioFmt = readLe16(wav, pos);
                channels = readLe16(wav, pos + 2);
                sampleRate = readLe32(wav, pos + 4);
                bitsPerSample = readLe16(wav, pos + 14);
            } else if (id == 0x64617461) { // "data"
                dataOff = pos;
                dataLen = chunkLen;
                break;
            }
            pos += chunkLen + (chunkLen & 1);
        }

        if (audioFmt != 1 || dataOff < 0 || channels < 1 || channels > 2 || sampleRate <= 0) {
            throw new IOException("Podržani su samo nekomprimirani PCM WAV (mono/stereo).");
        }

        int bytesPerSample = bitsPerSample / 8;
        if (bytesPerSample != 1 && bytesPerSample != 2 && bytesPerSample != 3) {
            throw new IOException("Podržani su 8, 16 ili 24-bitni WAV fajlovi.");
        }

        int totalSamples = dataLen / bytesPerSample;
        short[] out = new short[totalSamples];
        int p = dataOff;
        for (int i = 0; i < totalSamples; i++) {
            if (bytesPerSample == 1) {
                int u = wav[p++] & 0xFF;
                out[i] = (short) ((u - 128) << 8);
            } else if (bytesPerSample == 2) {
                int lo = wav[p++] & 0xFF;
                int hi = wav[p++];
                out[i] = (short) ((hi << 8) | lo);
            } else {
                p++; // drop lowest 8 bits of 24-bit LE
                int lo = wav[p++] & 0xFF;
                int hi = wav[p++];
                out[i] = (short) ((hi << 8) | lo);
            }
        }
        return new DecodedAudio(out, sampleRate, channels);
    }

    public static DecodedAudio fromRawS16Le(byte[] pcm, int sampleRate, int channels) {
        int n = pcm.length / 2;
        short[] s = new short[n];
        for (int i = 0; i < n; i++) {
            int lo = pcm[i * 2] & 0xFF;
            int hi = pcm[i * 2 + 1];
            s[i] = (short) ((hi << 8) | lo);
        }
        return new DecodedAudio(s, sampleRate > 0 ? sampleRate : EpSysExProtocol.NATIVE_SAMPLE_RATE,
                channels == 2 ? 2 : 1);
    }

    /**
     * Trims [startRatio..endRatio], optionally folds stereo->mono, and resamples
     * to targetRate (typically 46875 Hz for EP-133) as signed 16-bit LE PCM bytes.
     */
    public static byte[] prepareForEp133(DecodedAudio src, float startRatio, float endRatio,
                                         boolean forceMono, int targetRate) {
        int totalFrames = src.frameCount();
        if (totalFrames <= 0) return new byte[0];

        float sR = Math.max(0f, Math.min(0.99f, startRatio));
        float eR = Math.max(sR + 0.005f, Math.min(1f, endRatio));
        int fStart = Math.max(0, Math.min(totalFrames - 1, Math.round(sR * totalFrames)));
        int fEnd = Math.max(fStart + 1, Math.min(totalFrames, Math.round(eR * totalFrames)));
        int inFrames = fEnd - fStart;

        int outCh = (forceMono || src.channels == 1) ? 1 : 2;
        double ratio = (double) src.sampleRate / (double) targetRate;
        int outFrames = Math.max(1, (int) Math.round(inFrames / ratio));

        byte[] pcm = new byte[outFrames * outCh * 2];
        int w = 0;
        for (int i = 0; i < outFrames; i++) {
            double srcPos = fStart + i * ratio;
            int idx0 = Math.min(fEnd - 1, (int) srcPos);
            int idx1 = Math.min(fEnd - 1, idx0 + 1);
            double frac = srcPos - idx0;

            if (outCh == 1) {
                double v0 = sampleMonoAt(src, idx0);
                double v1 = sampleMonoAt(src, idx1);
                short s = clampShort(Math.round(v0 + (v1 - v0) * frac));
                pcm[w++] = (byte) (s & 0xFF);
                pcm[w++] = (byte) ((s >> 8) & 0xFF);
            } else {
                for (int ch = 0; ch < 2; ch++) {
                    double v0 = src.samples[idx0 * 2 + ch];
                    double v1 = src.samples[idx1 * 2 + ch];
                    short s = clampShort(Math.round(v0 + (v1 - v0) * frac));
                    pcm[w++] = (byte) (s & 0xFF);
                    pcm[w++] = (byte) ((s >> 8) & 0xFF);
                }
            }
        }
        return pcm;
    }

    public static byte[] encodeWav(byte[] pcmS16Le, int sampleRate, int channels) {
        int ch = channels == 2 ? 2 : 1;
        int sr = sampleRate > 0 ? sampleRate : EpSysExProtocol.NATIVE_SAMPLE_RATE;
        int byteRate = sr * ch * 2;
        int blockAlign = ch * 2;
        int dataSize = pcmS16Le.length;

        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + dataSize);
        writeAscii(out, "RIFF");
        writeLe32(out, 36 + dataSize);
        writeAscii(out, "WAVE");
        writeAscii(out, "fmt ");
        writeLe32(out, 16);
        writeLe16(out, 1); // PCM
        writeLe16(out, ch);
        writeLe32(out, sr);
        writeLe32(out, byteRate);
        writeLe16(out, blockAlign);
        writeLe16(out, 16);
        writeAscii(out, "data");
        writeLe32(out, dataSize);
        out.write(pcmS16Le, 0, dataSize);
        return out.toByteArray();
    }

    public static float[] computePeaks(DecodedAudio audio, int bins) {
        float[] peaks = new float[bins];
        int frames = audio.frameCount();
        if (frames <= 0 || bins <= 0) return peaks;

        for (int b = 0; b < bins; b++) {
            int f0 = (int) ((long) b * frames / bins);
            int f1 = Math.max(f0 + 1, (int) ((long) (b + 1) * frames / bins));
            int step = Math.max(1, (f1 - f0) / 32);
            int maxAbs = 0;
            for (int f = f0; f < f1; f += step) {
                int v = Math.abs((int) sampleMonoAt(audio, f));
                if (v > maxAbs) maxAbs = v;
            }
            peaks[b] = Math.min(1f, maxAbs / 32768f);
        }
        return peaks;
    }

    private static double sampleMonoAt(DecodedAudio a, int frame) {
        if (a.channels == 1) return a.samples[frame];
        return 0.5 * (a.samples[frame * 2] + a.samples[frame * 2 + 1]);
    }

    private static short clampShort(long v) {
        if (v > 32767) return 32767;
        if (v < -32768) return -32768;
        return (short) v;
    }

    private static int readLe16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static int readLe32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
                | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static int readBe32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void writeAscii(ByteArrayOutputStream o, String s) {
        for (int i = 0; i < s.length(); i++) o.write(s.charAt(i));
    }

    private static void writeLe16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
        o.write((v >> 16) & 0xFF);
        o.write((v >> 24) & 0xFF);
    }
}
