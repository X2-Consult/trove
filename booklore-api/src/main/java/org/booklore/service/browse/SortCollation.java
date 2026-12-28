package org.booklore.service.browse;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Natural ordering for the browse text sorts: digits compare as numbers, so "Part 2" comes before
 * "Part 10", the way the web app has always sorted the book list. Migration V20 creates the ICU
 * collation on Postgres. Where it's missing (the H2 test database, or a Postgres built without ICU)
 * text sorts use the database's own ordering.
 */
@Slf4j
@Component
public class SortCollation {

    static final String NATURAL = "trove_natural";

    private final DataSource dataSource;
    // Checked on first use rather than at start-up, which can run before Flyway has created the collation.
    private volatile Boolean available;

    SortCollation(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** The expression under the natural collation, when the database has it. */
    Expression<String> natural(CriteriaBuilder cb, Expression<String> expression) {
        return isAvailable() && cb instanceof HibernateCriteriaBuilder hcb ? hcb.collate(expression, NATURAL) : expression;
    }

    boolean isAvailable() {
        Boolean result = available;
        if (result == null) {
            result = check();
            if (result != null) {
                available = result;
            }
        }
        return Boolean.TRUE.equals(result);
    }

    /** Whether the collation exists, or null when that couldn't be checked (asked again next time). */
    private Boolean check() {
        try (Connection connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                return false;
            }
            try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM pg_collation WHERE collname = ?")) {
                statement.setString(1, NATURAL);
                try (ResultSet rows = statement.executeQuery()) {
                    boolean found = rows.next();
                    if (!found) {
                        log.info("The {} collation isn't in the database, so book list text sorts use its own ordering", NATURAL);
                    }
                    return found;
                }
            }
        } catch (SQLException e) {
            log.warn("Couldn't check for the {} collation: {}", NATURAL, e.getMessage());
            return null;
        }
    }
}
