package dev.testingsuite.demo.orders;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * The database the application writes to, read with a connection of the test's own. The application is not asked
 * anything: its tables are the observable result, like its answers and its messages.
 */
final class OrdersDb {
    private static final String URL = "jdbc:h2:mem:orders;DB_CLOSE_DELAY=-1";

    private OrdersDb() {
    }

    static Optional<String> statusOf(long orderId) {
        return query("select status from orders where id = ?", orderId);
    }

    static long outboxRows(String topic, long orderId) {
        return query("select count(*) from outbox where topic = ? and msg_key = ?", topic, String.valueOf(orderId))
                .map(Long::parseLong)
                .orElse(0L);
    }

    private static Optional<String> query(String sql, Object... params) {
        try (Connection connection = DriverManager.getConnection(URL, "sa", "");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.ofNullable(rows.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the orders database: " + sql, e);
        }
    }
}
