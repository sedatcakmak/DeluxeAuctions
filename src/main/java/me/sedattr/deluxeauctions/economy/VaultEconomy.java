package me.sedattr.deluxeauctions.economy;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

public class VaultEconomy implements EconomyManager {
    private Economy economy;

    public VaultEconomy() {
        provider();
    }

    // The Vault provider (EssentialsX, CMI...) may register after this plugin is enabled, so it is looked up again when missing.
    private Economy provider() {
        if (this.economy == null) {
            RegisteredServiceProvider<Economy> rsp = Bukkit.getServer().getServicesManager().getRegistration(Economy.class);
            if (rsp != null)
                this.economy = rsp.getProvider();
        }

        return this.economy;
    }

    public boolean addBalance(OfflinePlayer player, Double count) {
        Economy provider = provider();
        return provider != null && provider.depositPlayer(player, count).transactionSuccess();
    }

    @Override
    public boolean removeBalance(OfflinePlayer player, Double count) {
        Economy provider = provider();
        return provider != null && provider.withdrawPlayer(player, count).transactionSuccess();
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        Economy provider = provider();
        return provider == null ? 0 : provider.getBalance(player);
    }
}
