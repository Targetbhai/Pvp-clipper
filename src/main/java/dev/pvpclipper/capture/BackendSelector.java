package dev.pvpclipper.capture;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

public final class BackendSelector {
    private BackendSelector() {}
    public static CaptureBackend create(MinecraftClient client) {
        if (FabricLoader.getInstance().isModLoaded("vulkanmod")) {
            return new VulkanBackend();
        }
        return new OpenGlPboBackend(client);
    }
}
