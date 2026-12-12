package gg.fotia.tags.storage;

import gg.fotia.tags.tag.PlayerTagData;
import gg.fotia.tags.tag.CustomTag;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.sql.*;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** 只连接显式指定的测试数据库，使用真实 Connector/J 验证首次保存不会丢失。 */
@EnabledIfSystemProperty(named = "fotiatags.test.mysql.port", matches = "[0-9]+")
class MySQLReconnectIntegrationTest {
    private MySQLManager manager;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void open() {
        manager = new MySQLManager(Logger.getLogger("mysql-reconnect-test"), "127.0.0.1",
                Integer.getInteger("fotiatags.test.mysql.port"), "fotiatags_reconnect_tests", "root", "");
        manager.initialize();
    }

    @AfterEach
    void close() {
        manager.close();
    }

    private Connection admin() throws SQLException {
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:"
                + Integer.getInteger("fotiatags.test.mysql.port")
                + "/fotiatags_reconnect_tests?useSSL=false", "root", "");
    }

    @Test
    void firstProfileSaveAfterServerIdleTimeoutIsPersisted() throws Exception {
        try (var c = admin(); var query = c.createStatement(); var rows = query.executeQuery("SELECT @@global.wait_timeout")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1), "The isolated database must use a 2-second idle timeout");
        }
        Thread.sleep(2500);
        manager.savePlayerProfile(player, "IdleProbe").get(10, TimeUnit.SECONDS);
        try (var c = admin(); var query = c.prepareStatement("SELECT player_name FROM fotiatags_players WHERE uuid=?")) {
            query.setString(1, player.toString());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next(), "First save after idle must create the profile");
                assertEquals("IdleProbe", rows.getString(1));
            }
        }
    }

    @Test
    void disconnectDuringProfileWriteRetriesTheSameSave() throws Exception {
        manager.savePlayerProfile(player, "Before").get(5, TimeUnit.SECONDS);
        try (var blocker = lock("fotiatags_players")) {
            var saved = manager.savePlayerProfile(player, "AfterDisconnect");
            killBlockedWrite("INSERT INTO fotiatags_players");
            blocker.rollback();
            saved.get(5, TimeUnit.SECONDS);
        }
        assertEquals("AfterDisconnect", manager.loadPlayerProfiles().get(5, TimeUnit.SECONDS).stream()
                .filter(profile -> profile.uuid().equals(player)).findFirst().orElseThrow().displayName());
    }

    @Test
    void disconnectHalfwayThroughSnapshotSaveRetriesTheWholeTransaction() throws Exception {
        PlayerTagData before = data("old", "old_effect");
        manager.savePlayerData(before).get(5, TimeUnit.SECONDS);
        try (var blocker = lock("fotiatags_owned")) {
            var saved = manager.savePlayerData(data("new", "new_effect"));
            // 此时玩家主表已经更新，但称号表的删除被另一个事务阻塞。
            killBlockedWrite("DELETE FROM fotiatags_owned");
            blocker.rollback();
            saved.get(5, TimeUnit.SECONDS);
        }
        var loaded = manager.loadPlayerData(player).get(5, TimeUnit.SECONDS);
        assertEquals("new", loaded.getCurrentTag());
        assertEquals(Map.of("new", -1L), loaded.getOwnedTags());
        assertEquals(Map.of("new_effect", -1L), loaded.getGradientData().ownedEffects());
        assertEquals("new_effect", loaded.getGradientData().selectedEffect(System.currentTimeMillis()));
        manager.savePlayerProfile(player, "AfterTransaction").get(5, TimeUnit.SECONDS);
        assertTrue(manager.loadPlayerProfiles().get(5, TimeUnit.SECONDS).stream()
                .anyMatch(profile -> profile.uuid().equals(player) && "AfterTransaction".equals(profile.displayName())));
    }

    @Test
    void sqlErrorRollsBackWithoutRetryAndNextTransactionStillWorks() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        try (var session = new MySqlSession(this::admin, MySqlConnectionSettings.DEFAULTS)) {
            SQLException failure = assertThrows(SQLException.class, () -> session.execute(connection -> {
                attempts.incrementAndGet();
                try (var query = connection.prepareStatement("INSERT INTO fotiatags_players(uuid) VALUES(?)")) {
                    query.setString(1, player.toString());
                    query.executeUpdate();
                }
                throw new SQLException("Deliberate non-connection SQL failure", "42000");
            }, true, true));
            assertEquals("42000", failure.getSQLState());
            assertEquals(1, attempts.get());
            assertTrue(session.execute(Connection::getAutoCommit, false, true));
            int remaining = session.execute(connection -> {
                try (var query = connection.prepareStatement("SELECT COUNT(*) FROM fotiatags_players WHERE uuid=?")) {
                    query.setString(1, player.toString());
                    try (var rows = query.executeQuery()) { rows.next(); return rows.getInt(1); }
                }
            }, false, true);
            assertEquals(0, remaining);
        }
        manager.savePlayerProfile(player, "AfterRollback").get(5, TimeUnit.SECONDS);
    }

    @Test
    void allPersistencePathsRecoverWithoutRepeatingSchemaInitialization() throws Exception {
        long schemaCreates = schemaCreates();
        manager.savePlayerProfile(player, "CrudProbe").get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.addPlayerTag(player, "tag", -1).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.setSelectedTag(player, "tag").get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.grantGradientEffect(player, "effect", -1).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.setSelectedGradientEffect(player, "effect").get(5, TimeUnit.SECONDS);
        var custom = new CustomTag("custom:probe", "prefix", "suffix", "nametag", "", "", 0);
        disconnectIdleSession();
        manager.saveCustomTag(player, custom).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.applyLevelReward(player, "basictool:vip:probe", "vip", 0, 1, false).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        var loaded = manager.loadPlayerData(player).get(5, TimeUnit.SECONDS);
        assertEquals("tag", loaded.getCurrentTag());
        assertTrue(loaded.hasTag("vip"));
        assertNotNull(loaded.getCustomTag("custom:probe"));
        assertEquals("effect", loaded.getGradientData().selectedEffect(System.currentTimeMillis()));
        disconnectIdleSession();
        assertEquals(player, manager.findPlayerId(player.toString()).get(5, TimeUnit.SECONDS).orElseThrow());
        disconnectIdleSession();
        manager.removeGradientEffect(player, "effect").get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.removePlayerTag(player, "tag").get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.deleteCustomTag(player, "custom:probe").get(5, TimeUnit.SECONDS);
        manager.saveCustomTag(player, custom).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.deleteCustomTag(player).get(5, TimeUnit.SECONDS);
        disconnectIdleSession();
        manager.applyLevelReward(player, "basictool:vip:probe", "vip", 0, 2, true).get(5, TimeUnit.SECONDS);
        loaded = manager.loadPlayerData(player).get(5, TimeUnit.SECONDS);
        assertTrue(loaded.getValidTags().isEmpty());
        assertTrue(loaded.getCustomTags().isEmpty());
        assertTrue(loaded.getGradientData().ownedEffects().isEmpty());
        assertEquals(schemaCreates, schemaCreates(), "Reconnect must not create or migrate tables");
    }

    private long schemaCreates() throws SQLException {
        try (var connection = admin(); var query = connection.createStatement();
             var rows = query.executeQuery("SHOW GLOBAL STATUS LIKE 'Com_create_table'")) {
            assertTrue(rows.next()); return rows.getLong(2);
        }
    }

    private void disconnectIdleSession() throws SQLException {
        try (var connection = admin(); var query = connection.createStatement();
             var rows = query.executeQuery("SELECT ID FROM information_schema.PROCESSLIST WHERE DB='fotiatags_reconnect_tests' AND ID<>CONNECTION_ID() AND COMMAND='Sleep'")) {
            assertTrue(rows.next());
            long id = rows.getLong(1);
            assertFalse(rows.next(), "Only the manager under test may have an idle session");
            try (var kill = connection.createStatement()) { kill.execute("KILL CONNECTION " + id); }
        }
    }

    @Test
    void oldTimerCannotRevokeRenewalOrAnotherSource() throws Exception {
        long old = System.currentTimeMillis() - 1;
        manager.addPlayerTag(player, "vip", old).get();
        manager.setSelectedTag(player, "vip").get();
        manager.addPlayerTag(player, "vip", -1).get();
        assertEquals(DatabaseManager.ExpiryResult.CHANGED, manager.expireTag(player, "vip", old).get());
        assertEquals("vip", manager.loadPlayerData(player).get().getCurrentTag());

        manager.applyLevelReward(player, "basictool:reward:test", "vip", 0, 1, false).get();
        manager.addPlayerTag(player, "vip", old).get();
        assertEquals(DatabaseManager.ExpiryResult.STILL_OWNED, manager.expireTag(player, "vip", old).get());
        var fetched = manager.loadPlayers(java.util.List.of(player, UUID.randomUUID())).get();
        assertEquals(2, fetched.size());
        assertEquals("vip", fetched.get(player).getCurrentTag());
        assertTrue(fetched.get(player).getOwnedTags().isEmpty());
        assertEquals(-1, fetched.get(player).getTagExpireTime("vip"));
        manager.addPlayerTag(player, "vip", -1).get();
        manager.removePlayerTag(player, "vip").get();
        assertEquals("vip", manager.loadPlayerData(player).get().getCurrentTag());
    }

    @Test
    void failedDeliveryRetainsOrderAndSuccessfulDeliveryExcludesRefund() throws Exception {
        var store = manager.orders();
        var order = new PaymentOrder(UUID.randomUUID(), player, "playerpoints", 500, false);
        store.prepare(order).get();
        assertTrue(store.move(order.id(), OrderStore.State.CHARGING, OrderStore.State.PAID).get());
        assertThrows(java.util.concurrent.ExecutionException.class,
                () -> store.deliverEffect(order.id(), player, null, -1).get());
        assertTrue(store.overdue(Long.MAX_VALUE).get().stream().anyMatch(p -> p.order().equals(order)));
        var tag = new CustomTag("custom:test", "A", "", "icon", "", "playerpoints-order", 500);
        store.deliverTag(order.id(), player, tag).get();
        assertFalse(store.move(order.id(), OrderStore.State.PAID, OrderStore.State.REFUNDING).get());
        assertTrue(manager.loadPlayerData(player).get().getCustomTag().hasPointsOrder());
        store.deleteTag(player, tag.getId(), order).get();
        assertTrue(store.move(order.id(), OrderStore.State.REFUND, OrderStore.State.REFUNDING).get());
        assertFalse(store.move(order.id(), OrderStore.State.REFUND, OrderStore.State.REFUNDING).get());
        assertTrue(store.finish(order.id(), OrderStore.State.REFUNDING).get());
    }

    private PlayerTagData data(String tag, String effect) {
        var data = new PlayerTagData(player);
        data.addTag(tag, -1);
        data.setCurrentTag(tag);
        data.getGradientData().grant(effect, -1);
        data.getGradientData().setSelectedEffectUnchecked(effect);
        return data;
    }

    private Connection lock(String table) throws SQLException {
        Connection connection = admin();
        try (var settings = connection.createStatement()) { settings.execute("SET SESSION wait_timeout=30"); }
        connection.setAutoCommit(false);
        try (var query = connection.prepareStatement("SELECT uuid FROM " + table + " WHERE uuid=? FOR UPDATE")) {
            query.setString(1, player.toString());
            try (var rows = query.executeQuery()) { assertTrue(rows.next()); }
        }
        return connection;
    }

    private void killBlockedWrite(String statement) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try (var connection = admin(); var query = connection.prepareStatement("""
                    SELECT ID FROM information_schema.PROCESSLIST
                    WHERE DB='fotiatags_reconnect_tests' AND ID<>CONNECTION_ID()
                      AND INFO LIKE ? AND INFO LIKE ?
                    """)) {
                query.setString(1, statement + "%");
                query.setString(2, "%" + player + "%");
                try (var rows = query.executeQuery()) {
                    if (rows.next()) {
                        long id = rows.getLong(1);
                        try (var kill = connection.createStatement()) { kill.execute("KILL CONNECTION " + id); }
                        return;
                    }
                }
            }
            Thread.sleep(20);
        }
        fail("The write did not reach the expected locked statement: " + statement);
    }
}
