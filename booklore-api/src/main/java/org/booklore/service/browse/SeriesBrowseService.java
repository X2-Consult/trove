package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.browse.SeriesPage;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.ReadStatus;
import org.booklore.service.book.BookQueryService;
import org.booklore.service.series.SeriesGrouping;
import org.booklore.service.series.SeriesService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Collator;
import java.time.Instant;
import java.util.*;

/**
 * The series browser and series page, worked out on the server so the web app doesn't need every
 * book: the series of the books the user can see (their libraries, less content restrictions, as the
 * browse API), grouped as /api/v1/series groups them, with the figures the web app used to compute
 * from the full list (series-data.service.ts).
 */
@Service
@RequiredArgsConstructor
public class SeriesBrowseService {

    static final int COVER_BOOKS = 7;
    static final int MAX_PAGE_SIZE = 500;

    private static final String READ = ReadStatus.READ.name();

    private final BrowseScopeFactory scopeFactory;
    private final SeriesService seriesService;
    private final UserReadingFacts readingFacts;
    private final BookQueryService bookQueryService;
    private final BookPageFetcher bookPageFetcher;
    private final SortCollation sortCollation;
    private final EntityManager entityManager;

    /**
     * A page of series matching {@code query} (in the name shown or an author) and {@code status}
     * (all, not-started, in-progress, completed or abandoned), in {@code sort} order (name-asc,
     * name-desc, book-count, progress, recently-read or recently-added).
     */
    @Transactional(readOnly = true)
    public SeriesPage page(String query, String status, String sort, int page, int size) {
        BrowseScope scope = scopeFactory.current();
        Map<Long, Instant> addedOn = visibleAddedOn(scope);
        SeriesService.Grouped grouped = seriesService.seriesOf(addedOn.keySet());
        Map<Long, UserReadingFacts.Facts> facts = readingFacts.load(scope.userId());

        String term = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<SeriesPage.Summary> filtered = grouped.groups().stream()
                .map(group -> summarize(group, grouped.members(), addedOn, facts))
                .filter(summary -> term.isEmpty() || matches(summary, term))
                .filter(summary -> hasStatus(summary, status))
                .toList();
        Map<String, Integer> nameRanks = nameRanks(filtered.stream().map(SeriesPage.Summary::displayName).toList());
        List<SeriesPage.Summary> matching = filtered.stream().sorted(order(sort, nameRanks)).toList();

        int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        int pageNumber = Math.max(page, 0);
        int from = (int) Math.min((long) pageNumber * pageSize, matching.size());
        List<SeriesPage.Summary> content = matching.subList(from, Math.min(from + pageSize, matching.size()));
        int totalPages = (matching.size() + pageSize - 1) / pageSize;
        return new SeriesPage(content, cardBooks(content, scope.userId()),
                new SeriesPage.PageInfo(pageNumber, pageSize, matching.size(), totalPages));
    }

    /**
     * The books the user can see whose series name is {@code name}, ignoring case and spacing as series
     * grouping does: every series of that name, for the series page to group and show.
     */
    @Transactional(readOnly = true)
    public List<Book> booksNamed(String name) {
        String wanted = SeriesGrouping.normalize(name);
        if (wanted.isEmpty()) {
            return List.of();
        }
        BrowseScope scope = scopeFactory.current();
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata");
        query.multiselect(book.get("id"), metadata.get("seriesName"))
                .where(scope.visibleBook(book, query, cb), cb.isNotNull(metadata.get("seriesName")));
        List<Long> ids = entityManager.createQuery(query).getResultList().stream()
                .filter(row -> SeriesGrouping.normalize(row.get(1, String.class)).equals(wanted))
                .map(row -> row.get(0, Long.class))
                .toList();
        return listBooks(ids, scope.userId());
    }

    /** When each book the user can see was added, by book ID. */
    private Map<Long, Instant> visibleAddedOn(BrowseScope scope) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        query.multiselect(book.get("id"), book.get("addedOn")).where(scope.visibleBook(book, query, cb));
        Map<Long, Instant> addedOn = new HashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            addedOn.put(row.get(0, Long.class), row.get(1, Instant.class));
        }
        return addedOn;
    }

    private SeriesPage.Summary summarize(SeriesGrouping.Group group, Map<Long, SeriesGrouping.Member> members,
                                         Map<Long, Instant> addedOn, Map<Long, UserReadingFacts.Facts> facts) {
        Set<String> authors = new LinkedHashSet<>();
        int readCount = 0;
        Instant lastRead = null;
        Instant added = null;
        Long nextUnread = null;
        List<String> statuses = new ArrayList<>();
        for (Long bookId : group.bookIds()) {
            SeriesGrouping.Member member = members.get(bookId);
            if (member != null) {
                authors.addAll(member.authors());
            }
            UserReadingFacts.Facts bookFacts = UserReadingFacts.of(facts, bookId);
            if (READ.equals(bookFacts.readStatus())) {
                readCount++;
            } else if (nextUnread == null) {
                nextUnread = bookId;
            }
            statuses.add(bookFacts.readStatus());
            lastRead = later(lastRead, bookFacts.lastReadTime());
            added = later(added, addedOn.get(bookId));
        }
        List<Long> covers = group.bookIds().subList(0, Math.min(COVER_BOOKS, group.bookIds().size()));
        return new SeriesPage.Summary(group.key(), group.name(), group.displayName(), List.copyOf(authors),
                group.bookIds().size(), readCount, seriesStatus(statuses), lastRead, added, List.copyOf(covers), nextUnread);
    }

    /**
     * The user's status for a series from its books' statuses, as the series browser has always worked
     * it out: a book with no progress counts as unread, but one with progress and no status (UNSET)
     * makes the series partly read.
     */
    static String seriesStatus(List<String> bookStatuses) {
        if (bookStatuses.isEmpty()) {
            return ReadStatus.UNREAD.name();
        }
        List<String> statuses = bookStatuses.stream().map(s -> s == null ? ReadStatus.UNREAD.name() : s).toList();
        if (statuses.contains(ReadStatus.WONT_READ.name())) return ReadStatus.WONT_READ.name();
        if (statuses.contains(ReadStatus.ABANDONED.name())) return ReadStatus.ABANDONED.name();
        if (statuses.stream().allMatch(READ::equals)) return READ;
        if (statuses.stream().anyMatch(s -> s.equals(ReadStatus.READING.name()) || s.equals(ReadStatus.RE_READING.name())
                || s.equals(ReadStatus.PAUSED.name()))) {
            return ReadStatus.READING.name();
        }
        if (statuses.contains(READ)) return ReadStatus.PARTIALLY_READ.name();
        if (statuses.stream().allMatch(ReadStatus.UNREAD.name()::equals)) return ReadStatus.UNREAD.name();
        return ReadStatus.PARTIALLY_READ.name();
    }

    private static boolean matches(SeriesPage.Summary summary, String term) {
        return summary.displayName().toLowerCase(Locale.ROOT).contains(term)
                || summary.authors().stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains(term));
    }

    static boolean hasStatus(SeriesPage.Summary summary, String status) {
        String s = summary.seriesStatus();
        return switch (status == null ? "all" : status) {
            case "not-started" -> s.equals(ReadStatus.UNREAD.name());
            case "in-progress" -> s.equals(ReadStatus.READING.name()) || s.equals(ReadStatus.PARTIALLY_READ.name());
            case "completed" -> s.equals(READ);
            case "abandoned" -> s.equals(ReadStatus.ABANDONED.name()) || s.equals(ReadStatus.WONT_READ.name());
            default -> true;
        };
    }

    /**
     * Each name's place in the book list's natural order (digits as numbers; spaces and punctuation
     * before letters): from the database's collation when it has it, else Java's collator.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Integer> nameRanks(Collection<String> names) {
        List<String> distinct = names.stream().distinct().toList();
        List<String> ordered;
        if (sortCollation.isAvailable() && !distinct.isEmpty()) {
            ordered = entityManager.createNativeQuery("SELECT n FROM unnest(cast(:names AS text[])) AS t(n) ORDER BY n COLLATE "
                            + SortCollation.NATURAL + ", n", String.class)
                    .setParameter("names", distinct.toArray(String[]::new))
                    .getResultList();
        } else {
            ordered = distinct.stream().sorted(Collator.getInstance(Locale.ENGLISH)).toList();
        }
        Map<String, Integer> ranks = new HashMap<>();
        for (int i = 0; i < ordered.size(); i++) {
            ranks.putIfAbsent(ordered.get(i), i);
        }
        return ranks;
    }

    /** The series browser's sorts. Equal series keep name order. */
    static Comparator<SeriesPage.Summary> order(String sort, Map<String, Integer> nameRanks) {
        Comparator<SeriesPage.Summary> byNameRank = Comparator.comparingInt(s -> nameRanks.getOrDefault(s.displayName(), Integer.MAX_VALUE));
        Comparator<SeriesPage.Summary> byName = byNameRank.thenComparing(SeriesPage.Summary::key);
        Comparator<SeriesPage.Summary> first = switch (sort == null ? "name-asc" : sort) {
            case "name-desc" -> byNameRank.reversed();
            case "book-count" -> Comparator.comparingInt(SeriesPage.Summary::bookCount).reversed();
            case "progress" -> Comparator.comparingDouble(SeriesBrowseService::progress).reversed();
            case "recently-read" -> Comparator.comparing(SeriesPage.Summary::lastReadTime,
                    Comparator.nullsLast(Comparator.<Instant>reverseOrder()));
            case "recently-added" -> Comparator.comparing(SeriesPage.Summary::addedOn,
                    Comparator.nullsLast(Comparator.<Instant>reverseOrder()));
            default -> (a, b) -> 0;
        };
        return first.thenComparing(byName);
    }

    private static double progress(SeriesPage.Summary summary) {
        return summary.bookCount() > 0 ? (double) summary.readCount() / summary.bookCount() : 0;
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.isAfter(a) ? b : a;
    }

    /** The books the page's cards show: covers and each series' next unread book. */
    private List<Book> cardBooks(List<SeriesPage.Summary> content, Long userId) {
        Set<Long> ids = new LinkedHashSet<>();
        for (SeriesPage.Summary summary : content) {
            ids.addAll(summary.coverBookIds());
            if (summary.nextUnreadId() != null) {
                ids.add(summary.nextUnreadId());
            }
        }
        return listBooks(ids, userId);
    }

    /** These books as the book list sends them, with the user's progress. */
    private List<Book> listBooks(Collection<Long> ids, Long userId) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Book> books = bookQueryService.mapEntitiesToDto(bookQueryService.findAllForListByIds(ids), false, userId);
        bookPageFetcher.enrich(books, userId);
        return books;
    }
}
