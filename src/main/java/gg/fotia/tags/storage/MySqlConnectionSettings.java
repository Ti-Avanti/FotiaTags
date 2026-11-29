package gg.fotia.tags.storage;

import org.bukkit.configuration.ConfigurationSection;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** 启动时读取连接超时和重试上限，数据库线程不访问 Bukkit 配置。 */
record MySqlConnectionSettings(int validationSeconds, int connectMillis, int socketMillis,
                              int maxRetries, int retryDelayMillis) {
    static final MySqlConnectionSettings DEFAULTS = new MySqlConnectionSettings(2, 5000, 10000, 2, 200);

    static MySqlConnectionSettings read(ConfigurationSection config) {
        String path = "database.mysql.connection.";
        return new MySqlConnectionSettings(
                bounded(config, path + "validation-timeout-seconds", DEFAULTS.validationSeconds(), 1, 30),
                bounded(config, path + "connect-timeout-millis", DEFAULTS.connectMillis(), 100, 60000),
                bounded(config, path + "socket-timeout-millis", DEFAULTS.socketMillis(), 100, 120000),
                bounded(config, path + "max-retries", DEFAULTS.maxRetries(), 0, 5),
                bounded(config, path + "retry-delay-millis", DEFAULTS.retryDelayMillis(), 0, 5000));
    }

    Connection connect(String host, int port, String database, String username, String password) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", username);
        properties.setProperty("password", password);
        properties.setProperty("useSSL", "false");
        properties.setProperty("useUnicode", "true");
        properties.setProperty("characterEncoding", "UTF-8");
        // 由应用完整重放可安全重试的操作，避免驱动在事务中悄悄换连接。
        properties.setProperty("autoReconnect", "false");
        properties.setProperty("connectTimeout", Integer.toString(connectMillis));
        properties.setProperty("socketTimeout", Integer.toString(socketMillis));
        return DriverManager.getConnection("jdbc:mysql://" + host + ":" + port + "/" + database, properties);
    }

    private static int bounded(ConfigurationSection config, String key, int fallback, int min, int max) {
        return Math.max(min, Math.min(max, config.getInt(key, fallback)));
    }
}
