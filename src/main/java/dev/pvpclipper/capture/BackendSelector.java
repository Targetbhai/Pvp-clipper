package dev.pvpclipper.capture;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

public final class BackendSelector {
    private BackendSelector() {}
    public static CaptureBackend create(MinecraftClient client) {
        if (FabricLoader.getInstance().isModLoaded("vulkanmod")) {
            // VulkanMod does not provide a stable public third-party frame readback API.
            // Keep the integration isolated and fail closed instead of touching its internals.
            return new VulkanUnavailableBackend();
        }
        return new OpenGlPboBackend(client);
    }
}
