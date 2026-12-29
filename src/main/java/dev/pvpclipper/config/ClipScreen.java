package dev.pvpclipper.config;

import dev.pvpclipper.PvpClipperClient;
import dev.pvpclipper.capture.CaptureService;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;

public final class ClipScreen extends Screen {
    private final Screen parent;
    private boolean listening;
    public ClipScreen(Screen parent) { super(Text.literal("PvP Clipper")); this.parent = parent; }
    @Override protected void init() {
        int x = width / 2 - 100, y = height / 2 - 61;
        addDrawableChild(ButtonWidget.builder(enabledText(), b -> {
            ClipConfig.enabled = !ClipConfig.enabled; ClipConfig.save(); b.setMessage(enabledText());
        }).dimensions(x, y, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(modeText(), b -> {
            ClipConfig.mode = ClipConfig.mode.next(); ClipConfig.save(); b.setMessage(modeText());
        }).dimensions(x, y + 26, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(fpsText(), b -> {
            ClipConfig.fps = ClipConfig.nextFps(); ClipConfig.save(); b.setMessage(fpsText());
        }).dimensions(x, y + 52, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(keyText(), b -> {
            listening = true; b.setMessage(Text.literal("Press a key… (Esc cancels)"));
        }).dimensions(x, y + 78, 200, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("gui.done"), b -> close())
                .dimensions(x, y + 108, 200, 20).build());
    }
    private Text enabledText() { return Text.literal("Mod: " + (ClipConfig.enabled ? "On" : "Off")); }
    private Text modeText() { return Text.literal("Mode: " + ClipConfig.mode.label); }
    private Text fpsText() { return Text.literal("Video FPS: " + (ClipConfig.fps == 0 ? "Auto" : ClipConfig.fps)); }
    private Text keyText() { return Text.literal("Stop / Save: " + PvpClipperClient.saveKey.getBoundKeyLocalizedText().getString()); }
    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (listening) {
            listening = false;
            if (keyCode != 256) {
                PvpClipperClient.saveKey.setBoundKey(InputUtil.fromKeyCode(keyCode, scanCode));
                KeyBinding.updateKeysByCode();
                ClipConfig.save();
            }
            clearAndInit();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
    @Override public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta); super.render(context, mouseX, mouseY, delta);
    }
    @Override public void close() { if (client != null) client.setScreen(parent); }
}
