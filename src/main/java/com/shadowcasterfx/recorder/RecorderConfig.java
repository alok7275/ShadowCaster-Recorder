package com.shadowcasterfx.recorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Settings stored in config/shadowcast_recorder.json (also editable in the in-game Settings screen). */
public final class RecorderConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static RecorderConfig instance = new RecorderConfig();

    /** Folder for the videos. Empty = <game folder>/recordings. */
    public String folder = "";
    /** Frames per second, 5 to 60. */
    public int fps = 30;
    /** Video height in pixels (120 to 1080). 0 = same as the game window. */
    public int height = 720;
    /** JPEG quality 30 to 100 = the "bitrate" setting. Higher = better picture and bigger files. */
    public int jpegQuality = 80;
    /** Frames that may wait for encoding. Higher uses more RAM. */
    public int bufferFrames = 4;
    /** Encoder threads. 0 = automatic. */
    public int threads = 0;

    public static RecorderConfig get() {
        return instance;
    }

    public Path resolvedFolder() {
        if (folder == null || folder.isBlank()) {
            return FabricLoader.getInstance().getGameDir().resolve("recordings");
        }
        return Paths.get(folder.trim());
    }

    private void clamp() {
        fps = Math.max(5, Math.min(60, fps));
        if (height != 0) height = Math.max(120, Math.min(2160, height));
        jpegQuality = Math.max(30, Math.min(100, jpegQuality));
        bufferFrames = Math.max(2, Math.min(12, bufferFrames));
        threads = Math.max(0, Math.min(8, threads));
        if (folder == null) folder = "";
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("shadowcast_recorder.json");
    }

    public static void load() {
        Path p = file();
        try {
            if (Files.exists(p)) {
                RecorderConfig c = GSON.fromJson(Files.readString(p), RecorderConfig.class);
                if (c != null) instance = c;
            }
        } catch (Exception ignored) {
            instance = new RecorderConfig();
        }
        instance.clamp();
        save();
    }

    public static void save() {
        try {
            instance.clamp();
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(instance));
        } catch (IOException ignored) {
        }
    }
}
