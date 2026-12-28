package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.browse.BookCounts;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.ShelfEntity;
import org.booklore.service.opds.MagicShelfBookService;
import org.booklore.service.series.SeriesService;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * The sidebar's numbers, counted by the database over the books the user can see (their libraries,
 * less content restrictions: the books the browse API pages through), so the web app doesn't need
 * every book to show them. They match what the web app counted from the full list.
 */
@Service
@RequiredArgsConstructor
public class BookCountsService {

    private final BrowseScopeFactory scopeFactory;
    private final MagicShelfBookService magicShelfBookService;
    private final SeriesService seriesService;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public BookCounts counts() {
        BrowseScope scope = scopeFactory.current();
        Specification<BookEntity> visible = scope.visibleBooks();

        Map<Long, Long> magicShelves = new LinkedHashMap<>();
        magicShelfBookService.visibleShelfRules(scope.userId())
                .forEach((shelfId, rule) -> magicShelves.put(shelfId, count(visible.and(rule))));

        return new BookCounts(
                count(visible),
                count(visible.and(BookFilterSpecification.withShelfStatus(List.of("unshelved"), scope.userId()))),
                countBy(visible, (root, cb) -> root.get("library").get("id")),
                ownShelfCounts(visible, scope.userId()),
                magicShelves,
                seriesService.countSeries(ids(visible)));
    }

    private long count(Specification<BookEntity> spec) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> root = query.from(BookEntity.class);
        query.select(cb.countDistinct(root.get("id"))).where(spec.toPredicate(root, query, cb));
        return entityManager.createQuery(query).getSingleResult();
    }

    private Map<Long, Long> countBy(Specification<BookEntity> spec, BiFunction<Root<BookEntity>, CriteriaBuilder, Expression<Long>> key) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> root = query.from(BookEntity.class);
        Expression<Long> group = key.apply(root, cb);
        query.multiselect(group, cb.countDistinct(root.get("id")))
                .where(spec.toPredicate(root, query, cb))
                .groupBy(group);
        Map<Long, Long> counts = new LinkedHashMap<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            counts.put(row.get(0, Long.class), row.get(1, Long.class));
        }
        return counts;
    }

    /** Books on each of the user's own shelves; the web app shows another user's public shelf by its own count. */
    private Map<Long, Long> ownShelfCounts(Specification<BookEntity> visible, Long userId) {
        return countBy(visible, (root, cb) -> {
            Join<BookEntity, ShelfEntity> shelves = root.join("shelves");
            shelves.on(cb.equal(shelves.get("user").get("id"), userId));
            return shelves.get("id");
        });
    }

    private Set<Long> ids(Specification<BookEntity> spec) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> root = query.from(BookEntity.class);
        query.select(root.get("id")).where(spec.toPredicate(root, query, cb));
        return new HashSet<>(entityManager.createQuery(query).getResultList());
    }
}
