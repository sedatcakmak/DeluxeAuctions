package me.sedattr.deluxeauctions.economy;

import me.sedattr.deluxeauctions.others.Logger;
import org.bukkit.OfflinePlayer;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * CoinsEngine is no longer published on a public Maven repository, so its API is called by reflection
 * (su.nightexpress.coinsengine.api.CoinsEngineAPI) instead of being compiled against.
 */
public class CoinsEngineEconomy implements EconomyManager {
    private Object currency;
    private Method add;
    private Method remove;
    private Method balance;

    public CoinsEngineEconomy(String name) {
        try {
            Class<?> api = Class.forName("su.nightexpress.coinsengine.api.CoinsEngineAPI");
            Class<?> currencyClass = Class.forName("su.nightexpress.coinsengine.api.currency.Currency");

            this.currency = api.getMethod("getCurrency", String.class).invoke(null, name);
            if (this.currency == null) {
                Logger.sendConsoleMessage("CoinsEngine currency named &f" + name + " %level_color%is not found! Check coinsengine_currency in the economy.yml.", Logger.LogLevel.ERROR);
                return;
            }

            this.add = api.getMethod("addBalance", UUID.class, currencyClass, double.class);
            this.remove = api.getMethod("removeBalance", UUID.class, currencyClass, double.class);
            this.balance = api.getMethod("getBalance", UUID.class, currencyClass);
        } catch (Throwable e) {
            this.currency = null;
            Logger.sendConsoleMessage("CoinsEngine API could not be hooked: " + e, Logger.LogLevel.ERROR);
        }
    }

    public boolean isAvailable() {
        return this.currency != null;
    }

    @Override
    public boolean addBalance(OfflinePlayer player, Double count) {
        try {
            return (boolean) this.add.invoke(null, player.getUniqueId(), this.currency, count);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean removeBalance(OfflinePlayer player, Double count) {
        try {
            return (boolean) this.remove.invoke(null, player.getUniqueId(), this.currency, count);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        try {
            return (double) this.balance.invoke(null, player.getUniqueId(), this.currency);
        } catch (Exception e) {
            return 0;
        }
    }
}
