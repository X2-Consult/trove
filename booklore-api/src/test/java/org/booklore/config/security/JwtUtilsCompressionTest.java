package org.booklore.config.security;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.booklore.service.security.JwtSecretService;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * JJWT up to 0.13.0 inflates a compressed token's payload without a size limit
 * (GHSA-j78m-9g88-c867, no fixed release yet). Trove's tokens are never compressed, and these tests
 * pin that a compressed token sent to Trove is refused before its payload is inflated.
 */
class JwtUtilsCompressionTest {

    private static final String SECRET = "test-secret-that-is-long-enough-for-hs256-signing!!";
    // Zeros compress to a few kilobytes; inflating them would allocate at least this much.
    private static final int INFLATED_BYTES = 24 * 1024 * 1024;
    private static final long ALLOWED_ALLOCATION = 8L * 1024 * 1024;

    private final JwtUtils jwtUtils;

    JwtUtilsCompressionTest() {
        JwtSecretService secretService = mock(JwtSecretService.class);
        when(secretService.getSecret()).thenReturn(SECRET);
        jwtUtils = new JwtUtils(secretService);
    }

    @Test
    void compressedJweIsRefusedWithoutBeingInflated() throws Exception {
        // The advisory's attack: a JWE encrypted to a public key, carrying a compressed payload.
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair attackerChosen = generator.generateKeyPair();
        String jwe = Jwts.builder()
                .content(new byte[INFLATED_BYTES], "application/octet-stream")
                .encryptWith((RSAPublicKey) attackerChosen.getPublic(), Jwts.KEY.RSA_OAEP_256, Jwts.ENC.A256GCM)
                .compressWith(Jwts.ZIP.DEF)
                .compact();
        assertThat(jwe.length()).isLessThan(200_000);

        assertRefusedWithoutInflating(jwe);
    }

    @Test
    void compressedJwsWithAForgedSignatureIsRefusedWithoutBeingInflated() {
        String forged = Jwts.builder()
                .claim("padding", "0".repeat(INFLATED_BYTES))
                .subject("reader")
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .compressWith(Jwts.ZIP.DEF)
                .signWith(Keys.hmacShaKeyFor("not-trove's-secret-but-long-enough-for-hs256!!".getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
        assertThat(forged.length()).isLessThan(200_000);

        assertRefusedWithoutInflating(forged);
    }

    private void assertRefusedWithoutInflating(String token) {
        // The first refusal also loads JJWT's parsing classes (about 11 MB), so it isn't measured.
        // Inflating isn't cached, so a parser that inflates would still allocate it again below.
        assertThatThrownBy(() -> jwtUtils.extractClaims(token)).isInstanceOf(JwtException.class);
        long before = allocatedByThisThread();
        assertThat(jwtUtils.validateToken(token)).isFalse();
        long allocated = allocatedByThisThread() - before;

        assertThat(allocated).as("bytes allocated while refusing the token").isLessThan(ALLOWED_ALLOCATION);
    }

    private static long allocatedByThisThread() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }
}
