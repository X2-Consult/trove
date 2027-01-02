package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.browse.SortParser;
import org.booklore.browse.SortTerm;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.browse.BookCounts;
import org.booklore.model.dto.browse.FacetGroupsResponse.FacetGroup;
import org.booklore.model.dto.browse.FacetGroupsResponse.FacetLink;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.CategoryEntity;
import org.booklore.model.entity.ComicCreatorEntity;
import org.booklore.model.entity.ComicCreatorMappingEntity;
import org.booklore.model.entity.ComicMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MagicShelfEntity;
import org.booklore.model.entity.ShelfEntity;
import org.booklore.model.entity.TagEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.ComicCreatorRole;
import org.booklore.model.enums.ReadStatus;
import org.booklore.repository.BookOpdsRepositoryDataJpaTest;
import org.booklore.repository.BookRepository;
import org.booklore.service.migration.migrations.PopulateAuthorSortNamesMigration;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The browse API's Trove behaviour: the sorts, filters and search the web app has applied in the
 * browser, which Grimmory's own browse tests don't cover.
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
class BookBrowseTroveTest {

    @Autowired
    private DataSource dataSource;
    @Autowired
    private BookRepository bookRepository;
    @Autowired
    private BookSortRegistry sortRegistry;
    @Autowired
    private BookFacetRegistry facetRegistry;
    @Autowired
    private BrowseService<BookEntity, Book> bookBrowse;
    @Autowired
    private PopulateAuthorSortNamesMigration populateAuthorSortNames;
    @Autowired
    private BookCountsService bookCountsService;
    @Autowired
    private SortCollation sortCollation;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @PersistenceContext
    private EntityManager em;

    private BookLoreUserEntity user;
    private LibraryEntity library;
    private LibraryPathEntity libraryPath;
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
    }

    @AfterEach
    void signOut() {
        BrowseTestSupport.signOut();
    }

    // ---- sorts ----

    @Test
    void readStatusSortsInTheWebAppsOrderNotAlphabetically() {
        Long read = progress(book("A"), ReadStatus.READ);
        Long unread = progress(book("B"), ReadStatus.UNREAD);
        Long abandoned = progress(book("C"), ReadStatus.ABANDONED);
        Long reading = progress(book("D"), ReadStatus.READING);
        Long none = book("E").getId();
        em.flush();

        assertThat(sortedIds("readStatus")).containsExactly(unread, reading, read, abandoned, none);
        assertThat(sortedIds("-readStatus")).containsExactly(abandoned, read, reading, unread, none);
    }

    @Test
    void progressWithoutAStatusIsUnsetInTheFilterCountAndSort() {
        Long noStatus = progress(book("A"), null);
        Long stored = progress(book("B"), ReadStatus.UNSET);
        Long none = book("C").getId();
        Long read = progress(book("D"), ReadStatus.READ);
        em.flush();

        assertThat(facetIds("read_status", List.of("UNSET"))).containsExactlyInAnyOrder(noStatus, stored, none);
        signInAsReader();
        assertThat(count(facet("read_status"), "UNSET")).isEqualTo(3);
        assertThat(count(facet("read_status"), "READ")).isEqualTo(1);
        // The book list shows progress without a status as UNSET, first; a book without progress has no status, last.
        assertThat(sortedIds("readStatus")).startsWith(noStatus, stored).endsWith(read, none);
    }

    @Test
    void authorSortsByFirstAuthorAndBySurname() {
        Long ann = book("A", List.of("Ann Zed")).getId();
        Long bob = book("B", List.of("Bob Young", "Ann Zed")).getId();
        Long cher = book("C", List.of("Cher")).getId();
        Long none = book("D").getId();
        em.flush();

        assertThat(sortedIds("author")).containsExactly(ann, bob, cher, none);
        assertThat(sortedIds("authorSurnameVorname")).containsExactly(cher, bob, ann, none);
        assertThat(sortedIds("-authorSurnameVorname")).containsExactly(ann, bob, cher, none);
    }

    @Test
    void metadataScoreSortsTheWeakestMetadataFirstAndUnscoredBooksLast() {
        BookEntity good = book("A");
        good.setMetadataMatchScore(85.5f);
        BookEntity unscored = book("B");
        BookEntity poor = book("C");
        poor.setMetadataMatchScore(23f);
        BookEntity none = book("D");
        // A score of 0 is a score: the worst there is.
        none.setMetadataMatchScore(0f);
        em.flush();

        assertThat(sortedIds("metadataMatchScore")).containsExactly(none.getId(), poor.getId(), good.getId(), unscored.getId());
        assertThat(sortedIds("-metadataMatchScore")).containsExactly(good.getId(), poor.getId(), none.getId(), unscored.getId());
    }

    @Test
    void fileSortsUseTheBooksOwnFile() {
        BookEntity epub = book("A");
        file(epub, "z", "zulu.epub", BookFileType.EPUB, 300L, true);
        BookEntity pdf = book("B");
        // A supplementary file with an earlier id isn't the book's file.
        file(pdf, "a", "aardvark-notes.txt", BookFileType.PDF, 1L, false);
        file(pdf, "m", "mike.pdf", BookFileType.PDF, 100L, true);
        BookEntity physical = book("C");
        physical.setIsPhysical(true);
        em.flush();

        assertThat(sortedIds("fileName")).containsExactly(pdf.getId(), epub.getId(), physical.getId());
        assertThat(sortedIds("fileSizeKb")).containsExactly(pdf.getId(), epub.getId(), physical.getId());
        assertThat(sortedIds("-fileSizeKb")).containsExactly(epub.getId(), pdf.getId(), physical.getId());
        assertThat(sortedIds("bookType")).containsExactly(epub.getId(), pdf.getId(), physical.getId());
        assertThat(sortedIds("filePath")).containsExactly(pdf.getId(), epub.getId(), physical.getId());
    }

    @Test
    void lockedSortPutsFullyLockedBooksAfterTheRest() throws Exception {
        BookEntity locked = book("A");
        // Through the setters, which Hibernate's change tracking sees (setting the fields directly isn't saved).
        for (String field : BookSortRegistry.METADATA_LOCK_FIELDS) {
            BookMetadataEntity.class.getMethod("set" + Character.toUpperCase(field.charAt(0)) + field.substring(1), Boolean.class)
                    .invoke(locked.getMetadata(), Boolean.TRUE);
        }
        BookEntity partlyLocked = book("B");
        partlyLocked.getMetadata().setTitleLocked(true);
        em.flush();

        assertThat(sortedIds("locked,title")).containsExactly(partlyLocked.getId(), locked.getId());
        assertThat(sortedIds("-locked,title")).containsExactly(locked.getId(), partlyLocked.getId());
    }

    @Test
    void lockedSortCoversEveryStoredLock() {
        Set<String> entityLocks = Arrays.stream(BookMetadataEntity.class.getDeclaredFields())
                .filter(f -> f.getType() == Boolean.class && f.getName().endsWith("Locked"))
                .map(Field::getName)
                .collect(Collectors.toSet());
        assertThat(BookSortRegistry.METADATA_LOCK_FIELDS).containsExactlyInAnyOrderElementsOf(entityLocks);
    }

    @Test
    void smashwordsRatingSortsWithUnratedBooksLastBothWays() {
        BookEntity low = book("A");
        low.getMetadata().setSmashwordsRating(3.0);
        BookEntity high = book("B");
        high.getMetadata().setSmashwordsRating(4.5);
        Long unrated = book("C").getId();
        em.flush();

        assertThat(sortedIds("smashwordsRating")).containsExactly(low.getId(), high.getId(), unrated);
        assertThat(sortedIds("-smashwordsRating")).containsExactly(high.getId(), low.getId(), unrated);
    }

    @Test
    void textSortsAreNaturalWhereTheDatabaseHasTheCollation() {
        assumeTrue(sortCollation.isAvailable(), "needs Postgres with the trove_natural collation from V20");
        Long ten = book("Part 10").getId();
        Long two = book("Part 2").getId();
        Long one = book("part 1").getId();
        em.flush();

        assertThat(sortedIds("title")).containsExactly(one, two, ten);
        assertThat(sortedIds("-title")).containsExactly(ten, two, one);
    }

    // ---- author sort name ----

    @Test
    void surnameFirstPutsTheLastWordFirst() {
        assertThat(AuthorEntity.surnameFirst("Ann Lee Smith")).isEqualTo("smith, ann lee");
        assertThat(AuthorEntity.surnameFirst("  Ann   Smith ")).isEqualTo("smith, ann");
        assertThat(AuthorEntity.surnameFirst("Cher")).isEqualTo("cher");
        assertThat(AuthorEntity.surnameFirst(null)).isNull();
        assertThat(AuthorEntity.surnameFirst("A " + "b".repeat(300))).hasSize(255);
    }

    @Test
    void sortNameIsSetOnSaveAndFollowsARename() {
        AuthorEntity author = author("Ann Smith");
        em.flush();
        assertThat(storedSortName(author)).isEqualTo("smith, ann");

        author.setName("Ann Jones");
        em.flush();
        assertThat(storedSortName(author)).isEqualTo("jones, ann");
    }

    @Test
    void migrationFillsMissingSortNames() {
        AuthorEntity author = author("Ann Smith");
        em.flush();
        em.createQuery("UPDATE AuthorEntity a SET a.sortName = null WHERE a.id = :id").setParameter("id", author.getId()).executeUpdate();

        populateAuthorSortNames.execute();

        assertThat(storedSortName(author)).isEqualTo("smith, ann");
    }

    // ---- filters ----

    @Test
    void noFileTypeFindsBooksWithoutAFileThatArentPhysical() {
        BookEntity epub = book("A");
        file(epub, "", "a.epub", BookFileType.EPUB, 10L, true);
        BookEntity physical = book("B");
        physical.setIsPhysical(true);
        BookEntity lost = book("C");
        BookEntity onlyNotes = book("D");
        file(onlyNotes, "", "d.txt", BookFileType.PDF, 1L, false);
        em.flush();

        assertThat(facetIds("file_type", List.of("NO_FILE"))).containsExactlyInAnyOrder(lost.getId(), onlyNotes.getId());
        assertThat(facetIds("file_type", List.of("NO_FILE", "EPUB"))).containsExactlyInAnyOrder(lost.getId(), onlyNotes.getId(), epub.getId());
        assertThat(facetIds("file_type", List.of("PHYSICAL", "NO_FILE"))).containsExactlyInAnyOrder(physical.getId(), lost.getId(), onlyNotes.getId());

        signInAsReader();
        assertThat(count(facet("file_type"), "NO_FILE")).isEqualTo(2);
        assertThat(count(facet("file_type"), "EPUB")).isEqualTo(1);
    }

    @Test
    void fileSizeAndPageCountUseTheWebAppsRanges() {
        BookEntity big = book("A");
        file(big, "", "a.cbz", BookFileType.CBX, 150_000L, true);
        big.getMetadata().setPageCount(250);
        BookEntity small = book("B");
        file(small, "", "b.epub", BookFileType.EPUB, 500L, true);
        small.getMetadata().setPageCount(40);
        em.flush();

        assertThat(facetIds("file_size", List.of("102400..<256000"))).containsExactly(big.getId());
        assertThat(facetIds("page_count", List.of("200..<400"))).containsExactly(big.getId());

        signInAsReader();
        assertThat(facetRegistry.registry().find("file_size").listed())
                .containsSubsequence("0..<1024", "102400..<256000", "2097152..<5242880", "5242880..*");
        assertThat(count(facet("file_size"), "102400..<256000")).isEqualTo(1);
        assertThat(count(facet("page_count"), "0..<50")).isEqualTo(1);
    }

    @Test
    void fileSizeCountsTheFileTheFilterMatches() {
        BookEntity book = book("A");
        file(book, "", "a.epub", BookFileType.EPUB, 500L, true);
        file(book, "", "a.pdf", BookFileType.PDF, 150_000L, true);
        em.flush();

        assertThat(facetIds("file_size", List.of("0..<1024"))).containsExactly(book.getId());
        assertThat(facetIds("file_size", List.of("102400..<256000"))).isEmpty();
        signInAsReader();
        assertThat(count(facet("file_size"), "0..<1024")).isEqualTo(1);
        assertThat(count(facet("file_size"), "102400..<256000")).isZero();
    }

    @Test
    void namesThatDifferOnlyInCaseAreOneValueInTheirMostCommonSpelling() {
        for (String publisher : List.of("Northwind Press", "Northwind Press", "NORTHWIND PRESS", "Harbour House")) {
            book("Book " + publisher).getMetadata().setPublisher(publisher);
        }
        BookEntity bothGenres = book("Both Spellings");
        bothGenres.getMetadata().setCategories(Set.of(category("Space Opera"), category("space opera")));
        book("One Spelling").getMetadata().setCategories(Set.of(category("space opera")));
        em.flush();

        signInAsReader();
        FacetGroup publishers = facet("publisher");
        assertThat(publishers.links()).extracting(l -> l.value()).containsExactly("Northwind Press", "Harbour House");
        assertThat(count(publishers, "Northwind Press")).isEqualTo(3);
        assertThat(facetIds("publisher", List.of("Northwind Press"))).hasSize(3);
        // A book with both spellings counts once.
        assertThat(count(facet("genre"), "space opera")).isEqualTo(2);
        assertThat(facetIds("genre", List.of("space opera"))).hasSize(2);
        // Searching finds the value whatever its case.
        FacetGroup found = bookBrowse.getFacet("publisher", null, null, null, "northwind", PageRequest.of(0, 100)).facets().getFirst();
        assertThat(found.links()).extracting(l -> l.value()).containsExactly("Northwind Press");
    }

    @Test
    void comicCreatorsAreListedAndFilteredByRole() {
        BookEntity comic = book("A");
        creator(comic, "Ann Artist", ComicCreatorRole.COVER_ARTIST);
        BookEntity other = book("B");
        creator(other, "Ann Artist", ComicCreatorRole.PENCILLER);
        em.flush();

        assertThat(facetIds("comic_creator", List.of("Ann Artist:COVER_ARTIST"))).containsExactly(comic.getId());
        assertThat(facetIds("comic_creator", List.of("Ann Artist:coverArtist"))).containsExactly(comic.getId());
        assertThat(facetIds("comic_creator", List.of("Ann Artist"))).containsExactlyInAnyOrder(comic.getId(), other.getId());

        signInAsReader();
        assertThat(facet("comic_creator").links()).extracting(FacetLink::value)
                .containsExactlyInAnyOrder("Ann Artist:COVER_ARTIST", "Ann Artist:PENCILLER");
    }

    // ---- search ----

    @Test
    void searchIgnoresCaseAndAccents() {
        Long cafe = book("Café Stories").getId();
        book("Other").getId();
        em.flush();

        assertThat(searchIds("cafe")).containsExactly(cafe);
        assertThat(searchIds("CAFÉ")).containsExactly(cafe);
    }

    @Test
    void searchNeedsTwoCharacters() {
        Long a = book("Alpha").getId();
        Long b = book("Bravo").getId();
        em.flush();

        assertThat(searchIds("a")).containsExactlyInAnyOrder(a, b);
        assertThat(searchIds("  ")).containsExactlyInAnyOrder(a, b);
        assertThat(searchIds("al")).containsExactly(a);
    }

    @Test
    void searchMatchesAuthorsGenresIdentifiersAndFileNames() {
        Long byAuthor = book("A", List.of("Zoë Writer")).getId();
        BookEntity byGenre = book("B");
        byGenre.getMetadata().setCategories(Set.of(category("Space Opera")));
        BookEntity byIsbn = book("C");
        byIsbn.getMetadata().setIsbn13("9780000000017");
        BookEntity byAsin = book("D");
        byAsin.getMetadata().setAsin("B00TESTASI");
        BookEntity byFile = book("E");
        file(byFile, "", "Long_Voyage.epub", BookFileType.EPUB, 1L, true);
        em.flush();

        assertThat(searchIds("zoe writ")).containsExactly(byAuthor);
        assertThat(searchIds("opera")).containsExactly(byGenre.getId());
        assertThat(searchIds("00000001")).containsExactly(byIsbn.getId());
        assertThat(searchIds("b00test")).containsExactly(byAsin.getId());
        assertThat(searchIds("long_voyage")).containsExactly(byFile.getId());
    }

    @Test
    void searchTreatsWildcardsAsText() {
        BookEntity underscore = book("A");
        file(underscore, "", "my_book.epub", BookFileType.EPUB, 1L, true);
        BookEntity letter = book("B");
        file(letter, "", "myxbook.epub", BookFileType.EPUB, 1L, true);
        em.flush();

        assertThat(searchIds("my_book")).containsExactly(underscore.getId());
    }

    @Test
    void searchDoesNotMatchTags() {
        BookEntity tagged = book("A");
        TagEntity tag = TagEntity.builder().name("Wanderlust").build();
        em.persist(tag);
        tagged.getMetadata().setTags(Set.of(tag));
        em.flush();

        assertThat(searchIds("wanderlust")).isEmpty();
    }

    // ---- sidebar counts ----

    @Test
    void countsCoverTheReadersBooksShelvesAndSeries() {
        BookLoreUserEntity other = BookLoreUserEntity.builder().username("other").passwordHash("x").name("Other").build();
        em.persist(other);
        ShelfEntity own = shelf(user, false);
        ShelfEntity othersPublic = shelf(other, true);

        BookEntity first = book("Saga One", List.of("Ann Writer"));
        first.getMetadata().setSeriesName("Saga");
        first.getShelves().add(own);
        BookEntity second = book("Saga Two", List.of("Ann Writer"));
        second.getMetadata().setSeriesName("Saga");
        second.getShelves().add(own);
        BookEntity third = book("Other One", List.of("Bob Writer"));
        third.getMetadata().setSeriesName("Other Saga");
        third.getShelves().add(othersPublic);
        book("Standalone");

        // A book in a library the reader can't see counts nowhere.
        LibraryEntity hidden = LibraryEntity.builder().name("Hidden").icon("book").watch(false).build();
        em.persist(hidden);
        LibraryPathEntity hiddenPath = LibraryPathEntity.builder().library(hidden).path("/hidden").build();
        em.persist(hiddenPath);
        BookEntity unseen = BookEntity.builder().library(hidden).libraryPath(hiddenPath).addedOn(Instant.now()).deleted(false).shelves(new HashSet<>()).build();
        em.persist(unseen);
        BookMetadataEntity unseenMetadata = BookMetadataEntity.builder().book(unseen).title("Saga Hidden").seriesName("Hidden Saga").build();
        em.persist(unseenMetadata);
        unseen.setMetadata(unseenMetadata);
        unseen.getShelves().add(own);

        MagicShelfEntity sagas = MagicShelfEntity.builder().userId(user.getId()).name("Sagas").isPublic(false)
                .filterJson("{\"type\":\"group\",\"join\":\"and\",\"rules\":[{\"type\":\"rule\",\"field\":\"title\",\"operator\":\"contains\",\"value\":\"saga\"}]}")
                .build();
        em.persist(sagas);
        em.flush();
        signInAsReader();

        BookCounts counts = bookCountsService.counts();

        assertThat(counts.allBooks()).isEqualTo(4);
        // The book on the other user's public shelf is on none of the reader's shelves.
        assertThat(counts.unshelved()).isEqualTo(2);
        assertThat(counts.libraries()).containsExactly(Map.entry(library.getId(), 4L));
        assertThat(counts.shelves()).containsExactly(Map.entry(own.getId(), 2L));
        assertThat(counts.magicShelves()).containsEntry(sagas.getId(), 2L);
        assertThat(counts.series()).isEqualTo(2);
    }

    @Test
    void magicShelfSortsOnColumnsItsRulesDoNotSelect() {
        BookEntity older = book("Saga Beta", List.of("Ann Writer"));
        older.setAddedOn(Instant.parse("2026-01-01T00:00:00Z"));
        BookEntity newer = book("Saga Alpha", List.of("Ann Writer", "Bob Writer"));
        newer.setAddedOn(Instant.parse("2026-02-01T00:00:00Z"));
        book("Standalone", List.of("Ann Writer"));
        MagicShelfEntity sagas = MagicShelfEntity.builder().userId(user.getId()).name("Sagas").isPublic(false)
                .filterJson("{\"type\":\"group\",\"join\":\"and\",\"rules\":[{\"type\":\"rule\",\"field\":\"title\",\"operator\":\"contains\",\"value\":\"saga\"},"
                        + "{\"type\":\"rule\",\"field\":\"authors\",\"operator\":\"includes_any\",\"value\":[\"Ann Writer\"]}]}")
                .build();
        em.persist(sagas);
        em.flush();
        signInAsReader();
        List<String> facet = List.of("+shelf:magic:" + sagas.getId());

        // Matching on authors joins a collection, and these sorts order on columns from other tables.
        assertThat(bookBrowse.browse("title", facet, null, null, null, PageRequest.of(0, 10)).content())
                .extracting(book -> book.getMetadata().getTitle()).containsExactly("Saga Alpha", "Saga Beta");
        assertThat(bookBrowse.browse("-addedOn,title", facet, null, null, null, PageRequest.of(0, 10)).content())
                .extracting(book -> book.getMetadata().getTitle()).containsExactly("Saga Alpha", "Saga Beta");
        assertThat(bookCountsService.counts().magicShelves()).containsEntry(sagas.getId(), 2L);
    }

    // ---- statements per page ----

    @Test
    void pageStatementCountDoesNotGrowWithThePageSize() {
        for (int i = 0; i < 30; i++) {
            BookEntity book = book(String.format("Book %02d", i), List.of("Author " + (i % 4)));
            book.getMetadata().setCategories(Set.of(category("Genre " + (i % 3))));
            file(book, "", "book-" + i + ".epub", BookFileType.EPUB, 100L + i, true);
            progress(book, ReadStatus.READING);
        }
        em.flush();
        em.clear();
        signInAsReader();

        // The first request also sets up the user's default settings, once.
        bookBrowse.browse("title", null, null, null, null, PageRequest.of(0, 5));
        em.clear();

        long smallPage = statementsFor(() -> assertThat(bookBrowse.browse("title", null, null, "book", null,
                PageRequest.of(0, 5)).content()).hasSize(5));
        long fullPage = statementsFor(() -> assertThat(bookBrowse.browse("title", null, null, "book", null,
                PageRequest.of(0, 30)).content()).hasSize(30));
        long filtered = statementsFor(() -> assertThat(bookBrowse.browse("-addedOn", List.of("genre:Genre 1"), null, null, null,
                PageRequest.of(0, 30)).content()).hasSize(10));

        // The ids and total, the books with their collections, reading progress and the comic lookup:
        // the same few statements for 5 books as for 30 (14 when written), where loading each book's
        // parts one at a time would add statements for every book.
        assertThat(fullPage).as("statements for a page of 30").isEqualTo(smallPage).isLessThan(20);
        assertThat(filtered).as("statements for a filtered page").isLessThan(20);
    }

    private long statementsFor(Runnable run) {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        stats.setStatisticsEnabled(true);
        try {
            run.run();
            return stats.getPrepareStatementCount();
        } finally {
            stats.setStatisticsEnabled(false);
            em.clear();
        }
    }

    // ---- helpers ----

    private ShelfEntity shelf(BookLoreUserEntity owner, boolean isPublic) {
        ShelfEntity shelf = ShelfEntity.builder().user(owner).name("Shelf " + owner.getUsername() + isPublic).isPublic(isPublic).build();
        em.persist(shelf);
        return shelf;
    }

    @Test
    void severalValuesOfAOneValuePerBookFilterFindAnyOfThemWithAndLogic() {
        BookEntity low = book("Low");
        low.setMetadataMatchScore(55f);
        BookEntity mid = book("Mid");
        mid.setMetadataMatchScore(75f);
        BookEntity high = book("High");
        high.setMetadataMatchScore(85.5f);
        progress(mid, ReadStatus.READ);
        progress(high, ReadStatus.READING);
        em.flush();
        signInAsReader();

        // No book has two scores, so two bands find books in either, as the book list's own filter does.
        List<String> twoBands = List.of("match_score:70..<80", "match_score:80..<90");
        assertThat(bookBrowse.browse("title", twoBands, "and", null, null, PageRequest.of(0, 10)).content())
                .extracting(book -> book.getMetadata().getTitle()).containsExactly("High", "Mid");
        // A different filter still narrows them.
        List<String> twoBandsAndRead = List.of("match_score:70..<80", "match_score:80..<90", "read_status:READ");
        assertThat(bookBrowse.browse("title", twoBandsAndRead, "and", null, null, PageRequest.of(0, 10)).content())
                .extracting(book -> book.getMetadata().getTitle()).containsExactly("Mid");
    }

    private BookEntity book(String title) {
        return book(title, List.of());
    }

    private BookEntity book(String title, List<String> authorNames) {
        BookEntity book = BookEntity.builder()
                .library(library).libraryPath(libraryPath).addedOn(Instant.now()).deleted(false).shelves(new HashSet<>()).build();
        em.persist(book);
        BookMetadataEntity metadata = BookMetadataEntity.builder().book(book).title(title).build();
        // Set before saving, so the search text has them.
        metadata.setAuthors(authorNames.stream().map(this::author).toList());
        em.persist(metadata);
        book.setMetadata(metadata);
        return book;
    }

    private void file(BookEntity book, String subPath, String name, BookFileType type, Long sizeKb, boolean bookFormat) {
        BookFileEntity file = BookFileEntity.builder().book(book).fileSubPath(subPath).fileName(name)
                .bookType(type).fileSizeKb(sizeKb).isBookFormat(bookFormat).build();
        em.persist(file);
        book.getBookFiles().add(file);
    }

    private Long progress(BookEntity book, ReadStatus status) {
        em.persist(UserBookProgressEntity.builder().user(user).book(book).readStatus(status).build());
        return book.getId();
    }

    private void creator(BookEntity book, String name, ComicCreatorRole role) {
        ComicMetadataEntity comic = ComicMetadataEntity.builder().bookId(book.getId()).bookMetadata(book.getMetadata()).build();
        em.persist(comic);
        book.getMetadata().setComicMetadata(comic);
        ComicCreatorEntity creator = em.createQuery("SELECT c FROM ComicCreatorEntity c WHERE c.name = :name", ComicCreatorEntity.class)
                .setParameter("name", name).getResultStream().findFirst()
                .orElseGet(() -> {
                    ComicCreatorEntity created = ComicCreatorEntity.builder().name(name).build();
                    em.persist(created);
                    return created;
                });
        em.persist(ComicCreatorMappingEntity.builder().comicMetadata(comic).creator(creator).role(role).build());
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

    private String storedSortName(AuthorEntity author) {
        return (String) em.createNativeQuery("SELECT sort_name FROM author WHERE id = :id")
                .setParameter("id", author.getId()).getSingleResult();
    }

    private List<Long> sortedIds(String sort) {
        List<SortTerm> terms = SortParser.parse(sort, sortRegistry.registry().keys());
        Specification<BookEntity> spec = (root, query, cb) -> {
            query.orderBy(sortRegistry.registry().toOrders(terms, root, query, cb, user.getId(), null));
            return cb.conjunction();
        };
        return bookRepository.findAll(spec).stream().map(BookEntity::getId).toList();
    }

    private Set<Long> facetIds(String facet, List<String> values) {
        BrowseScope scope = new BrowseScope(user.getId(), true, Set.of(), null);
        return bookRepository.findAll(facetRegistry.registry().find(facet).filter().matching(values, scope)).stream()
                .map(BookEntity::getId).collect(Collectors.toSet());
    }

    private Set<Long> searchIds(String query) {
        return bookRepository.findAll(BookSearchSpecification.matching(query)).stream()
                .map(BookEntity::getId).collect(Collectors.toSet());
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

    private FacetGroup facet(String key) {
        return bookBrowse.getFacet(key, null, null, null, null, PageRequest.of(0, 100)).facets().stream()
                .filter(g -> g.metadata() != null && key.equals(g.metadata().key()))
                .findFirst().orElseThrow();
    }

    private Long count(FacetGroup group, String value) {
        return group.links().stream().filter(l -> value.equals(l.value())).findFirst()
                .map(l -> l.properties().numberOfItems()).orElse(null);
    }
}
