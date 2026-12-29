package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.exception.ApiError;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which ISBNs a library already has among the books the user can see, so the bulk ISBN import can
 * skip them without the web app loading every book.
 */
@Service
@RequiredArgsConstructor
public class ExistingIsbnService {

    static final int MAX_ISBNS = 1000;

    private final BrowseScopeFactory scopeFactory;
    private final EntityManager entityManager;

    /** The given ISBNs (compared in upper case) that a book the user can see in this library has as its ISBN-13 or ISBN-10. */
    @Transactional(readOnly = true)
    public Set<String> existing(Long libraryId, Collection<String> isbns) {
        Set<String> wanted = new TreeSet<>();
        for (String isbn : isbns == null ? Set.<String>of() : isbns) {
            if (isbn != null && !isbn.isBlank()) {
                wanted.add(isbn.strip().toUpperCase(Locale.ROOT));
            }
        }
        Set<String> found = new TreeSet<>();
        if (libraryId == null || wanted.isEmpty()) {
            return found;
        }
        if (wanted.size() > MAX_ISBNS) {
            throw ApiError.INVALID_INPUT.createException("At most " + MAX_ISBNS + " ISBNs at a time");
        }
        BrowseScope scope = scopeFactory.current();
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata");
        query.multiselect(metadata.get("isbn13"), metadata.get("isbn10")).where(
                scope.visibleBook(book, query, cb),
                cb.equal(book.get("library").get("id"), libraryId),
                cb.or(cb.upper(metadata.get("isbn13")).in(wanted), cb.upper(metadata.get("isbn10")).in(wanted)));
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            for (int i = 0; i < 2; i++) {
                String isbn = row.get(i, String.class);
                if (isbn != null && wanted.contains(isbn.toUpperCase(Locale.ROOT))) {
                    found.add(isbn.toUpperCase(Locale.ROOT));
                }
            }
        }
        return found;
    }
}
