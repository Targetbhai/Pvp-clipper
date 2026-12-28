package dev.pvpclipper.capture;

/** Render-thread-only capture source. Returned pixels are copied before this method returns. */
public interface CaptureBackend extends AutoCloseable {
    void captureFrame();
    @Override default void close() {}
}
