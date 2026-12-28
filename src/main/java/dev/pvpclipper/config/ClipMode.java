package dev.pvpclipper.config;

public enum ClipMode {
    FULL("Full Record", 0), LAST_15("Last 15s", 15), LAST_30("Last 30s", 30), LAST_60("Last 1m", 60);
    public final String label;
    public final int seconds;
    ClipMode(String label, int seconds) { this.label = label; this.seconds = seconds; }
    public ClipMode next() { return values()[(ordinal() + 1) % values().length]; }
}
