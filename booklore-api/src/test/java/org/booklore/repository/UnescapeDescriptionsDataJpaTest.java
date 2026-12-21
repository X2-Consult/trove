package org.booklore.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.service.migration.migrations.UnescapeDescriptionsMigration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

// Same configuration as BookOpdsRepositoryDataJpaTest, so the two share one Spring context.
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
public class UnescapeDescriptionsDataJpaTest {

    @Autowired
    private UnescapeDescriptionsMigration migration;

    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void savingUnescapesAndTheMigrationFixesDescriptionsAlreadyStoredEscaped() {
        long saved = persistBook("&lt;p&gt;Saved now&lt;/p&gt;");
        assertThat(description(saved)).isEqualTo("<p>Saved now</p>");

        long escaped = persistBook("placeholder");
        long real = persistBook("<p>Real</p>");
        long plain = persistBook("Plain &amp; simple");
        // Stored before the save hook existed: written straight to the table.
        entityManager.createNativeQuery("UPDATE book_metadata SET description = :d WHERE book_id = :id")
                .setParameter("d", "&lt;p&gt;It&rsquo;s a line.&lt;/p&gt;")
                .setParameter("id", escaped)
                .executeUpdate();
        entityManager.clear();

        migration.execute();
        entityManager.clear();

        assertThat(description(escaped)).isEqualTo("<p>It’s a line.</p>");
        assertThat(description(real)).isEqualTo("<p>Real</p>");
        assertThat(description(plain)).isEqualTo("Plain &amp; simple");
    }

    private String description(long bookId) {
        return entityManager.find(BookMetadataEntity.class, bookId).getDescription();
    }

    private long persistBook(String description) {
        LibraryEntity library = LibraryEntity.builder().name("Library " + System.nanoTime()).icon("book").watch(false).build();
        entityManager.persist(library);
        LibraryPathEntity libraryPath = LibraryPathEntity.builder().library(library).path("/test/" + System.nanoTime()).build();
        entityManager.persist(libraryPath);
        BookEntity book = BookEntity.builder().library(library).libraryPath(libraryPath).addedOn(Instant.now()).deleted(false).build();
        entityManager.persist(book);
        entityManager.flush();
        BookMetadataEntity metadata = BookMetadataEntity.builder().book(book).bookId(book.getId()).title("Title").description(description).build();
        entityManager.persist(metadata);
        entityManager.flush();
        entityManager.clear();
        return book.getId();
    }
}
