package dev.pvpclipper.capture;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Copies the finished screen image into CPU-readable memory. A slot is read the next time
 * VulkanMod reuses its frame index, after VulkanMod has waited on that frame's fence.
 */
public final class VulkanBackend implements CaptureBackend {
    private static final int SLOTS = 8;
    private static VulkanBackend active;

    private final Slot[] slots = new Slot[SLOTS];
    private long lastCopyNs;
    private boolean failed;
    private Method currentFrame, swapChain, device;

    VulkanBackend() {
        for (int i = 0; i < SLOTS; i++) slots[i] = new Slot();
        active = this;
    }

    /** Work happens in record(), which VulkanMod's render pass calls. */
    @Override public void captureFrame() {}

    public static void record(VkCommandBuffer commands) {
        VulkanBackend backend = active;
        if (backend == null || backend.failed) return;
        try { backend.copy(commands); }
        catch (Throwable e) {
            backend.failed = true;
            System.err.println("PvP Clipper: Vulkan capture stopped: " + e);
            e.printStackTrace();
        }
    }

    private void copy(VkCommandBuffer commands) throws Exception {
        if (currentFrame == null) {
            currentFrame = Class.forName("net.vulkanmod.vulkan.Renderer").getMethod("getCurrentFrame");
            Class<?> vulkan = Class.forName("net.vulkanmod.vulkan.Vulkan");
            swapChain = vulkan.getMethod("getSwapChain");
            device = vulkan.getMethod("getVkDevice");
            System.out.println("PvP Clipper: Vulkan capture active");
        }
        VkDevice dev = (VkDevice) device.invoke(null);
        Slot slot = slots[(Integer) currentFrame.invoke(null)];
        if (slot.pending) read(slot);

        long now = System.nanoTime();
        if (!CaptureService.accepting() || now - lastCopyNs < CaptureService.captureIntervalNs()) return;

        Object chain = swapChain.invoke(null);
        Object image = chain.getClass().getMethod("getColorAttachment").invoke(chain);
        long handle = (Long) image.getClass().getMethod("getId").invoke(image);
        int width = image.getClass().getField("width").getInt(image);
        int height = image.getClass().getField("height").getInt(image);
        int format = image.getClass().getField("format").getInt(image);
        boolean bgra = format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB;
        if (!bgra && format != VK_FORMAT_R8G8B8A8_UNORM && format != VK_FORMAT_R8G8B8A8_SRGB)
            throw new IllegalStateException("unsupported screen format " + format);
        if (width < 2 || height < 2) return;

        // Let the GPU shrink the frame so the CPU only reads a small image.
        double factor = Math.min(1.0, Math.min(854.0 / width, 480.0 / height));
        int w = Math.max(2, (int) (width * factor) & ~1);
        int h = Math.max(2, (int) (height * factor) & ~1);
        if (slot.width != w || slot.height != h) allocate(dev, slot, w, h);
        slot.timeNs = now;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(handle)
                    .oldLayout(KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, barrier);

            VkImageMemoryBarrier.Buffer small = VkImageMemoryBarrier.calloc(1, stack);
            small.get(0)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(slot.image)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .srcAccessMask(0)
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            small.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, small);

            VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
            blit.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            blit.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            blit.get(0).srcOffsets(1).set(width, height, 1);
            blit.get(0).dstOffsets(1).set(slot.width, slot.height, 1);
            vkCmdBlitImage(commands, handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    slot.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);

            small.get(0)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, small);

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.get(0).imageExtent().set(slot.width, slot.height, 1);
            vkCmdCopyImageToBuffer(commands, slot.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, slot.buffer, region);

            barrier.get(0)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(0);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    0, null, null, barrier);

            VkMemoryBarrier.Buffer host = VkMemoryBarrier.calloc(1, stack);
            host.get(0).sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_HOST_READ_BIT);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                    0, host, null, null);
        }
        slot.pending = true;
        lastCopyNs = now;
    }

    /** Outputs bottom-up RGBA like OpenGL; the GPU already resized and converted the colours. */
    private void read(Slot s) {
        s.pending = false;
        int stride = s.width * 4;
        byte[] out = new byte[stride * s.height];
        for (int y = 0; y < s.height; y++) s.mapped.get(y * stride, out, (s.height - 1 - y) * stride, stride);
        CaptureService.accept(out, s.width, s.height, s.timeNs);
    }

    private void allocate(VkDevice dev, Slot s, int width, int height) {
        free(s);
        s.device = dev;
        long size = (long) width * height * 4;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateBuffer(dev, info, null, handle), "create buffer");
            s.buffer = handle.get(0);

            VkMemoryRequirements need = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(dev, s.buffer, need);
            VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(dev.getPhysicalDevice(), memory);
            int visible = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
            // Cached memory is much faster for the CPU to read.
            int type = findType(memory, need.memoryTypeBits(), visible | VK_MEMORY_PROPERTY_HOST_CACHED_BIT);
            if (type < 0) type = findType(memory, need.memoryTypeBits(), visible);
            if (type < 0) throw new IllegalStateException("no readable GPU memory");

            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(need.size())
                    .memoryTypeIndex(type);
            check(vkAllocateMemory(dev, alloc, null, handle), "allocate memory");
            s.memory = handle.get(0);
            check(vkBindBufferMemory(dev, s.buffer, s.memory, 0), "bind memory");
            var pointer = stack.mallocPointer(1);
            check(vkMapMemory(dev, s.memory, 0, size, 0, pointer), "map memory");
            s.mapped = MemoryUtil.memByteBuffer(pointer.get(0), (int) size);

            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_R8G8B8A8_UNORM)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(width, height, 1);
            check(vkCreateImage(dev, imageInfo, null, handle), "create image");
            s.image = handle.get(0);
            vkGetImageMemoryRequirements(dev, s.image, need);
            int local = findType(memory, need.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            if (local < 0) throw new IllegalStateException("no GPU image memory");
            alloc.allocationSize(need.size()).memoryTypeIndex(local);
            check(vkAllocateMemory(dev, alloc, null, handle), "allocate image memory");
            s.imageMemory = handle.get(0);
            check(vkBindImageMemory(dev, s.image, s.imageMemory, 0), "bind image");
            s.width = width;
            s.height = height;
        }
    }

    private static int findType(VkPhysicalDeviceMemoryProperties memory, int allowed, int flags) {
        for (int i = 0; i < memory.memoryTypeCount(); i++)
            if ((allowed & (1 << i)) != 0 && (memory.memoryTypes(i).propertyFlags() & flags) == flags) return i;
        return -1;
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Could not " + what + " (" + result + ")");
    }

    private void free(Slot s) {
        if (s.buffer != 0) vkDestroyBuffer(s.device, s.buffer, null);
        if (s.memory != 0) vkFreeMemory(s.device, s.memory, null);
        if (s.image != 0) vkDestroyImage(s.device, s.image, null);
        if (s.imageMemory != 0) vkFreeMemory(s.device, s.imageMemory, null);
        s.buffer = 0; s.memory = 0; s.image = 0; s.imageMemory = 0; s.width = 0; s.height = 0; s.mapped = null; s.pending = false;
    }

    @Override public void close() {
        active = null;
        for (Slot s : slots) if (s.device != null) { vkDeviceWaitIdle(s.device); free(s); }
    }

    private static final class Slot {
        VkDevice device;
        long buffer, memory, image, imageMemory, timeNs;
        int width, height;
        boolean pending;
        ByteBuffer mapped;
    }
}
