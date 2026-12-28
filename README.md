# PvP Clipper

Fabric client project targeting Minecraft 1.21.1 and Java 21. It adds a ModMenu configuration screen and a remappable F8 save key. With OpenGL, the render hook reads the Minecraft framebuffer through fenced PBOs and sends copied frames to a daemon worker. F8 toggles Full Record mode; in rolling modes it writes the buffered clip.

## Build

1. Install a Java 21 JDK and Gradle 8.10 or newer.
2. From this directory run `gradle build`.
3. The mod jar is written to `build/libs/pvp-clipper-1.0.0.jar`.
4. Put the jar in the Minecraft 1.21.1 `mods` folder along with Fabric API. ModMenu is optional and supplies the configuration entry.

JCodec supplies pure-Java H.264 encoding and MP4 muxing. Rolling frames are zlib-compressed RGBA packets in a fixed 192 MiB ring. The worker saves at up to 30 FPS and downscales captures above 1920x1080 on PC or 1280x720 on Android launchers. Because ring storage has a fixed byte cap, highly detailed scenes can retain less than the selected time window. Its software encoder is CPU intensive; lower capture resolution/FPS is recommended on slower systems. Clips contain video only.

VulkanMod capture is disabled when VulkanMod is detected because there is no stable public third-party readback hook available to this mod. No VulkanMod classes are linked or required.
