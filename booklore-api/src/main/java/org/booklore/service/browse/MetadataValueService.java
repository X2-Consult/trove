package org.booklore.service.browse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.browse.MetadataValues;
import org.booklore.model.dto.browse.MetadataValues.ValueCount;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.MergeMetadataType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * The metadata manager's values: each author, genre, mood, tag, series, publisher and language
 * exactly as written, with how many books have it, over the books the user can see. Unlike the
 * browse facets, spellings that differ only in case stay apart, since the manager is where they are
 * found and merged.
 */
@Service
@RequiredArgsConstructor
public class MetadataValueService {

    /**
     * At most this many values in one book count request: enough for "select all" in a big library,
     * and under Postgres's limit on query parameters.
     */
    static final int MAX_VALUES = 20_000;

    private final BrowseScopeFactory scopeFactory;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public MetadataValues values() {
        BrowseScope scope = scopeFactory.current();
        return new MetadataValues(
                counts(scope, MergeMetadataType.authors),
                counts(scope, MergeMetadataType.categories),
                counts(scope, MergeMetadataType.moods),
                counts(scope, MergeMetadataType.tags),
                counts(scope, MergeMetadataType.series),
                counts(scope, MergeMetadataType.publishers),
                counts(scope, MergeMetadataType.languages));
    }

    /** How many books the user can see have any of these values, as written. */
    @Transactional(readOnly = true)
    public long bookCount(MergeMetadataType type, List<String> values) {
        if (type == null) {
            throw ApiError.INVALID_INPUT.createException("A metadata type is required.");
        }
        List<String> wanted = values == null ? List.of() : values.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.size() > MAX_VALUES) {
            throw ApiError.INVALID_INPUT.createException("At most " + MAX_VALUES + " values at a time.");
        }
        if (wanted.isEmpty()) {
            return 0;
        }
        BrowseScope scope = scopeFactory.current();
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = cb.createQuery(Long.class);
        Root<BookEntity> book = query.from(BookEntity.class);
        Expression<String> value = valueOf(book, type);
        query.select(cb.countDistinct(book.get("id")))
                .where(cb.and(scope.visibleBook(book, query, cb), value.in(wanted)));
        return entityManager.createQuery(query).getSingleResult();
    }

    /**
     * Each value with its book count, most books first, then by value. Series, publisher and
     * language skip empty text, as the metadata manager did.
     */
    private List<ValueCount> counts(BrowseScope scope, MergeMetadataType type) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<BookEntity> book = query.from(BookEntity.class);
        Expression<String> value = valueOf(book, type);
        Expression<Long> books = cb.countDistinct(book.get("id"));
        var visible = scope.visibleBook(book, query, cb);
        var where = isText(type) ? cb.and(visible, cb.isNotNull(value), cb.notEqual(value, "")) : cb.and(visible, cb.isNotNull(value));
        query.multiselect(value, books).where(where).groupBy(value);
        List<ValueCount> counts = new ArrayList<>();
        for (Tuple row : entityManager.createQuery(query).getResultList()) {
            counts.add(new ValueCount(row.get(0, String.class), row.get(1, Long.class)));
        }
        counts.sort(Comparator.comparingLong(ValueCount::count).reversed()
                .thenComparing(ValueCount::value, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ValueCount::value));
        return counts;
    }

    private static boolean isText(MergeMetadataType type) {
        return type == MergeMetadataType.series || type == MergeMetadataType.publishers || type == MergeMetadataType.languages;
    }

    private static Expression<String> valueOf(Root<BookEntity> book, MergeMetadataType type) {
        Join<BookEntity, BookMetadataEntity> metadata = book.join("metadata");
        return switch (type) {
            case authors -> metadata.join("authors").get("name");
            case categories -> metadata.join("categories").get("name");
            case moods -> metadata.join("moods").get("name");
            case tags -> metadata.join("tags").get("name");
            case series -> metadata.get("seriesName");
            case publishers -> metadata.get("publisher");
            case languages -> metadata.get("language");
        };
    }
}
