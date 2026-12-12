package gg.fotia.tags.storage;

import gg.fotia.tags.tag.CustomTag;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** 交付和移除待退款记录共用事务。外部支付接口只能在事务之外调用。 */
public final class OrderStore {
    public enum State { CHARGING, PAID, REFUND, REFUNDING, REVIEW }
    public record Pending(PaymentOrder order, State state, long updated) {}

    private final JdbcDatabase db;

    OrderStore(JdbcDatabase db) { this.db = db; }

    static void initialize(Connection c) throws SQLException {
        try (var q = c.createStatement()) {
            q.execute("""
                    CREATE TABLE IF NOT EXISTS fotiatags_pending_orders (
                        order_id VARCHAR(36) PRIMARY KEY, player_id VARCHAR(36) NOT NULL,
                        provider VARCHAR(32) NOT NULL, amount DOUBLE NOT NULL, legacy INT NOT NULL,
                        state VARCHAR(16) NOT NULL, updated_ms BIGINT NOT NULL
                    )
                    """);
        }
    }

    public CompletableFuture<Void> prepare(PaymentOrder order) {
        return db.submit("Failed to prepare tag order", false, false, c -> {
            insert(c, order, State.CHARGING);
            return null;
        });
    }

    private static void insert(Connection c, PaymentOrder order, State state) throws SQLException {
        try (var q = c.prepareStatement("""
                INSERT INTO fotiatags_pending_orders(order_id,player_id,provider,amount,legacy,state,updated_ms)
                VALUES(?,?,?,?,?,?,?)
                """)) {
            q.setString(1, order.id().toString());
            q.setString(2, order.player().toString());
            q.setString(3, order.provider());
            q.setDouble(4, order.amount());
            q.setInt(5, order.legacy() ? 1 : 0);
            q.setString(6, state.name());
            q.setLong(7, System.currentTimeMillis());
            q.executeUpdate();
        }
    }

    public CompletableFuture<Boolean> move(UUID id, State from, State to) {
        return db.submit("Failed to update tag order", false, false, c -> {
            try (var q = c.prepareStatement("""
                    UPDATE fotiatags_pending_orders SET state=?,updated_ms=? WHERE order_id=? AND state=?
                    """)) {
                q.setString(1, to.name());
                q.setLong(2, System.currentTimeMillis());
                q.setString(3, id.toString());
                q.setString(4, from.name());
                return q.executeUpdate() == 1;
            }
        });
    }

    public CompletableFuture<Boolean> finish(UUID id, State from) {
        return db.submit("Failed to finish tag order", false, c -> remove(c, id, from));
    }

    private static boolean remove(Connection c, UUID id, State from) throws SQLException {
        try (var q = c.prepareStatement("DELETE FROM fotiatags_pending_orders WHERE order_id=? AND state=?")) {
            q.setString(1, id.toString());
            q.setString(2, from.name());
            return q.executeUpdate() == 1;
        }
    }

    public CompletableFuture<List<Pending>> overdue(long cutoff) {
        return db.submit("Failed to recover tag orders", false, c -> {
            List<Pending> result = new ArrayList<>();
            try (var q = c.prepareStatement("""
                    SELECT order_id,player_id,provider,amount,legacy,state,updated_ms
                    FROM fotiatags_pending_orders WHERE state<>'REVIEW' AND updated_ms<=?
                    ORDER BY updated_ms LIMIT 32
                    """)) {
                q.setLong(1, cutoff);
                try (var r = q.executeQuery()) {
                    while (r.next()) {
                        var order = new PaymentOrder(UUID.fromString(r.getString(1)), UUID.fromString(r.getString(2)),
                                r.getString(3), r.getDouble(4), r.getBoolean(5));
                        result.add(new Pending(order, State.valueOf(r.getString(6)), r.getLong(7)));
                    }
                }
            }
            return result;
        });
    }

    public CompletableFuture<Void> deliverTag(UUID id, UUID player, CustomTag tag) {
        return deliver(id, c -> { PurchasedItems.saveTag(c, player, tag); return null; });
    }

    public CompletableFuture<Void> deliverEffect(UUID id, UUID player, String effect, long expires) {
        return deliver(id, c -> { PurchasedItems.grantEffect(c, player, effect, expires); return null; });
    }

    private CompletableFuture<Void> deliver(UUID id, JdbcDatabase.Work<Void> item) {
        return db.submit("Failed to deliver tag order", true, false, c -> {
            if (id != null && !remove(c, id, State.PAID)) throw new SQLException("Inactive tag order " + id);
            return item.run(c);
        });
    }

    public CompletableFuture<Void> deleteTag(UUID player, String tagId, PaymentOrder refund) {
        return db.submit("Failed to delete custom tag", true, false, c -> {
            PurchasedItems.deleteTag(c, player, tagId);
            if (refund != null) insert(c, refund, State.REFUND);
            return null;
        });
    }
}
