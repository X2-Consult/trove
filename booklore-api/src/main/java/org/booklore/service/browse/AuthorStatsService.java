package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.browse.AuthorBookStats;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.CategoryEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.ReadStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * The author browser's figures for every author name, worked out on the server so the web app
 * doesn't need every book. Over the books the user can see (as the browse API), with the same rules
 * the author browser applied to the full list: books match an author by name, ignoring case.
 */
@Service
@RequiredArgsConstructor
public class AuthorStatsService {

    private static final Set<String> IN_PROGRESS = Set.of(ReadStatus.READING.name(), ReadStatus.RE_READING.name());

    private final BrowseScopeFactory scopeFactory;
    private final UserReadingFacts readingFacts;
    private final EntityManager entityManager;

    private record BookRow(Long libraryId, String libraryName, Instant addedOn, String seriesName) {
    }

    private static final class Totals {
        final Set<Long> libraryIds = new TreeSet<>();
        final Set<String> libraryNames = new TreeSet<>();
        final Set<String> categories = new TreeSet<>();
        final Set<String> series = new HashSet<>();
        int books;
        int read;
        int inProgress;
        long ratingSum;
        int ratingCount;
        Instant latestAdded;
        Instant lastRead;
    }

    @Transactional(readOnly = true)
    public List<AuthorBookStats> stats() {
        BrowseScope scope = scopeFactory.current();
        Map<Long, BookRow> books = visibleBooks(scope);
        Map<Long, List<String>> categories = visibleCategories(scope);
        Map<Long, UserReadingFacts.Facts> facts = readingFacts.load(scope.userId());

        Map<String, Totals> byName = new LinkedHashMap<>();
        for (Tuple row : authorRows(scope)) {
            Long bookId = row.get(0, Long.class);
            String author = row.get(1, String.class);
            BookRow book = books.get(bookId);
            if (author == null || book == null) {
                continue;
            }
            Totals totals = byName.computeIfAbsent(author.toLowerCase(Locale.ROOT), k -> new Totals());
            totals.books++;
            if (book.libraryId() != null) totals.libraryIds.add(book.libraryId());
            if (book.libraryName() != null) totals.libraryNames.add(book.libraryName());
            totals.categories.addAll(categories.getOrDefault(bookId, List.of()));
            if (book.seriesName() != null && !book.seriesName().isEmpty()) {
                totals.series.add(book.seriesName().toLowerCase(Locale.ROOT));
            }
            totals.latestAdded = later(totals.latestAdded, book.addedOn());
            UserReadingFacts.Facts bookFacts = UserReadingFacts.of(facts, bookId);
            totals.lastRead = later(totals.lastRead, bookFacts.lastReadTime());
            if (ReadStatus.READ.name().equals(bookFacts.readStatus())) totals.read++;
            if (bookFacts.readStatus() != null && IN_PROGRESS.contains(bookFacts.readStatus())) totals.inProgress++;
            if (bookFacts.personalRating() != null) {
                totals.ratingSum += bookFacts.personalRating();
                totals.ratingCount++;
            }
        }

        List<AuthorBookStats> stats = new ArrayList<>(byName.size());
        byName.forEach((name, t) -> stats.add(new AuthorBookStats(name, List.copyOf(t.libraryIds), List.copyOf(t.libraryNames),
                List.copyOf(t.categories), t.books, t.read, t.inProgress, t.series.size(), t.latestAdded, t.lastRead,
                t.ratingSum, t.ratingCount)));
        return stats;
    }

    private Map<Long, BookRow> visibleBooks(BrowseScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, LibraryEntity> library = book.join("library", JoinType.LEFT);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata", JoinType.LEFT);
        query.multiselect(book.get("id"), library.get("id"), library.get("name"), book.get("addedOn"), metadata.get("seriesName"))
                .where(scope.visibleBook(book, query, cb));
        Map<Long, BookRow> rows = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            rows.put(row.get(0, Long.class), new BookRow(row.get(1, Long.class), row.get(2, String.class),
                    row.get(3, Instant.class), row.get(4, String.class)));
        }
        return rows;
    }

    /** (book ID, author name) for each author of each book the user can see. */
    private List<Tuple> authorRows(BrowseScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookMetadataEntity, AuthorEntity> author = book.join("metadata").join("authors");
        query.multiselect(book.get("id"), author.get("name")).where(scope.visibleBook(book, query, cb));
        return entityManager.createQuery(query).getResultList();
    }

    private Map<Long, List<String>> visibleCategories(BrowseScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookMetadataEntity, CategoryEntity> category = book.join("metadata").join("categories");
        query.multiselect(book.get("id"), category.get("name")).where(scope.visibleBook(book, query, cb));
        Map<Long, List<String>> categories = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            String name = row.get(1, String.class);
            if (name != null) {
                categories.computeIfAbsent(row.get(0, Long.class), k -> new ArrayList<>()).add(name);
            }
        }
        return categories;
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.isAfter(a) ? b : a;
    }
}
