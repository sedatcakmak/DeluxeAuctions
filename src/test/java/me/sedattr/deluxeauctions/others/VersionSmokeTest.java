package me.sedattr.deluxeauctions.others;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileInputStream;
import java.io.Reader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class VersionSmokeTest {
    @Test void parsing() {
        assertArrayEquals(new int[]{1, 8, 8}, VersionHelper.parse("1.8.8-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{1, 12, 2}, VersionHelper.parse("1.12.2-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{1, 16, 5}, VersionHelper.parse("1.16.5-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{1, 20, 4}, VersionHelper.parse("1.20.4-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{1, 21, 4}, VersionHelper.parse("1.21.4-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{1, 21, 11}, VersionHelper.parse("1.21.11-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{26, 1, 2}, VersionHelper.parse("26.1.2-R0.1-SNAPSHOT"));
        assertArrayEquals(new int[]{26, 3, 0}, VersionHelper.parse("26.3-R0.1-SNAPSHOT"));
        assertEquals(8, VersionHelper.legacy(VersionHelper.parse("1.8.8-R0.1")));
        assertTrue(VersionHelper.legacy(VersionHelper.parse("26.3-R0.1")) > 21);
        assertTrue(VersionHelper.isAtLeast(VersionHelper.parse("26.1.2"), 1, 21, 4));
        assertFalse(VersionHelper.isAtLeast(VersionHelper.parse("1.20.4"), 1, 20, 5));
    }
    // Every bundled .yml (found in src/main/resources) must parse; load() throws on a syntax error unlike loadConfiguration().
    @Test void resourcesLoad() throws Exception {
        File[] files = new File("src/main/resources").listFiles((dir, name) -> name.endsWith(".yml"));
        assertNotNull(files);
        assertTrue(files.length >= 6);
        for (File file : files) {
            YamlConfiguration yaml = new YamlConfiguration();
            try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                yaml.load(reader);
            }
            assertFalse(yaml.getKeys(false).isEmpty(), file.getName());
        }

        YamlConfiguration plugin = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/plugin.yml"), StandardCharsets.UTF_8));
        assertEquals("4.4", plugin.getString("version"));
        assertEquals("1.13", plugin.getString("api-version"));
        assertTrue(plugin.getBoolean("folia-supported"));
    }

    // database.yml is a bundled default file and the dev-branch menus/messages must be present.
    @Test void devPortResources() throws Exception {
        YamlConfiguration database = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/database.yml"), StandardCharsets.UTF_8));
        assertEquals("sqlite", database.getString("database.type"));
        assertTrue(database.isConfigurationSection("database.mysql_settings"));

        YamlConfiguration config = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        assertFalse(config.contains("database"), "database settings live in database.yml now");
        assertTrue(config.contains("settings.round_duration_pricing"));
        assertTrue(config.contains("settings.duration_fee.max_price_percent"));
        assertTrue(config.contains("permissions.admin_commands.transfer"));
        assertTrue(config.contains("commands.transfer"));

        YamlConfiguration menus = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/menus.yml"), StandardCharsets.UTF_8));
        assertTrue(menus.isConfigurationSection("relist_auctions"));
        assertTrue(menus.isConfigurationSection("manage_auctions.relist"));
        assertTrue(menus.isConfigurationSection("auctions_menu.auction_filter.currency_filter"));

        YamlConfiguration messages = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/messages.yml"), StandardCharsets.UTF_8));
        for (String key : new String[]{"relisted", "relist_nothing", "relist_not_enough_money", "admin_transferred", "admin_transfer_usage", "wrong_player"})
            assertTrue(messages.contains(key), key);
    }

    @Test void messagesAndFileVersion() {
        YamlConfiguration messages = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/messages.yml"), StandardCharsets.UTF_8));
        assertTrue(messages.contains("low_bid"));
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        assertEquals(1.6, config.getDouble("file_versions"));
    }
}
