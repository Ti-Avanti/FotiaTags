package gg.fotia.tags.storage;

import gg.fotia.tags.FotiaTags;
import gg.fotia.tags.tag.CustomTag;
import gg.fotia.tags.tag.PlayerTagData;
import gg.fotia.tags.tag.TagManager;

import java.sql.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MySQLManager implements DatabaseManager {
    private final Logger logger;
    private final MySqlSession session;
    private final gg.fotia.basictool.bridge.storage.SourceEntitlements levelRewards =
            new gg.fotia.basictool.bridge.storage.SourceEntitlements("fotiatags_level_rewards");
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "FotiaTags-MySQL");
        thread.setDaemon(true);
        return thread;
    });

    public MySQLManager(FotiaTags plugin, String host, int port, String database, String username, String password) {
        this(plugin.getLogger(), host, port, database, username, password,
                MySqlConnectionSettings.read(plugin.getConfigManager().getConfig()));
    }

    MySQLManager(Logger logger, String host, int port, String database, String username, String password) {
        this(logger, host, port, database, username, password, MySqlConnectionSettings.DEFAULTS);
    }

    MySQLManager(Logger logger, String host, int port, String database, String username, String password,
                 MySqlConnectionSettings settings) {
        this.logger = logger;
        session = new MySqlSession(() -> settings.connect(host, port, database, username, password), settings);
    }

    @Override
    public void initialize() {
        try {
            session.execute(connection -> { MySqlSchema.initialize(connection); return null; }, false, false);
            logger.info("MySQL database connected!");
        } catch (SQLException failure) {
            close();
            throw new IllegalStateException("MySQL database initialization failed", failure);
        }
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            session.close();
        }
    }

    private <T> CompletableFuture<T> submit(String error, boolean transaction, MySqlSession.Work<T> work) {
        return submit(error, transaction, true, work);
    }

    private <T> CompletableFuture<T> submit(String error, boolean transaction, boolean retryable,
                                           MySqlSession.Work<T> work) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return session.execute(work, transaction, retryable);
            } catch (SQLException failure) {
                logger.log(Level.SEVERE, error, failure);
                throw new CompletionException(failure);
            }
        }, executor);
    }

    @Override
    public CompletableFuture<PlayerTagData> loadPlayerData(UUID uuid) {
        return submit("Failed to load player data", false, connection -> {
            PlayerTagData data = new PlayerTagData(uuid);
            data.externalTags(levelRewards.active(connection, uuid));

            // 加载当前称号
            try (PreparedStatement stmt = connection.prepareStatement(
                    "SELECT current_tag, current_gradient FROM fotiatags_players WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();
                if (rs.next()) {
                    data.setCurrentTag(rs.getString("current_tag"));
                    data.getGradientData().setSelectedEffectUnchecked(rs.getString("current_gradient"));
                }
            }

            // 加载拥有的称号
            try (PreparedStatement stmt = connection.prepareStatement(
                    "SELECT tag_id, expire_time FROM fotiatags_owned WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    data.addTag(rs.getString("tag_id"), rs.getLong("expire_time"));
                }
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    "SELECT effect_id, expire_time FROM fotiatags_gradient_owned WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    data.getGradientData().grant(rs.getString("effect_id"), rs.getLong("expire_time"));
                }
            }

            try (PreparedStatement stmt = connection.prepareStatement("""
                    SELECT custom_tag_id, prefix, suffix, icon_id, particle_effect, payment_provider, purchase_price
                    FROM fotiatags_custom_tags
                    WHERE uuid = ?
                    ORDER BY created_at, custom_tag_id
                    """)) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    data.addCustomTag(new CustomTag(
                            rs.getString("custom_tag_id"),
                            rs.getString("prefix"),
                            rs.getString("suffix"),
                            rs.getString("icon_id"),
                            rs.getString("particle_effect"),
                            rs.getString("payment_provider"),
                            rs.getDouble("purchase_price")
                    ));
                }
            }
            return data;
        });
    }

    @Override
    public CompletableFuture<java.util.Optional<UUID>> findPlayerId(String identity) {
        return submit("Failed to find player identity", false, connection -> {
            return PlayerIdentityLookup.find(connection, identity);
        });
    }

    @Override
    public CompletableFuture<Void> savePlayerData(PlayerTagData data) {
        UUID uuid = data.getUuid();
        String currentTag = data.getCurrentTag();
        Map<String, Long> ownedTags = new HashMap<>(data.getOwnedTags());
        String currentGradient = data.getGradientData().selectedEffect(System.currentTimeMillis());
        Map<String, Long> ownedGradients = new HashMap<>(data.getGradientData().ownedEffects());

        return submit("Failed to save player data", true, connection -> {
            // 保存当前称号
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_players (uuid, current_tag, current_gradient) VALUES (?, ?, ?) " +
                            "ON DUPLICATE KEY UPDATE current_tag = VALUES(current_tag), " +
                            "current_gradient = VALUES(current_gradient)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, currentTag);
                stmt.setString(3, currentGradient);
                stmt.executeUpdate();
            }

            // 删除旧的称号数据
            try (PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM fotiatags_owned WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.executeUpdate();
            }

            // 保存新的称号数据
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_owned (uuid, tag_id, expire_time) VALUES (?, ?, ?)")) {
                for (var entry : ownedTags.entrySet()) {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, entry.getKey());
                    stmt.setLong(3, entry.getValue());
                    stmt.addBatch();
                }
                stmt.executeBatch();
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM fotiatags_gradient_owned WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.executeUpdate();
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_gradient_owned (uuid, effect_id, expire_time) VALUES (?, ?, ?)")) {
                for (var entry : ownedGradients.entrySet()) {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, entry.getKey());
                    stmt.setLong(3, entry.getValue());
                    stmt.addBatch();
                }
                stmt.executeBatch();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> addPlayerTag(UUID uuid, String tagId, long expireTime) {
        return submit("Failed to add player tag", true, connection -> {
            // 确保玩家记录存在
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT IGNORE INTO fotiatags_players (uuid) VALUES (?)")) {
                stmt.setString(1, uuid.toString());
                stmt.executeUpdate();
            }

            // 添加称号
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_owned (uuid, tag_id, expire_time) VALUES (?, ?, ?) " +
                            "ON DUPLICATE KEY UPDATE expire_time = VALUES(expire_time)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, tagId);
                stmt.setLong(3, expireTime);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> removePlayerTag(UUID uuid, String tagId) {
        return submit("Failed to remove player tag", true, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM fotiatags_owned WHERE uuid = ? AND tag_id = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, tagId);
                stmt.executeUpdate();
            }

            // 如果删除的是当前称号，清除当前称号
            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE fotiatags_players SET current_tag = NULL WHERE uuid = ? AND current_tag = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, tagId);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> setSelectedTag(UUID uuid, String tagId) {
        return submit("Failed to set selected tag", false, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_players (uuid, current_tag) VALUES (?, ?) " +
                            "ON DUPLICATE KEY UPDATE current_tag = VALUES(current_tag)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, tagId);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> grantGradientEffect(UUID uuid, String effectId, long expireTime) {
        return submit("Failed to grant gradient effect", true, connection -> {
            try (PreparedStatement player = connection.prepareStatement(
                    "INSERT IGNORE INTO fotiatags_players (uuid) VALUES (?)");
                 PreparedStatement effect = connection.prepareStatement(
                         "INSERT INTO fotiatags_gradient_owned (uuid, effect_id, expire_time) VALUES (?, ?, ?) " +
                                 "ON DUPLICATE KEY UPDATE expire_time = VALUES(expire_time)")) {
                player.setString(1, uuid.toString());
                player.executeUpdate();
                effect.setString(1, uuid.toString());
                effect.setString(2, effectId);
                effect.setLong(3, expireTime);
                effect.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> removeGradientEffect(UUID uuid, String effectId) {
        return submit("Failed to remove gradient effect", true, connection -> {
            try (PreparedStatement effect = connection.prepareStatement(
                    "DELETE FROM fotiatags_gradient_owned WHERE uuid = ? AND effect_id = ?");
                 PreparedStatement selected = connection.prepareStatement(
                         "UPDATE fotiatags_players SET current_gradient = NULL WHERE uuid = ? AND current_gradient = ?")) {
                effect.setString(1, uuid.toString());
                effect.setString(2, effectId);
                effect.executeUpdate();
                selected.setString(1, uuid.toString());
                selected.setString(2, effectId);
                selected.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> setSelectedGradientEffect(UUID uuid, String effectId) {
        return submit("Failed to set selected gradient effect", false, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_players (uuid, current_gradient) VALUES (?, ?) " +
                            "ON DUPLICATE KEY UPDATE current_gradient = VALUES(current_gradient)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, effectId);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> saveCustomTag(UUID uuid, CustomTag customTag) {
        return submit("Failed to save custom tag", true, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT IGNORE INTO fotiatags_players (uuid) VALUES (?)")) {
                stmt.setString(1, uuid.toString());
                stmt.executeUpdate();
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    """
                    INSERT INTO fotiatags_custom_tags
                        (uuid, custom_tag_id, prefix, suffix, icon_id, particle_effect, payment_provider, purchase_price)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        prefix = VALUES(prefix),
                        suffix = VALUES(suffix),
                        icon_id = VALUES(icon_id),
                        particle_effect = VALUES(particle_effect),
                        payment_provider = VALUES(payment_provider),
                        purchase_price = VALUES(purchase_price)
                    """)) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, customTag.getId());
                stmt.setString(3, customTag.getPrefix());
                stmt.setString(4, customTag.getSuffix());
                stmt.setString(5, customTag.getIconId());
                stmt.setString(6, customTag.getParticleEffect());
                stmt.setString(7, customTag.getPaymentProvider());
                stmt.setDouble(8, customTag.getPurchasePrice());
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteCustomTag(UUID uuid, String customTagId) {
        // 删除结果参与后续结算，提交结果不明时不可自动重放。
        return submit("Failed to delete custom tag", true, false, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM fotiatags_custom_tags WHERE uuid = ? AND custom_tag_id = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, customTagId);
                if (stmt.executeUpdate() == 0) {
                    throw new SQLException("Custom tag does not exist: " + customTagId);
                }
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE fotiatags_players SET current_tag = NULL WHERE uuid = ? AND current_tag = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, customTagId);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteCustomTag(UUID uuid) {
        return submit("Failed to delete custom tag", true, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM fotiatags_custom_tags WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                stmt.executeUpdate();
            }

            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE fotiatags_players SET current_tag = NULL WHERE uuid = ? AND (current_tag = ? OR current_tag LIKE 'custom:%')")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, TagManager.CUSTOM_TAG_ID);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> savePlayerProfile(UUID uuid, String playerName) {
        return submit("Failed to save player profile", false, connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO fotiatags_players (uuid, player_name) VALUES (?, ?) " +
                            "ON DUPLICATE KEY UPDATE player_name = VALUES(player_name)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, playerName);
                stmt.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<List<PlayerProfile>> loadPlayerProfiles() {
        return submit("Failed to load player profiles", false, connection -> {
            List<PlayerProfile> profiles = new ArrayList<>();
            try (PreparedStatement stmt = connection.prepareStatement("""
                    SELECT p.uuid,
                           p.player_name,
                           p.current_tag,
                           COUNT(DISTINCT o.tag_id) AS owned_count,
                           CASE WHEN COUNT(c.custom_tag_id) = 0 THEN 0 ELSE 1 END AS has_custom
                    FROM fotiatags_players p
                    LEFT JOIN fotiatags_owned o
                           ON o.uuid = p.uuid AND (o.expire_time = -1 OR o.expire_time > ?)
                    LEFT JOIN fotiatags_custom_tags c ON c.uuid = p.uuid
                    GROUP BY p.uuid, p.player_name, p.current_tag
                    ORDER BY LOWER(COALESCE(p.player_name, p.uuid))
                    """)) {
                stmt.setLong(1, System.currentTimeMillis());
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    profiles.add(new PlayerProfile(
                            UUID.fromString(rs.getString("uuid")),
                            rs.getString("player_name"),
                            rs.getString("current_tag"),
                            rs.getInt("owned_count"),
                            rs.getInt("has_custom") == 1
                    ));
                }
            }
            return profiles;
        });
    }

    @Override
    public CompletableFuture<Void> applyLevelReward(UUID player, String source, String tag, long expires, long version, boolean revoke) {
        return submit("Failed to apply level reward", true, connection -> {
            if (source.startsWith("basictool:vip:") || source.startsWith("basictool:identity:"))
                VipTitleSelection.apply(connection, levelRewards, player, source, tag, expires, version, revoke);
            else levelRewards.apply(connection, player, source, tag, expires, version, revoke);
            return null;
        });
    }
}
