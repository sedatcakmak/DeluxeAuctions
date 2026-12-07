package me.sedattr.deluxeauctions.database;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseConfigMigratorTest {
    private static final String CONFIG = String.join("\n",
            "# main settings",
            "settings:",
            "  enable_plugin: true # keep me",
            "",
            "# PLUGIN DATABASE",
            "database:",
            "  type: \"mysql\"",
            "  table_prefix: \"da_\"",
            "  mysql_settings: # FOR MYSQL DATABASE",
            "    link: \"org.mariadb.jdbc.Driver\"",
            "    url: \"jdbc:mariadb://localhost:3306/auction\"",
            "    user: \"root\"",
            "    password: \"pa$$ word: #1\"",
            "",
            "# PLUGIN ADDONS",
            "addons:",
            "  bungeecord: false",
            "file_versions: 1.5",
            "");

    private static YamlConfiguration load(File file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        return yaml;
    }

    private void checkMigrated(File dir) throws Exception {
        YamlConfiguration database = load(new File(dir, "database.yml"));
        assertEquals("mysql", database.getString("database.type"));
        assertEquals("da_", database.getString("database.table_prefix"));
        assertEquals("org.mariadb.jdbc.Driver", database.getString("database.mysql_settings.link"));
        assertEquals("jdbc:mariadb://localhost:3306/auction", database.getString("database.mysql_settings.url"));
        assertEquals("root", database.getString("database.mysql_settings.user"));
        assertEquals("pa$$ word: #1", database.getString("database.mysql_settings.password"));

        YamlConfiguration config = load(new File(dir, "config.yml"));
        assertFalse(config.contains("database"));
        assertTrue(config.getBoolean("settings.enable_plugin"));
        assertFalse(config.getBoolean("addons.bungeecord", true));
        assertEquals(1.5, config.getDouble("file_versions"));

        // The old config.yml is kept in backups/ with the legacy section intact.
        File[] backups = new File(dir, "backups").listFiles((d, name) -> name.startsWith("config_before_database_move_"));
        assertNotNull(backups);
        assertEquals(1, backups.length);
        assertEquals("mysql", load(backups[0]).getString("database.type"));
    }

    @Test
    void movesLegacySectionAndIsIdempotent(@TempDir File dir) throws Exception {
        Files.writeString(new File(dir, "config.yml").toPath(), CONFIG, StandardCharsets.UTF_8);

        List<String> log = new ArrayList<>();
        assertEquals(DatabaseConfigMigrator.Result.MIGRATED, DatabaseConfigMigrator.migrate(dir, log));
        checkMigrated(dir);

        String databaseBefore = Files.readString(new File(dir, "database.yml").toPath());
        String configBefore = Files.readString(new File(dir, "config.yml").toPath());

        // Second run (next startup): nothing to do, nothing rewritten.
        assertEquals(DatabaseConfigMigrator.Result.NOT_NEEDED, DatabaseConfigMigrator.migrate(dir, log));
        assertEquals(databaseBefore, Files.readString(new File(dir, "database.yml").toPath()));
        assertEquals(configBefore, Files.readString(new File(dir, "config.yml").toPath()));
        assertEquals(1, new File(dir, "backups").listFiles().length);
    }

    @Test
    void worksWithWindowsLineEndings(@TempDir File dir) throws Exception {
        Files.writeString(new File(dir, "config.yml").toPath(), CONFIG.replace("\n", "\r\n"), StandardCharsets.UTF_8);

        assertEquals(DatabaseConfigMigrator.Result.MIGRATED, DatabaseConfigMigrator.migrate(dir, new ArrayList<>()));
        checkMigrated(dir);
    }

    @Test
    void neverOverwritesExistingDatabaseFile(@TempDir File dir) throws Exception {
        Files.writeString(new File(dir, "config.yml").toPath(), CONFIG, StandardCharsets.UTF_8);
        String existing = "database:\n  type: \"sqlite\"\n";
        Files.writeString(new File(dir, "database.yml").toPath(), existing, StandardCharsets.UTF_8);

        assertEquals(DatabaseConfigMigrator.Result.NOT_NEEDED, DatabaseConfigMigrator.migrate(dir, new ArrayList<>()));
        assertEquals(existing, Files.readString(new File(dir, "database.yml").toPath()));
        // config.yml is untouched, so the legacy keys stay readable.
        assertEquals("mysql", load(new File(dir, "config.yml")).getString("database.type"));
        assertFalse(new File(dir, "backups").exists());
    }

    @Test
    void nothingToMoveWithoutLegacySection(@TempDir File dir) throws Exception {
        String config = "settings:\n  enable_plugin: true\n";
        Files.writeString(new File(dir, "config.yml").toPath(), config, StandardCharsets.UTF_8);

        assertEquals(DatabaseConfigMigrator.Result.NOT_NEEDED, DatabaseConfigMigrator.migrate(dir, new ArrayList<>()));
        assertFalse(new File(dir, "database.yml").exists());
        assertEquals(config, Files.readString(new File(dir, "config.yml").toPath()));
    }

    @Test
    void removeBlockKeepsOtherLines() {
        String text = "a: 1\n# PLUGIN DATABASE\ndatabase:\n  type: sqlite\n\n# next\nb: 2\n";
        String result = DatabaseConfigMigrator.removeTopLevelBlock(text);
        assertNotNull(result);
        assertTrue(result.contains("a: 1"));
        assertTrue(result.contains("b: 2"));
        assertTrue(result.contains("# next"));
        assertFalse(result.contains("type: sqlite"));
        // two database keys: refuse to guess
        assertNull(DatabaseConfigMigrator.removeTopLevelBlock("database:\n  a: 1\ndatabase:\n  b: 2\n"));
    }
}
