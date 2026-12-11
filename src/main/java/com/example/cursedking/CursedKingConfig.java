package com.example.cursedking;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** User-editable slash settings stored in config/cursedking.json. */
final class CursedKingConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("cursedking.json");
    private static Settings settings;

    static final class SlashSettings {
        public float damage = 300.0f;
        public double length = 8.0;
        public double thickness = 1.0;
    }

    static final class Settings {
        public SlashSettings horizontal = new SlashSettings();
        public SlashSettings vertical = new SlashSettings();
        public boolean cuttingEnabled = true;
        public double cuttingWidth = 0.6;
        public double travelSpeed = 2.4;
    }

    static Settings get() {
        if (settings == null) load();
        return settings;
    }

    private static void load() {
        try {
            Files.createDirectories(FILE.getParent());
            if (Files.exists(FILE)) {
                Settings loaded = GSON.fromJson(Files.readString(FILE), Settings.class);
                settings = loaded == null ? new Settings() : loaded;
                if (settings.horizontal == null) settings.horizontal = new SlashSettings();
                if (settings.vertical == null) settings.vertical = new SlashSettings();
            } else {
                settings = new Settings();
            }
            save();
        } catch (IOException | RuntimeException e) {
            settings = new Settings();
            System.err.println("[Cursed King] Could not load config; using defaults: " + e.getMessage());
        }
    }

    private static void save() {
        try {
            Files.writeString(FILE, GSON.toJson(settings));
        } catch (IOException e) {
            System.err.println("[Cursed King] Could not save config: " + e.getMessage());
        }
    }
}
