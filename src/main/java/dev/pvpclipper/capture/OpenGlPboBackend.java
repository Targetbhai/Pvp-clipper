package dev.pvpclipper.capture;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL32;
import java.nio.ByteBuffer;

/** Three-slot PBO readback. Fenced slots are only mapped after a non-blocking ready check. */
final class OpenGlPboBackend implements CaptureBackend {
    private static final int SLOT_COUNT = 3;
    private final MinecraftClient client;
    private final int[] pbo = new int[SLOT_COUNT];
    private final long[] fences = new long[SLOT_COUNT];
    private int width = -1, height = -1;
    OpenGlPboBackend(MinecraftClient client) {
        this.client = client;
        for (int i = 0; i < SLOT_COUNT; i++) pbo[i] = GL15.glGenBuffers();
    }
    @Override public void captureFrame() {
        Framebuffer fb = client.getFramebuffer();
        int w = fb.textureWidth, h = fb.textureHeight;
        if (w <= 0 || h <= 0) return;
        if (w != width || h != height) allocate(w, h);
        drainReady(w, h);
        int free = -1;
        for (int i = 0; i < SLOT_COUNT; i++) if (fences[i] == 0) { free = i; break; }
        if (free < 0) return; // GPU is behind; drop this capture rather than wait.
        fb.beginRead();
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[free]);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        fb.endRead();
        fences[free] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }
    private void drainReady(int w, int h) {
        for (int i = 0; i < SLOT_COUNT; i++) {
            long sync = fences[i];
            if (sync == 0) continue;
            int state = GL32.glClientWaitSync(sync, 0, 0L);
            if (state != GL32.GL_ALREADY_SIGNALED && state != GL32.GL_CONDITION_SATISFIED) continue;
            GL32.glDeleteSync(sync); fences[i] = 0;
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[i]);
            ByteBuffer mapped = GL15.glMapBuffer(GL21.GL_PIXEL_PACK_BUFFER, GL15.GL_READ_ONLY, (long) w * h * 4, null);
            if (mapped != null) {
                byte[] rgba = new byte[w * h * 4]; mapped.get(rgba);
                GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
                CaptureService.accept(rgba, w, h, System.nanoTime());
            }
        }
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
    }
    private void allocate(int w, int h) {
        width = w; height = h;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (fences[i] != 0) { GL32.glDeleteSync(fences[i]); fences[i] = 0; }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbo[i]);
            GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, (long) w * h * 4, GL15.GL_STREAM_READ);
        }
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
    }
    @Override public void close() {
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (fences[i] != 0) GL32.glDeleteSync(fences[i]);
            GL15.glDeleteBuffers(pbo[i]);
        }
    }
}
