package dev.pvpclipper.capture;

/** Optional-backend boundary; deliberately contains no VulkanMod class references. */
final class VulkanUnavailableBackend implements CaptureBackend {
    private boolean reported;
    @Override public void captureFrame() {
        if (!reported) {
            System.err.println("PvP Clipper: VulkanMod detected, but no supported public capture hook is available; capture is disabled.");
            reported = true;
        }
    }
}
