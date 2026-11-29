package gg.fotia.tags.storage;

import java.sql.*;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** 管理单条串行使用的连接；每次操作先探测，断线后关闭旧连接并有限重试。 */
final class MySqlSession implements AutoCloseable {
    @FunctionalInterface
    interface Connector { Connection open() throws SQLException; }

    @FunctionalInterface
    interface Work<T> { T run(Connection connection) throws SQLException; }

    private final Connector connector;
    private final MySqlConnectionSettings settings;
    private Connection connection;
    private boolean closed;

    MySqlSession(Connector connector, MySqlConnectionSettings settings) {
        this.connector = connector;
        this.settings = settings;
    }

    synchronized <T> T execute(Work<T> work, boolean transaction, boolean retryable) throws SQLException {
        SQLException firstFailure = null;
        for (int attempt = 0; ; attempt++) {
            if (closed) throw new SQLException("MySQL session is closed", "08003");
            if (Thread.currentThread().isInterrupted()) throw new SQLException("MySQL operation interrupted", "HY008");
            try {
                Connection current = validConnection();
                return transaction ? inTransaction(current, work) : work.run(current);
            } catch (SQLException failure) {
                boolean disconnected = isDisconnect(failure);
                if (disconnected) discard(failure);
                if (!disconnected || !retryable || attempt >= settings.maxRetries()) {
                    if (firstFailure != null && firstFailure != failure) failure.addSuppressed(firstFailure);
                    throw failure;
                }
                if (firstFailure == null) firstFailure = failure;
                try {
                    Thread.sleep(settings.retryDelayMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    SQLException cancelled = new SQLException("MySQL retry interrupted", "HY008", interrupted);
                    cancelled.addSuppressed(failure);
                    throw cancelled;
                }
            }
        }
    }

    private Connection validConnection() throws SQLException {
        if (connection != null) {
            try {
                if (!connection.isClosed() && connection.isValid(settings.validationSeconds())) return connection;
            } catch (SQLException invalid) {
                discard(invalid);
            }
            discard(null);
        }
        connection = connector.open();
        return connection;
    }

    private <T> T inTransaction(Connection current, Work<T> work) throws SQLException {
        Throwable failure = null;
        try {
            current.setAutoCommit(false);
            T result = work.run(current);
            current.commit();
            return result;
        } catch (SQLException | RuntimeException error) {
            failure = error;
            try {
                current.rollback();
            } catch (SQLException rollback) {
                error.addSuppressed(rollback);
                // 回滚失败时直接丢弃，不能用 setAutoCommit(true) 提交残留的部分写入。
                discard(error);
            }
            throw error;
        } finally {
            if (connection == current) {
                try {
                    current.setAutoCommit(true);
                } catch (SQLException restore) {
                    if (failure != null) failure.addSuppressed(restore);
                    // 已确认提交成功时只换连接，不把清理失败当作业务失败重复执行。
                    discard(restore);
                }
            }
        }
    }

    static boolean isDisconnect(SQLException failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<Throwable>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable error = pending.removeFirst();
            if (!seen.add(error)) continue;
            if (error instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.startsWith("08") || sql instanceof SQLRecoverableException
                        || sql instanceof SQLTransientConnectionException || sql instanceof SQLNonTransientConnectionException) return true;
                if (sql.getNextException() != null) pending.add(sql.getNextException());
            }
            if (error.getCause() != null) pending.add(error.getCause());
        }
        return false;
    }

    private void discard(Throwable failure) {
        Connection old = connection;
        connection = null;
        if (old != null) {
            try {
                old.close();
            } catch (SQLException close) {
                if (failure != null) failure.addSuppressed(close);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        discard(null);
    }
}
