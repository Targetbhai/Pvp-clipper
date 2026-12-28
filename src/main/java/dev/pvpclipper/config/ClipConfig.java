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
    private ClipConfig() {}
    public static void load() {
        try (Reader r = Files.newBufferedReader(FILE)) {
            Data d = GSON.fromJson(r, Data.class);
            if (d != null) { enabled = d.enabled; if (d.mode != null) mode = d.mode; }
        } catch (Exception ignored) { }
    }
    public static void save() {
        try { Files.createDirectories(FILE.getParent()); try (Writer w = Files.newBufferedWriter(FILE)) { GSON.toJson(new Data(enabled, mode), w); } }
        catch (Exception e) { System.err.println("PvP Clipper: could not save config: " + e.getMessage()); }
    }
    private record Data(boolean enabled, ClipMode mode) {}
}
