package org.booklore.repository;

import org.booklore.config.security.RefreshTokenHashes;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.RefreshTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RefreshTokenRepository extends JpaRepository<RefreshTokenEntity, Long> {

    /** Matches the stored column exactly: a hash, or a raw token stored before hashing. */
    Optional<RefreshTokenEntity> findByToken(String token);

    /** Looks a presented refresh token up by its hash, then as a raw token stored before hashing. */
    default Optional<RefreshTokenEntity> findByRawToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return findByToken(RefreshTokenHashes.hash(rawToken)).or(() -> findByToken(rawToken));
    }

    List<RefreshTokenEntity> findAllByUserAndRevokedFalse(BookLoreUserEntity user);

    void deleteByUser(BookLoreUserEntity user);

    /**
     * Revokes the token only if it's still active, and says whether this call did it. Two refreshes
     * racing with one token can't both win: the loser updates no row.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revoked = true, t.revocationDate = :now WHERE t.id = :id AND t.revoked = false")
    int revokeIfActive(@Param("id") Long id, @Param("now") Instant now);

    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revoked = true, t.revocationDate = :now WHERE t.user.id = :userId AND t.revoked = false")
    int revokeAllForUser(@Param("userId") Long userId, @Param("now") Instant now);
}
