package org.booklore.config.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Refresh tokens are stored as their SHA-256, like API tokens, so a copy of the database (a backup,
 * a leaked dump) holds nothing that can be redeemed for a session. Rows written before this held the
 * raw token; lookups try both until those have expired (30 days).
 */
public final class RefreshTokenHashes {

    private RefreshTokenHashes() {
    }

    public static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
