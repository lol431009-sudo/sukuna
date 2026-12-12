package com.example.cursedking;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * All gameplay balancing values live in config/cursedking.json.
 * Values are loaded once at startup; restart the game after editing the file.
 */
final class CursedKingConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("cursedking.json");
    private static Settings settings;

    static final class AbilityCost {
        public float cost;
        public int cooldownTicks;
        AbilityCost(float cost, int cooldownTicks) {
            this.cost = cost;
            this.cooldownTicks = cooldownTicks;
        }
    }

    static final class SlashSettings {
        public float cost = 150.0f;
        public int cooldownTicks = 100;
        public float damage = 300.0f;
        public double length = 8.0;
        public double thickness = 1.0;
        public double range = 100.0;
    }

    static final class CleaveSettings {
        public float cost = 50.0f;
        public int cooldownTicks = 10;
        public float baseDamage = 60.0f;
        public float maxHealthMultiplier = 0.5f;
        public double range = 9.0;
        public double aimDot = 0.5;
        public double visualWidth = 4.8;
        public double visualHeight = 2.4;
    }

    static final class FlameSettings {
        public float cost = 250.0f;
        public int cooldownTicks = 60;
        public double aimRange = 150.0;
        public double projectileSpeed = 3.2;
        public int chargeTicks = 10;
        public double damageRadius = 12.0;
        public float damage = 400.0f;
        public double terrainWipeRadius = 12.0;
        public double visualSpread = 3.0;
        public int lavaPatchCount = 6;
        public double lavaPatchRadius = 4.5;
    }

    static final class DomainSettings {
        public int durationTicks = 1200;
        public float cost = 600.0f;
        public int cooldownTicks = 1200;
        public int flattenRadius = 200;
        public int domeRadius = 40;
        public float energyDrainPerTick = 3.0f;
        public float damage = 500.0f;
        public int damageIntervalTicks = 5;
    }

    static final class EnergySettings {
        public float maximum = 1000.0f;
        public float passiveRestorationPerTick = 1.0f;
    }

    static final class ComboSettings {
        public float activationCost = 0.0f;
        public int cooldownTicks = 100;
        public float energyDrainPerTick = 18.0f;
        public int pulseIntervalTicks = 4;
        public double patternSize = 28.0;
        public double patternSpacing = 6.0;
    }

    static final class Settings {
        public EnergySettings energy = new EnergySettings();
        public SlashSettings horizontal = new SlashSettings();
        public SlashSettings vertical = new SlashSettings();
        public CleaveSettings cleave = new CleaveSettings();
        public FlameSettings flame = new FlameSettings();
        public DomainSettings domain = new DomainSettings();
        public ComboSettings combo = new ComboSettings();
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
            } else {
                settings = new Settings();
            }
            // Fill missing sections when upgrading from an older config file.
            if (settings.energy == null) settings.energy = new EnergySettings();
            if (settings.horizontal == null) settings.horizontal = new SlashSettings();
            if (settings.vertical == null) settings.vertical = new SlashSettings();
            if (settings.cleave == null) settings.cleave = new CleaveSettings();
            if (settings.flame == null) settings.flame = new FlameSettings();
            if (settings.domain == null) settings.domain = new DomainSettings();
            if (settings.combo == null) settings.combo = new ComboSettings();
            // New R+G lattice settings: migrate older JSON files with missing values.
            if (settings.combo.patternSize <= 0) settings.combo.patternSize = 28.0;
            if (settings.combo.patternSpacing <= 0) settings.combo.patternSpacing = 6.0;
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
