package com.nightbeam.donutshards.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

public final class YamlKeyMerger {
    public static final List<String> MANAGED_FILES = List.of(
            "config.yml",
            "database.yml",
            "messages.yml",
            "zones.yml",
            "shop.yml",
            "gui.yml",
            "kills.yml"
    );

    private YamlKeyMerger() {
    }

    /**
     * Adds missing keys to every managed file.
     *
     * @throws IllegalStateException if a file is not valid YAML or cannot be read. It is left exactly as it is, and the
     *                               caller must not carry on with the empty settings it would otherwise load as.
     */
    public static void mergeAll(Plugin plugin) {
        var unreadable = new ArrayList<String>();
        for (var file : MANAGED_FILES) {
            try {
                merge(plugin, file);
            } catch (IOException | InvalidConfigurationException error) {
                plugin.getLogger().severe(file + " could not be read and was left unchanged: " + error.getMessage());
                unreadable.add(file);
            }
        }
        if (!unreadable.isEmpty()) {
            throw new IllegalStateException("Fix the YAML in " + String.join(", ", unreadable) + " and try again.");
        }
    }

    public static void merge(Plugin plugin, String filename) throws IOException, InvalidConfigurationException {
        var dataFile = new File(plugin.getDataFolder(), filename);
        var defaults = loadDefault(plugin, filename);
        if (defaults == null || defaults.getKeys(false).isEmpty()) {
            return;
        }
        if (!dataFile.exists()) {
            plugin.saveResource(filename, false);
            return;
        }
        try {
            mergeFile(dataFile, filename, defaults);
        } catch (UncheckedIOException error) {
            plugin.getLogger().log(Level.WARNING, "Could not save merged " + filename, error.getCause());
        }
    }

    /** Merges into an existing file. Nothing is written if the file cannot be read. */
    static void mergeFile(File file, String filename, ConfigurationSection defaults)
            throws IOException, InvalidConfigurationException {
        // Not loadConfiguration: it returns an empty config for a broken file, which would then be saved over it.
        var existing = new YamlConfiguration();
        existing.load(file);
        mergeInto(filename, existing, defaults);
        try {
            existing.save(file);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    public static YamlConfiguration loadDefault(Plugin plugin, String filename) {
        try (var stream = plugin.getResource(filename)) {
            if (stream == null) {
                return new YamlConfiguration();
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException error) {
            plugin.getLogger().log(Level.WARNING, "Could not read default " + filename, error);
            return new YamlConfiguration();
        }
    }

    /**
     * {@link #mergeMissing} with one exception: an operator's shop layout is never changed. Example categories are
     * not added to an existing shop.yml, and Daily Deals arrive switched off (the example slots may be taken).
     */
    static void mergeInto(String filename, ConfigurationSection target, ConfigurationSection defaults) {
        if (!"shop.yml".equals(filename)) {
            mergeMissing(target, defaults);
            return;
        }
        var hadDeals = target.contains("deals");
        for (var key : defaults.getKeys(false)) {
            if ("categories".equals(key) && target.contains(key)) {
                continue;
            }
            if (!target.contains(key)) {
                target.set(key, defaults.get(key));
            } else if (target.isConfigurationSection(key) && defaults.isConfigurationSection(key)) {
                mergeMissing(target.getConfigurationSection(key), defaults.getConfigurationSection(key));
            }
        }
        if (!hadDeals && target.isConfigurationSection("deals")) {
            target.set("deals.enabled", false);
        }
    }

    static void mergeMissing(ConfigurationSection target, ConfigurationSection defaults) {
        for (var key : defaults.getKeys(false)) {
            if (!target.contains(key)) {
                target.set(key, defaults.get(key));
            } else if (target.isConfigurationSection(key) && defaults.isConfigurationSection(key)) {
                mergeMissing(target.getConfigurationSection(key), defaults.getConfigurationSection(key));
            }
        }
    }
}
