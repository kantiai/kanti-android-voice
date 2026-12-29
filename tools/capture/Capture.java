import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.MediaRecorder;
import android.os.Looper;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** Test tool. Records what an emulator plays, as 16-bit mono samples at 24 kHz: Capture FILE SECONDS. Runs as the adb shell (Android 12 or newer), see build.sh. */
public final class Capture {
    static final class Shell extends ContextWrapper {
        Shell(Context c) { super(c); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public AttributionSource getAttributionSource() { return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build(); }
        @Override public Context getApplicationContext() { return this; }
        @Override public Context createContext(android.content.ContextParams p) { return this; }
    }
    public static void main(String[] a) throws Exception {
        Looper.prepareMainLooper();
        Class<?> t = Class.forName("android.app.ActivityThread");
        Object thread = t.getMethod("systemMain").invoke(null);
        Context c = new Shell((Context) t.getMethod("getSystemContext").invoke(thread));
        AudioFormat f = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
        AudioRecord r = new AudioRecord.Builder().setContext(c).setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX).setAudioFormat(f).setBufferSizeInBytes(96000).build();
        byte[] b = new byte[4800];
        long end = System.nanoTime() + (long) (Double.parseDouble(a[1]) * 1e9);
        r.startRecording();
        try (OutputStream out = new FileOutputStream(a[0])) {
            boolean told = false;
            AudioTimestamp at = new AudioTimestamp();
            while (System.nanoTime() < end) {
                int n = r.read(b, 0, b.length);
                if (n < 0) throw new IllegalStateException("read " + n);
                out.write(b, 0, n);
                // The time on the phone's clock of the first sample, so that events in the log can be placed in the sound.
                if (!told && r.getTimestamp(at, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && at.framePosition > 0) {
                    long first = at.nanoTime - at.framePosition * 1000000000L / 24000;
                    System.out.println("START " + (System.currentTimeMillis() - (System.nanoTime() - first) / 1000000)); System.out.flush();
                    told = true;
                }
            }
        }
        r.stop(); r.release();
        System.exit(0);
    }
}
