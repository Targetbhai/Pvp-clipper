package dev.pvpclipper.mixin;

import org.lwjgl.vulkan.VK10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Lets the recorder copy from VulkanMod's screen images. */
@Pseudo
@Mixin(targets = "net.vulkanmod.vulkan.framebuffer.SwapChain", remap = false)
abstract class VulkanSwapChainMixin {
    @ModifyArg(method = "createSwapChain", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;imageUsage(I)Lorg/lwjgl/vulkan/VkSwapchainCreateInfoKHR;"))
    private int pvpclipper$allowCopy(int usage) {
        return usage | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    }
}
