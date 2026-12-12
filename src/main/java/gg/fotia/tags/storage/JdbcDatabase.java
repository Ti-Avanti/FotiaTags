package gg.fotia.tags.storage;

import gg.fotia.tags.tag.PlayerTagData;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

abstract class JdbcDatabase implements DatabaseManager {
    private final OrderStore orders = new OrderStore(this);

    @Override
    public OrderStore orders() { return orders; }

    @Override
    public CompletableFuture<Void> grantGradientEffect(UUID player, String effect, long expires) {
        return submit("Failed to grant gradient", true, c -> {
            PurchasedItems.grantEffect(c, player, effect, expires);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> saveCustomTag(UUID player, gg.fotia.tags.tag.CustomTag tag) {
        return submit("Failed to save custom tag", true, c -> {
            PurchasedItems.saveTag(c, player, tag);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteCustomTag(UUID player, String tag) {
        return orders.deleteTag(player, tag, null);
    }

    @FunctionalInterface
    interface Work<T> { T run(Connection connection) throws SQLException; }

    abstract <T> CompletableFuture<T> submit(String error, boolean transaction, boolean retryable, Work<T> work);

    final <T> CompletableFuture<T> submit(String error, boolean transaction, Work<T> work) {
        return submit(error, transaction, true, work);
    }

    @Override
    public CompletableFuture<PlayerTagData> loadPlayerData(UUID uuid) {
        return loadPlayers(List.of(uuid)).thenApply(players -> players.get(uuid));
    }

    @Override
    public CompletableFuture<Map<UUID, PlayerTagData>> loadPlayers(List<UUID> players) {
        List<UUID> ids = List.copyOf(players);
        return submit("Failed to load player data", true, connection -> PlayerQueries.load(connection, ids));
    }

    @Override
    public CompletableFuture<Void> removePlayerTag(UUID uuid, String tagId) {
        return submit("Failed to remove player tag", true, connection -> {
            removeOwnership(connection, uuid, tagId, null);
            return null;
        });
    }

    @Override
    public CompletableFuture<ExpiryResult> expireTag(UUID uuid, String tagId, long expectedExpiry) {
        return submit("Failed to expire tag", true, connection ->
                removeOwnership(connection, uuid, tagId, expectedExpiry));
    }

    // 到期任务只能删除它实际观察到的那份限时授权。管理员主动撤回不受时间限制。
    private static ExpiryResult removeOwnership(Connection c, UUID id, String tag, Long expected) throws SQLException {
        long now = System.currentTimeMillis();
        if (expected != null && (expected == -1 || expected > now)) return ExpiryResult.CHANGED;
        String sql = "DELETE FROM fotiatags_owned WHERE uuid=? AND tag_id=?"
                + (expected == null ? "" : " AND expire_time=? AND expire_time<>-1 AND expire_time<=?");
        try (var q = c.prepareStatement(sql)) {
            q.setString(1, id.toString());
            q.setString(2, tag);
            if (expected != null) {
                q.setLong(3, expected);
                q.setLong(4, now);
            }
            if (q.executeUpdate() == 0) return ExpiryResult.CHANGED;
        }
        try (var q = c.prepareStatement("""
                SELECT 1 FROM fotiatags_level_rewards WHERE player_id=? AND resource_id=?
                  AND revoked=0 AND (expires_ms=0 OR expires_ms>?) LIMIT 1
                """)) {
            q.setString(1, id.toString());
            q.setString(2, tag);
            q.setLong(3, now);
            try (var rows = q.executeQuery()) {
                if (rows.next()) return ExpiryResult.STILL_OWNED;
            }
        }
        try (var q = c.prepareStatement("UPDATE fotiatags_players SET current_tag=NULL WHERE uuid=? AND current_tag=?")) {
            q.setString(1, id.toString());
            q.setString(2, tag);
            q.executeUpdate();
        }
        return ExpiryResult.REMOVED;
    }

    @Override
    public CompletableFuture<ProfilePage> profilePage(int index, int size) {
        return submit("Failed to read profile page", true, c -> PlayerQueries.page(c, index, size));
    }

    @Override
    public CompletableFuture<List<PlayerProfile>> loadPlayerProfiles() {
        return profilePage(0, Integer.MAX_VALUE).thenApply(ProfilePage::profiles);
    }
}
