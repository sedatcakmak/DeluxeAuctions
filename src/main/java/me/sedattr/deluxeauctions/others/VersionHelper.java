package me.sedattr.deluxeauctions.others;

import org.bukkit.Bukkit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses "1.8.8-R0.1", "1.20.4-R0.1-SNAPSHOT", "26.1.2-R0.1-SNAPSHOT". */
public final class VersionHelper {
    private static final Pattern P = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static int[] current;

    private VersionHelper() {}

    /** @return {major, minor, patch}; unknown -> {1, 8, 0}. Pure function, unit-testable without a server. */
    public static int[] parse(String s) {
        if (s != null) {
            Matcher m = P.matcher(s);
            if (m.find())
                return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
        }
        return new int[]{1, 8, 0};
    }

    /** Old-style int used by existing `version >= 13` checks: 1.x -> x (8..21), 26.y -> 126 (always above 21). */
    public static int legacy(int[] v) {
        return v[0] > 1 ? 100 + v[0] : v[1];
    }

    public static int[] current() {
        if (current == null) current = parse(Bukkit.getBukkitVersion());
        return current;
    }

    public static int version() {
        return legacy(current());
    }

    public static boolean isAtLeast(int[] v, int major, int minor, int patch) {
        if (v[0] != major) return v[0] > major;
        if (v[1] != minor) return v[1] > minor;
        return v[2] >= patch;
    }

    /** e.g. isAtLeast(1, 20, 5) for data components / new GameProfile; isAtLeast(1, 21, 4) for CustomModelDataComponent. */
    public static boolean isAtLeast(int major, int minor, int patch) {
        return isAtLeast(current(), major, minor, patch);
    }
}
