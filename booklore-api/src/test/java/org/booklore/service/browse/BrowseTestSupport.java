package org.booklore.service.browse;

import org.booklore.model.dto.BookLoreUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;

/**
 * Shared set-up for the browse database tests, which run on the shared H2 test context (Grimmory runs
 * them against a database container and mocks AuthenticationService, which would need a context of
 * their own here).
 */
public final class BrowseTestSupport {

    private BrowseTestSupport() {
    }

    /** Signs the user in the way AuthenticationService reads it: as the security context's principal. */
    static void signIn(BookLoreUser user) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    static void signOut() {
        SecurityContextHolder.clearContext();
    }

    /**
     * Gives H2 the md5(text) function Postgres has, which the random sort uses. Runs on its own
     * connection so the DDL's implicit commit can't touch the test's transaction.
     */
    static void registerH2Functions(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE ALIAS IF NOT EXISTS MD5 FOR 'org.booklore.service.browse.BrowseTestSupport.md5'");
        } catch (SQLException e) {
            throw new IllegalStateException("Couldn't register md5 for H2", e);
        }
    }

    /** Postgres md5(text): the lowercase hex MD5 of the text's UTF-8 bytes. Public for H2's alias. */
    public static String md5(String value) {
        if (value == null) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
