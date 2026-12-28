package dev.pvpclipper;

import dev.pvpclipper.capture.CaptureService;
import dev.pvpclipper.config.ClipConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public final class PvpClipperClient implements ClientModInitializer {
    public static final String MOD_ID = "pvpclipper";
    public static KeyBinding saveKey;

    @Override public void onInitializeClient() {
        ClipConfig.load();
        saveKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.pvpclipper.save", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8,
                "category.pvpclipper"));
        CaptureService.initialize();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> CaptureService.shutdown());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (saveKey.wasPressed()) CaptureService.trigger();
        });
    }
}
