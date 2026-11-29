package party.db;

import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static party.TestProxy.of;

class DBConnectionTest {
    List<String> calls = new ArrayList<>();
    boolean failCommit, failRollback;
    Connection connection = of(Connection.class, (proxy, method, args) -> {
        calls.add(method.getName());
        if (method.getName().equals("commit") && failCommit) throw new SQLException("commit failed");
        if (method.getName().equals("rollback") && failRollback) throw new SQLException("rollback failed");
        return null;
    });
    DataSource source = of(DataSource.class, (proxy, method, args) -> connection);

    @Test void commitsAndReturnsSameConnectionThenCloses() throws Exception {
        int value = DBConnection.inTransaction(source, c -> { assertSame(connection, c); return 7; });
        assertEquals(7, value);
        assertEquals(List.of("setAutoCommit", "commit", "close"), calls);
    }
    @Test void sqlFailureRollsBackAndCloses() {
        SQLException original = new SQLException("insert failed");
        assertSame(original, assertThrows(SQLException.class,
            () -> DBConnection.inTransaction(source, c -> { throw original; })));
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }
    @Test void runtimeFailureRollsBackAndCloses() {
        assertThrows(IllegalStateException.class,
            () -> DBConnection.inTransaction(source, c -> { throw new IllegalStateException(); }));
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }
    @Test void commitFailureAttemptsRollback() {
        failCommit = true;
        assertThrows(SQLException.class, () -> DBConnection.inTransaction(source, c -> 1));
        assertEquals(List.of("setAutoCommit", "commit", "rollback", "close"), calls);
    }
    @Test void rollbackFailureDoesNotHideOriginal() {
        failRollback = true;
        SQLException failure = assertThrows(SQLException.class,
            () -> DBConnection.inTransaction(source, c -> { throw new SQLException("original"); }));
        assertEquals("original", failure.getMessage());
        assertEquals("rollback failed", failure.getSuppressed()[0].getMessage());
        assertEquals("close", calls.get(calls.size() - 1));
    }
}
