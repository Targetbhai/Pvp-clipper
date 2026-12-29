package dev.pvpclipper.capture;

import dev.pvpclipper.config.ClipConfig;
import dev.pvpclipper.config.ClipMode;
import net.minecraft.client.MinecraftClient;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.text.Text;
import java.util.zip.InflaterInputStream;

/** Capture ingress is bounded; compression, muxing, and disk writes run on this daemon worker. */
public final class CaptureService {
    private static final int MAX_RING_BYTES = 192 * 1024 * 1024;
    private static final int FULL_FPS = 30;
    private static final BlockingQueue<Frame> queue = new ArrayBlockingQueue<>(2);
    private static final Deque<CompressedFrame> ring = new ArrayDeque<>();
    private static final AtomicBoolean fullRequested = new AtomicBoolean();
    private static final AtomicInteger clipRequests = new AtomicInteger();
    private static final AtomicBoolean shuttingDown = new AtomicBoolean();
    private static CaptureBackend backend;
    private static volatile boolean accepting;
    private static volatile boolean recording;
    private static volatile String lastError;
    private static long ringBytes;
    private static long lastAcceptedNs;
    private static Mp4Writer fullWriter;
    private static Path fullPath;
    private static ClipMode workerMode;
    private static Thread workerThread;

    private CaptureService() {}
    public static void initialize() {
        backend = BackendSelector.create(MinecraftClient.getInstance());
        workerThread = new Thread(CaptureService::work, "PvP Clipper encode and mux");
        workerThread.setDaemon(true); workerThread.start();
    }
    public static void captureRenderFrame() {
        accepting = ClipConfig.enabled;
        if (!accepting) fullRequested.set(false);
        if (accepting && backend != null) backend.captureFrame();
    }
    static void accept(byte[] rgba, int w, int h, long time) {
        if (accepting) queue.offer(new Frame(rgba, w, h, time));
    }
    static boolean accepting() { return accepting; }
    /** Minimum time between captured frames, with slack so render timing does not halve the rate. */
    static long captureIntervalNs() {
        int fps = ClipConfig.fps == 0 ? 60 : ClipConfig.fps;
        if (ClipConfig.mode == ClipMode.FULL) fps = Math.min(fps, FULL_FPS);
        return 900_000_000L / fps;
    }
    public static void trigger() {
        if (!ClipConfig.enabled) return;
        if (ClipConfig.mode == ClipMode.FULL) fullRequested.set(!fullRequested.get());
        else clipRequests.incrementAndGet();
    }
    public static boolean isRecording() { return recording; }
    public static String lastError() { return lastError; }
    public static void shutdown() {
        fullRequested.set(false);
        shuttingDown.set(true);
        Thread worker = workerThread;
        if (worker != null) try { worker.join(TimeUnit.SECONDS.toMillis(5)); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (backend != null) backend.close();
    }

    private static void work() {
        while (true) try {
            Frame f = queue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (workerMode != ClipConfig.mode) { clearRing(); workerMode = ClipConfig.mode; }
            syncFullMode();
            saveRequestedClips();
            if (shuttingDown.get()) { closeFull(); return; }
            if (f == null) continue;
            if (f.timeNs - lastAcceptedNs < captureIntervalNs()) continue;
            lastAcceptedNs = f.timeNs;
            Frame scaled = scaleForEncoder(f);
            if (fullWriter != null) {
                try { fullWriter.write(scaled.rgba, scaled.width, scaled.height); }
                catch (Exception e) { fail("Full recording failed", e); closeFull(); }
            }
            if (ClipConfig.mode != ClipMode.FULL && accepting) addToRing(scaled);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); closeFull(); return;
        } catch (Exception e) { fail("Capture worker failed", e); }
    }

    private static void syncFullMode() {
        boolean wanted = ClipConfig.enabled && ClipConfig.mode == ClipMode.FULL && fullRequested.get();
        if (ClipConfig.mode != ClipMode.FULL || !ClipConfig.enabled) fullRequested.set(false);
        if (wanted && fullWriter == null) {
            try {
                Path path = ClipPaths.next();
                fullWriter = new Mp4Writer(path, ClipConfig.fps == 0 ? FULL_FPS : Math.min(ClipConfig.fps, FULL_FPS));
                fullPath = path;
                recording = true;
                System.out.println("PvP Clipper recording to " + path);
                say("Recording started");
            } catch (Exception e) { fullRequested.set(false); fail("Could not start recording", e); }
        } else if (!wanted && fullWriter != null) closeFull();
    }

    private static void closeFull() {
        Mp4Writer writer = fullWriter;
        fullWriter = null;
        recording = false;
        if (writer != null) try { writer.close(); }
        catch (Exception e) { fail("Could not finalize MP4", e); }
        Path saved = fullPath;
        fullPath = null;
        if (saved != null) { ClipPaths.mediaScan(saved); System.out.println("PvP Clipper saved " + saved); say("Saved " + saved.getFileName()); }
    }

    private static void addToRing(Frame f) throws IOException {
        byte[] packed = deflate(f.rgba);
        if (!ring.isEmpty() && (ring.peekLast().width != f.width || ring.peekLast().height != f.height)) clearRing();
        CompressedFrame item = new CompressedFrame(packed, f.width, f.height, f.timeNs);
        ring.addLast(item); ringBytes += packed.length;
        long durationNs = Math.max(1, ClipConfig.mode.seconds) * 1_000_000_000L;
        while (!ring.isEmpty() && (ringBytes > MAX_RING_BYTES || f.timeNs - ring.peekFirst().timeNs > durationNs))
            ringBytes -= ring.removeFirst().data.length;
    }

    private static void saveRequestedClips() {
        int requested = clipRequests.getAndSet(0);
        for (int i = 0; i < requested; i++) {
            if (ring.isEmpty()) { fail("Clip buffer is empty; wait for the selected duration of gameplay", null); continue; }
            List<CompressedFrame> snapshot = new ArrayList<>(ring);
            try {
                Path output = ClipPaths.next();
                say("Saving clip, keep the game open...");
                long start = snapshot.get(0).timeNs;
                int fps = ClipConfig.fps;
                if (fps == 0) { // Auto: match the rate that was actually captured.
                    long span = snapshot.get(snapshot.size() - 1).timeNs - start;
                    fps = span > 0 ? (int) Math.round((snapshot.size() - 1) * 1e9 / span) : 30;
                    fps = Math.max(10, Math.min(60, fps));
                }
                try (Mp4Writer writer = new Mp4Writer(output, fps)) {
                    // Repeat frames by timestamp so slow capture does not make a sped-up video.
                    long written = 0;
                    for (CompressedFrame frame : snapshot) {
                        byte[] pixels = inflate(frame.data, frame.width * frame.height * 4);
                        long due = Math.round((frame.timeNs - start) * (double) fps / 1e9) + 1;
                        while (written < due) { writer.write(pixels, frame.width, frame.height); written++; }
                    }
                }
                ClipPaths.mediaScan(output);
                System.out.println("PvP Clipper saved " + output + " (" + snapshot.size() + " frames)");
                say("Saved " + output.getFileName());
            } catch (Exception e) { fail("Could not save rolling clip", e); }
        }
    }

    private static byte[] deflate(byte[] src) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(src.length, 1 << 20));
        Deflater fast = new Deflater(Deflater.BEST_SPEED);
        try (DeflaterOutputStream z = new DeflaterOutputStream(out, fast)) { z.write(src); }
        finally { fast.end(); }
        return out.toByteArray();
    }
    private static byte[] inflate(byte[] src, int expected) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(expected);
        try (InflaterInputStream z = new InflaterInputStream(new ByteArrayInputStream(src))) { z.transferTo(out); }
        byte[] decoded = out.toByteArray();
        if (decoded.length != expected) throw new IOException("Corrupt frame in clip buffer");
        return decoded;
    }

    private static Frame scaleForEncoder(Frame f) {
        int cap = ClipPaths.isAndroid() ? 1280 : 1920;
        int maxHeight = ClipPaths.isAndroid() ? 720 : 1080;
        double factor = Math.min(1.0, Math.min((double) cap / f.width, (double) maxHeight / f.height));
        int w = Math.max(2, ((int) (f.width * factor)) & ~1);
        int h = Math.max(2, ((int) (f.height * factor)) & ~1);
        if (w == f.width && h == f.height) return f;
        byte[] pixels = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            int sy = (int) ((long) y * f.height / h);
            for (int x = 0; x < w; x++) {
                int sx = (int) ((long) x * f.width / w);
                int from = (sy * f.width + sx) * 4, to = (y * w + x) * 4;
                System.arraycopy(f.rgba, from, pixels, to, 4);
            }
        }
        return new Frame(pixels, w, h, f.timeNs);
    }
    private static void clearRing() { ring.clear(); ringBytes = 0; }
    private static void fail(String message, Exception e) {
        lastError = message + (e == null ? "" : ": " + e.getMessage());
        System.err.println("PvP Clipper: " + lastError);
        say(lastError);
    }
    private static void say(String message) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> client.inGameHud.setOverlayMessage(Text.literal("PvP Clipper: " + message), false));
    }
    private record Frame(byte[] rgba, int width, int height, long timeNs) {}
    private record CompressedFrame(byte[] data, int width, int height, long timeNs) {}
}
