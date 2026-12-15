package com.kang.transcript;

import java.io.*;

/** 16 kHz mono PCM16 temp file. The whole recording lives on disk;
 *  callers only ever materialize one bounded window/segment at a
 *  time, so Java heap use does not grow with recording length. */
public class PcmFile {
    public static class Writer implements AudioDecoder.Sink, Closeable {
        private final BufferedOutputStream out;
        private final byte[] buf = new byte[16384];
        private int n = 0;
        public long count = 0;
        public Writer(File f) throws IOException {
            out = new BufferedOutputStream(new FileOutputStream(f), 1 << 16);
        }
        public void add(float v) {
            int s = Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
            buf[n++] = (byte) s; buf[n++] = (byte) (s >> 8);
            count++;
            if (n == buf.length) {
                try { out.write(buf); } catch (IOException e) { throw new RuntimeException(e); }
                n = 0;
            }
        }
        public void close() throws IOException {
            if (n > 0) out.write(buf, 0, n);
            n = 0; out.close();
        }
    }

    /** Read at most len samples starting at startSample as float[]. */
    public static float[] readRange(File f, long startSample, int len) throws IOException {
        float[] out = new float[len];
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(startSample * 2L);
            byte[] buf = new byte[Math.min(len * 2, 1 << 16)];
            int done = 0;
            while (done < len) {
                int want = Math.min(buf.length, (len - done) * 2);
                int r = raf.read(buf, 0, want);
                if (r <= 0) break;
                int frames = r / 2;
                for (int i = 0; i < frames; i++) {
                    out[done + i] = ((short) ((buf[2 * i] & 0xff) | (buf[2 * i + 1] << 8))) / 32768f;
                }
                done += frames;
                if (r % 2 == 1) raf.seek(raf.getFilePointer() - 1);
            }
        }
        return out;
    }
}
