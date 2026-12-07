package me.sedattr.deluxeauctions.database;

import me.sedattr.deluxeauctions.DeluxeAuctions;
import me.sedattr.auctionsapi.cache.AuctionCache;
import me.sedattr.auctionsapi.cache.PlayerCache;
import me.sedattr.deluxeauctions.managers.*;
import me.sedattr.deluxeauctions.others.Logger;
import me.sedattr.deluxeauctions.others.TaskUtils;
import me.sedattr.deluxeauctions.others.Utils;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.*;
import java.time.ZonedDateTime;
import java.util.*;

public class SQLiteDatabase implements DatabaseManager {
    private Connection connection;
    private final File file;

    private String auctions;
    private String items;
    private String stats;

    // Read by name: the column is appended by a migration, so its position depends on the
    // table's history. Rows written before it existed (or by an older build) read as 0.
    private static long readDuration(ResultSet set) {
        try {
            return set.getLong("duration");
        } catch (SQLException ignored) {
            return 0L;
        }
    }

    private void load(ResultSet set) throws SQLException {
        long endTime = set.getLong(7);
        String auctionUUID = set.getString(1);
        UUID uuid = UUID.fromString(auctionUUID);

        long daysTime = DeluxeAuctions.getInstance().configFile.getInt("settings.purge_auctions", 0) * 86400L;
        if (daysTime > 0) {
            daysTime += endTime;
            if (ZonedDateTime.now().toInstant().getEpochSecond() > daysTime) {
                deleteAuction(auctionUUID);
                AuctionCache.removeUpdatingAuction(uuid);
                return;
            }
        }

        UUID owner = UUID.fromString(set.getString(2));
        String displayName = set.getString(3);

        ItemStack item = Utils.itemFromBase64(set.getString(4));
        double price = set.getDouble(6);
        AuctionType type = AuctionType.valueOf(set.getString(8));
        boolean isClaimed = set.getBoolean(9);
        String economy = set.getString(10);
        long duration = readDuration(set);

        Auction auction = new Auction(uuid, owner, displayName, item, price, type, economy, endTime, isClaimed);
        auction.setAuctionDuration(duration);
        if (auction.getAuctionCategory().isEmpty()) {
            AuctionCache.removeUpdatingAuction(uuid);
            return;
        }

        /*
        if (check) {
            Auction oldAuction = AuctionCache.getAuction(uuid);
            if (oldAuction == null) {
                AuctionCreateEvent event = new AuctionCreateEvent(Bukkit.getPlayer(owner), auction);
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled())
                    return;
            }
        }
        */

        String bids = set.getString(5);
        if (bids != null) {
            List<PlayerBid> playerBids = new ArrayList<>();

            String[] args = bids.split(",,");
            for (String arg : args) {
                String[] newArgs = arg.split(",");
                if (newArgs.length < 6)
                    continue;

                UUID orderUUID = UUID.fromString(newArgs[0]);
                UUID ownerUUID = UUID.fromString(newArgs[1]);
                String ownerDisplayName = newArgs[2];
                double bidPrice = Double.parseDouble(newArgs[3]);
                long bidTime = Long.parseLong(newArgs[4]);
                boolean collected = !type.equals(AuctionType.NORMAL) || Boolean.parseBoolean(newArgs[5]);

                PlayerBid playerBid = new PlayerBid(orderUUID, ownerUUID, ownerDisplayName, bidPrice, bidTime, collected);
                playerBids.add(playerBid);
            }

            auction.getAuctionBids().addPlayerBids(playerBids);
        }

        AuctionCache.addAuction(auction);
        AuctionCache.removeUpdatingAuction(uuid);
    }

    public void shutdown() {
        try {
            if (isConnected())
                this.connection.close();
        } catch (SQLException e) {
            // Never throw out of shutdown: it runs inside onDisable and would abort the
            // rest of the disable sequence.
            Logger.sendConsoleMessage("Error while closing database connection: " + e.getMessage(), Logger.LogLevel.ERROR);
        }
    }

    public void backupDatabase() {
        File file = new File(DeluxeAuctions.getInstance().getDataFolder(), "database.db");
        if (file.exists()) {
            try {
                File oldBackupFile = new File(DeluxeAuctions.getInstance().getDataFolder() + File.separator + "backups", "database_backup.db");
                if (!oldBackupFile.exists()) {
                    new File(DeluxeAuctions.getInstance().getDataFolder() + File.separator + "backups").mkdirs();

                    Files.copy(Paths.get(file.getPath()), Paths.get(DeluxeAuctions.getInstance().getDataFolder() + File.separator + "backups" + File.separator + "database_backup.db"));
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public SQLiteDatabase() {
        this.file = new File(DeluxeAuctions.getInstance().getDataFolder(), "database.db");

        if (!this.file.exists()) {
            try {
                this.file.createNewFile();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        DeluxeAuctions.getInstance().dataHandler.debug("SQLite is connecting...");
        if (getConnection() == null) {
            DeluxeAuctions.getInstance().dataHandler.debug("SQLite is not connected, plugin will not work correctly!");
            return;
        }

        String prefix = DeluxeAuctions.getInstance().databaseConfig.getString("database.table_prefix", "");
        this.auctions = prefix + "auctions";
        this.stats = prefix + "stats";
        this.items = prefix + "items";

        try (
                PreparedStatement statement1 = this.connection.prepareStatement("CREATE TABLE IF NOT EXISTS " + this.auctions + " (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "owner VARCHAR(36), " +
                        "display_name TEXT, " +
                        "item MEDIUMTEXT, " +
                        "bids MEDIUMTEXT, " +
                        "price DOUBLE, " +
                        "end_time INT(11), " +
                        "type TEXT, " +
                        "claimed BOOL, " +
                        "economy TEXT, " +
                        "duration BIGINT DEFAULT 0);");

                PreparedStatement statement2 = this.connection.prepareStatement("CREATE TABLE IF NOT EXISTS " + this.items + " (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "create_item MEDIUMTEXT);");

                PreparedStatement statement3 = this.connection.prepareStatement("CREATE TABLE IF NOT EXISTS " + this.stats + " (" +
                        "uuid VARCHAR(36) PRIMARY KEY, " +
                        "won_auctions INTEGER, " +
                        "lost_auctions INTEGER, " +
                        "total_bids INTEGER, " +
                        "highest_bid DOUBLE, " +
                        "spent_money DOUBLE, " +
                        "created_auctions INTEGER, " +
                        "expired_auctions INTEGER, " +
                        "sold_auctions INTEGER, " +
                        "earned_money DOUBLE, " +
                        "total_fees DOUBLE);")
        ) {
            statement1.execute();
            statement2.execute();
            statement3.execute();
        } catch (SQLException x) {
            x.printStackTrace();
        }

        try (Connection connection = getConnection();
             PreparedStatement checkColumn = connection.prepareStatement("PRAGMA table_info(" + this.auctions + ");");
             ResultSet resultSet = checkColumn.executeQuery()) {

            boolean columnExists = false;
            while (resultSet.next()) {
                String columnName = resultSet.getString("name"); // In SQLite the column name is "name"
                if ("economy".equalsIgnoreCase(columnName)) {
                    columnExists = true;
                    break;
                }
            }

            if (!columnExists) {
                backupDatabase();

                try (PreparedStatement addColumn = connection.prepareStatement("ALTER TABLE " + this.auctions + " ADD COLUMN economy TEXT;")) {
                    addColumn.executeUpdate();
                    DeluxeAuctions.getInstance().dataHandler.debug("Column 'economy' has been added to " + this.auctions + " table.");
                }
            }

        } catch (SQLException e) {
            e.printStackTrace();
        }

        // Listing duration, used to relist an expired auction for the same length of time.
        try {
            Connection connection = getConnection();
            if (connection != null) {
                boolean durationExists = false;
                try (PreparedStatement checkColumn = connection.prepareStatement("PRAGMA table_info(" + this.auctions + ");");
                     ResultSet resultSet = checkColumn.executeQuery()) {
                    while (resultSet.next())
                        if ("duration".equalsIgnoreCase(resultSet.getString("name"))) {
                            durationExists = true;
                            break;
                        }
                }

                if (!durationExists)
                    try (PreparedStatement addColumn = connection.prepareStatement("ALTER TABLE " + this.auctions + " ADD COLUMN duration BIGINT DEFAULT 0;")) {
                        addColumn.executeUpdate();
                        DeluxeAuctions.getInstance().dataHandler.debug("Column 'duration' has been added to " + this.auctions + " table.");
                    }
            }
        } catch (SQLException e) {
            e.printStackTrace();
        }

        DeluxeAuctions.getInstance().dataHandler.debug("SQLite is connected!");
    }

    public Connection getConnection() {
        try {
            if (isConnected())
                return this.connection;

            Class.forName("org.sqlite.JDBC");
            return this.connection = DriverManager.getConnection("jdbc:sqlite:" + this.file.getAbsolutePath());
        } catch (SQLException | ClassNotFoundException e) {
            throw new RuntimeException(e);
        }
    }

    public boolean isConnected() {
        if (this.connection != null)
            try {
                return !this.connection.isClosed();
            } catch (Exception e) {
                e.printStackTrace();
            }

        return false;
    }

    // DELETE FUNCTIONS
    public void deleteAuction(String uuid) {
        String sql = "DELETE FROM " + this.auctions + " WHERE uuid = ?";
        runTask(() -> {
            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                statement.setString(1, uuid);
                statement.execute();
            } catch (SQLException x) {
                handleSQLException(x, () -> deleteAuction(uuid));
            }
        });
    }

    public void deleteItem(UUID uuid) {
        String sql = "DELETE FROM " + this.items + " WHERE uuid = ?";
        runTask(() -> {
            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                statement.execute();
            } catch (SQLException x) {
                x.printStackTrace();
            }
        });
    }
    //

    public boolean loadAuctions() {
        String sql = "SELECT * FROM " + this.auctions;
        runTask(() -> {
            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                ResultSet set = statement.executeQuery();

                long time = System.currentTimeMillis();
                while (set.next()) {
                    if (DeluxeAuctions.getInstance().disabled)
                        return;

                    try {
                        load(set);
                    } catch (Exception e) {
                        Logger.sendConsoleMessage("An auction could not be loaded and was skipped: " + e, Logger.LogLevel.ERROR);
                    }
                }

                DeluxeAuctions.getInstance().loaded = true;
                Logger.sendConsoleMessage("&f" + set.getRow() + " %level_color%auctions loaded in &f" + (System.currentTimeMillis()-time) + " ms%level_color%!", Logger.LogLevel.INFO);
            } catch (Exception x) {
                Logger.sendConsoleMessage("Auctions could not be loaded from the database, so the plugin stays locked! Check your database settings.", Logger.LogLevel.ERROR);
                x.printStackTrace();
            }
        });
        return true;
    }

    public void loadAuction(UUID uuid) {
        String sql = "SELECT * FROM " + this.auctions + " WHERE uuid = ?";
        runTask(() -> {
            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                statement.setString(1, uuid.toString());

                ResultSet set = statement.executeQuery();
                if (set.next())
                    load(set);
            } catch (SQLException x) {
                handleSQLException(x, () -> {
                    AuctionCache.addUpdatingAuction(uuid);
                    loadAuction(uuid);
                });
            }
        });
    }

    public void loadItem(UUID uuid) {
        String items = "SELECT * FROM " + this.items + " WHERE uuid = ?";

        runTask(() -> {
            try (
                    PreparedStatement itemsStatement = getConnection().prepareStatement(items)
            ) {
                itemsStatement.setString(1, uuid.toString());
                ResultSet item = itemsStatement.executeQuery();

                if (item.next()) {
                    String createItem = item.getString(2);
                    if (createItem != null) {
                        ItemStack newItem = Utils.itemFromBase64(createItem);
                        if (newItem != null)
                            PlayerCache.setItem(uuid, newItem);
                        else
                            PlayerCache.removeItem(uuid);
                    }
                }
            } catch (SQLException x) {
                handleSQLException(x, () -> loadItem(uuid));
            }
        });
    }

    public void loadStat(UUID uuid) {
        String stats = "SELECT * FROM " + this.stats + " WHERE uuid = ?";

        runTask(() -> {
            try (
                    PreparedStatement statsStatement = getConnection().prepareStatement(stats)
            ) {
                statsStatement.setString(1, uuid.toString());
                ResultSet stat = statsStatement.executeQuery();

                if (stat.next()) {
                    int wonAuctions = stat.getInt(2);
                    int lostAuctions = stat.getInt(3);
                    int totalBids = stat.getInt(4);
                    double highestBid = stat.getDouble(5);
                    double spentMoney = stat.getDouble(6);

                    int createdAuctions = stat.getInt(7);
                    int expiredAuctions = stat.getInt(8);
                    int soldAuctions = stat.getInt(9);
                    double earnedMoney = stat.getDouble(10);
                    double totalFees = stat.getDouble(11);

                    PlayerStats data = PlayerCache.getStats(uuid);
                    data.setWonAuctions(wonAuctions);
                    data.setLostAuctions(lostAuctions);
                    data.setTotalBids(totalBids);
                    data.setHighestBid(highestBid);
                    data.setSpentMoney(spentMoney);

                    data.setCreatedAuctions(createdAuctions);
                    data.setExpiredAuctions(expiredAuctions);
                    data.setSoldAuctions(soldAuctions);
                    data.setEarnedMoney(earnedMoney);
                    data.setTotalFees(totalFees);
                }
            } catch (SQLException x) {
                handleSQLException(x, () -> loadStat(uuid));
            }
        });
    }

    public void saveAuctions() {
        String sql = "REPLACE INTO " + this.auctions + " (uuid, owner, display_name, item, bids, price, end_time, type, claimed, economy, duration) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);";
        runTask(() -> {
            Connection connection = getConnection();
            if (connection == null)
                return;

            // Wrap the bulk save in a single transaction + commit only on shutdown, where it
            // runs on the main thread: one commit instead of one fsync-per-row makes the
            // shutdown flush dramatically shorter. During normal async runtime saves we stay
            // on autocommit so a background thread never flips the shared connection's mode.
            boolean transactional = DeluxeAuctions.getInstance().disabled;
            boolean previousAutoCommit = true;

            long time = System.currentTimeMillis();
            int saved = 0;
            int skipped = 0;
            int batched = 0;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (transactional) {
                    previousAutoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                }

                for (Auction auction : AuctionCache.getAuctions().values()) {
                    String base64 = Utils.itemToBase64(auction.getAuctionItem());
                    // Skip auctions whose item cannot be serialized (nested container/bundle
                    // bombs) or is too large to ever load back: writing it would replace the
                    // last good row with empty data, so leave the stored row untouched.
                    if (auction.getAuctionItem() != null && (base64.isEmpty() || base64.length() > 1_398_102)) {
                        skipped++;
                        continue;
                    }

                    StringBuilder playerBids = new StringBuilder();
                    List<PlayerBid> bids = auction.getAuctionBids().getPlayerBids();
                    if (!bids.isEmpty()) {
                        for (PlayerBid bid : bids)
                            playerBids.append(",,").append(bid.toString());

                        playerBids.delete(0, 2);
                    }

                    statement.setString(1, auction.getAuctionUUID().toString());
                    statement.setString(2, auction.getAuctionOwner().toString());
                    statement.setString(3, auction.getAuctionOwnerDisplayName());
                    statement.setString(4, base64);
                    statement.setString(5, playerBids.toString());
                    statement.setDouble(6, auction.getAuctionPrice());
                    statement.setLong(7, auction.getAuctionEndTime());
                    statement.setString(8, auction.getAuctionType().name());
                    statement.setBoolean(9, auction.isSellerClaimed());
                    statement.setString(10, auction.getEconomyKey());
                    statement.setLong(11, auction.getAuctionDuration());

                    statement.addBatch();
                    saved++;
                    if (++batched >= 1000) {
                        statement.executeBatch();
                        batched = 0;
                    }
                }

                if (batched > 0)
                    statement.executeBatch();
                if (transactional)
                    connection.commit();

                Logger.sendConsoleMessage("&f" + saved + " %level_color%auctions saved in &f" + (System.currentTimeMillis()-time) + " ms%level_color%!"
                        + (skipped > 0 ? " &7(" + skipped + " skipped)" : ""), Logger.LogLevel.INFO);
                DeluxeAuctions.getInstance().converting = false;
            } catch (SQLException x) {
                if (transactional)
                    try {
                        connection.rollback();
                    } catch (SQLException ignored) {
                    }
                handleSQLException(x, this::saveAuctions);
            } finally {
                if (transactional)
                    try {
                        connection.setAutoCommit(previousAutoCommit);
                    } catch (SQLException ignored) {
                    }
            }
        });
    }

    public void saveAuction(Auction auction) {
        String sql = "REPLACE INTO " + this.auctions + " (uuid, owner, display_name, item, bids, price, end_time, type, claimed, economy, duration) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);";
        runTask(() -> {
            StringBuilder playerBids = new StringBuilder();
            List<PlayerBid> bids = auction.getAuctionBids().getPlayerBids();
            if (!bids.isEmpty()) {
                for (PlayerBid bid : bids) {
                    String string = bid.toString();

                    playerBids.append(",,").append(string);
                }

                playerBids.delete(0, 2);
            }

            String base64 = Utils.itemToBase64(auction.getAuctionItem());
            if (auction.getAuctionItem() != null && (base64.isEmpty() || base64.length() > 1_398_102)) {
                Logger.sendConsoleMessage("Skipped saving unserializable auction &f" + auction.getAuctionUUID(), Logger.LogLevel.WARN);
                AuctionCache.removeUpdatingAuction(auction.getAuctionUUID());
                return;
            }

            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                statement.setString(1, auction.getAuctionUUID().toString());
                statement.setString(2, auction.getAuctionOwner().toString());
                statement.setString(3, auction.getAuctionOwnerDisplayName());
                statement.setString(4, base64);
                statement.setString(5, playerBids.toString());
                statement.setDouble(6, auction.getAuctionPrice());
                statement.setLong(7, auction.getAuctionEndTime());
                statement.setString(8, auction.getAuctionType().name());
                statement.setBoolean(9, auction.isSellerClaimed());
                statement.setString(10, auction.getEconomyKey());
                statement.setLong(11, auction.getAuctionDuration());

                statement.execute();

                AuctionCache.removeUpdatingAuction(auction.getAuctionUUID());
            } catch (SQLException x) {
                AuctionCache.removeUpdatingAuction(auction.getAuctionUUID());
                handleSQLException(x, () -> {
                    AuctionCache.removeUpdatingAuction(auction.getAuctionUUID());
                    saveAuction(auction);
                });
            }
        });
    }

    public void saveItem(UUID uuid, ItemStack item) {
        if (item != null) {
            String base64 = Utils.itemToBase64(item);
            String sql = "REPLACE INTO " + this.items + " (uuid, create_item) VALUES (?, ?)";
            runTask(() -> {
                try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                    statement.setString(1, uuid.toString());
                    statement.setString(2, base64);

                    statement.execute();
                } catch (SQLException x) {
                    x.printStackTrace();
                }
            });
        } else {
            deleteItem(uuid);
        }
    }

    public void saveStats(PlayerStats stats) {
        String uuid = stats.getPlayer().toString();
        String sql = "REPLACE INTO " + this.stats + " (uuid, won_auctions, lost_auctions, total_bids, highest_bid, spent_money, created_auctions, expired_auctions, sold_auctions, earned_money, total_fees) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        runTask(() -> {
            try (
                    PreparedStatement statement = getConnection().prepareStatement(sql)
            ) {
                statement.setString(1, uuid);
                statement.setInt(2, stats.getWonAuctions());
                statement.setInt(3, stats.getLostAuctions());
                statement.setInt(4, stats.getTotalBids());
                statement.setDouble(5, stats.getHighestBid());
                statement.setDouble(6, stats.getSpentMoney());
                statement.setInt(7, stats.getCreatedAuctions());
                statement.setInt(8, stats.getExpiredAuctions());
                statement.setInt(9, stats.getSoldAuctions());
                statement.setDouble(10, stats.getEarnedMoney());
                statement.setDouble(11, stats.getTotalFees());

                statement.execute();
            } catch (SQLException x) {
                handleSQLException(x, () -> saveStats(stats));
            }
        });
    }

    public PlayerStats loadStatsSync(UUID uuid) {
        String sql = "SELECT * FROM " + this.stats + " WHERE uuid = ?";
        try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
            statement.setString(1, uuid.toString());
            ResultSet stat = statement.executeQuery();
            if (!stat.next())
                return null;

            PlayerStats data = new PlayerStats(uuid);
            data.setWonAuctions(stat.getInt(2));
            data.setLostAuctions(stat.getInt(3));
            data.setTotalBids(stat.getInt(4));
            data.setHighestBid(stat.getDouble(5));
            data.setSpentMoney(stat.getDouble(6));
            data.setCreatedAuctions(stat.getInt(7));
            data.setExpiredAuctions(stat.getInt(8));
            data.setSoldAuctions(stat.getInt(9));
            data.setEarnedMoney(stat.getDouble(10));
            data.setTotalFees(stat.getDouble(11));
            return data;
        } catch (Exception x) {
            x.printStackTrace();
            return null;
        }
    }

    public void deleteStats(UUID uuid) {
        String sql = "DELETE FROM " + this.stats + " WHERE uuid = ?";
        runTask(() -> {
            try (PreparedStatement statement = getConnection().prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                statement.execute();
            } catch (SQLException x) {
                handleSQLException(x, () -> deleteStats(uuid));
            }
        });
    }

    private void runTask(Runnable task) {
        if (DeluxeAuctions.getInstance().disabled)
            task.run();
        else
            TaskUtils.runAsync(task);
    }

    private int shutdownRetries = 0;

    private void handleSQLException(SQLException x, Runnable retryTask) {
        if (DeluxeAuctions.getInstance().disabled) {
            // Sync retry during shutdown, but bounded - an unreachable database
            // would otherwise recurse until StackOverflowError
            if (this.shutdownRetries >= 3) {
                x.printStackTrace();
                return;
            }

            this.shutdownRetries++;
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            retryTask.run();
            return;
        }

        if (x.getMessage().startsWith("[SQLITE_BUSY]"))
            try {
                TaskUtils.runLaterAsync(retryTask, 10);
            } catch (Exception e) {
                TaskUtils.runLater(retryTask, 10);
                e.printStackTrace();
            }
        else
            x.printStackTrace();
    }
}