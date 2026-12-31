package org.booklore.service.komga;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.mapper.komga.KomgaMapper;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.CategoryEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.UserContentRestrictionEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.ContentRestrictionMode;
import org.booklore.model.enums.ContentRestrictionType;
import org.booklore.repository.BookOpdsRepositoryDataJpaTest;
import org.booklore.repository.BookRepository;
import org.booklore.service.browse.BrowseScope;
import org.booklore.service.browse.BrowseScopeFactory;
import org.junit.jupiter.api.BeforeEach;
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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

/**
 * The Komga API's books come from the database a page at a time: the books a user can see (their
 * libraries, less restricted and deleted books), and each book's series by the Komga mapper's rule.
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
class KomgaBookIndexTest {

    private static final Instant ADDED = Instant.parse("2026-01-01T00:00:00Z");

    @Autowired
    private BookRepository bookRepository;
    @Autowired
    private KomgaMapper komgaMapper;
    @Autowired
    private BrowseScopeFactory scopes;

    @PersistenceContext
    private EntityManager em;

    private BookLoreUserEntity user;
    private LibraryEntity library;
    private LibraryPathEntity libraryPath;
    private LibraryEntity hiddenLibrary;
    private LibraryPathEntity hiddenPath;

    @BeforeEach
    void seed() {
        user = BookLoreUserEntity.builder().username("komga-reader").passwordHash("x").name("Reader").build();
        em.persist(user);
        library = LibraryEntity.builder().name("Komga Lib").icon("book").watch(false).build();
        em.persist(library);
        libraryPath = LibraryPathEntity.builder().library(library).path("/komga-books").build();
        em.persist(libraryPath);
        hiddenLibrary = LibraryEntity.builder().name("Komga Other").icon("book").watch(false).build();
        em.persist(hiddenLibrary);
        hiddenPath = LibraryPathEntity.builder().library(hiddenLibrary).path("/komga-other").build();
        em.persist(hiddenPath);
    }

    /** An index whose mapper groups books without a series, or doesn't, whatever the app setting says. */
    private KomgaBookIndex index(boolean groupUnknown) {
        KomgaMapper mapper = spy(komgaMapper);
        doReturn(groupUnknown).when(mapper).isGroupUnknown();
        return new KomgaBookIndex(em, bookRepository, mapper);
    }

    private BrowseScope reader() {
        return scopes.forUser(user.getId(), false, Set.of(library.getId()));
    }

    private BrowseScope admin() {
        return scopes.forUser(user.getId(), true, Set.of());
    }

    @Test
    void aReaderSeesTheirLibrariesBooksLessRestrictedAndDeletedOnesPagedInIdOrder() {
        BookEntity a = book(library, "A", null, null);
        BookEntity b = book(library, "B", null, null);
        BookEntity c = book(library, "C", null, null);
        BookEntity deleted = book(library, "Gone", null, null);
        deleted.setDeleted(true);
        BookEntity restricted = book(library, "Dark", null, null);
        CategoryEntity horror = CategoryEntity.builder().name("Komga Horror").build();
        em.persist(horror);
        restricted.getMetadata().setCategories(new HashSet<>(Set.of(horror)));
        BookEntity hidden = book(hiddenLibrary, "Elsewhere", null, null);
        em.persist(UserContentRestrictionEntity.builder().user(user).restrictionType(ContentRestrictionType.CATEGORY)
                .mode(ContentRestrictionMode.EXCLUDE).value("Komga Horror").build());
        em.flush();
        em.clear();
        KomgaBookIndex index = index(true);

        assertThat(index.count(reader(), null)).isEqualTo(3);
        assertThat(index.idPage(reader(), null, 0, 2)).containsExactly(a.getId(), b.getId());
        assertThat(index.idPage(reader(), null, 2, 2)).containsExactly(c.getId());
        assertThat(index.count(reader(), hiddenLibrary.getId())).isZero();
        assertThat(index.seriesRows(reader(), null)).extracting(KomgaBookIndex.SeriesRow::id)
                .containsExactly(a.getId(), b.getId(), c.getId());

        // An admin sees every library, restricted books included, but never deleted ones.
        assertThat(index.idPage(admin(), null, 0, 10)).containsExactly(a.getId(), b.getId(), c.getId(), restricted.getId(), hidden.getId());
        assertThat(index.count(admin(), hiddenLibrary.getId())).isEqualTo(1);

        assertThat(index.load(List.of(c.getId(), a.getId(), deleted.getId()))).extracting(BookEntity::getId)
                .containsExactly(c.getId(), a.getId());
    }

    @Test
    void eachBookIsListedUnderTheSeriesTheMapperGivesItsWholeRecord() {
        // (A book with no title, named by its main file, can't be stored in H2's stricter schema:
        // KomgaMapperTest covers that rule.)
        BookEntity second = book(library, "Two", "Alpha Saga", 2f);
        BookEntity first = book(library, "One", "Alpha Saga", 1f);
        BookEntity loner = book(library, "Lone Title", null, null);
        file(loner, "loner.epub", BookFileType.EPUB);
        em.flush();
        em.clear();

        for (boolean groupUnknown : List.of(true, false)) {
            KomgaBookIndex index = index(groupUnknown);
            List<KomgaBookIndex.SeriesRow> rows = index.seriesRows(admin(), library.getId());

            assertThat(rows).extracting(KomgaBookIndex.SeriesRow::seriesName).containsExactly(
                    "Alpha Saga", "Alpha Saga", groupUnknown ? "Unknown Series" : "Lone Title");
            assertThat(rows).extracting(KomgaBookIndex.SeriesRow::seriesNumber).containsExactly(2f, 1f, null);
            assertThat(rows).allSatisfy(row -> assertThat(row.libraryId()).isEqualTo(library.getId()));

            // The same names the mapper gives the books' whole records.
            KomgaMapper mapper = spy(komgaMapper);
            doReturn(groupUnknown).when(mapper).isGroupUnknown();
            List<BookEntity> books = index.load(List.of(second.getId(), first.getId(), loner.getId()));
            assertThat(rows).extracting(KomgaBookIndex.SeriesRow::seriesName)
                    .containsExactlyElementsOf(books.stream().map(mapper::getBookSeriesName).toList());
            em.clear();
        }
    }

    private BookEntity book(LibraryEntity in, String title, String seriesName, Float seriesNumber) {
        BookEntity book = BookEntity.builder()
                .library(in).libraryPath(in == library ? libraryPath : hiddenPath).addedOn(ADDED).deleted(false)
                .shelves(new HashSet<>()).build();
        em.persist(book);
        BookMetadataEntity metadata = BookMetadataEntity.builder().book(book).title(title)
                .seriesName(seriesName).seriesNumber(seriesNumber).build();
        em.persist(metadata);
        book.setMetadata(metadata);
        return book;
    }

    private void file(BookEntity book, String name, BookFileType type) {
        BookFileEntity file = BookFileEntity.builder().book(book).fileSubPath("").fileName(name)
                .bookType(type).fileSizeKb(10L).isBookFormat(true).build();
        em.persist(file);
        book.getBookFiles().add(file);
    }
}
