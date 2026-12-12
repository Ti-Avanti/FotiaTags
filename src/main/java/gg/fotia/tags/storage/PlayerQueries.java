package gg.fotia.tags.storage;

import gg.fotia.basictool.bridge.storage.SourceEntitlements;
import gg.fotia.tags.tag.CustomTag;
import gg.fotia.tags.tag.PlayerTagData;
import java.sql.*;
import java.util.*;

final class PlayerQueries {
    private PlayerQueries() {}

    @FunctionalInterface
    private interface Row { void read(ResultSet row, PlayerTagData data) throws SQLException; }

    static Map<UUID, PlayerTagData> load(Connection c, List<UUID> ids) throws SQLException {
        Map<UUID, PlayerTagData> players = new LinkedHashMap<>();
        for (UUID id : ids) players.put(id, new PlayerTagData(id));
        if (players.isEmpty()) return players;
        String in = "(" + String.join(",", Collections.nCopies(players.size(), "?")) + ")";
        read(c, players, "SELECT uuid,current_tag,current_gradient FROM fotiatags_players WHERE uuid IN " + in,
                (r, data) -> {
                    data.setCurrentTag(r.getString(2));
                    data.getGradientData().setSelectedEffectUnchecked(r.getString(3));
                });
        read(c, players, "SELECT uuid,tag_id,expire_time FROM fotiatags_owned WHERE uuid IN " + in,
                (r, data) -> data.addTag(r.getString(2), r.getLong(3)));
        read(c, players, "SELECT uuid,effect_id,expire_time FROM fotiatags_gradient_owned WHERE uuid IN " + in,
                (r, data) -> data.getGradientData().grant(r.getString(2), r.getLong(3)));
        read(c, players, """
                SELECT uuid,custom_tag_id,prefix,suffix,icon_id,particle_effect,payment_provider,purchase_price
                FROM fotiatags_custom_tags WHERE uuid IN
                """ + in + " ORDER BY uuid,created_at,custom_tag_id",
                (r, data) -> data.addCustomTag(new CustomTag(r.getString(2), r.getString(3), r.getString(4),
                        r.getString(5), r.getString(6), r.getString(7), r.getDouble(8))));
        Map<UUID, Map<String, Long>> rewards = new HashMap<>();
        long now = System.currentTimeMillis();
        read(c, players, "SELECT player_id,resource_id,expires_ms FROM fotiatags_level_rewards WHERE revoked=0 AND player_id IN " + in,
                (r, data) -> {
                    long expiry = r.getLong(3);
                    if (expiry == 0 || expiry > now) rewards.computeIfAbsent(data.getUuid(), ignored -> new HashMap<>())
                            .merge(r.getString(2), expiry, SourceEntitlements::union);
                });
        rewards.forEach((id, grants) -> players.get(id).externalTags(grants));
        return players;
    }

    private static void read(Connection c, Map<UUID, PlayerTagData> players, String sql, Row row) throws SQLException {
        try (var query = c.prepareStatement(sql)) {
            int index = 1;
            for (UUID id : players.keySet()) query.setString(index++, id.toString());
            try (var rows = query.executeQuery()) {
                while (rows.next()) row.read(rows, players.get(UUID.fromString(rows.getString(1))));
            }
        }
    }

    static DatabaseManager.ProfilePage page(Connection c, int requested, int size) throws SQLException {
        int pages;
        try (var query = c.createStatement(); var rows = query.executeQuery("SELECT COUNT(*) FROM fotiatags_players")) {
            pages = rows.next() ? (int) Math.max(1, (rows.getLong(1) + size - 1) / size) : 1;
        }
        int index = Math.min(pages - 1, Math.max(0, requested));
        List<PlayerProfile> result = new ArrayList<>();
        String key = PlayerIdentityLookup.nameKey(c);
        try (var query = c.prepareStatement("""
                SELECT p.uuid,p.player_name,p.current_tag,
                  (SELECT COUNT(*) FROM fotiatags_owned o WHERE o.uuid=p.uuid AND (o.expire_time=-1 OR o.expire_time>?))
                  + (SELECT COUNT(DISTINCT r.resource_id) FROM fotiatags_level_rewards r
                     WHERE r.player_id=p.uuid AND r.revoked=0 AND (r.expires_ms=0 OR r.expires_ms>?)
                     AND NOT EXISTS (SELECT 1 FROM fotiatags_owned o WHERE o.uuid=p.uuid AND o.tag_id=r.resource_id
                        AND (o.expire_time=-1 OR o.expire_time>?))),
                  EXISTS(SELECT 1 FROM fotiatags_custom_tags t WHERE t.uuid=p.uuid)
                FROM (SELECT uuid,player_name,current_tag FROM fotiatags_players ORDER BY %s,uuid LIMIT ? OFFSET ?) p
                ORDER BY LOWER(p.player_name),p.uuid
                """.formatted(key))) {
            long now = System.currentTimeMillis();
            for (int i = 1; i <= 3; i++) query.setLong(i, now);
            query.setInt(4, size);
            query.setLong(5, (long) index * size);
            try (var r = query.executeQuery()) {
                while (r.next()) result.add(new PlayerProfile(UUID.fromString(r.getString(1)), r.getString(2),
                        r.getString(3), r.getInt(4), r.getBoolean(5)));
            }
        }
        return new DatabaseManager.ProfilePage(List.copyOf(result), index, pages);
    }
}
