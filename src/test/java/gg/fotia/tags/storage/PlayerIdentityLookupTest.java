package gg.fotia.tags.storage;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerIdentityLookupTest {
    @Test
    void findsStoredPlayersWithoutInventingUuidsAndRejectsAmbiguousNames() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            connection.createStatement().execute("CREATE TABLE fotiatags_players (uuid TEXT PRIMARY KEY, player_name TEXT)");
            UUID id = UUID.randomUUID();
            try (var insert = connection.prepareStatement("INSERT INTO fotiatags_players VALUES (?, ?)")) {
                insert.setString(1, id.toString()); insert.setString(2, "Steve_One"); insert.executeUpdate();
                assertEquals(id, PlayerIdentityLookup.find(connection, "steve_one").orElseThrow());
                assertEquals(id, PlayerIdentityLookup.find(connection, id.toString()).orElseThrow());
                assertTrue(PlayerIdentityLookup.find(connection, "Missing").isEmpty());
                assertTrue(PlayerIdentityLookup.find(connection, "' OR 1=1 --").isEmpty());
                insert.setString(1, UUID.randomUUID().toString()); insert.executeUpdate();
                assertTrue(PlayerIdentityLookup.find(connection, "Steve_One").isEmpty());
                assertEquals(id, PlayerIdentityLookup.find(connection, id.toString()).orElseThrow());
            }
        }
    }

    @Test
    void sqliteProfileListAndBulkReadsCombineActiveSources() throws Exception {
        try (var c = DriverManager.getConnection("jdbc:sqlite::memory:"); var q = c.createStatement()) {
            q.execute("CREATE TABLE fotiatags_players(uuid TEXT PRIMARY KEY, player_name TEXT, current_tag TEXT, current_gradient TEXT)");
            q.execute("CREATE INDEX ft_profile_names ON fotiatags_players(LOWER(player_name),uuid)");
            q.execute("CREATE TABLE fotiatags_owned(uuid TEXT, tag_id TEXT, expire_time INTEGER)");
            q.execute("CREATE TABLE fotiatags_gradient_owned(uuid TEXT, effect_id TEXT, expire_time INTEGER, PRIMARY KEY(uuid,effect_id))");
            q.execute("""
                    CREATE TABLE fotiatags_custom_tags(uuid TEXT,custom_tag_id TEXT,prefix TEXT,suffix TEXT,
                    icon_id TEXT,particle_effect TEXT,payment_provider TEXT,purchase_price REAL,created_at TEXT,
                    updated_at TEXT,PRIMARY KEY(uuid,custom_tag_id))
                    """);
            var grants = new gg.fotia.basictool.bridge.storage.SourceEntitlements("fotiatags_level_rewards");
            grants.initialize(c);
            OrderStore.initialize(c);
            var id = UUID.randomUUID();
            var other = UUID.randomUUID();
            q.execute("INSERT INTO fotiatags_players VALUES ('" + id + "','Alice','vip',NULL),('" + other + "','bob',NULL,NULL)");
            q.execute("INSERT INTO fotiatags_owned VALUES ('" + id + "','vip',-1)");
            c.setAutoCommit(false);
            grants.apply(c, id, "source1", "vip", 0, 1, false);
            grants.apply(c, id, "source2", "extra", 0, 1, false);
            PurchasedItems.saveTag(c, id, new gg.fotia.tags.tag.CustomTag("custom:a","a","","icon","","playerpoints-order",5));
            PurchasedItems.grantEffect(c, id, "ocean", -1);
            c.commit();
            var page = PlayerQueries.page(c, 0, 1);
            assertEquals(2, page.pages());
            assertEquals(2, page.profiles().get(0).ownedTagCount());
            assertEquals(other, PlayerQueries.page(c, 100, 1).profiles().get(0).uuid());
            var players = PlayerQueries.load(c, java.util.List.of(id, other));
            assertTrue(players.get(id).getCustomTag().hasPointsOrder());
            assertTrue(players.get(id).getGradientData().owns("ocean", System.currentTimeMillis()));
            assertTrue(players.get(other).getValidTags().isEmpty());
        }
    }
}
