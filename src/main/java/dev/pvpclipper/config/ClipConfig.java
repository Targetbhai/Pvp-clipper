package dev.pvpclipper.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ClipConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pvpclipper.json");
    public static volatile boolean enabled = true;
    public static volatile ClipMode mode = ClipMode.LAST_15;
    /** Video frames per second; 0 means auto. */
    public static volatile int fps = 0;
    private ClipConfig() {}
    public static int nextFps() { return switch (fps) { case 0 -> 30; case 30 -> 60; case 60 -> 90; default -> 0; }; }
    public static void load() {
        try (Reader r = Files.newBufferedReader(FILE)) {
            Data d = GSON.fromJson(r, Data.class);
            if (d != null) { enabled = d.enabled; if (d.mode != null) mode = d.mode; fps = d.fps == 30 || d.fps == 60 || d.fps == 90 ? d.fps : 0; }
        } catch (Exception ignored) { }
    }
    public static void save() {
        try { Files.createDirectories(FILE.getParent()); try (Writer w = Files.newBufferedWriter(FILE)) { GSON.toJson(new Data(enabled, mode, fps), w); } }
        catch (Exception e) { System.err.println("PvP Clipper: could not save config: " + e.getMessage()); }
    }
    private record Data(boolean enabled, ClipMode mode, int fps) {}
}
