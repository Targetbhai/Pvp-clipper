package dev.pvpclipper.capture;

import org.jcodec.api.SequenceEncoder;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.model.ColorSpace;
import org.jcodec.common.model.Picture;
import org.jcodec.common.model.Rational;
import java.io.IOException;
import java.nio.file.Path;

/** Minimal pure-Java AVC/MP4 writer. All calls are made by CaptureService's worker. */
final class Mp4Writer implements AutoCloseable {
    private final SequenceEncoder encoder;
    private int width = -1, height = -1;
    Mp4Writer(Path output, int fps) throws IOException {
        encoder = SequenceEncoder.createWithFps(NIOUtils.writableChannel(output.toFile()), new Rational(fps, 1));
    }
    void write(byte[] rgba, int w, int h) throws IOException {
        if (width == -1) { width = w; height = h; }
        if (width != w || height != h) throw new IOException("Frame size changed during recording");
        Picture rgb = Picture.create(w, h, ColorSpace.RGB);
        byte[] dst = rgb.getPlaneData(0);
        // OpenGL readback is bottom-up; JCodec pictures are top-down.
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int src = ((h - 1 - y) * w + x) * 4;
            int target = (y * w + x) * 3;
            dst[target] = (byte) ((rgba[src] & 255) - 128);
            dst[target + 1] = (byte) ((rgba[src + 1] & 255) - 128);
            dst[target + 2] = (byte) ((rgba[src + 2] & 255) - 128);
        }
        encoder.encodeNativeFrame(rgb);
    }
    @Override public void close() throws IOException { encoder.finish(); }
}
