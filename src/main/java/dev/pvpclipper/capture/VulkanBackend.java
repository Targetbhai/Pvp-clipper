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

        long size = (long) width * height * 4;
        if (slot.size != size) allocate(dev, slot, size);
        slot.width = width;
        slot.height = height;
        slot.bgra = bgra;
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

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.get(0).imageExtent().set(width, height, 1);
            vkCmdCopyImageToBuffer(commands, handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, slot.buffer, region);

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

    /** Downscales to at most 1280x720 while reading, and outputs bottom-up RGBA like OpenGL. */
    private void read(Slot s) {
        s.pending = false;
        double factor = Math.min(1.0, Math.min(1280.0 / s.width, 720.0 / s.height));
        int w = Math.max(2, (int) (s.width * factor) & ~1);
        int h = Math.max(2, (int) (s.height * factor) & ~1);
        byte[] out = new byte[w * h * 4];
        byte[] row = new byte[s.width * 4];
        for (int y = 0; y < h; y++) {
            int sy = (int) ((long) y * s.height / h);
            s.mapped.get(sy * s.width * 4, row);
            int to = (h - 1 - y) * w * 4;
            for (int x = 0; x < w; x++, to += 4) {
                int from = (int) ((long) x * s.width / w) * 4;
                out[to] = row[from + (s.bgra ? 2 : 0)];
                out[to + 1] = row[from + 1];
                out[to + 2] = row[from + (s.bgra ? 0 : 2)];
                out[to + 3] = (byte) 255;
            }
        }
        CaptureService.accept(out, w, h, s.timeNs);
    }

    private void allocate(VkDevice dev, Slot s, long size) {
        free(s);
        s.device = dev;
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
            s.size = size;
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
        s.buffer = 0; s.memory = 0; s.size = 0; s.mapped = null; s.pending = false;
    }

    @Override public void close() {
        active = null;
        for (Slot s : slots) if (s.device != null) { vkDeviceWaitIdle(s.device); free(s); }
    }

    private static final class Slot {
        VkDevice device;
        long buffer, memory, size, timeNs;
        int width, height;
        boolean bgra, pending;
        ByteBuffer mapped;
    }
}
