package org.booklore.service.book;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.dto.Book;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.ComicCharacterEntity;
import org.booklore.model.entity.ComicMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookOpdsRepositoryDataJpaTest;
import org.booklore.repository.BookRepository;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loading the book list must take a fixed number of queries, whatever the number of books. Comic
 * metadata read through each book ran one query per book (GET /api/v1/books ran 4,510 of them for
 * 4,510 books).
 *
 * <p>Same context configuration as the other H2 repository tests, so it reuses their cached context.
 */
@SpringBootTest(classes = {
        BookloreApplication.class
})
@Transactional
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
class BookListQueryCountDataJpaTest {

    private static final int BOOKS = 30;

    @Autowired
    private BookQueryService bookQueryService;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @PersistenceContext
    private EntityManager entityManager;

    @AfterEach
    void stopCounting() {
        statistics().setStatisticsEnabled(false);
    }

    @Test
    void listQueriesAreOneStatementEach() {
        LibraryEntity library = persistLibrary();
        entityManager.clear();

        Statistics stats = statistics();
        stats.clear();
        stats.setStatisticsEnabled(true);
        List<Long> ids = bookRepository.findListedBookIdsByLibraryIds(Set.of(library.getId()));
        assertThat(ids).hasSize(BOOKS);
        assertThat(stats.getPrepareStatementCount()).as("the list's ids").isEqualTo(1);

        entityManager.clear();
        stats.clear();
        assertThat(bookRepository.findAllForListByIds(ids)).hasSize(BOOKS);
        assertThat(stats.getPrepareStatementCount()).as("a batch of the list").isEqualTo(1);
    }

    @Test
    void bookListQueryCountDoesNotGrowWithTheNumberOfBooks() {
        LibraryEntity library = persistLibrary();
        entityManager.clear();

        Statistics stats = statistics();
        stats.clear();
        stats.setStatisticsEnabled(true);

        List<Long> ids = bookRepository.findListedBookIdsByLibraryIds(Set.of(library.getId()));
        List<Book> books = bookQueryService.getListBooksByIds(ids, false, null, bookQueryService.bookIdsWithComicMetadata());

        long statements = stats.getPrepareStatementCount();
        stats.setStatisticsEnabled(false);

        assertThat(books).hasSize(BOOKS);
        Book comic = books.stream()
                .filter(b -> b.getPrimaryFile() != null && b.getPrimaryFile().getBookType() == BookFileType.CBX)
                .findFirst().orElseThrow();
        // The list view keeps the comic fields its filters use (characters here) and strips the rest.
        assertThat(comic.getMetadata().getComicMetadata()).isNotNull();
        assertThat(comic.getMetadata().getComicMetadata().getCharacters()).containsExactly(characterName);
        assertThat(comic.getMetadata().getComicMetadata().getVolumeName()).isNull();
        assertThat(books).filteredOn(b -> b != comic).allSatisfy(b -> assertThat(b.getMetadata().getComicMetadata()).isNull());
        // The list query, the author/category/tag/mood collections and the comic lookups: a handful
        // of statements however many books there are, against one or more per book before.
        assertThat(statements).as("SQL statements for %d books", BOOKS).isLessThan(BOOKS / 2);
    }

    private String characterName;

    /** A library of BOOKS books; the first is a comic with comic metadata naming one character. */
    private LibraryEntity persistLibrary() {
        LibraryEntity library = LibraryEntity.builder().name("Query Count Library").icon("book").watch(false).build();
        entityManager.persist(library);
        LibraryPathEntity path = LibraryPathEntity.builder().library(library).path("/test/query-count/" + System.nanoTime()).build();
        entityManager.persist(path);

        BookEntity comicBook = null;
        for (int i = 0; i < BOOKS; i++) {
            BookEntity book = persistBook(library, path, i, i == 0 ? BookFileType.CBX : BookFileType.EPUB);
            if (i == 0) {
                comicBook = book;
            }
        }
        ComicCharacterEntity character = ComicCharacterEntity.builder().name("Query Count Hero " + System.nanoTime()).build();
        entityManager.persist(character);
        entityManager.persist(ComicMetadataEntity.builder()
                .bookId(comicBook.getId())
                .volumeName("Volume One")
                .characters(new HashSet<>(Set.of(character)))
                .build());
        entityManager.flush();
        characterName = character.getName();
        return library;
    }

    private BookEntity persistBook(LibraryEntity library, LibraryPathEntity path, int i, BookFileType type) {
        BookEntity book = BookEntity.builder().library(library).libraryPath(path).addedOn(Instant.now()).deleted(false).build();
        entityManager.persist(book);
        entityManager.persist(BookMetadataEntity.builder().book(book).bookId(book.getId()).title("Book " + i).build());
        entityManager.persist(BookFileEntity.builder()
                .book(book)
                .fileName("book-" + i + (type == BookFileType.CBX ? ".cbz" : ".epub"))
                .fileSubPath("")
                .isBookFormat(true)
                .folderBased(false)
                .bookType(type)
                .build());
        return book;
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }
}
