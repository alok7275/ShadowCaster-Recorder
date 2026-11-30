package com.shadowcasterfx.recorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Settings stored in config/shadowcast_recorder.json. */
public final class RecorderConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static RecorderConfig instance = new RecorderConfig();

    /** Folder for the videos. Empty = <game folder>/recordings. */
    public String folder = "";
    /** Frames per second, 5 to 60. */
    public int fps = 30;
    /** 1 = full window size, 2 = half size (lighter on weak PCs and phones), 3 = third. */
    public int scaleDown = 1;
    /** JPEG quality 30 to 100. Higher = better picture and bigger files. */
    public int jpegQuality = 85;
    /** Frames that may wait for encoding. Higher uses more RAM. */
    public int bufferFrames = 6;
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
        scaleDown = Math.max(1, Math.min(4, scaleDown));
        jpegQuality = Math.max(30, Math.min(100, jpegQuality));
        bufferFrames = Math.max(2, Math.min(16, bufferFrames));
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
