package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookFile;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.progress.CbxProgress;
import org.booklore.model.dto.progress.EpubProgress;
import org.booklore.model.dto.progress.KoProgress;
import org.booklore.model.dto.progress.KoboProgress;
import org.booklore.model.dto.progress.PdfProgress;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.service.progress.ReadingProgressService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The books the stats pages chart, with only the fields their charts read, so they don't need the
 * whole library list. Each value is the one the full list gives the same book: the same books
 * (those the user can see), the same main file, and the user's reading progress added by the same
 * code. Built from a few column queries rather than whole book records, a batch of books at a time,
 * so the endpoint can write each batch out and the whole library is never in memory at once.
 */
@Service
@RequiredArgsConstructor
public class StatsBookService {

    private final BrowseScopeFactory scopeFactory;
    private final ReadingProgressService readingProgressService;
    private final EntityManager entityManager;

    /** Books per batch. The queries read only a few columns, so batches can be larger than the book list's. */
    static final int BATCH_SIZE = 2000;

    /** The whole list at once, for callers that need it as a list. */
    @Transactional(readOnly = true)
    public List<Book> books() {
        List<Book> books = new ArrayList<>();
        forEachBatch(BATCH_SIZE, books::addAll);
        return books;
    }

    @Transactional(readOnly = true)
    public void forEachBatch(Consumer<List<Book>> batches) {
        forEachBatch(BATCH_SIZE, batches);
    }

    /**
     * Hands over the books a batch at a time, in ID order. The persistence context is cleared after
     * each batch, which is safe because the transaction only reads.
     */
    @Transactional(readOnly = true)
    public void forEachBatch(int batchSize, Consumer<List<Book>> batches) {
        BrowseScope scope = scopeFactory.current();
        List<Long> ids = visibleIds(scope);
        Map<Long, List<BookFileType>> formatPriorities = new HashMap<>();
        for (int from = 0; from < ids.size(); from += batchSize) {
            List<Long> slice = ids.subList(from, Math.min(ids.size(), from + batchSize));
            Batch batch = new Batch(scope, slice.getFirst(), slice.getLast());
            Map<Long, Book> books = baseRows(batch);
            addPrimaryFiles(batch, books, formatPriorities);
            addNames(batch, books, "authors", (meta, names) -> meta.setAuthors(List.copyOf(names)), true);
            // Sets, as in the book list, which doesn't keep them in a fixed order either.
            addNames(batch, books, "categories", (meta, names) -> meta.setCategories(names.stream().collect(Collectors.toSet())), false);
            addNames(batch, books, "moods", (meta, names) -> meta.setMoods(names.stream().collect(Collectors.toSet())), false);
            addNames(batch, books, "tags", (meta, names) -> meta.setTags(names.stream().collect(Collectors.toSet())), false);
            addProgress(scope.userId(), books);
            batches.accept(new ArrayList<>(books.values()));
            entityManager.clear();
        }
    }

    /**
     * A batch of the books: those the user can see with IDs from {@code first} to {@code last}, a run of
     * the IDs in order. Picked out by that range rather than by listing the IDs: each batch's queries
     * then take two parameters, not thousands.
     */
    private record Batch(BrowseScope scope, long first, long last) {
        Predicate of(Root<BookEntity> book, CriteriaQuery<?> query, CriteriaBuilder cb) {
            return cb.and(scope.visibleBook(book, query, cb), cb.between(book.get("id"), first, last));
        }
    }

    /** The IDs of the books the user can see, in order. */
    private List<Long> visibleIds(BrowseScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> book = query.from(BookEntity.class);
        query.select(book.get("id")).where(scope.visibleBook(book, query, cb)).orderBy(cb.asc(book.get("id")));
        return entityManager.createQuery(query).getResultList();
    }

    /**
     * The metadata the charts read. The book list's list view leaves out the series total and the
     * Lubimyczytac rating, so they are left out here too and the charts give the same results.
     */
    private static final List<String> METADATA_COLUMNS = List.of(
            "title", "publisher", "publishedDate", "seriesName", "seriesNumber", "pageCount", "language",
            "rating", "amazonRating", "amazonReviewCount", "goodreadsRating", "goodreadsReviewCount", "hardcoverRating",
            "ranobedbRating", "applebooksRating", "smashwordsRating");

    /** Each book's own fields and the metadata the charts read, in ID order. */
    private Map<Long, Book> baseRows(Batch batch) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, LibraryEntity> library = book.join("library", JoinType.LEFT);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata", JoinType.LEFT);
        List<jakarta.persistence.criteria.Selection<?>> columns = new ArrayList<>(List.of(
                book.get("id"), library.get("id"), book.get("addedOn"), book.get("metadataMatchScore"), metadata.get("bookId")));
        METADATA_COLUMNS.forEach(column -> columns.add(metadata.get(column)));
        query.multiselect(columns).where(batch.of(book, query, cb)).orderBy(cb.asc(book.get("id")));

        Map<Long, Book> books = new LinkedHashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            Long id = row.get(0, Long.class);
            Book dto = Book.builder()
                    .id(id)
                    .libraryId(row.get(1, Long.class))
                    .addedOn(row.get(2, Instant.class))
                    .metadataMatchScore(row.get(3, Float.class))
                    .build();
            if (row.get(4) != null) {
                int i = 5;
                dto.setMetadata(BookMetadata.builder()
                        .bookId(id)
                        .title(row.get(i++, String.class))
                        .publisher(row.get(i++, String.class))
                        .publishedDate(row.get(i++, LocalDate.class))
                        .seriesName(row.get(i++, String.class))
                        .seriesNumber(row.get(i++, Float.class))
                        .pageCount(row.get(i++, Integer.class))
                        .language(row.get(i++, String.class))
                        .rating(row.get(i++, Double.class))
                        .amazonRating(row.get(i++, Double.class))
                        .amazonReviewCount(row.get(i++, Integer.class))
                        .goodreadsRating(row.get(i++, Double.class))
                        .goodreadsReviewCount(row.get(i++, Integer.class))
                        .hardcoverRating(row.get(i++, Double.class))
                        .ranobedbRating(row.get(i++, Double.class))
                        .applebooksRating(row.get(i++, Double.class))
                        .smashwordsRating(row.get(i, Double.class))
                        .build());
            }
            books.put(id, dto);
        }
        return books;
    }

    /**
     * Each book's main file, by the book list's rule: of its book-format files in ID order, the first
     * of the library's preferred format, else the first. Only its format and size are used.
     */
    private void addPrimaryFiles(Batch batch, Map<Long, Book> books, Map<Long, List<BookFileType>> priorities) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, BookFileEntity> file = book.join("bookFiles");
        Join<BookEntity, LibraryEntity> library = book.join("library", JoinType.LEFT);
        query.multiselect(book.get("id"), file.get("id"), file.get("bookType"), library.get("id"), file.get("fileSizeKb"))
                .where(cb.and(batch.of(book, query, cb), cb.isTrue(file.get("isBookFormat"))))
                .orderBy(cb.asc(book.get("id")), cb.asc(file.get("id")));

        Map<Long, List<Tuple>> filesByBook = new LinkedHashMap<>();
        Set<Long> libraryIds = new HashSet<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            filesByBook.computeIfAbsent(row.get(0, Long.class), k -> new ArrayList<>()).add(row);
            if (row.get(3) != null) libraryIds.add(row.get(3, Long.class));
        }
        addFormatPriorities(libraryIds, priorities);
        filesByBook.forEach((bookId, files) -> {
            Book dto = books.get(bookId);
            if (dto == null) return;
            List<BookFileType> priority = files.getFirst().get(3) == null ? List.of()
                    : priorities.getOrDefault(files.getFirst().get(3, Long.class), List.of());
            Tuple primary = files.getFirst();
            outer:
            for (BookFileType format : priority) {
                for (Tuple f : files) {
                    if (f.get(2) == format) {
                        primary = f;
                        break outer;
                    }
                }
            }
            dto.setPrimaryFile(BookFile.builder()
                    .id(primary.get(1, Long.class))
                    .bookId(bookId)
                    .isBook(true)
                    .bookType(primary.get(2, BookFileType.class))
                    .fileSizeKb(primary.get(4, Long.class))
                    .build());
        });
    }

    /** Adds the format priority of each of these libraries not already in {@code priorities}. */
    private void addFormatPriorities(Set<Long> libraryIds, Map<Long, List<BookFileType>> priorities) {
        Set<Long> missing = new HashSet<>(libraryIds);
        missing.removeAll(priorities.keySet());
        if (missing.isEmpty()) {
            return;
        }
        for (LibraryEntity library : entityManager.createQuery(
                "SELECT l FROM LibraryEntity l WHERE l.id IN :ids", LibraryEntity.class).setParameter("ids", missing).getResultList()) {
            priorities.put(library.getId(), library.getFormatPriority() == null ? List.of() : List.copyOf(library.getFormatPriority()));
        }
    }

    /** The names in one of the metadata's lists (authors in their order), for each book that has any. */
    private void addNames(Batch batch, Map<Long, Book> books, String collection,
                          java.util.function.BiConsumer<BookMetadata, List<String>> set, boolean ordered) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata");
        if (ordered) {
            jakarta.persistence.criteria.ListJoin<BookMetadataEntity, AuthorEntity> authors = metadata.joinList(collection);
            query.multiselect(book.get("id"), authors.get("name"))
                    .where(batch.of(book, query, cb))
                    .orderBy(cb.asc(book.get("id")), cb.asc(authors.index()));
        } else {
            Join<BookMetadataEntity, ?> named = metadata.join(collection);
            query.multiselect(book.get("id"), named.get("name")).where(batch.of(book, query, cb));
        }
        Map<Long, List<String>> names = new LinkedHashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            names.computeIfAbsent(row.get(0, Long.class), k -> new ArrayList<>()).add(row.get(1, String.class));
        }
        names.forEach((bookId, list) -> {
            Book dto = books.get(bookId);
            if (dto != null && dto.getMetadata() != null) {
                set.accept(dto.getMetadata(), list);
            }
        });
    }

    /**
     * The user's read status, rating, finish date and progress, set by the code that sets them on the
     * full list, then cut down to the percentages the charts read.
     */
    private void addProgress(Long userId, Map<Long, Book> books) {
        Set<Long> ids = books.keySet();
        Map<Long, UserBookProgressEntity> progress = readingProgressService.fetchUserProgress(userId, ids);
        Map<Long, UserBookFileProgressEntity> fileProgress = readingProgressService.fetchUserFileProgress(userId, ids);
        for (Book book : books.values()) {
            UserBookProgressEntity bookProgress = progress.get(book.getId());
            UserBookFileProgressEntity bookFileProgress = fileProgress.get(book.getId());
            if (bookProgress == null && bookFileProgress == null) continue;
            readingProgressService.enrichBookWithProgress(book, bookProgress, bookFileProgress);
            book.setLastReadTime(null);
            book.setAudiobookProgress(null);
            book.setEpubProgress(percentOnly(book.getEpubProgress(), EpubProgress::getPercentage, p -> EpubProgress.builder().percentage(p).build()));
            book.setPdfProgress(percentOnly(book.getPdfProgress(), PdfProgress::getPercentage, p -> PdfProgress.builder().percentage(p).build()));
            book.setCbxProgress(percentOnly(book.getCbxProgress(), CbxProgress::getPercentage, p -> CbxProgress.builder().percentage(p).build()));
            book.setKoboProgress(percentOnly(book.getKoboProgress(), KoboProgress::getPercentage, p -> KoboProgress.builder().percentage(p).build()));
            book.setKoreaderProgress(percentOnly(book.getKoreaderProgress(), KoProgress::getPercentage, p -> KoProgress.builder().percentage(p).build()));
        }
    }

    private static <P> P percentOnly(P progress, Function<P, Float> percentage, Function<Float, P> build) {
        return progress == null ? null : build.apply(percentage.apply(progress));
    }
}
