package dev.pvpclipper.mixin;

import dev.pvpclipper.capture.VulkanBackend;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the frame copy to VulkanMod's command buffer just before it is closed. */
@Pseudo
@Mixin(targets = "net.vulkanmod.vulkan.pass.DefaultMainPass", remap = false)
abstract class VulkanMainPassMixin {
    @Inject(method = "end", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK10;vkEndCommandBuffer(Lorg/lwjgl/vulkan/VkCommandBuffer;)I"))
    private void pvpclipper$copy(VkCommandBuffer commands, CallbackInfo ci) {
        VulkanBackend.record(commands);
    }
}
