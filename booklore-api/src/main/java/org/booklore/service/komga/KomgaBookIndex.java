package org.booklore.service.komga;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.mapper.komga.KomgaMapper;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.repository.BookRepository;
import org.booklore.service.browse.BrowseScope;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The Komga API's view of the books a user can see, read from the database a page at a time, so no
 * request loads a whole library. Which books a user sees comes from {@link BrowseScope}: their
 * libraries and content restrictions, as in the web app's paged views.
 */
@Component
@RequiredArgsConstructor
public class KomgaBookIndex {

    /** Books per lookup by ID, to keep each query's IN list modest. */
    static final int LOAD_BATCH = 1000;

    private final EntityManager entityManager;
    private final BookRepository bookRepository;
    private final KomgaMapper komgaMapper;

    /** A book as the series lists need it, with the series it's listed under ({@link KomgaMapper#seriesName}). */
    public record SeriesRow(Long id, Long libraryId, String seriesName, Float seriesNumber) {
    }

    /** How many books the user can see, in one library or (with no library) in all of theirs. */
    public long count(BrowseScope scope, Long libraryId) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> book = query.from(BookEntity.class);
        query.select(cb.count(book)).where(visible(scope, libraryId, book, query, cb));
        return entityManager.createQuery(query).getSingleResult();
    }

    /** A page of the IDs of the books the user can see, in ID order. */
    public List<Long> idPage(BrowseScope scope, Long libraryId, int offset, int limit) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> book = query.from(BookEntity.class);
        query.select(book.get("id")).where(visible(scope, libraryId, book, query, cb)).orderBy(cb.asc(book.get("id")));
        return entityManager.createQuery(query).setFirstResult(offset).setMaxResults(limit).getResultList();
    }

    /**
     * Every book the user can see, in ID order, with the series it's listed under: a few columns a
     * book rather than whole records. A book with no series name or title is named by its main file;
     * working that out takes the book's whole record, so only those books are loaded. A book with no
     * name at all (no series, title or files) is left out, as it can't be listed in a series.
     */
    public List<SeriesRow> seriesRows(BrowseScope scope, Long libraryId) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, LibraryEntity> library = book.join("library", JoinType.LEFT);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata", JoinType.LEFT);
        query.multiselect(book.get("id"), library.get("id"), metadata.get("seriesName"), metadata.get("title"), metadata.get("seriesNumber"))
                .where(visible(scope, libraryId, book, query, cb))
                .orderBy(cb.asc(book.get("id")));
        List<Tuple> rows = entityManager.createQuery(query).getResultList();

        boolean groupUnknown = komgaMapper.isGroupUnknown();
        Map<Long, String> fileNames = new HashMap<>();
        if (!groupUnknown) {
            List<Long> untitled = rows.stream()
                    .filter(row -> row.get(2) == null && row.get(3) == null)
                    .map(row -> row.get(0, Long.class))
                    .toList();
            for (BookEntity untitledBook : load(untitled)) {
                BookFileEntity file = untitledBook.getPrimaryBookFile();
                fileNames.put(untitledBook.getId(), file != null ? file.getFileName() : null);
            }
        }
        List<SeriesRow> books = new ArrayList<>(rows.size());
        for (Tuple row : rows) {
            Long id = row.get(0, Long.class);
            String name = komgaMapper.seriesName(row.get(2, String.class), row.get(3, String.class), groupUnknown, () -> fileNames.get(id));
            if (name != null) {
                books.add(new SeriesRow(id, row.get(1, Long.class), name, row.get(4, Float.class)));
            }
        }
        return books;
    }

    /** The books with these IDs, whole, in the order given. */
    public List<BookEntity> load(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, BookEntity> byId = new HashMap<>();
        for (int from = 0; from < ids.size(); from += LOAD_BATCH) {
            bookRepository.findAllForListByIds(ids.subList(from, Math.min(ids.size(), from + LOAD_BATCH)))
                    .forEach(loaded -> byId.put(loaded.getId(), loaded));
        }
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    /** Lets go of the books loaded so far; for a long list loaded a batch at a time. Reads only. */
    public void release() {
        entityManager.clear();
    }

    private static Predicate visible(BrowseScope scope, Long libraryId, Root<BookEntity> book, CriteriaQuery<?> query, CriteriaBuilder cb) {
        Predicate visible = scope.visibleBook(book, query, cb);
        return libraryId == null ? visible : cb.and(visible, cb.equal(book.get("library").get("id"), libraryId));
    }
}
