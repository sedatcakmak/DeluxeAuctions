package me.sedattr.deluxeauctions.others;

import com.google.common.collect.ImmutableMultimap;
import me.sedattr.deluxeauctions.DeluxeAuctions;
import net.kyori.adventure.text.Component;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.yaml.snakeyaml.external.biz.base64Coder.Base64Coder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Utils {
    private static String sanitizeForCommand(String input) {
        if (input == null) return "";
        return input.replaceAll("[;&|`$(){}\\[\\]!#]", "")
                    .replaceAll("\\s+", " ")
                    .trim();
    }

    public static boolean hasPermission(CommandSender player, String... strings) {
        if (player.isOp())
            return true;
        if (strings.length < 2)
            return true;

        String type = strings[0];
        String object = strings[1];
        ConfigurationSection section = DeluxeAuctions.getInstance().configFile.getConfigurationSection("permissions." + type);
        if (section == null)
            return true;

        String enabled = section.getString("enabled");
        if (enabled != null && !enabled.isEmpty() && !section.getBoolean("enabled"))
            return !type.equalsIgnoreCase("bypass");

        if (type.equals("item") || type.equals("category")) {
            String permission = section.getString("permission");
            if (permission == null || permission.isEmpty())
                return true;

            permission = permission
                    .replace("%" + type + "_name%", object);

            List<String> list = section.getStringList(type + "_list");
            if (list.contains(object))
                return player.hasPermission(permission);
            else
                return true;
        }

        String permission = section.getString(object);
        if (permission == null || permission.isEmpty())
            return true;

        return player.hasPermission(permission);
    }

    public static String strip(String text) {
        if (text == null || text.isEmpty())
            return "";

        text = Utils.colorize(text);
        return ChatColor.stripColor(text);
    }

    public static void changeName(ItemStack item, String name, PlaceholderUtil placeholderUtil) {
        if (item == null)
            return;
        if (name.isEmpty())
            return;

        ItemMeta meta = item.getItemMeta();
        if (meta == null)
            return;

        meta.setDisplayName(colorize(replacePlaceholders(name, placeholderUtil)));

        item.setItemMeta(meta);
    }

    public static void changeLore(ItemStack item, List<String> lore, PlaceholderUtil placeholderUtil) {
        if (item == null)
            return;
        if (lore.isEmpty())
            return;

        ItemMeta meta = item.getItemMeta();
        if (meta == null)
            return;

        List<String> newLore = new ArrayList<>();

        for (String line : lore)
            newLore.add(Utils.colorize(replacePlaceholders(line, placeholderUtil)));

        meta.setLore(newLore);
        item.setItemMeta(meta);
    }

    private static final Pattern HEX_PATTERN = Pattern.compile("#([a-fA-F0-9]{6})");

    public static String hex(String message) {
        if (message == null || message.isEmpty())
            return "";

        // Fast path: no '#' means there is nothing to translate, which holds for almost every
        // config line. Avoids allocating a Matcher for each lore line of each item.
        if (message.indexOf('#') < 0)
            return ChatColor.translateAlternateColorCodes('&', message);

        Matcher matcher = HEX_PATTERN.matcher(message);
        if (!matcher.find())
            return ChatColor.translateAlternateColorCodes('&', message);

        // Single pass. The previous version recompiled the Pattern on every call, ran
        // String#replace across the whole message per match and then restarted matching from
        // index 0 -- quadratic on lines with several hex colours, and this runs for every lore
        // line of every item on every menu refresh (once per second, per viewer).
        StringBuilder builder = new StringBuilder(message.length() + 16);
        do {
            String hex = matcher.group(1);

            StringBuilder replacement = new StringBuilder(14).append("&x");
            for (int i = 0; i < hex.length(); i++)
                replacement.append('&').append(hex.charAt(i));

            matcher.appendReplacement(builder, replacement.toString());
        } while (matcher.find());
        matcher.appendTail(builder);

        return ChatColor.translateAlternateColorCodes('&', builder.toString());
    }

    public static String colorize(String s) {
        if (s == null || s.isEmpty())
            return "";

        if (DeluxeAuctions.getInstance().version < 16)
            return ChatColor.translateAlternateColorCodes('&', s);

        return hex(s);
    }

    // 1.21.4 turned custom_model_data into a structured component (floats/flags/strings/colors)
    // and deprecated the plain int setter. Resource packs select their model through a
    // range_dispatch on floats[0], so writing only the legacy int leaves modern packs with no
    // value to dispatch on and the item renders with its default texture.
    // The component API is reached by reflection (holder below), so no 1.21.4+ type is linked
    // on older servers.
    private static final class CustomModelDataComponentCompat {
        private static final java.lang.reflect.Method GET;
        private static final java.lang.reflect.Method SET;
        private static final java.lang.reflect.Method HAS;
        private static final java.lang.reflect.Method GET_FLOATS;
        private static final java.lang.reflect.Method SET_FLOATS;
        private static final boolean SUPPORTED;

        static {
            java.lang.reflect.Method get = null, set = null, has = null, getFloats = null, setFloats = null;
            boolean supported = false;
            if (VersionHelper.isAtLeast(1, 21, 4)) {
                try {
                    Class<?> component = Class.forName("org.bukkit.inventory.meta.components.CustomModelDataComponent");
                    get = ItemMeta.class.getMethod("getCustomModelDataComponent");
                    set = ItemMeta.class.getMethod("setCustomModelDataComponent", component);
                    has = ItemMeta.class.getMethod("hasCustomModelDataComponent");
                    getFloats = component.getMethod("getFloats");
                    setFloats = component.getMethod("setFloats", List.class);
                    supported = true;
                } catch (Throwable ignored) {
                }
            }
            GET = get;
            SET = set;
            HAS = has;
            GET_FLOATS = getFloats;
            SET_FLOATS = setFloats;
            SUPPORTED = supported;
        }
    }

    /**
     * Writes {@code model} in whichever representation the running server understands.
     */
    @SuppressWarnings("deprecation")
    public static void applyCustomModelData(ItemMeta meta, int model) {
        if (meta == null || model == 0)
            return;

        if (!CustomModelDataComponentCompat.SUPPORTED) {
            meta.setCustomModelData(model);
            return;
        }

        try {
            Object component = CustomModelDataComponentCompat.GET.invoke(meta);
            CustomModelDataComponentCompat.SET_FLOATS.invoke(component, Collections.singletonList((float) model));
            CustomModelDataComponentCompat.SET.invoke(meta, component);
        } catch (Throwable e) {
            meta.setCustomModelData(model);
        }
    }

    /**
     * Reads the custom model data back, covering both representations so that config-driven
     * matching (categories, blacklist) keeps working for items that carry only the component.
     */
    @SuppressWarnings("deprecation")
    public static int getCustomModelData(ItemMeta meta) {
        if (meta == null)
            return 0;

        if (meta.hasCustomModelData())
            return meta.getCustomModelData();

        if (CustomModelDataComponentCompat.SUPPORTED) {
            try {
                if ((Boolean) CustomModelDataComponentCompat.HAS.invoke(meta)) {
                    Object component = CustomModelDataComponentCompat.GET.invoke(meta);
                    List<?> floats = (List<?>) CustomModelDataComponentCompat.GET_FLOATS.invoke(component);
                    if (floats != null && !floats.isEmpty())
                        return ((Number) floats.get(0)).intValue();
                }
            } catch (Throwable ignored) {
            }
        }

        return 0;
    }

    public static String itemToBase64(ItemStack item) {
        if (item == null)
            return "";

        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            BukkitObjectOutputStream dataOutput = new BukkitObjectOutputStream(outputStream);

            dataOutput.writeObject(item);
            dataOutput.close();
            return Base64Coder.encodeLines(outputStream.toByteArray());
        } catch (Throwable e) {
            // Catch Throwable, not Exception: deeply-nested items (shulker/bundle "container
            // bombs") overflow the NBT codec with a StackOverflowError, which is an Error and
            // would otherwise escape, abort the whole save batch and crash plugin shutdown.
            Logger.sendConsoleMessage("Item could not be serialized (" + item.getType() + "): " + e.getClass().getSimpleName(), Logger.LogLevel.WARN);
            return "";
        }
    }

    public static ItemStack itemFromBase64(String data) {
        try {
            if (data == null || data.isEmpty())
                return null;

            // Pre-check: Base64 encoded string length * 3/4 gives approximate decoded size
            if (data.length() > 1_398_102) { // ~1MB after Base64 decode
                Logger.sendConsoleMessage("SECURITY: Base64 input too large! (" + data.length() + " chars)", Logger.LogLevel.WARN);
                return null;
            }

            byte[] decoded = Base64Coder.decodeLines(data);
            if (decoded.length > 1_048_576) { // 1MB limit -- DoS prevention
                Logger.sendConsoleMessage("SECURITY: Base64 size limit exceeded! (" + decoded.length + " bytes)", Logger.LogLevel.WARN);
                return null;
            }

            ByteArrayInputStream inputStream = new ByteArrayInputStream(decoded);
            BukkitObjectInputStream dataInput = new BukkitObjectInputStream(inputStream);
            Object object = dataInput.readObject();
            dataInput.close();

            if (!(object instanceof ItemStack item))
                return null;
            if (item.getType() == null || item.getType() == Material.AIR)
                return null;

            return item;
        } catch (Throwable e) {
            // Throwable, not Exception: a crafted nested item can overflow the codec on load
            // too. Skip the single bad row instead of aborting the whole auction load.
            Logger.sendConsoleMessage("Base64 deserialization error: " + e.getClass().getSimpleName(), Logger.LogLevel.WARN);
            return null;
        }
    }

    // A crafted item can nest containers (shulker boxes, bundles) hundreds of levels deep.
    // Serializing it overflows the NBT codec with a StackOverflowError, so it must be rejected
    // before it ever enters an auction. Limits sit far above anything legitimate gameplay can
    // build (vanilla can't even nest a shulker inside a shulker).
    private static final int MAX_CONTAINER_DEPTH = 5;
    private static final int MAX_CONTAINER_NODES = 512;

    /** BundleMeta (1.17+) by name, so legacy servers never resolve the class. */
    private static final class BundleReflect {
        private static final Class<?> META;
        private static final java.lang.reflect.Method GET_ITEMS;

        static {
            Class<?> meta = null;
            java.lang.reflect.Method getItems = null;
            try {
                meta = Class.forName("org.bukkit.inventory.meta.BundleMeta");
                getItems = meta.getMethod("getItems");
            } catch (Throwable ignored) {
            }
            META = meta;
            GET_ITEMS = getItems;
        }

        @SuppressWarnings("unchecked")
        private static List<ItemStack> items(ItemMeta meta) throws ReflectiveOperationException {
            if (META == null || GET_ITEMS == null || !META.isInstance(meta))
                return null;

            return (List<ItemStack>) GET_ITEMS.invoke(meta);
        }
    }

    public static boolean isItemTooComplex(ItemStack item) {
        if (item == null)
            return false;

        try {
            ArrayDeque<AbstractMap.SimpleEntry<ItemStack, Integer>> queue = new ArrayDeque<>();
            queue.add(new AbstractMap.SimpleEntry<>(item, 0));
            int nodes = 0;

            while (!queue.isEmpty()) {
                AbstractMap.SimpleEntry<ItemStack, Integer> entry = queue.poll();
                ItemStack current = entry.getKey();
                int depth = entry.getValue();
                if (current == null || current.getType() == Material.AIR)
                    continue;

                if (depth > MAX_CONTAINER_DEPTH || ++nodes > MAX_CONTAINER_NODES)
                    return true;

                ItemMeta meta = current.getItemMeta();
                if (meta == null)
                    continue;

                List<ItemStack> inner = BundleReflect.items(meta);
                if (inner != null) {
                    for (ItemStack item2 : inner)
                        queue.add(new AbstractMap.SimpleEntry<>(item2, depth + 1));
                } else if (meta instanceof org.bukkit.inventory.meta.BlockStateMeta stateMeta && stateMeta.hasBlockState()) {
                    // InventoryHolder (not block.Container, which does not exist on 1.8) covers shulker boxes, chests, ...
                    if (stateMeta.getBlockState() instanceof org.bukkit.inventory.InventoryHolder holder)
                        for (ItemStack item2 : holder.getInventory().getContents())
                            queue.add(new AbstractMap.SimpleEntry<>(item2, depth + 1));
                }
            }
        } catch (Throwable t) {
            // Never block a listing because detection itself failed (e.g. a very old server
            // without BundleMeta). The serialize-side guard still protects shutdown.
            return false;
        }

        return false;
    }

    public static String replacePlaceholders(String message, PlaceholderUtil placeholderUtil) {
        if (placeholderUtil == null)
            return message;

        Map<String, String> placeholders = placeholderUtil.getPlaceholders();
        if (placeholders != null && !placeholders.isEmpty())
            for (Map.Entry<String, String> placeholder : placeholders.entrySet()) {
                String key = placeholder.getKey();
                String value = placeholder.getValue();

                message = message
                        .replace(key, value);
            }

        return message;
    }

    public static boolean isLaggy(Player player) {
        ConfigurationSection playerSection = DeluxeAuctions.getInstance().configFile.getConfigurationSection("settings.anti_lag.player");
        if (playerSection != null && playerSection.getBoolean("enabled")) {
            int maximumPing = playerSection.getInt("maximum_ping", 250);
            int playerPing = 0;
            if (VersionHelper.isAtLeast(1, 17, 0))
                playerPing = player.getPing();
            else {
                // Legacy servers (before Player#getPing): read the ping from the NMS handle.
                try {
                    Object entityPlayer = player.getClass().getMethod("getHandle").invoke(player);
                    playerPing = (int) entityPlayer.getClass().getField("ping").get(entityPlayer);
                } catch (Exception ignored) {
                }
            }

            if (playerPing > maximumPing)
                return true;
        }

        ConfigurationSection serverSection = DeluxeAuctions.getInstance().configFile.getConfigurationSection("settings.anti_lag.server");
        if (serverSection != null && serverSection.getBoolean("enabled")) {
            double tps = ServerTps.getTPS(serverSection.getInt("seconds", 5)*20);
            if (tps <= 0)
                return false;

            double minimumTps = serverSection.getDouble("minimum_tps", 15);
            return tps < minimumTps;
        }

        return false;
    }

    public static boolean isDisabledWorld(String world) {
        ConfigurationSection section = DeluxeAuctions.getInstance().configFile.getConfigurationSection("settings.disabled_worlds");
        if (section == null || !section.getBoolean("enabled"))
            return false;

        List<String> worlds = section.getStringList("world_list");
        if (worlds.isEmpty())
            return false;

        return worlds.contains(world);
    }

    public static void playSound(Player player, String type) {
        if (type == null || type.isEmpty())
            return;

        ConfigurationSection section = DeluxeAuctions.getInstance().configFile.getConfigurationSection("sounds." + type);
        if (section == null)
            return;
        if (!section.getBoolean("enabled"))
            return;

        String name = section.getString("name");
        if (name == null || name.isEmpty())
            return;

        float volume = (float) section.getDouble("volume", 1.0);
        float pitch = (float) section.getDouble("pitch", 1.0);

        Sound sound = findSound(name);
        if (sound != null)
            player.playSound(player.getLocation(), sound, volume, pitch);
        else if (name.contains("."))
            // Namespaced sound key like "entity.player.levelup" (also works for resource pack sounds).
            player.playSound(player.getLocation(), name.toLowerCase(Locale.ENGLISH), volume, pitch);
        else
            DeluxeAuctions.getInstance().dataHandler.debug(name + " %level_color%is not a valid sound name!");
    }

    // Sound is an enum on legacy servers and an interface on new ones, so valueOf is called by reflection to work on both.
    private static Sound findSound(String name) {
        try {
            return (Sound) Sound.class.getMethod("valueOf", String.class).invoke(null, name.toUpperCase(Locale.ENGLISH));
        } catch (Exception e) {
            return null;
        }
    }

    public static void broadcastMessage(Player player, String type, PlaceholderUtil placeholderUtil) {
        TaskUtils.runAsync(() -> {
            ConfigurationSection section = DeluxeAuctions.getInstance().configFile.getConfigurationSection("broadcast_messages");
            if (section == null || !section.getBoolean("enabled")) {
                if (!type.endsWith("broadcast"))
                    Utils.sendMessage(player, type, placeholderUtil);
                return;
            }

            String sendPermission = section.getString("send_permission", "");
            if (!sendPermission.isEmpty()) {
                if (!player.hasPermission(sendPermission) && !player.isOp()) {
                    Utils.sendMessage(player, type, placeholderUtil);
                    return;
                }
            }

            if (type.endsWith("broadcast") && section.getBoolean("check_if_muted") && DeluxeAuctions.getInstance().muteManager != null)
                if (DeluxeAuctions.getInstance().muteManager.isMuted(player))
                    return;

            for (String command : section.getStringList("commands")) {
                String parsed = command
                        .replace("%player_displayname%", sanitizeForCommand(player.getDisplayName()))
                        .replace("%player_name%", sanitizeForCommand(player.getName()))
                        .replace("%player_uuid%", String.valueOf(player.getUniqueId()));

                if (parsed.startsWith("[player]"))
                    TaskUtils.run(player, () -> player.performCommand(parsed.replace("[player]", "").trim()));
                else
                    TaskUtils.run(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), parsed.replace("[console]", "").trim()));
            }

            String message = messages(type).getString(type, "");
            if (message.isEmpty())
                return;

            String text = section.getString(type + ".text");
            if (text == null || text.isEmpty()) {
                Utils.sendMessage(player, type, placeholderUtil);
                return;
            }

            String hover = section.getString(type + ".hover");
            String clickType = section.getString(type + ".type", "SUGGEST_COMMAND");

            String finalMessage = Utils.colorize(Utils.replacePlaceholders(message, placeholderUtil));
            String finalHover = hover != null && !hover.isEmpty() ? Utils.colorize(Utils.replacePlaceholders(hover, placeholderUtil)) : null;
            String finalText = Utils.replacePlaceholders(text, placeholderUtil);
            String seePermission = section.getString("see_permission", "");

            TaskUtils.run(() -> {
                try {
                    ClickableChat.send(player, type, finalMessage, finalHover, clickType, finalText, seePermission);
                } catch (NoClassDefFoundError | NoSuchMethodError e) {
                    // Server without the Adventure API: send the message without hover/click.
                    for (Player online : recipients(player, type, seePermission))
                        online.sendMessage(finalMessage);
                }
            });
        });
    }

    private static Collection<? extends Player> recipients(Player player, String type, String seePermission) {
        if (!type.contains("broadcast"))
            return Collections.singletonList(player);

        List<Player> players = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers())
            if (seePermission.isEmpty() || online.hasPermission(seePermission) || online.isOp())
                players.add(online);

        return players;
    }

    /** Adventure API (Paper). Kept in its own class so servers without it can still load Utils. */
    private static final class ClickableChat {
        // Component.text(legacyString) embeds Spigot's hex sequences as literal text, which the vanilla
        // client parses nibble by nibble (the last one wins). Use a hex-aware legacy serializer instead.
        private static final LegacyComponentSerializer LEGACY_HEX_SERIALIZER = LegacyComponentSerializer.builder()
                .hexColors()
                .useUnusualXRepeatedCharacterHexFormat()
                .build();

        private static Component toComponent(String legacy) {
            if (legacy == null || legacy.isEmpty())
                return Component.empty();

            return LEGACY_HEX_SERIALIZER.deserialize(legacy);
        }

        private static void send(Player player, String type, String message, String hover, String clickType, String text, String seePermission) {
            Component base = toComponent(message);

            if (hover != null)
                base = base.hoverEvent(HoverEvent.showText(toComponent(hover)));

            try {
                ClickEvent.Action action = ClickEvent.Action.valueOf(clickType);
                base = base.clickEvent(ClickEvent.clickEvent(action, text));
            } catch (IllegalArgumentException ignored) {}

            if (type.contains("broadcast")) {
                if (!seePermission.isEmpty()) {
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        if (!online.hasPermission(seePermission) && !online.isOp())
                            continue;

                        online.sendMessage(base);
                    }
                } else {
                    Bukkit.getServer().sendMessage(base);
                }
            }
            else
                player.sendMessage(base);
        }
    }

    private static YamlConfiguration defaultMessages;

    /** The messages.yml of the server, or the default one inside the jar when the key is missing (e.g. after an update). */
    private static ConfigurationSection messages(String key) {
        YamlConfiguration file = DeluxeAuctions.getInstance().messagesFile;
        if (file.contains(key))
            return file;

        if (defaultMessages == null) {
            InputStream stream = DeluxeAuctions.getInstance().getResource("messages.yml");
            defaultMessages = stream == null ? new YamlConfiguration() : YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }

        return defaultMessages;
    }

    public static Boolean sendMessage(CommandSender player, String text, PlaceholderUtil placeholderUtil) {
        if (player == null)
            return false;

        List<String> messageList = messages(text).getStringList(text);
        if (messageList.isEmpty()) {
            String message = messages(text).getString(text);
            if (message == null) {
                DeluxeAuctions.getInstance().dataHandler.debug(text + " %level_color%message is not found in messages.yml");
                return false;
            }
            if (message.isEmpty())
                return false;

            player.sendMessage(placeholderApi(player, colorize(replacePlaceholders(message, placeholderUtil))));
        } else
            for (String message : messageList)
                player.sendMessage(placeholderApi(player, colorize(replacePlaceholders(message, placeholderUtil))));

        return true;
    }

    public static Boolean sendMessage(CommandSender player, String text) {
        if (player == null)
            return false;

        List<String> messageList = messages(text).getStringList(text);
        if (messageList.isEmpty()) {
            String message = messages(text).getString(text);

            if (message == null) {
                DeluxeAuctions.getInstance().dataHandler.debug(text + " %level_color%message is not found in messages.yml");
                return false;
            }
            if (message.isEmpty())
                return false;

            player.sendMessage(placeholderApi(player, colorize(message)));
        } else
            for (String message : messageList)
                player.sendMessage(placeholderApi(player, colorize(message)));

        return true;
    }

    public static String capitalize(String text){
        String c = (text != null) ? text.trim() : "";
        String[] words = c.split(" ");

        StringBuilder result = new StringBuilder();
        for (String w : words)
            result.append(w.length() > 1 ? w.substring(0, 1).toUpperCase(Locale.US) + w.substring(1).toLowerCase(Locale.US) : w).append(" ");

        return result.toString().trim();
    }

    public static List<String> getLore(ItemStack item) {
        if (item == null)
            return Collections.emptyList();

        ItemMeta meta = item.getItemMeta();
        if (meta == null)
            return Collections.emptyList();

        List<String> lore = meta.getLore();
        if (lore == null || lore.isEmpty())
            return Collections.emptyList();

        List<String> newLore = new ArrayList<>(lore.size());
        for (String line : lore)
            newLore.add(Utils.colorize(line));

        return newLore;
    }

    public static String placeholderApi(CommandSender player, String message) {
        if (!(player instanceof Player))
            return message;
        if (!DeluxeAuctions.getInstance().placeholderApi)
            return message;

        return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders((Player) player, message);
    }

    public static String getDisplayName(ItemStack item) {
        if (item == null)
            return "";

        String itemName;

        ItemMeta meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName())
            itemName = item.getItemMeta().getDisplayName();
        else
            itemName = org.bukkit.ChatColor.WHITE + capitalize(item.getType().name()
                    .replace("_ITEM", "")
                    .replace("_", " "));

        return itemName;
    }

    public static boolean hasEmptySlot(Player player) {
        int slot = player.getInventory().firstEmpty();
        return slot >= 0;
    }

    public static ItemStack createItemFromSection(ConfigurationSection section, PlaceholderUtil placeholderUtil) {
        if (section == null)
            return null;

        Object object = section.get("item");
        if (object instanceof ItemStack)
            return (ItemStack) object;

        String ecoItems = section.getString("eco_items");
        if (ecoItems != null && !ecoItems.isEmpty() && DeluxeAuctions.getInstance().ecoItemsAddon != null) {
            ItemStack itemStack = DeluxeAuctions.getInstance().ecoItemsAddon.getEcoItem(ecoItems);
            if (itemStack != null)
                return itemStack;
        }

        String materialName = section.getString("material");
        if (materialName == null)
            return null;

        Material material = MaterialHelper.getMaterial(materialName);
        if (material == null)
            return null;

        ItemStack item = null;
        if (material.name().toUpperCase(Locale.ENGLISH).contains("SKULL_ITEM") || material.name().toUpperCase(Locale.ENGLISH).contains("PLAYER_HEAD")) {
            String skin = section.getString("skin");
            if (skin != null && !skin.isEmpty())
                item = new SkullTexture().getSkull(material, section.getString("skin"));
        }

        if (item == null) {
            int data = section.getInt("data", 0);
            if (data != 0 && DeluxeAuctions.getInstance().version < 13)
                item = new ItemStack(material, Math.max(section.getInt("amount"), 1), (short) data);
            else
                item = new ItemStack(material, Math.max(section.getInt("amount"), 1));
        }

        ItemMeta meta = item.getItemMeta();
        if (meta == null)
            return item;

        String name = section.getString("name");
        if (name != null && !section.getBoolean("disable_name"))
            meta.setDisplayName(Utils.colorize(replacePlaceholders(name, placeholderUtil)));

        List<String> lore = section.getStringList("lore");
        if (!lore.isEmpty()) {
            List<String> newLore = new ArrayList<>();

            for (String line : lore)
                newLore.add(Utils.colorize(replacePlaceholders(line, placeholderUtil)));

            meta.setLore(newLore);
        }

        addItemFlags(meta, section.getStringList("flags"));

        if (DeluxeAuctions.getInstance().version > 13)
            applyCustomModelData(meta, section.getInt("model", 0));

        item.setItemMeta(meta);

        List<String> enchants = section.getStringList("enchants");
        if (!enchants.isEmpty())
            for (String enchant : enchants) {
                String[] args = enchant.split("[:]", 2);
                if (args.length < 2)
                    continue;

                Enchantment enchantment = findEnchantment(args[0]);
                if (enchantment == null)
                    continue;

                item.addUnsafeEnchantment(enchantment, Integer.parseInt(args[1]));
            }

        return item;
    }

    @SuppressWarnings("deprecation")
    public static Enchantment findEnchantment(String name) {
        Enchantment enchantment = Enchantment.getByName(name);
        if (enchantment == null && DeluxeAuctions.getInstance().version > 12) {
            try {
                enchantment = Enchantment.getByKey(NamespacedKey.minecraft(name.toLowerCase(Locale.ENGLISH)));
            } catch (Exception ignored) {
            }
        }

        return enchantment;
    }

    private static ItemFlag findFlag(String name) {
        name = name.toUpperCase(Locale.ENGLISH);
        try {
            return ItemFlag.valueOf(name);
        } catch (IllegalArgumentException ignored) {
        }

        // HIDE_POTION_EFFECTS was renamed to HIDE_ADDITIONAL_TOOLTIP in 1.20.5.
        String other = name.equals("HIDE_POTION_EFFECTS") ? "HIDE_ADDITIONAL_TOOLTIP" : name.equals("HIDE_ADDITIONAL_TOOLTIP") ? "HIDE_POTION_EFFECTS" : null;
        if (other != null) {
            try {
                return ItemFlag.valueOf(other);
            } catch (IllegalArgumentException ignored) {
            }
        }

        DeluxeAuctions.getInstance().dataHandler.debug(name + " %level_color%is not a valid item flag on this server version!");
        return null;
    }

    /** Adds the item flags (or ALL) to the meta. Unknown flags are skipped instead of throwing. */
    public static void addItemFlags(ItemMeta meta, List<String> flags) {
        if (meta == null || flags == null || flags.isEmpty())
            return;

        boolean all = flags.contains("ALL");
        Set<ItemFlag> itemFlags = new LinkedHashSet<>();
        if (all)
            itemFlags.addAll(Arrays.asList(ItemFlag.values()));
        else
            for (String flag : flags) {
                ItemFlag itemFlag = findFlag(flag);
                if (itemFlag != null)
                    itemFlags.add(itemFlag);
            }

        if (itemFlags.isEmpty())
            return;

        if (all && DeluxeAuctions.getInstance().version > 13)
            meta.setAttributeModifiers(ImmutableMultimap.of());

        if (itemFlags.contains(ItemFlag.HIDE_ATTRIBUTES) && VersionHelper.isAtLeast(1, 20, 5))
            hideDefaultAttributes(meta);

        meta.addItemFlags(itemFlags.toArray(new ItemFlag[0]));
    }

    /**
     * Since 1.20.5 HIDE_ATTRIBUTES does nothing for items that only have their vanilla attributes,
     * so a harmless zero-value modifier is added to make the item carry an attribute component.
     * Kept in its own class so the 1.20.5+ API types are never loaded on older servers.
     */
    private static void hideDefaultAttributes(ItemMeta meta) {
        try {
            AttributeHider.apply(meta);
        } catch (Throwable e) {
            DeluxeAuctions.getInstance().dataHandler.debug("HIDE_ATTRIBUTES workaround failed: " + e);
        }
    }

    private static final class AttributeHider {
        @SuppressWarnings({"deprecation", "removal"}) // the UUID constructor is the only one that exists on 1.20.5 - 1.20.6
        private static void apply(ItemMeta meta) {
            if (meta.hasAttributeModifiers())
                return;

            Attribute attribute = null;
            for (String name : new String[]{"LUCK", "GENERIC_LUCK"}) { // renamed in 1.21.3
                try {
                    attribute = (Attribute) Attribute.class.getField(name).get(null);
                    break;
                } catch (Exception ignored) {
                }
            }
            if (attribute == null)
                return;

            AttributeModifier modifier = VersionHelper.isAtLeast(1, 21, 0)
                    ? new AttributeModifier(new NamespacedKey(DeluxeAuctions.getInstance(), "hide_attributes"), 0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY)
                    : new AttributeModifier(UUID.nameUUIDFromBytes("deluxeauctions_hide_attributes".getBytes()), "hide_attributes", 0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);
            meta.addAttributeModifier(attribute, modifier);
        }
    }
}
