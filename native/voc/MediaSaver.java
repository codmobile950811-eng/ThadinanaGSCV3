package local.djiunchained.voc;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;

import local.djiunchained.voc.protocol.H264AccessUnit;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Saves N3 video (H.264 passthrough -> MP4, no re-encoding), photos (JPEG) and text files
 * (settings backup, flight log) on the phone.
 * Android 10+: public Movies / Pictures / Download folder (MediaStore).
 * Android 9 and older: app folder  Android/data/<package>/files/...  (needs no permission).
 */
final class MediaSaver {
    static final String SUB = "ThadiNaNaGSC";

    private final Context ctx;
    private final Object lock = new Object();

    // recording state
    private volatile boolean want;            // user pressed REC
    private MediaMuxer muxer;
    private int track = -1;
    private long t0 = -1;
    private long startedAt;                   // elapsedRealtime of the first written frame
    private Out recOut;
    private long frames;
    private volatile String error = "";
    private volatile String lastSaved = "";
    private volatile int photos;

    MediaSaver(Context c) {
        ctx = c.getApplicationContext();
    }

    private static final class Out {
        Uri uri;
        File file;
        ParcelFileDescriptor pfd;
        OutputStream os;
        String shown;
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    /** kind: 0 = video, 1 = image, 2 = download (text) */
    private Out open(int kind, String name, String mime, boolean wantStream) throws IOException {
        Out o = new Out();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver r = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            String dir = kind == 0 ? Environment.DIRECTORY_MOVIES : kind == 1 ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS;
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, dir + "/" + SUB);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri base = kind == 0 ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : kind == 1 ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            o.uri = r.insert(base, v);
            if (o.uri == null) throw new IOException("MediaStore insert failed");
            o.pfd = r.openFileDescriptor(o.uri, "rw");
            if (o.pfd == null) throw new IOException("cannot open file");
            if (wantStream) o.os = r.openOutputStream(o.uri);
            o.shown = dir + "/" + SUB + "/" + name;
        } else {
            String dir = kind == 0 ? Environment.DIRECTORY_MOVIES : kind == 1 ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS;
            File base = ctx.getExternalFilesDir(dir);
            if (base == null) base = new File(ctx.getFilesDir(), dir);
            File d = new File(base, SUB);
            if (!d.exists() && !d.mkdirs()) throw new IOException("cannot create folder " + d);
            o.file = new File(d, name);
            if (wantStream) o.os = new FileOutputStream(o.file);
            o.shown = o.file.getAbsolutePath();
        }
        return o;
    }

    private void finish(Out o, String mime) {
        try { if (o.os != null) o.os.close(); } catch (Throwable ignored) { }
        try { if (o.pfd != null) o.pfd.close(); } catch (Throwable ignored) { }
        try {
            if (o.uri != null && Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                ctx.getContentResolver().update(o.uri, v, null, null);
            } else if (o.file != null) {
                MediaScannerConnection.scanFile(ctx, new String[]{o.file.getAbsolutePath()}, new String[]{mime}, null);
            }
        } catch (Throwable ignored) { }
    }

    private void discard(Out o) {
        try { if (o.os != null) o.os.close(); } catch (Throwable ignored) { }
        try { if (o.pfd != null) o.pfd.close(); } catch (Throwable ignored) { }
        try {
            if (o.uri != null) ctx.getContentResolver().delete(o.uri, null, null);
            else if (o.file != null) o.file.delete();
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ photo / text
    String savePhoto(byte[] jpeg) throws IOException {
        Out o = open(1, "N3_" + stamp() + ".jpg", "image/jpeg", true);
        try {
            o.os.write(jpeg);
            o.os.flush();
        } catch (IOException | RuntimeException e) {
            discard(o);
            throw e;
        }
        finish(o, "image/jpeg");
        photos++;
        lastSaved = o.shown;
        return o.shown;
    }

    String saveText(String name, String mime, byte[] data) throws IOException {
        String safe = name.replaceAll("[^A-Za-z0-9._ -]", "_");
        Out o = open(2, safe, mime, true);
        try {
            o.os.write(data);
            o.os.flush();
        } catch (IOException | RuntimeException e) {
            discard(o);
            throw e;
        }
        finish(o, mime);
        return o.shown;
    }

    // ------------------------------------------------------------------ recording
    boolean isRecording() { return want; }
    int photoCount() { return photos; }
    String lastSaved() { return lastSaved; }
    String error() { return error; }

    int recSeconds() {
        synchronized (lock) {
            if (!want || startedAt == 0) return 0;
            return (int) ((SystemClock.elapsedRealtime() - startedAt) / 1000);
        }
    }

    void startRec() {
        synchronized (lock) {
            error = "";
            want = true;          // the file is created when the next key frame arrives
        }
    }

    void stopRec() {
        synchronized (lock) {
            want = false;
            closeMuxer(true);
        }
    }

    /** Called for every H.264 access unit (decoder thread). */
    void feed(H264AccessUnit u, int w, int h) {
        if (!want) return;
        synchronized (lock) {
            if (!want) return;
            try {
                if (muxer == null) {
                    if (!u.keyFrame() || u.sps() == null || u.pps() == null) return;
                    String name = "N3_" + stamp() + ".mp4";
                    recOut = open(0, name, "video/mp4", false);
                    MediaFormat f = MediaFormat.createVideoFormat("video/avc", w > 0 ? w : 1920, h > 0 ? h : 1080);
                    f.setByteBuffer("csd-0", ByteBuffer.wrap(u.sps()));
                    f.setByteBuffer("csd-1", ByteBuffer.wrap(u.pps()));
                    f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
                    if (recOut.pfd != null) muxer = new MediaMuxer(recOut.pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    else muxer = new MediaMuxer(recOut.file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    track = muxer.addTrack(f);
                    muxer.start();
                    t0 = -1;
                    frames = 0;
                    startedAt = SystemClock.elapsedRealtime();
                }
                long us = SystemClock.elapsedRealtimeNanos() / 1000L;
                if (t0 < 0) t0 = us;
                MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                byte[] d = u.data();
                bi.set(0, d.length, us - t0, u.keyFrame() ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(track, ByteBuffer.wrap(d), bi);
                frames++;
            } catch (Throwable t) {
                error = "REC error: " + t;
                want = false;
                closeMuxer(true);
            }
        }
    }

    private void closeMuxer(boolean keep) {
        MediaMuxer m = muxer;
        Out o = recOut;
        long n = frames;
        muxer = null;
        recOut = null;
        startedAt = 0;
        frames = 0;
        if (m == null) {
            if (o != null) discard(o);
            return;
        }
        boolean ok = n > 0;
        try { m.stop(); } catch (Throwable t) { ok = false; }
        try { m.release(); } catch (Throwable ignored) { }
        if (o != null) {
            if (ok && keep) {
                finish(o, "video/mp4");
                lastSaved = o.shown;
            } else {
                discard(o);
            }
        }
    }

    void close() {
        stopRec();
    }
}
