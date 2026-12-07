package me.sedattr.deluxeauctions.others;

import me.sedattr.deluxeauctions.DeluxeAuctions;
import me.sedattr.deluxeauctions.inventoryapi.HInventory;
import me.sedattr.deluxeauctions.inventoryapi.inventory.InventoryAPI;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

public final class TaskUtils {
    public static boolean isFolia;

    static {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            isFolia = true;
        } catch (final ClassNotFoundException e) {
            isFolia = false;
        }
    }

    public static void run(Runnable runnable) {
        if (isFolia) {
            DeluxeAuctions.getInstance().getServer().getGlobalRegionScheduler().execute(DeluxeAuctions.getInstance(), runnable);
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    runnable.run();
                }
            }.runTask(DeluxeAuctions.getInstance());
        }
    }

    // Entity-bound tasks (inventory, commands, item changes): on Folia they must run on the region thread that owns the player.
    public static void run(Player player, Runnable runnable) {
        if (isFolia)
            player.getScheduler().run(DeluxeAuctions.getInstance(), task -> runnable.run(), null);
        else
            run(runnable);
    }

    public static void runLater(Player player, Runnable runnable, long delayTicks) {
        if (isFolia)
            player.getScheduler().runDelayed(DeluxeAuctions.getInstance(), task -> runnable.run(), null, Math.max(1L, delayTicks));
        else
            runLater(runnable, delayTicks);
    }

    public static void closeInventory(Player player) {
        if (isFolia)
            run(player, player::closeInventory);
        else
            player.closeInventory();
    }

    // Console commands must run on the global region thread on Folia.
    public static void dispatchConsoleCommand(String command) {
        if (isFolia)
            run(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
        else
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
    }

    public static void runAsync(Runnable runnable) {
        if (isFolia) {
            DeluxeAuctions.getInstance().getServer().getAsyncScheduler().runNow(DeluxeAuctions.getInstance(), scheduledTask -> runnable.run());
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    runnable.run();
                }
            }.runTaskAsynchronously(DeluxeAuctions.getInstance());
        }
    }

    public static void runLater(Runnable runnable, long delayTicks) {
        if (isFolia) {
            DeluxeAuctions.getInstance().getServer().getGlobalRegionScheduler().runDelayed(DeluxeAuctions.getInstance(), task -> runnable.run(), delayTicks);
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    runnable.run();
                }
            }.runTaskLater(DeluxeAuctions.getInstance(), delayTicks);
        }
    }

    public static void runLaterAsync(Runnable runnable, long delayTicks) {
        if (isFolia) {
            DeluxeAuctions.getInstance().getServer().getAsyncScheduler().runDelayed(DeluxeAuctions.getInstance(), scheduledTask -> runnable.run(), delayTicks * 50, java.util.concurrent.TimeUnit.MILLISECONDS);
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    runnable.run();
                }
            }.runTaskLaterAsynchronously(DeluxeAuctions.getInstance(), delayTicks);
        }
    }

    public static void runTimerAsync(Runnable runnable, long delayTicks, long periodTicks) {
        if (isFolia) {
            DeluxeAuctions.getInstance().getServer().getAsyncScheduler().runAtFixedRate(DeluxeAuctions.getInstance(), scheduledTask -> runnable.run(), delayTicks * 50, periodTicks * 50, java.util.concurrent.TimeUnit.MILLISECONDS);
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    runnable.run();
                }
            }.runTaskTimerAsynchronously(DeluxeAuctions.getInstance(), delayTicks, periodTicks);
        }
    }

    public static void runTimerAsync(Player player, String id, Runnable runnable, long delayTicks, long periodTicks) {
        if (isFolia) {
            // Menu updates touch the player's inventory, so they run on the player's region thread.
            player.getScheduler().runAtFixedRate(DeluxeAuctions.getInstance(), task -> {
                HInventory inventory = InventoryAPI.getInventory(player);
                if (inventory == null) {
                    cancelTask(task);
                    return;
                }

                String inventoryId = inventory.getId();
                if (!inventoryId.equalsIgnoreCase(id)) {
                    if (id.equalsIgnoreCase("auctions") && inventoryId.equalsIgnoreCase("search")) {
                        runnable.run();
                        return;
                    }

                    cancelTask(task);
                    return;
                }

                runnable.run();
            }, null, Math.max(1L, delayTicks), Math.max(1L, periodTicks));
        } else {
            new BukkitRunnable() {
                @Override
                public void run() {
                    HInventory inventory = InventoryAPI.getInventory(player);
                    if (inventory == null) {
                        cancel();
                        return;
                    }

                    String inventoryId = inventory.getId();
                    if (!inventoryId.equalsIgnoreCase(id)) {
                        if (id.equalsIgnoreCase("auctions") && inventoryId.equalsIgnoreCase("search")) {
                            runnable.run();
                            return;
                        }

                        cancel();
                        return;
                    }

                    runnable.run();
                }
            }.runTaskTimerAsynchronously(DeluxeAuctions.getInstance(), delayTicks, periodTicks);
        }
    }

    private static void cancelTask(io.papermc.paper.threadedregions.scheduler.ScheduledTask task) {
        if (!isFolia)
            return;

        task.cancel();
    }
}