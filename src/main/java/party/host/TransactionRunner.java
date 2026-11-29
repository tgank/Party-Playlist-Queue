package party.host;

import java.sql.SQLException;
import party.db.DBConnection;

/** Wraps Kenzie's DBConnection.inTransaction so tests can swap in a fake database. */
public interface TransactionRunner {
    <T> T run(DBConnection.TransactionWork<T> work) throws SQLException;

    TransactionRunner DATABASE = new TransactionRunner() {
        @Override
        public <T> T run(DBConnection.TransactionWork<T> work) throws SQLException {
            return DBConnection.inTransaction(work);
        }
    };
}
