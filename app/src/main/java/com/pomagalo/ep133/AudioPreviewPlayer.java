package com.pomagalo.ep133;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

/**
 * Plays raw 16-bit LE PCM samples locally on the Android device for quick auditioning.
 */
public final class AudioPreviewPlayer {

    private AudioTrack track;

    public synchronized void play(byte[] pcmS16Le, int sampleRate, int channels) {
        stop();
        if (pcmS16Le == null || pcmS16Le.length < 4) return;
        try {
            int sr = sampleRate > 0 ? sampleRate : EpSysExProtocol.NATIVE_SAMPLE_RATE;
            int chMask = (channels == 2) ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            int minBuf = AudioTrack.getMinBufferSize(sr, chMask, AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf, pcmS16Le.length);

            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setChannelMask(chMask)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(bufSize)
                    .build();

            t.write(pcmS16Le, 0, pcmS16Le.length);
            t.play();
            this.track = t;
        } catch (Exception ignored) {
            stop();
        }
    }

    public synchronized void stop() {
        if (track != null) {
            try { track.stop(); } catch (Exception ignored) {}
            try { track.release(); } catch (Exception ignored) {}
            track = null;
        }
    }
}
