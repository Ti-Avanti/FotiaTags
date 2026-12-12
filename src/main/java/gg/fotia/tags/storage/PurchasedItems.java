package gg.fotia.tags.storage;

import gg.fotia.tags.tag.CustomTag;
import java.sql.*;
import java.util.UUID;

final class PurchasedItems {
    private PurchasedItems() {}

    private static boolean ensurePlayer(Connection c, UUID player) throws SQLException {
        boolean sqlite = c.getMetaData().getDatabaseProductName().equalsIgnoreCase("SQLite");
        String insert = sqlite ? "INSERT OR IGNORE" : "INSERT IGNORE";
        try (var q = c.prepareStatement(insert + " INTO fotiatags_players (uuid) VALUES (?)")) {
            q.setString(1, player.toString());
            q.executeUpdate();
        }
        return sqlite;
    }

    static void grantEffect(Connection c, UUID player, String effect, long expires) throws SQLException {
        boolean sqlite = ensurePlayer(c, player);
        String conflict = sqlite ? " ON CONFLICT(uuid,effect_id) DO UPDATE SET expire_time=excluded.expire_time"
                : " ON DUPLICATE KEY UPDATE expire_time=VALUES(expire_time)";
        try (var q = c.prepareStatement(
                "INSERT INTO fotiatags_gradient_owned (uuid,effect_id,expire_time) VALUES (?,?,?)" + conflict)) {
            q.setString(1, player.toString());
            q.setString(2, effect);
            q.setLong(3, expires);
            q.executeUpdate();
        }
    }

    static void saveTag(Connection c, UUID player, CustomTag tag) throws SQLException {
        boolean sqlite = ensurePlayer(c, player);
        String conflict = sqlite ? """
                ON CONFLICT(uuid,custom_tag_id) DO UPDATE SET prefix=excluded.prefix,suffix=excluded.suffix,
                  icon_id=excluded.icon_id,particle_effect=excluded.particle_effect,
                  payment_provider=excluded.payment_provider,purchase_price=excluded.purchase_price,updated_at=CURRENT_TIMESTAMP
                """ : """
                ON DUPLICATE KEY UPDATE prefix=VALUES(prefix),suffix=VALUES(suffix),icon_id=VALUES(icon_id),
                  particle_effect=VALUES(particle_effect),payment_provider=VALUES(payment_provider),purchase_price=VALUES(purchase_price)
                """;
        try (var q = c.prepareStatement("""
                INSERT INTO fotiatags_custom_tags
                (uuid,custom_tag_id,prefix,suffix,icon_id,particle_effect,payment_provider,purchase_price)
                VALUES (?,?,?,?,?,?,?,?)
                """ + conflict)) {
            q.setString(1, player.toString());
            q.setString(2, tag.getId());
            q.setString(3, tag.getPrefix());
            q.setString(4, tag.getSuffix());
            q.setString(5, tag.getIconId());
            q.setString(6, tag.getParticleEffect());
            q.setString(7, tag.storedPaymentProvider());
            q.setDouble(8, tag.getPurchasePrice());
            q.executeUpdate();
        }
    }

    static void deleteTag(Connection c, UUID player, String tagId) throws SQLException {
        try (var q = c.prepareStatement("DELETE FROM fotiatags_custom_tags WHERE uuid=? AND custom_tag_id=?")) {
            q.setString(1, player.toString());
            q.setString(2, tagId);
            if (q.executeUpdate() == 0) throw new SQLException("Custom tag does not exist: " + tagId);
        }
        try (var q = c.prepareStatement("""
                UPDATE fotiatags_players SET current_tag=NULL,updated_at=CURRENT_TIMESTAMP WHERE uuid=? AND current_tag=?
                """)) {
            q.setString(1, player.toString());
            q.setString(2, tagId);
            q.executeUpdate();
        }
    }
}
