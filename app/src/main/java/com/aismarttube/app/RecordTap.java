package com.aismarttube.app;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;

/**
 * Sits in the player's sound path. It changes nothing: every piece of sound goes on unchanged, and while a
 * recorder is set it also gets a copy. It sees the sound before volume and speed, so the file is the clean original.
 */
@SuppressWarnings("UnsafeOptInUsageError")
final class RecordTap extends BaseAudioProcessor {

    volatile Mp3Recorder rec;
    volatile int rate, ch;
    volatile boolean pcm16;
    /** called (on the player thread) when the sound format changed under a running recording */
    volatile Runnable formatChanged;

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat in) throws UnhandledAudioFormatException {
        pcm16 = in.encoding == C.ENCODING_PCM_16BIT;
        rate = in.sampleRate;
        ch = in.channelCount;
        Mp3Recorder r = rec;
        if (r != null && (!pcm16 || r.rate != rate || r.ch != ch)) {
            rec = null;
            r.stop();
            Runnable f = formatChanged;
            if (f != null) f.run();
        }
        return pcm16 ? in : AudioProcessor.AudioFormat.NOT_SET;   // other sound formats pass through untouched
    }

    @Override
    public void queueInput(ByteBuffer in) {
        int n = in.remaining();
        if (n == 0) return;
        Mp3Recorder r = rec;
        if (r != null) {
            byte[] b = new byte[n];
            int p = in.position();
            in.get(b);
            in.position(p);
            r.write(b);
        }
        ByteBuffer out = replaceOutputBuffer(n);
        out.put(in);
        out.flip();
    }
}
