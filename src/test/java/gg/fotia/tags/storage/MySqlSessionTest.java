package gg.fotia.tags.storage;

import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MySqlSessionTest {
    private static final MySqlConnectionSettings FAST = new MySqlConnectionSettings(1, 100, 100, 2, 0);

    @Test
    void unavailableDatabaseHasBoundedRetriesAndOriginalErrorIsPreserved() {
        AtomicInteger attempts = new AtomicInteger();
        try (var session = new MySqlSession(() -> {
            throw new SQLTransientConnectionException("attempt-" + attempts.incrementAndGet(), "08001");
        }, FAST)) {
            SQLException failure = assertThrows(SQLException.class, () -> session.execute(connection -> null, false, true));
            assertEquals(3, attempts.get());
            assertEquals("attempt-3", failure.getMessage());
            assertEquals("attempt-1", failure.getSuppressed()[0].getMessage());
        }
    }

    @Test
    void authenticationFailureAndNonReplayableOperationsAreNotRetried() {
        AtomicInteger attempts = new AtomicInteger();
        try (var session = new MySqlSession(() -> {
            attempts.incrementAndGet();
            throw new SQLException("access denied", "28000");
        }, FAST)) {
            assertThrows(SQLException.class, () -> session.execute(connection -> null, false, true));
            assertEquals(1, attempts.get());
        }
        attempts.set(0);
        try (var session = new MySqlSession(() -> {
            attempts.incrementAndGet();
            throw new SQLException("connection lost", "08S01");
        }, FAST)) {
            assertThrows(SQLException.class, () -> session.execute(connection -> null, true, false));
            assertEquals(1, attempts.get());
        }
    }

    @Test
    void recognizesNestedConnectionFailuresButNotSqlOrConstraintErrors() {
        var batch = new BatchUpdateException("batch failed", "HY000", 0, new int[0]);
        batch.setNextException(new SQLException("connection lost", "08S01"));
        assertTrue(MySqlSession.isDisconnect(batch));
        assertTrue(MySqlSession.isDisconnect(new SQLRecoverableException("reconnect")));
        assertFalse(MySqlSession.isDisconnect(new SQLIntegrityConstraintViolationException("duplicate", "23000")));
        assertFalse(MySqlSession.isDisconnect(new SQLSyntaxErrorException("syntax", "42000")));
    }

    @Test
    void interruptStopsRetryDelayAndClosePreventsReopening() throws Exception {
        CountDownLatch attempted = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<SQLException> failure = new AtomicReference<>();
        var settings = new MySqlConnectionSettings(1, 100, 100, 2, 5000);
        try (var session = new MySqlSession(() -> {
            attempts.incrementAndGet(); attempted.countDown();
            throw new SQLException("connection lost", "08001");
        }, settings)) {
            Thread worker = new Thread(() -> {
                try { session.execute(connection -> null, false, true); }
                catch (SQLException error) { failure.set(error); }
            });
            worker.start();
            assertTrue(attempted.await(2, TimeUnit.SECONDS));
            worker.interrupt(); worker.join(2000);
            assertFalse(worker.isAlive());
            assertEquals("HY008", failure.get().getSQLState());
            assertEquals(1, attempts.get());
            session.close();
            assertThrows(SQLException.class, () -> session.execute(connection -> null, false, true));
            assertEquals(1, attempts.get());
        }
    }
}
