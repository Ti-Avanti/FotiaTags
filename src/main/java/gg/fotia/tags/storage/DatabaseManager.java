package gg.fotia.tags.storage;

import gg.fotia.tags.tag.PlayerTagData;
import gg.fotia.tags.tag.CustomTag;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface DatabaseManager {

    CompletableFuture<Void> applyLevelReward(UUID player, String source, String tag, long expires, long version, boolean revoke);

    OrderStore orders();

    void initialize();

    void close();

    CompletableFuture<PlayerTagData> loadPlayerData(UUID uuid);

    CompletableFuture<Map<UUID, PlayerTagData>> loadPlayers(List<UUID> players);

    CompletableFuture<ExpiryResult> expireTag(UUID uuid, String tagId, long expectedExpiry);

    enum ExpiryResult { REMOVED, STILL_OWNED, CHANGED }

    record ProfilePage(List<PlayerProfile> profiles, int page, int pages) {}
    CompletableFuture<ProfilePage> profilePage(int index, int size);

    /** 异步查询已保存的玩家名或 UUID；未知或存在同名歧义时返回空。 */
    CompletableFuture<java.util.Optional<UUID>> findPlayerId(String identity);

    CompletableFuture<Void> savePlayerData(PlayerTagData data);

    CompletableFuture<Void> addPlayerTag(UUID uuid, String tagId, long expireTime);

    CompletableFuture<Void> removePlayerTag(UUID uuid, String tagId);

    CompletableFuture<Void> setSelectedTag(UUID uuid, String tagId);

    CompletableFuture<Void> grantGradientEffect(UUID uuid, String effectId, long expireTime);

    CompletableFuture<Void> removeGradientEffect(UUID uuid, String effectId);

    CompletableFuture<Void> setSelectedGradientEffect(UUID uuid, String effectId);

    CompletableFuture<Void> saveCustomTag(UUID uuid, CustomTag customTag);

    CompletableFuture<Void> deleteCustomTag(UUID uuid);

    CompletableFuture<Void> deleteCustomTag(UUID uuid, String customTagId);

    CompletableFuture<Void> savePlayerProfile(UUID uuid, String playerName);

    CompletableFuture<List<PlayerProfile>> loadPlayerProfiles();
}
