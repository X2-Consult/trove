package org.booklore.service.opds;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.MagicShelfEntity;
import org.booklore.repository.BookOpdsRepositoryDataJpaTest;
import org.booklore.repository.BookRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A magic shelf whose rules the database can't run shows no books, so it can't fail the filter list
 * and sidebar counts it shares a transaction with.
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
class MagicShelfRulesCheckTest {

    private static final Specification<BookEntity> REFUSED =
            (root, query, cb) -> cb.equal(cb.function("no_such_function", Integer.class, root.get("id")), 1);
    private static final Specification<BookEntity> FINE = (root, query, cb) -> cb.isNotNull(root.get("id"));

    @Autowired
    private MagicShelfBookService magicShelfBookService;
    @Autowired
    private BookRepository bookRepository;
    @PersistenceContext
    private EntityManager em;

    private MagicShelfEntity shelf(String filterJson) {
        MagicShelfEntity shelf = MagicShelfEntity.builder().userId(1L).name("Checked").isPublic(false).filterJson(filterJson).build();
        em.persist(shelf);
        em.flush();
        return shelf;
    }

    @Test
    void rulesTheDatabaseRefusesLeaveTheShelfEmpty() {
        MagicShelfEntity broken = shelf("{\"type\":\"group\",\"join\":\"and\",\"rules\":[]}");

        assertThat(magicShelfBookService.rulesRun(broken, REFUSED)).isFalse();
        // The answer is kept for this version of the rules, so the query isn't tried again.
        assertThat(magicShelfBookService.rulesRun(broken, FINE)).isFalse();
        // The check ran in a transaction of its own: this one still works.
        assertThat(bookRepository.count()).isNotNegative();
    }

    @Test
    void rulesThatRunAreKeptAndAChangeIsCheckedAgain() {
        MagicShelfEntity shelf = shelf("{\"type\":\"group\",\"join\":\"and\",\"rules\":[]}");
        assertThat(magicShelfBookService.rulesRun(shelf, FINE)).isTrue();

        shelf.setFilterJson("{\"type\":\"group\",\"join\":\"or\",\"rules\":[]}");
        assertThat(magicShelfBookService.rulesRun(shelf, REFUSED)).isFalse();
    }
}
