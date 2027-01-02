package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.browse.AuthorBookStats;
import org.booklore.model.dto.browse.MetadataValues;
import org.booklore.model.dto.browse.MetadataValues.ValueCount;
import org.booklore.model.dto.browse.SeriesPage;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.CategoryEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MergeMetadataType;
import org.booklore.model.enums.ReadStatus;
import org.booklore.repository.BookOpdsRepositoryDataJpaTest;
import org.booklore.model.entity.ShelfEntity;
import org.booklore.model.entity.UserContentRestrictionEntity;
import org.booklore.model.enums.ContentRestrictionMode;
import org.booklore.model.enums.ContentRestrictionType;
import org.booklore.service.book.BookListService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The series browser, series page and author browser figures the server works out for the web app,
 * which match what the web app worked out from the full book list; the bulk ISBN import's check; and
 * the metadata manager's values; and the stats pages' book list.
 */
@SpringBootTest(classes = {
        BookloreApplication.class
})
@Transactional
// Same context configuration as the other H2 repository tests, so the suite shares one context.
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.datasource.url=jdbc:h2:mem:testdb;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "app.path-config=build/tmp/test-config",
        "app.bookdrop-folder=build/tmp/test-bookdrop",
        "spring.main.allow-bean-definition-overriding=true",
        "spring.task.scheduling.enabled=false",
        "app.task.scan-library-cron=*/1 * * * * *",
        "app.task.process-bookdrop-cron=*/1 * * * * *",
        "app.features.oidc-enabled=false"
})
@Import(BookOpdsRepositoryDataJpaTest.TestConfig.class)
class SeriesAndAuthorBrowseTest {

    private static final Instant DAY_1 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant DAY_2 = Instant.parse("2026-01-02T00:00:00Z");
    private static final Instant DAY_3 = Instant.parse("2026-01-03T00:00:00Z");

    @Autowired
    private DataSource dataSource;
    @Autowired
    private SeriesBrowseService seriesBrowse;
    @Autowired
    private AuthorStatsService authorStats;
    @Autowired
    private ExistingIsbnService existingIsbns;
    @Autowired
    private MetadataValueService metadataValues;
    @Autowired
    private StatsBookService statsBooks;
    @Autowired
    private BookListService bookList;

    @PersistenceContext
    private EntityManager em;

    private BookLoreUserEntity user;
    private LibraryEntity library;
    private LibraryPathEntity libraryPath;
    private LibraryEntity hiddenLibrary;
    private LibraryPathEntity hiddenPath;
    private final Map<String, AuthorEntity> authors = new HashMap<>();
    private final Map<String, CategoryEntity> categories = new HashMap<>();

    @BeforeEach
    void seed() {
        BrowseTestSupport.registerH2Functions(dataSource);
        user = BookLoreUserEntity.builder().username("reader").passwordHash("x").name("Reader").build();
        em.persist(user);
        library = LibraryEntity.builder().name("Lib").icon("book").watch(false).build();
        em.persist(library);
        libraryPath = LibraryPathEntity.builder().library(library).path("/books").build();
        em.persist(libraryPath);
        hiddenLibrary = LibraryEntity.builder().name("Other").icon("book").watch(false).build();
        em.persist(hiddenLibrary);
        hiddenPath = LibraryPathEntity.builder().library(hiddenLibrary).path("/other").build();
        em.persist(hiddenPath);
    }

    @AfterEach
    void signOut() {
        BrowseTestSupport.signOut();
    }

    @Test
    void seriesPageHasEachSeriesFiguresOverTheBooksTheUserCanSee() {
        BookEntity one = book(library, "One", "Alpha Saga", 1f, DAY_1, "Ann Zed");
        BookEntity two = book(library, "Two", "Alpha Saga", 2f, DAY_3, "Ann Zed", "Bo Ray");
        BookEntity three = book(library, "Three", "Alpha Saga", 3f, DAY_2, "Ann Zed");
        book(hiddenLibrary, "Hidden", "Alpha Saga", 4f, DAY_3, "Ann Zed");
        BookEntity beta = book(library, "Beta One", "Beta", 1f, DAY_1, "Cy Vale");
        book(library, "Beta Two", "Beta", 2f, DAY_1, "Cy Vale");
        progress(one, ReadStatus.READ, null, DAY_2);
        progress(two, ReadStatus.READING, null, DAY_3);
        em.flush();
        signInAsReader();

        SeriesPage page = seriesBrowse.page(null, "all", "name-asc", 0, 100);
        assertThat(page.page().totalElements()).isEqualTo(2);
        SeriesPage.Summary alpha = page.content().getFirst();
        assertThat(alpha.displayName()).isEqualTo("Alpha Saga");
        assertThat(alpha.bookCount()).isEqualTo(3);
        assertThat(alpha.readCount()).isEqualTo(1);
        assertThat(alpha.seriesStatus()).isEqualTo("READING");
        assertThat(alpha.authors()).containsExactly("Ann Zed", "Bo Ray");
        assertThat(alpha.coverBookIds()).containsExactly(one.getId(), two.getId(), three.getId());
        assertThat(alpha.nextUnreadId()).isEqualTo(two.getId());
        assertThat(alpha.lastReadTime()).isEqualTo(DAY_3);
        assertThat(alpha.addedOn()).isEqualTo(DAY_3);
        assertThat(page.content().get(1).seriesStatus()).isEqualTo("UNREAD");
        // The cards' books come with the page, with the user's progress.
        assertThat(page.books()).extracting(Book::getId).contains(one.getId(), two.getId(), three.getId(), beta.getId());
        assertThat(page.books()).filteredOn(b -> b.getId().equals(one.getId())).extracting(Book::getReadStatus).containsExactly("READ");
    }

    @Test
    void seriesPageSearchesFiltersSortsAndPages() {
        BookEntity one = book(library, "One", "Alpha Saga", 1f, DAY_1, "Ann Zed");
        book(library, "Two", "Alpha Saga", 2f, DAY_1, "Ann Zed");
        BookEntity done = book(library, "Gamma One", "Gamma", 1f, DAY_2, "Cy Vale");
        BookEntity dropped = book(library, "Delta One", "Delta", 1f, DAY_1, "Cy Vale");
        book(library, "Beta One", "Beta", 1f, DAY_3, "Di Moss");
        progress(one, ReadStatus.READ, null, DAY_1);
        progress(done, ReadStatus.READ, null, DAY_2);
        progress(dropped, ReadStatus.ABANDONED, null, DAY_3);
        em.flush();
        signInAsReader();

        assertThat(names(seriesBrowse.page("zed", "all", "name-asc", 0, 100))).containsExactly("Alpha Saga");
        assertThat(names(seriesBrowse.page("gam", "all", "name-asc", 0, 100))).containsExactly("Gamma");
        assertThat(names(seriesBrowse.page(null, "not-started", "name-asc", 0, 100))).containsExactly("Beta");
        assertThat(names(seriesBrowse.page(null, "in-progress", "name-asc", 0, 100))).containsExactly("Alpha Saga");
        assertThat(names(seriesBrowse.page(null, "completed", "name-asc", 0, 100))).containsExactly("Gamma");
        assertThat(names(seriesBrowse.page(null, "abandoned", "name-asc", 0, 100))).containsExactly("Delta");

        assertThat(names(seriesBrowse.page(null, "all", "name-desc", 0, 100))).containsExactly("Gamma", "Delta", "Beta", "Alpha Saga");
        assertThat(names(seriesBrowse.page(null, "all", "book-count", 0, 100))).startsWith("Alpha Saga");
        assertThat(names(seriesBrowse.page(null, "all", "progress", 0, 100))).containsExactly("Gamma", "Alpha Saga", "Beta", "Delta");
        assertThat(names(seriesBrowse.page(null, "all", "recently-read", 0, 100))).containsExactly("Delta", "Gamma", "Alpha Saga", "Beta");
        assertThat(names(seriesBrowse.page(null, "all", "recently-added", 0, 100))).containsExactly("Beta", "Gamma", "Alpha Saga", "Delta");

        SeriesPage second = seriesBrowse.page(null, "all", "name-asc", 1, 3);
        assertThat(names(second)).containsExactly("Gamma");
        assertThat(second.page().totalElements()).isEqualTo(4);
        assertThat(second.page().totalPages()).isEqualTo(2);
        assertThat(second.books()).extracting(Book::getId).containsExactly(done.getId());
    }

    @Test
    void seriesStatusFollowsTheSeriesBrowsersRules() {
        assertThat(SeriesBrowseService.seriesStatus(Arrays.asList(null, null))).isEqualTo("UNREAD");
        assertThat(SeriesBrowseService.seriesStatus(List.of("READ", "READ"))).isEqualTo("READ");
        assertThat(SeriesBrowseService.seriesStatus(Arrays.asList("READ", null))).isEqualTo("PARTIALLY_READ");
        assertThat(SeriesBrowseService.seriesStatus(Arrays.asList("PAUSED", "READ"))).isEqualTo("READING");
        assertThat(SeriesBrowseService.seriesStatus(List.of("READ", "WONT_READ", "ABANDONED"))).isEqualTo("WONT_READ");
        // Progress without a status isn't unread to the series browser.
        assertThat(SeriesBrowseService.seriesStatus(Arrays.asList("UNSET", null))).isEqualTo("PARTIALLY_READ");
    }

    @Test
    void booksNamedFindsEverySeriesOfThatNameTheUserCanSee() {
        BookEntity one = book(library, "One", "Alpha  Saga", 1f, DAY_1, "Ann Zed");
        BookEntity other = book(library, "Other", "alpha saga", 1f, DAY_1, "Bo Ray");
        book(hiddenLibrary, "Hidden", "Alpha Saga", 2f, DAY_1, "Ann Zed");
        book(library, "Longer", "Alpha Saga Extra", 1f, DAY_1, "Ann Zed");
        em.flush();
        signInAsReader();

        assertThat(seriesBrowse.booksNamed(" ALPHA saga ")).extracting(Book::getId).containsExactlyInAnyOrder(one.getId(), other.getId());
        assertThat(seriesBrowse.booksNamed("")).isEmpty();
    }

    @Test
    void authorStatsCountEachAuthorsBooksAsTheAuthorBrowserDid() {
        BookEntity one = book(library, "One", "Alpha Saga", 1f, DAY_1, "Ann Zed");
        BookEntity two = book(library, "Two", "Alpha Saga", 2f, DAY_3, "Ann Zed", "Bo Ray");
        BookEntity three = book(library, "Three", null, null, DAY_2, "Ann Zed");
        // No progress at all on this one.
        book(library, "Four", null, null, DAY_1, "Ann Zed");
        book(hiddenLibrary, "Hidden", "Beta", 1f, DAY_3, "Ann Zed");
        one.getMetadata().setCategories(new HashSet<>(Set.of(category("Mystery"))));
        two.getMetadata().setCategories(new HashSet<>(Set.of(category("Mystery"), category("Drama"))));
        progress(one, ReadStatus.READ, 4, DAY_1);
        progress(two, ReadStatus.RE_READING, 5, DAY_2);
        progress(three, null, null, null);
        em.flush();
        signInAsReader();

        Map<String, AuthorBookStats> stats = new HashMap<>();
        authorStats.stats().forEach(s -> stats.put(s.name(), s));
        assertThat(stats).containsOnlyKeys("ann zed", "bo ray");
        AuthorBookStats ann = stats.get("ann zed");
        assertThat(ann.bookCount()).isEqualTo(4);
        assertThat(ann.readCount()).isEqualTo(1);
        assertThat(ann.inProgressCount()).isEqualTo(1);
        assertThat(ann.seriesCount()).isEqualTo(1);
        assertThat(ann.libraryIds()).containsExactly(library.getId());
        assertThat(ann.libraryNames()).containsExactly("Lib");
        assertThat(ann.categories()).containsExactly("Drama", "Mystery");
        assertThat(ann.latestAddedOn()).isEqualTo(DAY_3);
        assertThat(ann.lastReadTime()).isEqualTo(DAY_2);
        assertThat(ann.ratingSum()).isEqualTo(9);
        assertThat(ann.ratingCount()).isEqualTo(2);
        assertThat(stats.get("bo ray").bookCount()).isEqualTo(1);
    }

    @Test
    void existingIsbnsAreThoseOfTheLibrarysBooksTheUserCanSee() {
        book(library, "One", null, null, DAY_1).getMetadata().setIsbn13("9780000000001");
        book(library, "Two", null, null, DAY_1).getMetadata().setIsbn10("000000000x");
        book(hiddenLibrary, "Hidden", null, null, DAY_1).getMetadata().setIsbn13("9780000000002");
        em.flush();
        signInAsReader();

        assertThat(existingIsbns.existing(library.getId(), List.of("9780000000001", "000000000X", "9780000000002", "9789999999999")))
                .containsExactly("000000000X", "9780000000001");
        // Not the user's library: nothing, even though a book there has the ISBN.
        assertThat(existingIsbns.existing(hiddenLibrary.getId(), List.of("9780000000002"))).isEmpty();
        assertThat(existingIsbns.existing(library.getId(), List.of())).isEmpty();
    }

    @Test
    void metadataValuesKeepEachSpellingWithItsBookCount() {
        BookEntity one = book(library, "One", "Alpha Saga", 1f, DAY_1, "Ann Zed");
        BookEntity two = book(library, "Two", "alpha saga", 2f, DAY_1, "Ann Zed", "Bo Ray");
        BookEntity three = book(library, "Three", "Alpha Saga", 3f, DAY_1, "ann zed");
        BookEntity hidden = book(hiddenLibrary, "Hidden", "Hidden Saga", 1f, DAY_1, "Ann Zed");
        one.getMetadata().setCategories(new HashSet<>(Set.of(category("Mystery"))));
        two.getMetadata().setCategories(new HashSet<>(Set.of(category("Mystery"), category("Drama"))));
        hidden.getMetadata().setCategories(new HashSet<>(Set.of(category("Drama"))));
        one.getMetadata().setPublisher("North Press");
        two.getMetadata().setPublisher("");
        three.getMetadata().setLanguage("en");
        em.flush();
        signInAsReader();

        MetadataValues values = metadataValues.values();
        // Most books first, then by name; spellings that differ in case stay apart; the hidden library's
        // books don't count.
        assertThat(values.authors()).containsExactly(new ValueCount("Ann Zed", 2), new ValueCount("ann zed", 1),
                new ValueCount("Bo Ray", 1));
        assertThat(values.series()).containsExactly(new ValueCount("Alpha Saga", 2), new ValueCount("alpha saga", 1));
        assertThat(values.categories()).containsExactly(new ValueCount("Mystery", 2), new ValueCount("Drama", 1));
        // Empty text isn't a value.
        assertThat(values.publishers()).containsExactly(new ValueCount("North Press", 1));
        assertThat(values.languages()).containsExactly(new ValueCount("en", 1));
        assertThat(values.moods()).isEmpty();
        assertThat(values.tags()).isEmpty();

        // Books with any of the values, each once.
        assertThat(metadataValues.bookCount(MergeMetadataType.categories, List.of("Mystery", "Drama"))).isEqualTo(2);
        assertThat(metadataValues.bookCount(MergeMetadataType.authors, List.of("Ann Zed", "ann zed"))).isEqualTo(3);
        assertThat(metadataValues.bookCount(MergeMetadataType.series, List.of("alpha saga"))).isEqualTo(1);
        assertThat(metadataValues.bookCount(MergeMetadataType.series, List.of("Hidden Saga"))).isZero();
        assertThat(metadataValues.bookCount(MergeMetadataType.publishers, List.of())).isZero();
    }

    @Test
    void statsListHasTheChartedFieldsWithTheFullListsValues() {
        library.setFormatPriority(new java.util.ArrayList<>(List.of(BookFileType.PDF)));
        BookEntity one = book(library, "One", "Alpha Saga", 1f, DAY_1, "Ann Zed", "Bo Ray");
        BookEntity two = book(library, "Two", null, null, DAY_2, "Cy Vale");
        book(hiddenLibrary, "Hidden", null, null, DAY_3, "Ann Zed");
        BookMetadataEntity meta = one.getMetadata();
        meta.setPublisher("North Press");
        meta.setLanguage("en");
        meta.setPageCount(320);
        meta.setPublishedDate(java.time.LocalDate.parse("2020-05-01"));
        // Left out of the book list's list view, so out of the stats list too.
        meta.setSeriesTotal(3);
        meta.setLubimyczytacRating(4.0);
        meta.setAmazonRating(4.2);
        meta.setGoodreadsRating(3.9);
        meta.setGoodreadsReviewCount(120);
        meta.setCategories(new HashSet<>(Set.of(category("Mystery"), category("Drama"))));
        // The library prefers PDF, so the PDF is the main file though the EPUB came first.
        file(one, "one.epub", BookFileType.EPUB, true, 100L);
        file(one, "one.pdf", BookFileType.PDF, true, 300L);
        file(two, "two.epub", BookFileType.EPUB, true, 200L);
        // Not a book format, so not the main file, though it's the preferred type.
        file(two, "notes.pdf", BookFileType.PDF, false, 500L);
        em.persist(UserBookProgressEntity.builder().user(user).book(one).readStatus(ReadStatus.READ).personalRating(4)
                .dateFinished(DAY_3).epubProgressPercent(55.5f).pdfProgressPercent(10f).build());
        em.flush();
        em.clear();
        signInAsReader();

        List<Book> stats = statsBooks.books();
        List<Book> full = bookList.books(false);
        assertThat(stats).extracting(Book::getId).containsExactlyInAnyOrderElementsOf(full.stream().map(Book::getId).toList());
        assertThat(stats).hasSize(2);
        Map<Long, Book> fullById = new HashMap<>();
        full.forEach(b -> fullById.put(b.getId(), b));
        for (Book book : stats) {
            Book expected = fullById.get(book.getId());
            assertThat(book.getLibraryId()).isEqualTo(expected.getLibraryId());
            assertThat(book.getAddedOn()).isEqualTo(expected.getAddedOn());
            assertThat(book.getMetadataMatchScore()).isEqualTo(expected.getMetadataMatchScore());
            assertThat(book.getReadStatus()).isEqualTo(expected.getReadStatus());
            assertThat(book.getPersonalRating()).isEqualTo(expected.getPersonalRating());
            assertThat(book.getDateFinished()).isEqualTo(expected.getDateFinished());
            assertThat(book.getPrimaryFile().getBookType()).isEqualTo(expected.getPrimaryFile().getBookType());
            assertThat(book.getPrimaryFile().getFileSizeKb()).isEqualTo(expected.getPrimaryFile().getFileSizeKb());
            assertThat(percent(book.getEpubProgress())).isEqualTo(percent(expected.getEpubProgress()));
            assertThat(percent(book.getPdfProgress())).isEqualTo(percent(expected.getPdfProgress()));
            BookMetadata m = book.getMetadata();
            BookMetadata e = expected.getMetadata();
            assertThat(m.getTitle()).isEqualTo(e.getTitle());
            assertThat(m.getAuthors()).isEqualTo(e.getAuthors());
            assertThat(m.getCategories()).isEqualTo(e.getCategories());
            assertThat(m.getSeriesName()).isEqualTo(e.getSeriesName());
            assertThat(m.getSeriesNumber()).isEqualTo(e.getSeriesNumber());
            assertThat(m.getSeriesTotal()).isEqualTo(e.getSeriesTotal());
            assertThat(m.getPublisher()).isEqualTo(e.getPublisher());
            assertThat(m.getLanguage()).isEqualTo(e.getLanguage());
            assertThat(m.getPageCount()).isEqualTo(e.getPageCount());
            assertThat(m.getPublishedDate()).isEqualTo(e.getPublishedDate());
            assertThat(m.getAmazonRating()).isEqualTo(e.getAmazonRating());
            assertThat(m.getGoodreadsRating()).isEqualTo(e.getGoodreadsRating());
            assertThat(m.getGoodreadsReviewCount()).isEqualTo(e.getGoodreadsReviewCount());
        }
        Book first = stats.stream().filter(b -> b.getId().equals(one.getId())).findFirst().orElseThrow();
        Book second = stats.stream().filter(b -> b.getId().equals(two.getId())).findFirst().orElseThrow();
        assertThat(second.getPrimaryFile().getBookType()).isEqualTo(BookFileType.EPUB);
        assertThat(first.getPrimaryFile().getBookType()).isEqualTo(BookFileType.PDF);
        // The main file's size, for Library Size.
        assertThat(first.getPrimaryFile().getFileSizeKb()).isEqualTo(300L);
        assertThat(second.getPrimaryFile().getFileSizeKb()).isEqualTo(200L);
        assertThat(first.getMetadata().getAuthors()).containsExactly("Ann Zed", "Bo Ray");
        assertThat(first.getReadStatus()).isEqualTo("READ");
        assertThat(first.getEpubProgress().getPercentage()).isEqualTo(55.5f);
        // Only what the charts read: no positions, paths or last-read times.
        assertThat(first.getEpubProgress().getCfi()).isNull();
        assertThat(first.getLastReadTime()).isNull();
        assertThat(first.getMetadata().getSeriesTotal()).isNull();
        assertThat(first.getMetadata().getLubimyczytacRating()).isNull();
        assertThat(first.getPrimaryFile().getFilePath()).isNull();
    }

    @Test
    void theBookListAndStatsListAreTheSameWrittenInSmallBatches() {
        CategoryEntity excluded = category("Horror");
        ShelfEntity shelf = ShelfEntity.builder().user(user).name("Favourites").build();
        em.persist(shelf);
        for (int i = 1; i <= 7; i++) {
            BookEntity book = book(library, "Book " + i, i % 2 == 0 ? "Even Saga" : null, (float) i, DAY_1, "Ann Zed");
            file(book, "book" + i + ".epub", BookFileType.EPUB, true);
            // Three books on the shelf, in different batches.
            if (i == 1 || i == 5 || i == 7) {
                book.getShelves().add(shelf);
            }
            if (i == 4) {
                book.getMetadata().setCategories(new HashSet<>(Set.of(excluded)));
            }
            if (i == 5) {
                em.persist(UserBookProgressEntity.builder().user(user).book(book).readStatus(ReadStatus.READING)
                        .epubProgressPercent(40f).build());
            }
        }
        book(hiddenLibrary, "Hidden", null, null, DAY_2, "Ann Zed");
        // The reader isn't an admin, so their content restrictions apply to each batch.
        em.persist(UserContentRestrictionEntity.builder().user(user).restrictionType(ContentRestrictionType.CATEGORY)
                .mode(ContentRestrictionMode.EXCLUDE).value("Horror").build());
        em.flush();
        em.clear();
        signInAsReader();

        for (boolean withDescription : List.of(false, true)) {
            List<Book> whole = bookList.books(withDescription);
            List<List<Book>> batches = new ArrayList<>();
            bookList.forEachBatch(withDescription, 3, batches::add);
            assertThat(whole).hasSize(6);
            assertThat(batches).hasSize(3);
            assertThat(batches.stream().flatMap(List::stream).toList())
                    .usingRecursiveFieldByFieldElementComparator()
                    .containsExactlyElementsOf(whole);
            assertThat(whole).extracting(Book::getId).isSorted();
            // Each book's shelves carry the shelf's size, counted without loading the shelf.
            assertThat(whole).filteredOn(b -> b.getShelves() != null && !b.getShelves().isEmpty())
                    .hasSize(3)
                    .allSatisfy(b -> assertThat(b.getShelves()).singleElement()
                            .satisfies(s -> assertThat(s.getBookCount()).isEqualTo(3)));
        }

        List<Book> stats = statsBooks.books();
        List<List<Book>> statsBatches = new ArrayList<>();
        statsBooks.forEachBatch(4, statsBatches::add);
        assertThat(statsBatches).hasSize(2);
        assertThat(statsBatches.stream().flatMap(List::stream).toList())
                .usingRecursiveFieldByFieldElementComparator()
                .containsExactlyElementsOf(stats);
        assertThat(stats).extracting(Book::getId).containsExactlyElementsOf(bookList.books(false).stream().map(Book::getId).toList());
        assertThat(stats.stream().filter(b -> "READING".equals(b.getReadStatus()))).hasSize(1);
    }

    private static Float percent(Object progress) {
        if (progress == null) return null;
        try {
            return (Float) progress.getClass().getMethod("getPercentage").invoke(progress);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void file(BookEntity book, String name, BookFileType type, boolean bookFormat) {
        file(book, name, type, bookFormat, 10L);
    }

    private void file(BookEntity book, String name, BookFileType type, boolean bookFormat, long sizeKb) {
        BookFileEntity file = BookFileEntity.builder().book(book).fileSubPath("").fileName(name)
                .bookType(type).fileSizeKb(sizeKb).isBookFormat(bookFormat).build();
        em.persist(file);
        book.getBookFiles().add(file);
    }

    private static List<String> names(SeriesPage page) {
        return page.content().stream().map(SeriesPage.Summary::displayName).toList();
    }

    private BookEntity book(LibraryEntity in, String title, String seriesName, Float seriesNumber, Instant addedOn, String... authorNames) {
        BookEntity book = BookEntity.builder()
                .library(in).libraryPath(in == library ? libraryPath : hiddenPath).addedOn(addedOn).deleted(false)
                .shelves(new HashSet<>()).build();
        em.persist(book);
        BookMetadataEntity metadata = BookMetadataEntity.builder().book(book).title(title)
                .seriesName(seriesName).seriesNumber(seriesNumber).build();
        metadata.setAuthors(Arrays.stream(authorNames).map(this::author).toList());
        em.persist(metadata);
        book.setMetadata(metadata);
        return book;
    }

    private void progress(BookEntity book, ReadStatus status, Integer rating, Instant lastRead) {
        em.persist(UserBookProgressEntity.builder().user(user).book(book).readStatus(status)
                .personalRating(rating).lastReadTime(lastRead).build());
    }

    private AuthorEntity author(String name) {
        return authors.computeIfAbsent(name, n -> {
            AuthorEntity author = AuthorEntity.builder().name(n).build();
            em.persist(author);
            return author;
        });
    }

    private CategoryEntity category(String name) {
        return categories.computeIfAbsent(name, n -> {
            CategoryEntity category = CategoryEntity.builder().name(n).build();
            em.persist(category);
            return category;
        });
    }

    private void signInAsReader() {
        BookLoreUser.UserPermissions permissions = new BookLoreUser.UserPermissions();
        permissions.setAdmin(false);
        BrowseTestSupport.signIn(BookLoreUser.builder()
                .id(user.getId())
                .assignedLibraries(List.of(Library.builder().id(library.getId()).build()))
                .permissions(permissions)
                .build());
    }
}
