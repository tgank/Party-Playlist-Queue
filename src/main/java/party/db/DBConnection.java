package party.db;

import java.sql.Connection;
import java.sql.SQLException;
import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

/** Tomcat owns the pool. Every checkout must be closed with try-with-resources. */
public final class DBConnection {
    public static final String JNDI_NAME = "java:comp/env/jdbc/PartyMusicQueue";
    private DBConnection() {}

    private static DataSource dataSource() throws SQLException {
        InitialContext context = null;
        try {
            context = new InitialContext();
            return (DataSource) context.lookup(JNDI_NAME);
        } catch (NamingException | ClassCastException e) {
            throw new SQLException("Configure the Tomcat JDBC resource " + JNDI_NAME, e);
        } finally {
            if (context != null) {
                try { context.close(); } catch (NamingException ignored) { /* Lookup completed. */ }
            }
        }
    }

    public static Connection getConnection() throws SQLException {
        return dataSource().getConnection();
    }

    @FunctionalInterface
    public interface TransactionWork<T> {
        T execute(Connection connection) throws SQLException;
    }

    public static <T> T inTransaction(TransactionWork<T> work) throws SQLException {
        return inTransaction(dataSource(), work);
    }

    /** Pass this ONE connection through every DAO involved; publish only after this returns. */
    public static <T> T inTransaction(DataSource source, TransactionWork<T> work) throws SQLException {
        try (Connection connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = work.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try { connection.rollback(); }
                catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                throw failure;
            }
            // Closing returns the connection to Tomcat's pool, which resets auto-commit.
        }
    }
}
