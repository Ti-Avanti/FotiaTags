package gg.fotia.tags.storage;

import java.sql.*;

/** 仅在插件初始化时建表和迁移，恢复数据库连接不重复执行结构变更。 */
final class MySqlSchema {
    private final Connection connection;

    private MySqlSchema(Connection connection) { this.connection = connection; }

    static void initialize(Connection connection) throws SQLException {
        new MySqlSchema(connection).createTables();
    }

    private void createTables() throws SQLException {
        new gg.fotia.basictool.bridge.storage.SourceEntitlements("fotiatags_level_rewards").initialize(connection);
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS fotiatags_players (
                    uuid VARCHAR(36) PRIMARY KEY,
                    player_name VARCHAR(16),
                    current_tag VARCHAR(64),
                    current_gradient VARCHAR(64),
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                )
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS fotiatags_owned (
                    id INT AUTO_INCREMENT PRIMARY KEY,
                    uuid VARCHAR(36) NOT NULL,
                    tag_id VARCHAR(64) NOT NULL,
                    expire_time BIGINT DEFAULT -1,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    UNIQUE KEY unique_player_tag (uuid, tag_id)
                )
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS fotiatags_gradient_owned (
                    uuid VARCHAR(36) NOT NULL,
                    effect_id VARCHAR(64) NOT NULL,
                    expire_time BIGINT DEFAULT -1,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (uuid, effect_id)
                )
            """);

        }
        migrateOrCreateCustomTagsTable();
        addMissingPlayerColumns();
        OrderStore.initialize(connection);
        addColumnIfMissing("fotiatags_players", "player_name_key", "VARCHAR(16) GENERATED ALWAYS AS (LOWER(player_name)) VIRTUAL");
        try (var query = connection.createStatement();
             var rows = query.executeQuery("SHOW INDEX FROM fotiatags_players WHERE Key_name='ft_profile_names'")) {
            if (!rows.next()) {
                try (var ddl = connection.createStatement()) {
                    ddl.execute("CREATE INDEX ft_profile_names ON fotiatags_players(player_name_key,uuid)");
                } catch (SQLException failure) {
                    if (failure.getErrorCode() != 1061) throw failure;
                }
            }
        }
    }

    private void migrateOrCreateCustomTagsTable() throws SQLException {
        if (!tableExists("fotiatags_custom_tags")) {
            createCustomTagsTable();
            return;
        }

        if (!hasColumn("fotiatags_custom_tags", "custom_tag_id")) {
            createCustomTagsTable("fotiatags_custom_tags_new");
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("""
                    INSERT INTO fotiatags_custom_tags_new
                        (uuid, custom_tag_id, prefix, suffix, icon_id, particle_effect, payment_provider, purchase_price, created_at, updated_at)
                    SELECT uuid,
                           CONCAT('custom:', LOWER(SUBSTRING(REPLACE(uuid, '-', ''), 1, 12))),
                           prefix,
                           suffix,
                           icon_id,
                           '',
                           '',
                           0,
                           created_at,
                           updated_at
                    FROM fotiatags_custom_tags
                """);
                stmt.execute("""
                    UPDATE fotiatags_players p
                    JOIN fotiatags_custom_tags_new c ON c.uuid = p.uuid
                    SET p.current_tag = c.custom_tag_id
                    WHERE p.current_tag = '__custom__'
                """);
                stmt.execute("DROP TABLE fotiatags_custom_tags");
                stmt.execute("RENAME TABLE fotiatags_custom_tags_new TO fotiatags_custom_tags");
            }
            return;
        }

        addMissingCustomTagColumns();
    }

    private void createCustomTagsTable() throws SQLException {
        createCustomTagsTable("fotiatags_custom_tags");
    }

    private void createCustomTagsTable(String tableName) throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS %s (
                    uuid VARCHAR(36) NOT NULL,
                    custom_tag_id VARCHAR(80) NOT NULL,
                    prefix TEXT NOT NULL,
                    suffix TEXT NOT NULL,
                    icon_id VARCHAR(64) NOT NULL,
                    particle_effect VARCHAR(64) DEFAULT '',
                    payment_provider VARCHAR(32) DEFAULT '',
                    purchase_price DOUBLE DEFAULT 0,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                    PRIMARY KEY (uuid, custom_tag_id)
                )
            """.formatted(tableName));
        }
    }

    private void addMissingCustomTagColumns() throws SQLException {
        addColumnIfMissing("fotiatags_custom_tags", "particle_effect", "VARCHAR(64) DEFAULT ''");
        addColumnIfMissing("fotiatags_custom_tags", "payment_provider", "VARCHAR(32) DEFAULT ''");
        addColumnIfMissing("fotiatags_custom_tags", "purchase_price", "DOUBLE DEFAULT 0");
    }

    private void addMissingPlayerColumns() throws SQLException {
        addColumnIfMissing("fotiatags_players", "player_name", "VARCHAR(16)");
        addColumnIfMissing("fotiatags_players", "current_gradient", "VARCHAR(64)");
    }

    private boolean tableExists(String table) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet tables = metaData.getTables(connection.getCatalog(), null, table, null)) {
            return tables.next();
        }
    }

    private boolean hasColumn(String table, String column) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet columns = metaData.getColumns(connection.getCatalog(), null, table, column)) {
            return columns.next();
        }
    }

    private void addColumnIfMissing(String table, String column, String definition) throws SQLException {
        if (!hasColumn(table, column)) {
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
        }
    }

}
