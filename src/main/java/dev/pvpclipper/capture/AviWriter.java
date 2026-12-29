package dev.pvpclipper.capture;

import org.lwjgl.stb.STBIWriteCallback;
import org.lwjgl.stb.STBImageWrite;
import org.lwjgl.system.MemoryUtil;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Motion-JPEG AVI: frames are compressed during play, so saving only copies bytes. */
final class AviWriter implements AutoCloseable {
    private static final int HEADER = 224; // Everything before the first frame chunk.
    private final Path output, part;
    private final RandomAccessFile file;
    private final int fps;
    private final List<int[]> index = new ArrayList<>();
    private int width, height, largest;
    private boolean failed;

    AviWriter(Path output, int fps) throws IOException {
        this.output = output;
        this.fps = fps;
        part = output.resolveSibling(output.getFileName() + ".part");
        file = new RandomAccessFile(part.toFile(), "rw");
        file.setLength(0);
        file.seek(HEADER);
    }

    /** Compresses a bottom-up RGBA frame with the native stb library that ships with Minecraft. */
    static byte[] jpeg(byte[] rgba, int w, int h) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 17);
        ByteBuffer pixels = MemoryUtil.memAlloc(w * h * 4);
        try (STBIWriteCallback sink = STBIWriteCallback.create((context, data, size) -> {
            byte[] chunk = new byte[size];
            MemoryUtil.memByteBuffer(data, size).get(chunk);
            out.write(chunk, 0, chunk.length);
        })) {
            for (int y = h - 1; y >= 0; y--) pixels.put(rgba, y * w * 4, w * 4);
            pixels.flip();
            STBImageWrite.stbi_write_jpg_to_func(sink, 0L, w, h, 4, pixels, 80);
        } finally {
            MemoryUtil.memFree(pixels);
        }
        if (out.size() == 0) throw new IOException("JPEG compression failed");
        return out.toByteArray();
    }

    void write(byte[] jpeg, int w, int h) throws IOException {
        if (width == 0) { width = w; height = h; }
        if (width != w || height != h) throw new IOException("Frame size changed during recording");
        index.add(new int[] {(int) file.getFilePointer() - (HEADER - 4), jpeg.length});
        ByteBuffer chunk = little(8);
        tag(chunk, "00dc").putInt(jpeg.length);
        file.write(chunk.array());
        file.write(jpeg);
        if ((jpeg.length & 1) != 0) file.write(0);
        largest = Math.max(largest, jpeg.length);
    }

    /** Stop well before the classic AVI size limit. */
    boolean full() throws IOException { return file.getFilePointer() > 1_000_000_000L; }

    /** Keeps an unfinished file under its .part name. */
    void abort() { failed = true; }

    @Override public void close() throws IOException {
        try (file) {
            if (failed) return;
            int moviEnd = (int) file.getFilePointer();
            ByteBuffer idx = little(8 + index.size() * 16);
            tag(idx, "idx1").putInt(index.size() * 16);
            for (int[] e : index) tag(idx, "00dc").putInt(0x10).putInt(e[0]).putInt(e[1]);
            file.write(idx.array());
            long end = file.getFilePointer();

            ByteBuffer h = little(HEADER);
            tag(h, "RIFF").putInt((int) end - 8); tag(h, "AVI ");
            tag(h, "LIST").putInt(192); tag(h, "hdrl");
            tag(h, "avih").putInt(56).putInt(1_000_000 / fps).putInt(largest * fps).putInt(0).putInt(0x10)
                    .putInt(index.size()).putInt(0).putInt(1).putInt(largest).putInt(width).putInt(height)
                    .putInt(0).putInt(0).putInt(0).putInt(0);
            tag(h, "LIST").putInt(116); tag(h, "strl");
            tag(h, "strh").putInt(56); tag(h, "vids"); tag(h, "MJPG");
            h.putInt(0).putInt(0).putInt(0).putInt(1).putInt(fps).putInt(0).putInt(index.size())
                    .putInt(largest).putInt(-1).putInt(0)
                    .putShort((short) 0).putShort((short) 0).putShort((short) width).putShort((short) height);
            tag(h, "strf").putInt(40).putInt(40).putInt(width).putInt(height)
                    .putShort((short) 1).putShort((short) 24);
            tag(h, "MJPG").putInt(width * height * 3).putInt(0).putInt(0).putInt(0).putInt(0);
            tag(h, "LIST").putInt(moviEnd - (HEADER - 4)); tag(h, "movi");
            file.seek(0);
            file.write(h.array());
        }
        Files.move(part, output);
    }

    private static ByteBuffer little(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }
    private static ByteBuffer tag(ByteBuffer b, String id) {
        for (int i = 0; i < 4; i++) b.put((byte) id.charAt(i));
        return b;
    }
}
