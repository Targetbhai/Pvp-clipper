package dev.pvpclipper.capture;

import net.minecraft.client.MinecraftClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class ClipPaths {
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private ClipPaths() {}
    static Path next() throws Exception {
        Path game = MinecraftClient.getInstance().runDirectory.toPath();
        Path primary;
        if (isAndroid()) primary = Path.of("/storage/emulated/0/Movies/MinecraftClips");
        else primary = Path.of(System.getProperty("user.home", "."), "Videos", "MinecraftClips");
        try { Files.createDirectories(primary); if (Files.isWritable(primary)) return unique(primary); }
        catch (Exception ignored) { }
        Path fallback = game.resolve("clips");
        Files.createDirectories(fallback);
        return unique(fallback);
    }
    private static Path unique(Path dir) {
        String base = "clip_" + LocalDateTime.now().format(NAME);
        Path candidate = dir.resolve(base + ".mp4");
        for (int n = 1; Files.exists(candidate); n++) candidate = dir.resolve(base + "_" + n + ".mp4");
        return candidate;
    }
    static boolean isAndroid() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String vendor = System.getProperty("java.vendor", "").toLowerCase(Locale.ROOT);
        return os.contains("android") || vendor.contains("android") || System.getenv("POJAV_RENDERER") != null
                || System.getenv("POJAVLAUNCHER") != null || System.getenv("ZALITH") != null
                || System.getenv("ANDROID_ROOT") != null || System.getenv("ANDROID_DATA") != null;
    }
    static void mediaScan(Path path) {
        if (!isAndroid()) return;
        try { new ProcessBuilder("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                "-d", path.toUri().toString()).redirectErrorStream(true).start(); }
        catch (Exception ignored) { }
    }
}
