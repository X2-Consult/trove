package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.booklore.model.enums.ReadStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * One user's reading status, rating and last read time for every book they have progress on, in two
 * queries, for screens that sum these over many books (series and author figures). The values are
 * the ones a book in the book list carries (ReadingProgressService.enrichBookWithProgress): a status
 * of UNSET where there's progress but no status, none where there's no progress, and the later of the
 * book's and its files' last read times.
 */
@Component
@RequiredArgsConstructor
public class UserReadingFacts {

    private final EntityManager entityManager;

    /** A book's reading facts for one user. {@code readStatus} is null when the user has no progress on it. */
    public record Facts(String readStatus, Integer personalRating, Instant lastReadTime) {
    }

    private static final Facts NONE = new Facts(null, null, null);

    /** Facts by book ID; a book the user has no progress on is missing, see {@link #of}. */
    public Map<Long, Facts> load(Long userId) {
        Map<Long, Facts> facts = new HashMap<>();
        if (userId == null) {
            return facts;
        }
        for (Object[] row : entityManager.createQuery("""
                        SELECT p.book.id, p.readStatus, p.personalRating, p.lastReadTime
                        FROM UserBookProgressEntity p WHERE p.user.id = :userId""", Object[].class)
                .setParameter("userId", userId).getResultList()) {
            ReadStatus status = (ReadStatus) row[1];
            facts.put((Long) row[0], new Facts(status == null ? ReadStatus.UNSET.name() : status.name(),
                    (Integer) row[2], (Instant) row[3]));
        }
        for (Object[] row : entityManager.createQuery("""
                        SELECT f.bookFile.book.id, MAX(f.lastReadTime)
                        FROM UserBookFileProgressEntity f WHERE f.user.id = :userId
                        GROUP BY f.bookFile.book.id""", Object[].class)
                .setParameter("userId", userId).getResultList()) {
            Long bookId = (Long) row[0];
            Instant fileRead = (Instant) row[1];
            Facts current = facts.get(bookId);
            if (current == null) {
                facts.put(bookId, new Facts(null, null, fileRead));
            } else if (fileRead != null && (current.lastReadTime() == null || fileRead.isAfter(current.lastReadTime()))) {
                facts.put(bookId, new Facts(current.readStatus(), current.personalRating(), fileRead));
            }
        }
        return facts;
    }

    public static Facts of(Map<Long, Facts> facts, long bookId) {
        return facts.getOrDefault(bookId, NONE);
    }
}
