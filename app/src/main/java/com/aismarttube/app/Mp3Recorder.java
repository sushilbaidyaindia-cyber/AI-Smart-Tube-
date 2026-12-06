package com.aismarttube.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.concurrent.LinkedBlockingQueue;

import javax.sound.sampled.AudioFormat;

import de.sciss.jump3r.lowlevel.LameEncoder;

/** Takes the sound the player is playing (16-bit PCM pieces) and writes it as an MP3 file in Music/AISmartTube. */
final class Mp3Recorder {

    interface Done {
        /** error is "" when the file was saved */
        void onDone(String name, long seconds, String error);
    }

    private static final byte[] END = new byte[0];

    final int rate, ch;
    private final Context app;
    private final String base;
    private final Done done;
    private final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
    private volatile boolean closing;
    private volatile long bytes;

    Mp3Recorder(Context c, String base, int rate, int ch, Done done) {
        this.app = c.getApplicationContext();
        this.base = base;
        this.rate = rate;
        this.ch = ch;
        this.done = done;
    }

    void start() {
        Thread t = new Thread(this::run, "mp3-record");
        t.start();
    }

    /** called on the player's thread for every piece of sound */
    void write(byte[] b) {
        if (closing) return;
        bytes += b.length;
        q.offer(b);
    }

    void stop() {
        if (closing) return;
        closing = true;
        q.offer(END);
    }

    long seconds() {
        long per = (long) rate * ch * 2;
        return per <= 0 ? 0 : bytes / per;
    }

    private abstract static class Out {
        OutputStream stream;
        abstract void finish();
        abstract void abort();
    }

    private Out open(String name) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            final ContentResolver cr = app.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg");
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/AISmartTube");
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);
            final Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("ফাইল তৈরি করা যায়নি");
            OutputStream os = cr.openOutputStream(uri);
            if (os == null) throw new Exception("ফাইল খোলা যায়নি");
            Out o = new Out() {
                void finish() {
                    ContentValues u = new ContentValues();
                    u.put(MediaStore.Audio.Media.IS_PENDING, 0);
                    cr.update(uri, u, null, null);
                }
                void abort() { try { cr.delete(uri, null, null); } catch (Throwable ignore) { } }
            };
            o.stream = os;
            return o;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "AISmartTube");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("ফোল্ডার তৈরি করা যায়নি");
        final File f = new File(dir, name);
        Out o = new Out() {
            void finish() {
                android.media.MediaScannerConnection.scanFile(app, new String[]{f.getAbsolutePath()}, new String[]{"audio/mpeg"}, null);
            }
            void abort() { f.delete(); }
        };
        o.stream = new java.io.BufferedOutputStream(new FileOutputStream(f), 64 * 1024);
        return o;
    }

    private static LameEncoder newEncoder(AudioFormat af) {
        try {
            java.lang.reflect.Constructor<LameEncoder> k = LameEncoder.class.getConstructor(
                    AudioFormat.class, int.class, int.class, int.class, boolean.class);
            return k.newInstance(af, 128, -1, 7, false);
        } catch (Throwable t) {
            return new LameEncoder(af);
        }
    }

    private void run() {
        Out out = null;
        LameEncoder enc = null;
        String err = "";
        String name = base + ".mp3";
        try {
            if (ch < 1 || ch > 2) throw new Exception("এই অডিও ফরম্যাট সমর্থিত নয় (চ্যানেল " + ch + ")");
            out = open(name);
            enc = newEncoder(new AudioFormat(rate, 16, ch, true, false));
            byte[] mp3 = new byte[enc.getMP3BufferSize()];
            int pcmMax = enc.getPCMBufferSize();
            while (true) {
                byte[] chunk = q.take();
                if (chunk == END) break;
                int off = 0;
                while (off < chunk.length) {
                    int len = Math.min(pcmMax, chunk.length - off);
                    int w = enc.encodeBuffer(chunk, off, len, mp3);
                    if (w > 0) out.stream.write(mp3, 0, w);
                    off += len;
                }
            }
            int w = enc.encodeFinish(mp3);
            if (w > 0) out.stream.write(mp3, 0, w);
            out.stream.flush();
            out.stream.close();
            if (bytes == 0) {
                out.abort();
                err = "কিছু রেকর্ড হয়নি (এর মধ্যে কোনো শব্দ চলেনি)";
            } else {
                out.finish();
            }
        } catch (Throwable t) {
            err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            try { if (out != null) { out.stream.close(); out.abort(); } } catch (Throwable ignore) { }
        } finally {
            try { if (enc != null) enc.close(); } catch (Throwable ignore) { }
        }
        final String e = err;
        final String n = name;
        final long s = seconds();
        done.onDone(n, s, e);
    }
}
