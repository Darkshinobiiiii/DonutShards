package com.nightbeam.donutshards.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class YamlKeyMergerBrokenFileTest {
    @Test
    void aFileWithAYamlMistakeIsLeftExactlyAsItWas(@TempDir Path directory) throws Exception {
        var file = directory.resolve("config.yml");
        var broken = "server-id: lobby\ncurrencies:\n  - id: \"a:b\"\n   singular: A\n";
        Files.writeString(file, broken);
        var defaults = new YamlConfiguration();
        defaults.set("server-id", "server-1");
        defaults.set("debug", false);

        assertThatThrownBy(() -> YamlKeyMerger.mergeFile(file.toFile(), "config.yml", defaults))
                .isInstanceOf(InvalidConfigurationException.class);
        assertThat(Files.readString(file)).isEqualTo(broken);

        Files.writeString(file, "server-id: lobby\n");
        YamlKeyMerger.mergeFile(file.toFile(), "config.yml", defaults);
        assertThat(Files.readString(file)).contains("server-id: lobby").contains("debug: false");
    }
}
