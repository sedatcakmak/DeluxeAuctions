package me.sedattr.deluxeauctions.managers;

import lombok.Getter;
import lombok.Setter;
import me.sedattr.auctionsapi.AuctionHook;
import me.sedattr.deluxeauctions.DeluxeAuctions;
import me.sedattr.auctionsapi.events.*;
import me.sedattr.auctionsapi.cache.AuctionCache;
import me.sedattr.auctionsapi.cache.CategoryCache;
import me.sedattr.auctionsapi.cache.PlayerCache;
import me.sedattr.deluxeauctions.others.PlaceholderUtil;
import me.sedattr.deluxeauctions.others.Utils;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.UUID;

@Getter
public class Auction {
    private final UUID auctionUUID;
    private final double auctionPrice;
    private final AuctionType auctionType;
    private final AuctionBids auctionBids = new AuctionBids();
    // Stored economy name (null/empty when none) and the resolved economy. The economy plugin may
    // be hooked after the auctions load, so an unresolved name is looked up again on next use.
    private final String economyName;
    private volatile Economy economy;

    @Setter private UUID auctionOwner;
    @Setter private String auctionOwnerDisplayName;
    private long auctionStartTime;

    private ItemStack auctionItem;
    private String auctionCategory;
    @Setter private long auctionEndTime;
    @Setter private boolean sellerClaimed = false;
    // Listing length in seconds as chosen at creation. Persisted so an expired auction can be
    // relisted for the same duration; 0 means unknown (rows saved before the column existed).
    @Setter private long auctionDuration;

    public Auction(Economy economy, Double price, AuctionType type, long time) {
        this.auctionUUID = UUID.randomUUID();
        this.economy = economy;
        this.economyName = economy == null ? null : economy.getKey();
        this.auctionPrice = price;
        this.auctionType = type;
        this.auctionStartTime = ZonedDateTime.now().toInstant().getEpochSecond();
        this.auctionEndTime = this.auctionStartTime + time;
        this.auctionDuration = time;
    }

    public Auction(UUID uuid, UUID owner, String displayName, ItemStack item, Double price, AuctionType type, String economy, long end, boolean sellerClaimed) {
        this.auctionUUID = uuid;
        this.auctionPrice = price;
        this.auctionItem = item;    
        this.auctionType = type;
        this.auctionEndTime = end;
        this.auctionOwnerDisplayName = displayName;
        this.auctionOwner = owner;
        this.sellerClaimed = sellerClaimed;
        this.auctionCategory = CategoryCache.getItemCategory(item);

        this.economyName = economy == null || economy.isEmpty() ? null : economy;
        if (this.economyName == null)
            this.economy = DeluxeAuctions.getInstance().createEconomy;
        else
            this.economy = DeluxeAuctions.getInstance().economies.get(this.economyName);
    }

    /**
     * The economy of this auction. While its stored economy is not registered yet (late-loading
     * economy plugin) the current default is returned without being cached, and the name is looked
     * up again on the next call.
     */
    public Economy getEconomy() {
        Economy resolved = this.economy;
        if (resolved != null)
            return resolved;

        DeluxeAuctions instance = DeluxeAuctions.getInstance();
        if (this.economyName != null) {
            resolved = instance.economies.get(this.economyName);
            if (resolved != null) {
                this.economy = resolved;
                return resolved;
            }
        }
        return instance.createEconomy;
    }

    /** Economy key to persist: the stored name while it is unresolved, never the fallback's key. */
    public String getEconomyKey() {
        Economy current = getEconomy();
        if (this.economy == null && this.economyName != null)
            return this.economyName;
        return current == null ? "" : current.getKey();
    }

    public boolean create(Player player, double totalFee) {
        // NaN/Infinity bypasses comparison-based checks, so reject it before the auction is saved
        if (!Double.isFinite(this.auctionPrice) || this.auctionPrice <= 0 || !Double.isFinite(totalFee) || totalFee < 0) {
            Utils.sendMessage(player, "wrong_price");
            return false;
        }

        ItemStack item = PlayerCache.getItem(player.getUniqueId());
        if (item == null || item.getType().equals(Material.AIR)) {
            Utils.sendMessage(player, "item_not_found");
            return false;
        }

        double balance = getEconomy().getManager().getBalance(player);
        if (balance < totalFee) {
            Utils.playSound(player, "not_enough_money");
            Utils.sendMessage(player, "not_enough_money", new PlaceholderUtil()
                    .addPlaceholder("%required_money%", DeluxeAuctions.getInstance().numberFormat.format(totalFee-balance)));
            return false;
        }

        this.auctionCategory = CategoryCache.getItemCategory(item);
        if (this.auctionCategory.isEmpty()) {
            Utils.sendMessage(player, "unsellable_item");
            return false;
        }

        // Reject deeply-nested container items (shulker/bundle "bombs"): they overflow the NBT
        // codec on save and used to crash plugin shutdown. Treated as unsellable.
        if (Utils.isItemTooComplex(item)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") tried to list an over-nested item; rejected.");
            Utils.sendMessage(player, "unsellable_item");
            return false;
        }

        this.auctionItem = item;
        this.auctionOwnerDisplayName = !player.getDisplayName().isEmpty() ? player.getDisplayName() : player.getName();
        this.auctionOwner = player.getUniqueId();

        AuctionCreateEvent event = new AuctionCreateEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled())
            return false;

        PlayerPreferences playerPreferences = PlayerCache.getPreferences(this.auctionOwner);
        boolean status = playerPreferences.updateCreateItem(player, -1, false);
        if (!status)
            return false;

        if (!getEconomy().getManager().removeBalance(player, totalFee))
            return false;

        playerPreferences.setCreateEconomy(DeluxeAuctions.getInstance().createEconomy);
        playerPreferences.setCreatePrice(DeluxeAuctions.getInstance().createPrice);
        playerPreferences.setCreateTime(DeluxeAuctions.getInstance().createTime);

        AuctionCache.addAuction(this);
        AuctionCache.addUpdatingAuction(this.auctionUUID);

        PlayerStats stats = PlayerCache.getStats(this.auctionOwner);
        stats.addCreatedAuction();
        stats.addTotalFees(totalFee);

        DeluxeAuctions.getInstance().dataHandler.writeToLog("[PLAYER CREATED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") created " + this.auctionType + " auction for " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");
        DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") created auction (" + this.auctionUUID + ") for " + this.auctionItem.getType().name() + "!");

        DeluxeAuctions.getInstance().databaseManager.saveAuction(this);
        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);
        return true;
    }

    /**
     * Whether this auction ran out without a single bid or purchase and the seller has not taken
     * the item back yet: the only state in which it can be relisted.
     */
    public boolean isExpiredUnsold() {
        return !this.sellerClaimed
                && this.auctionBids.getPlayerBids().isEmpty()
                && ZonedDateTime.now().toInstant().getEpochSecond() > this.auctionEndTime;
    }

    /**
     * Puts an expired, unsold auction back on sale in place: same UUID, item, price, type and
     * economy, with a fresh start/end time. The item never leaves the database row, so there is
     * no window in which it exists both in the player's inventory and on the auction house.
     *
     * @return empty string on success, otherwise the messages.yml key explaining the failure
     */
    public synchronized String relist(Player player, long duration, double totalFee) {
        Economy economy = getEconomy();
        if (AuctionCache.getAuction(this.auctionUUID) == null)
            return "refreshing";

        if (!player.getUniqueId().equals(this.auctionOwner))
            return "relist_not_expired";

        if (!isExpiredUnsold())
            return "relist_not_expired";

        if (duration <= 0 || !Double.isFinite(totalFee) || totalFee < 0
                || !Double.isFinite(this.auctionPrice) || this.auctionPrice <= 0)
            return "wrong_price";

        if (this.auctionItem == null || this.auctionItem.getType().equals(Material.AIR))
            return "item_not_found";

        if (AuctionHook.isAuctionTypeDisabled(this.auctionType.name()))
            return "relist_disabled_type";

        if (this.auctionPrice > AuctionHook.getPriceLimit(player, "price_limit"))
            return "relist_price_limit";

        String sellable = AuctionHook.isSellable(player, this.auctionItem);
        if (!sellable.isEmpty())
            return sellable;

        if (Utils.isItemTooComplex(this.auctionItem))
            return "unsellable_item";

        if (Utils.isLaggy(player))
            return "laggy";

        if (AuctionCache.isAuctionUpdating(this.auctionUUID))
            return "refreshing";

        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID))
            return "refreshing";

        if (economy.getManager().getBalance(player) < totalFee)
            return "relist_not_enough_money";

        AuctionCache.addUpdatingAuction(this.auctionUUID);

        // Listeners see the auction as it will be listed (a fresh create has its end time set
        // before the event too): e.g. the Skript check that a listing must not outlive an
        // expiring item compares against auctionEndTime. Rolled back if anything refuses.
        long oldStartTime = this.auctionStartTime;
        long oldEndTime = this.auctionEndTime;
        long now = ZonedDateTime.now().toInstant().getEpochSecond();
        this.auctionStartTime = now;
        this.auctionEndTime = now + duration;

        AuctionCreateEvent event = new AuctionCreateEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            this.auctionStartTime = oldStartTime;
            this.auctionEndTime = oldEndTime;
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            return "relist_failed";
        }

        if (totalFee > 0 && !economy.getManager().removeBalance(player, totalFee)) {
            this.auctionStartTime = oldStartTime;
            this.auctionEndTime = oldEndTime;
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            return "relist_not_enough_money";
        }

        this.auctionDuration = duration;
        this.auctionOwnerDisplayName = !player.getDisplayName().isEmpty() ? player.getDisplayName() : player.getName();

        PlayerStats stats = PlayerCache.getStats(this.auctionOwner);
        stats.addCreatedAuction();
        stats.addTotalFees(totalFee);

        DeluxeAuctions.getInstance().dataHandler.writeToLog("[PLAYER RELISTED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") relisted " + this.auctionType + " auction for " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") at " + this.auctionPrice + " for " + duration + "s, fee " + totalFee + "!");
        DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") relisted auction (" + this.auctionUUID + ")!");

        // saveAuction clears the updating flag and tells the other servers to reload this row.
        DeluxeAuctions.getInstance().databaseManager.saveAuction(this);
        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);
        return "";
    }

    public boolean isEnded() {
        if (this.sellerClaimed)
            return true;

        if (this.auctionType.equals(AuctionType.BIN))
            if (!this.auctionBids.getPlayerBids().isEmpty())
                return true;

        return ZonedDateTime.now().toInstant().getEpochSecond() > this.auctionEndTime;
    }

    public synchronized boolean cancel(Player player) {
        // Check if auction is already deleted
        if (AuctionCache.getAuction(this.auctionUUID) == null)
            return false;

        // Check if auction is ended already
        if (isEnded())
            return false;

        // Check if seller is claimed auction
        if (this.isSellerClaimed())
            return false;

        // Check if someone bid to the auction
        if (!this.auctionBids.getPlayerBids().isEmpty())
            return false;

        // Check if player has no empty slot
        if (!Utils.hasEmptySlot(player)) {
            Utils.sendMessage(player, "no_empty_slot");
            return false;
        }

        // Check if player is laggy
        if (Utils.isLaggy(player)) {
            Utils.sendMessage(player, "laggy");
            return false;
        }

        // Check if auction is updating in multi-server system
        if (AuctionCache.isAuctionUpdating(this.auctionUUID)) {
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Check if auction is updating in multi-server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID)) {
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Custom event
        AuctionCancelEvent event = new AuctionCancelEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled())
            return false;

        // Update auction in multi server
        if (DeluxeAuctions.getInstance().multiServerManager != null && !DeluxeAuctions.getInstance().multiServerManager.deleteAuction(this.auctionUUID)) {
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        AuctionCache.addUpdatingAuction(this.auctionUUID);

        // Give Item
        this.sellerClaimed = true;
        ItemStack[] backup = new ItemStack[36];
        for (int i = 0; i < 36; i++) {
            ItemStack slot = player.getInventory().getItem(i);
            backup[i] = slot != null ? slot.clone() : null;
        }
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(this.auctionItem.clone());
        if (!leftover.isEmpty()) {
            for (int i = 0; i < 36; i++) player.getInventory().setItem(i, backup[i]);
            this.sellerClaimed = false;
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            Utils.sendMessage(player, "no_empty_slot");
            return false;
        }

        // Log
        DeluxeAuctions.getInstance().dataHandler.writeToLog("[PLAYER CANCELLED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") cancelled " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");
        DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") cancelled auction (" + this.auctionUUID + ") for " + this.auctionItem.getType().name() + "!");

        // Stats
        PlayerStats stats = PlayerCache.getStats(player.getUniqueId());
        stats.removeCreatedAuction();

        // Database first, then cache (prevents dupe on crash)
        DeluxeAuctions.getInstance().databaseManager.deleteAuction(this.auctionUUID.toString());
        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);

        // Remove from cache
        AuctionCache.addEndedAuction(this);
        AuctionCache.removeAuction(this.auctionUUID);
        return true;
    }

    public synchronized boolean placeBid(Player player, double price) {
        Economy economy = getEconomy();
        if (AuctionCache.getAuction(this.auctionUUID) == null) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is not found in the auction list, it can't be sold again!");
            return false;
        }

        // Check if auction is already ended
        if (isEnded()) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is already ended, it can't be sold again!");
            return false;
        }

        // Check if seller is claimed
        if (this.isSellerClaimed()) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is already claimed by the seller, it can't be sold again!");
            return false;
        }

        // Check if auction type is not normal
        if (!this.auctionType.equals(AuctionType.NORMAL)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") type is not NORMAL, it can't be sold with bid method!");
            return false;
        }

        // Check if player's balance is not enough
        if (economy.getManager().getBalance(player) < price) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") does not enough have money for auction (" + this.auctionUUID + ")!");
            return false;
        }

        // Check if bid is low (NaN bypasses <= comparisons, so it must be rejected explicitly)
        AuctionBids bids = this.getAuctionBids();
        double bidPrice = bids.getHighestBid() == null ? this.auctionPrice : bids.getHighestBid().getBidPrice();
        if (!Double.isFinite(price) || !Double.isFinite(bidPrice) || price <= bidPrice) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to bid low to auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "low_bid");
            return false;
        }

        // Check if auction is new
        long time = DeluxeAuctions.getInstance().configFile.getLong("settings.bid_cooldown", 0);
        if (time > 0 && this.auctionStartTime > 0) {
            long difference = ZonedDateTime.now().toInstant().getEpochSecond() - this.auctionStartTime;
            if (difference < time) {
                DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to bid new auction (" + this.auctionUUID + "), bid is still on cooldown!");
                Utils.sendMessage(player, "bid_cooldown", new PlaceholderUtil()
                        .addPlaceholder("%seconds_left%", String.valueOf(difference)));
                return false;
            }
        }

        // Check if player is laggy
        if (Utils.isLaggy(player)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is laggy to bid auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "laggy");
            return false;
        }

        // Check if auction is updating in multi-server system
        if (AuctionCache.isAuctionUpdating(this.auctionUUID)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to bid refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Check if auction is updating in multi-server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to bid refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Custom event
        PlayerBidEvent event = new PlayerBidEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled())
            return false;

        // Multi server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && ! DeluxeAuctions.getInstance().multiServerManager.playerPlaceBidAuction(this.auctionUUID, player.getUniqueId(), price)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to bid refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is bid to auction (" + this.auctionUUID + ")!");
        AuctionCache.addUpdatingAuction(this.auctionUUID);

        // Add Time
        this.auctionEndTime += DeluxeAuctions.getInstance().configFile.getLong("settings.add_time_when_bid", 0);

        // Log
        DeluxeAuctions.getInstance().dataHandler.writeToLog("[PLAYER BID AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") bid " + price + " COINS for " + Bukkit.getOfflinePlayer(this.auctionOwner).getName() + "'s " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ")!");

        // Refund previous highest bidder BEFORE charging new bidder
        PlayerBid highestBid = this.auctionBids.getHighestBid();
        if (highestBid != null && !highestBid.isCollected()) {
            OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(highestBid.getBidOwner());
            if (!economy.getManager().addBalance(offlinePlayer, highestBid.getBidPrice())) {
                // Refund failed — cancel entire operation
                AuctionCache.removeUpdatingAuction(this.auctionUUID);
                Utils.sendMessage(player, "refreshing");
                return false;
            }
            highestBid.setCollected(true);
        }

        // Charge new bidder
        if (!economy.getManager().removeBalance(player, price)) {
            // New bidder can't pay — rollback previous bidder's refund
            if (highestBid != null && highestBid.isCollected()) {
                OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(highestBid.getBidOwner());
                economy.getManager().removeBalance(offlinePlayer, highestBid.getBidPrice());
                highestBid.setCollected(false);
            }
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            return false;
        }

        // Stats
        PlayerStats stats = PlayerCache.getStats(player.getUniqueId());
        stats.addTotalBids();
        stats.setHighestBid(price);
        stats.addSpentMoney(price);

        // Bid Auctions
        this.auctionBids.addPlayerBid(new PlayerBid(player, price));

        // Database
        DeluxeAuctions.getInstance().databaseManager.saveAuction(this);
        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);

        return true;
    }

    public synchronized boolean purchase(Player player) {
        Economy economy = getEconomy();
        if (AuctionCache.getAuction(this.auctionUUID) == null) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is not found in the auction list, it can't be sold again!");
            return false;
        }

        // Checking auction status
        if (isEnded()) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is already ended, it can't be sold again!");
            return false;
        }

        // If it's claimed already, don't let to sell auction again
        if (this.isSellerClaimed()) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") is already claimed by the seller, it can't be sold again!");
            return false;
        }

        // Checking auction type anyway
        if (!this.auctionType.equals(AuctionType.BIN)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Auction (" + this.auctionUUID + ") type is not BIN, it can't be sold with purchase method!");
            return false;
        }

        // Balance check
        if (economy.getManager().getBalance(player) < this.auctionPrice) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") does not enough have money for auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "not_enough_money", new PlaceholderUtil().addPlaceholder("%required_money%", DeluxeAuctions.getInstance().numberFormat.format(this.auctionPrice-economy.getManager().getBalance(player))));
            return false;
        }

        // Empty slot check
        if (!Utils.hasEmptySlot(player)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") does not have enough slot to purchase auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "no_empty_slot");
            return false;
        }

        // Check if auction is new
        long time = DeluxeAuctions.getInstance().configFile.getLong("settings.purchase_cooldown", 0);
        if (time > 0 && this.auctionStartTime > 0) {
            long difference = ZonedDateTime.now().toInstant().getEpochSecond() - this.auctionStartTime;
            long remainingTime = time - difference;

            if (difference < time) {
                DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to purchase new auction (" + this.auctionUUID + "), purchase is still on cooldown!");
                Utils.sendMessage(player, "purchase_cooldown", new PlaceholderUtil()
                        .addPlaceholder("%seconds_left%", String.valueOf(remainingTime)));
                return false;
            }
        }

        // Lag check
        if (Utils.isLaggy(player)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is laggy to purchase auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "laggy");
            return false;
        }

        if (AuctionCache.isAuctionUpdating(this.auctionUUID)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to purchase refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Check if auction is updating in multi-server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID)) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to purchase refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        // Cancellable event
        AuctionPurchaseEvent event = new AuctionPurchaseEvent(player, this);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ")'s auction (" + this.auctionUUID + ") purchase event is cancelled!");
            return false;
        }

        if (DeluxeAuctions.getInstance().multiServerManager != null && !DeluxeAuctions.getInstance().multiServerManager.playerBoughtAuction(this.auctionUUID, player.getUniqueId())) {
            DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is trying to purchase refreshing auction (" + this.auctionUUID + ")!");
            Utils.sendMessage(player, "refreshing");
            return false;
        }

        DeluxeAuctions.getInstance().dataHandler.debug("Player (" + player.getUniqueId() + ") is purchased auction (" + this.auctionUUID + ")!");
        AuctionCache.addUpdatingAuction(this.auctionUUID);

        // Re-check balance right before deduction to minimize race window
        if (economy.getManager().getBalance(player) < this.auctionPrice) {
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            Utils.sendMessage(player, "not_enough_money", new PlaceholderUtil().addPlaceholder("%required_money%", DeluxeAuctions.getInstance().numberFormat.format(this.auctionPrice)));
            return false;
        }

        // Deduct balance first
        if (!economy.getManager().removeBalance(player, this.auctionPrice)) {
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            return false;
        }

        // Give item -- rollback balance if inventory is full
        HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(this.auctionItem.clone());
        if (!leftover.isEmpty()) {
            economy.getManager().addBalance(player, this.auctionPrice);
            AuctionCache.removeUpdatingAuction(this.auctionUUID);
            Utils.sendMessage(player, "no_empty_slot");
            return false;
        }

        // Log
        DeluxeAuctions.getInstance().dataHandler.writeToLog("[PLAYER BOUGHT AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") bought " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") for " + this.auctionPrice + " COINS from " + Bukkit.getOfflinePlayer(this.auctionOwner).getName() + "!");

        // Bid auctions
        PlayerBid playerBid = new PlayerBid(player, this.auctionPrice, true);
        this.auctionBids.addPlayerBid(playerBid);

        // Stats
        PlayerStats stats = PlayerCache.getStats(player.getUniqueId());
        stats.addSpentMoney(this.auctionPrice);
        stats.addWonAuction();

       // Database
        DeluxeAuctions.getInstance().databaseManager.saveAuction(this);
        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);

        return true;
    }

    public synchronized String sellerCollect(Player player, boolean isAll) {
        if (AuctionCache.getAuction(this.auctionUUID) == null)
            return "";

        if (!isEnded())
            return "";

        if (this.isSellerClaimed())
            return "";

        PlayerBid highestBid = this.auctionBids.getHighestBid();
        if (highestBid == null && !Utils.hasEmptySlot(player)) {
            if (!isAll)
                Utils.sendMessage(player, "no_empty_slot");
            return "";
        }

        if (Utils.isLaggy(player)) {
            if (!isAll)
                Utils.sendMessage(player, "laggy");
            return "";
        }

        if (AuctionCache.isAuctionUpdating(this.auctionUUID)) {
            if (!isAll)
                Utils.sendMessage(player, "refreshing");
            return "";
        }

        // Check if auction is updating in multi-server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID)) {
            if (!isAll)
                Utils.sendMessage(player, "refreshing");
            return "";
        }

        if (!isAll) {
            AuctionCollectEvent event = new AuctionCollectEvent(player, this, highestBid == null);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled())
                return "";
        }

        boolean isAllClaimed = this.getAuctionBids().isAllCollected();
        if (DeluxeAuctions.getInstance().multiServerManager != null) {
            boolean status;
            if (isAllClaimed)
                status = DeluxeAuctions.getInstance().multiServerManager.deleteAuction(this.auctionUUID);
            else
                status = DeluxeAuctions.getInstance().multiServerManager.sellerCollectedAuction(this.auctionUUID);

            if (!status) {
                if (!isAll)
                    Utils.sendMessage(player, "refreshing");
                return "";
            }
        }

        AuctionCache.addUpdatingAuction(this.auctionUUID);

        this.sellerClaimed = true;
        PlayerStats stats = PlayerCache.getStats(player.getUniqueId());
        String type;

        if (highestBid == null) {
            DeluxeAuctions.getInstance().dataHandler.writeToLog("[SELLER COLLECTED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") collected ITEM from " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");
            ItemStack[] backup = new ItemStack[36];
            for (int i = 0; i < 36; i++) {
                ItemStack slot = player.getInventory().getItem(i);
                backup[i] = slot != null ? slot.clone() : null;
            }
            HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(this.auctionItem.clone());
            if (!leftover.isEmpty()) {
                for (int i = 0; i < 36; i++) player.getInventory().setItem(i, backup[i]);
                this.sellerClaimed = false;
                AuctionCache.removeUpdatingAuction(this.auctionUUID);
                if (!isAll) Utils.sendMessage(player, "no_empty_slot");
                return "";
            }
            type = "item";

            stats.addExpiredAuction();
        } else {
            DeluxeAuctions.getInstance().dataHandler.writeToLog("[SELLER COLLECTED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") collected " + highestBid.getBidPrice() + " COINS from " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");
            if (!getEconomy().getManager().addBalance(player, highestBid.getBidPrice())) {
                this.sellerClaimed = false;
                AuctionCache.removeUpdatingAuction(this.auctionUUID);
                return "";
            }
            type = "money";

            stats.addSoldAuction();
            stats.addEarnedMoney(highestBid.getBidPrice());
        }

        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);

        // Database first, then cache (prevents dupe on crash)
        if (isAllClaimed) {
            DeluxeAuctions.getInstance().databaseManager.deleteAuction(this.auctionUUID.toString());
            AuctionCache.addEndedAuction(this);
            AuctionCache.removeAuction(this.auctionUUID);
        } else
            DeluxeAuctions.getInstance().databaseManager.saveAuction(this);

        return type;
    }

    public synchronized String buyerCollect(Player player, boolean isAll) {
        if (AuctionCache.getAuction(this.auctionUUID) == null)
            return "";

        if (!isEnded())
            return "";

        PlayerBid playerBid = this.auctionBids.getPlayerBid(player.getUniqueId());
        if (playerBid == null)
            return "";

        PlayerBid highestBid = this.auctionBids.getHighestBid();
        if (highestBid == null)
            return "";

        if (playerBid == highestBid && !Utils.hasEmptySlot(player)) {
            if (!isAll)
                Utils.sendMessage(player, "no_empty_slot");
            return "";
        }

        if (Utils.isLaggy(player)) {
            if (!isAll)
                Utils.sendMessage(player, "laggy");
            return "";
        }

        if (AuctionCache.isAuctionUpdating(this.auctionUUID)) {
            if (!isAll)
                Utils.sendMessage(player, "refreshing");
            return "";
        }

        // Check if auction is updating in multi-server system
        if (DeluxeAuctions.getInstance().multiServerManager != null && DeluxeAuctions.getInstance().multiServerManager.isAuctionUpdating(this.auctionUUID)) {
            if (!isAll)
                Utils.sendMessage(player, "refreshing");
            return "";
        }

        if (!isAll) {
            AuctionCollectEvent event = new AuctionCollectEvent(player, this, false);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled())
                return "";
        }

        boolean isClaimed = playerBid.isCollected();
        playerBid.setCollected(true);

        boolean isAllClaimed = this.sellerClaimed && this.getAuctionBids().isAllCollected();
        if (DeluxeAuctions.getInstance().multiServerManager != null) {
            boolean status;

            if (isAllClaimed)
                status = DeluxeAuctions.getInstance().multiServerManager.deleteAuction(this.auctionUUID);
            else
                status = DeluxeAuctions.getInstance().multiServerManager.buyerCollectedAuction(this.auctionUUID, player.getUniqueId());

            if (!status) {
                playerBid.setCollected(false);

                if (!isAll)
                    Utils.sendMessage(player, "refreshing");
                return "";
            }
        }

        AuctionCache.addUpdatingAuction(this.auctionUUID);

        String type;
        PlayerStats stats = PlayerCache.getStats(player.getUniqueId());
        if (playerBid == highestBid) {
            type = "item";
            DeluxeAuctions.getInstance().dataHandler.writeToLog("[BUYER COLLECTED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") collected ITEM from " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");

            if (!isClaimed) {
                ItemStack[] backup = new ItemStack[36];
                for (int i = 0; i < 36; i++) {
                    ItemStack slot = player.getInventory().getItem(i);
                    backup[i] = slot != null ? slot.clone() : null;
                }
                HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(this.auctionItem.clone());
                if (!leftover.isEmpty()) {
                    for (int i = 0; i < 36; i++) player.getInventory().setItem(i, backup[i]);
                    playerBid.setCollected(false);
                    AuctionCache.removeUpdatingAuction(this.auctionUUID);
                    if (!isAll) Utils.sendMessage(player, "no_empty_slot");
                    return "";
                }
            }

            stats.addWonAuction();
        } else {
            type = "money";
            DeluxeAuctions.getInstance().dataHandler.writeToLog("[BUYER COLLECTED AUCTION] " + player.getName() + " (" + player.getUniqueId() + ") collected from " + Utils.getDisplayName(this.auctionItem) + " (" + this.auctionUUID + ") auction!");

            if (!isClaimed) {
                if (!getEconomy().getManager().addBalance(player, playerBid.getBidPrice())) {
                    playerBid.setCollected(false);
                    AuctionCache.removeUpdatingAuction(this.auctionUUID);
                    return "";
                }
            }

            stats.addLostAuction();
        }

        DeluxeAuctions.getInstance().databaseManager.saveStats(stats);

        // Database first, then cache (prevents dupe on crash)
        if (isAllClaimed) {
            DeluxeAuctions.getInstance().databaseManager.deleteAuction(this.auctionUUID.toString());
            AuctionCache.addEndedAuction(this);
            AuctionCache.removeAuction(this.auctionUUID);
        } else
            DeluxeAuctions.getInstance().databaseManager.saveAuction(this);

        return type;
    }
}
