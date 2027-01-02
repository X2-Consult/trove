package org.booklore.service.browse;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.Nulls;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.booklore.browse.SortContext;
import org.booklore.browse.SortOrderBuilder;
import org.booklore.browse.SortRegistry;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.enums.ReadStatus;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class BookSortRegistry {

    private static final List<String> PROGRESS_PERCENT_FIELDS = List.of(
            "pdfProgressPercent", "epubProgressPercent", "cbxProgressPercent",
            "koreaderProgressPercent", "koboProgressPercent");

    // Read statuses in the order the web app's book list sorts them; books with no status sort last.
    private static final List<ReadStatus> READ_STATUS_ORDER = List.of(
            ReadStatus.UNSET, ReadStatus.UNREAD, ReadStatus.READING, ReadStatus.RE_READING,
            ReadStatus.PARTIALLY_READ, ReadStatus.PAUSED, ReadStatus.READ, ReadStatus.ABANDONED, ReadStatus.WONT_READ);

    // Every metadata lock: the "Locked" sort puts books with all of them on after the rest.
    static final List<String> METADATA_LOCK_FIELDS = List.of(
            "titleLocked", "subtitleLocked", "publisherLocked", "publishedDateLocked", "descriptionLocked",
            "seriesNameLocked", "seriesNumberLocked", "seriesTotalLocked", "isbn13Locked", "isbn10Locked",
            "asinLocked", "goodreadsIdLocked", "comicvineIdLocked", "hardcoverIdLocked", "hardcoverBookIdLocked",
            "googleIdLocked", "pageCountLocked", "languageLocked", "amazonRatingLocked", "amazonReviewCountLocked",
            "goodreadsRatingLocked", "goodreadsReviewCountLocked", "hardcoverRatingLocked", "hardcoverReviewCountLocked",
            "lubimyczytacIdLocked", "lubimyczytacRatingLocked", "ranobedbIdLocked", "ranobedbRatingLocked",
            "audibleIdLocked", "audibleRatingLocked", "audibleReviewCountLocked",
            "applebooksIdLocked", "applebooksRatingLocked", "applebooksReviewCountLocked",
            "smashwordsIdLocked", "smashwordsRatingLocked", "smashwordsReviewCountLocked",
            "coverLocked", "audiobookCoverLocked", "authorsLocked", "categoriesLocked", "moodsLocked", "tagsLocked",
            "reviewsLocked", "narratorLocked", "abridgedLocked", "boxSetLocked", "ageRatingLocked", "contentRatingLocked");

    private final SortCollation collation;
    private final SortRegistry<BookEntity> registry;

    BookSortRegistry(SortCollation collation) {
        this.collation = collation;
        this.registry = build();
    }

    public SortRegistry<BookEntity> registry() {
        return registry;
    }

    private SortRegistry<BookEntity> build() {
        Map<String, SortOrderBuilder<BookEntity>> builders = new LinkedHashMap<>();

        builders.put("id", rootField("id"));
        builders.put("addedOn", rootField("addedOn"));
        // Ascending puts the books with the weakest metadata first; unscored books go last.
        builders.put("metadataMatchScore", rootField("metadataMatchScore"));

        for (String field : List.of("title", "subtitle", "seriesName", "publisher", "narrator", "language")) {
            builders.put(field, ctx -> List.of(order(ctx, natural(ctx, metadataJoin(ctx).get(field)))));
        }

        for (String field : List.of(
                "seriesNumber", "publishedDate",
                "amazonRating", "amazonReviewCount", "goodreadsRating", "goodreadsReviewCount",
                "hardcoverRating", "hardcoverReviewCount", "ranobedbRating",
                "lubimyczytacRating",
                "audibleRating", "audibleReviewCount",
                "applebooksRating", "applebooksReviewCount",
                "smashwordsRating", "smashwordsReviewCount",
                "pageCount")) {
            builders.put(field, metadataField(field));
        }

        for (String field : List.of("personalRating", "lastReadTime", "dateFinished")) {
            builders.put(field, progressField(field));
        }
        builders.put("readStatus", readStatusRank());

        // The first author's name; "author" is the web app's name for it.
        SortOrderBuilder<BookEntity> authorName = ctx -> List.of(order(ctx, natural(ctx, authorJoin(ctx).get("name"))));
        builders.put("authorName", authorName);
        builders.put("author", authorName);
        builders.put("authorSurnameVorname", ctx -> List.of(order(ctx, natural(ctx, authorJoin(ctx).get("sortName")))));

        // The book's own file (see primaryFileJoin); Physical books, with none, sort last.
        builders.put("bookType", ctx -> List.of(order(ctx, primaryFileJoin(ctx).get("bookType"))));
        builders.put("fileName", ctx -> List.of(order(ctx, natural(ctx, primaryFileJoin(ctx).get("fileName")))));
        builders.put("fileSizeKb", ctx -> List.of(order(ctx, primaryFileJoin(ctx).get("fileSizeKb"))));
        builders.put("filePath", ctx -> {
            Join<?, ?> file = primaryFileJoin(ctx);
            return List.of(
                    order(ctx, natural(ctx, getSortJoin(ctx.root(), "libraryPath").get("path"))),
                    order(ctx, natural(ctx, file.get("fileSubPath"))),
                    order(ctx, natural(ctx, file.get("fileName"))));
        });
        builders.put("locked", allMetadataLocked());

        builders.put("readingProgress", readingProgress());
        builders.put("random", random());

        return new SortRegistry<>(builders);
    }

    private static SortOrderBuilder<BookEntity> rootField(String field) {
        return ctx -> List.of(order(ctx, ctx.root().get(field)));
    }

    private static SortOrderBuilder<BookEntity> metadataField(String field) {
        return ctx -> List.of(order(ctx, metadataJoin(ctx).get(field)));
    }

    private static SortOrderBuilder<BookEntity> progressField(String field) {
        return ctx -> List.of(order(ctx, progressJoin(ctx).get(field)));
    }

    private Expression<String> natural(SortContext<BookEntity> ctx, Path<String> text) {
        return collation.natural(ctx.cb(), text);
    }

    private static SortOrderBuilder<BookEntity> readStatusRank() {
        return ctx -> {
            CriteriaBuilder cb = ctx.cb();
            // As the book list shows it: progress without a status is UNSET, no progress is empty.
            Join<?, ?> progress = progressJoin(ctx);
            CriteriaBuilder.SimpleCase<ReadStatus, Integer> rank =
                    cb.selectCase(cb.coalesce(progress.<ReadStatus>get("readStatus"), ReadStatus.UNSET));
            for (int i = 0; i < READ_STATUS_ORDER.size(); i++) {
                rank = rank.when(READ_STATUS_ORDER.get(i), i);
            }
            return List.of(order(ctx, cb.<Integer>selectCase()
                    .when(cb.isNull(progress.get("id")), cb.nullLiteral(Integer.class))
                    .otherwise(rank.otherwise(cb.nullLiteral(Integer.class)))));
        };
    }

    private static SortOrderBuilder<BookEntity> allMetadataLocked() {
        return ctx -> {
            CriteriaBuilder cb = ctx.cb();
            Join<?, ?> metadata = metadataJoin(ctx);
            Predicate allLocked = cb.and(METADATA_LOCK_FIELDS.stream()
                    .map(field -> cb.isTrue(metadata.get(field)))
                    .toArray(Predicate[]::new));
            return List.of(order(ctx, cb.<Integer>selectCase().when(allLocked, 1).otherwise(0)));
        };
    }

    private static SortOrderBuilder<BookEntity> readingProgress() {
        return ctx -> {
            CriteriaBuilder cb = ctx.cb();
            var progress = progressJoin(ctx);
            Expression<Float> greatest = null;
            for (String field : PROGRESS_PERCENT_FIELDS) {
                Expression<Float> value = cb.coalesce(progress.get(field), cb.literal(0f));
                greatest = greatest == null ? value : greatestOf(cb, greatest, value);
            }
            return List.of(order(ctx, greatest));
        };
    }

    private static SortOrderBuilder<BookEntity> random() {
        return ctx -> List.of(order(ctx, randomOrderExpression(ctx.cb(), ctx.root().<Long>get("id"), ctx.randomSeed())));
    }

    static Expression<byte[]> randomOrderExpression(CriteriaBuilder cb, Expression<Long> id, Integer randomSeed) {
        int seed = randomSeed == null ? 0 : randomSeed;
        return cb.function("md5", byte[].class, cb.concat(id.cast(String.class), ":" + seed));
    }

    private static Expression<Float> greatestOf(CriteriaBuilder cb, Expression<Float> a, Expression<Float> b) {
        return cb.<Float>selectCase()
                .when(cb.greaterThanOrEqualTo(a, b), a)
                .otherwise(b);
    }

    // Empty values sort last either way. Grimmory gets this from a global Hibernate setting
    // (hibernate.order_by.default_null_ordering: last); Trove asks for it here, for the browse sorts only.
    private static Order order(SortContext<BookEntity> ctx, Expression<?> expression) {
        return ctx.descending() ? ctx.cb().desc(expression, Nulls.LAST) : ctx.cb().asc(expression, Nulls.LAST);
    }

    private static Join<?, ?> getSortJoin(From<?, ?> root, String name) {
        String alias = "sort_" + name;
        for (var join : root.getJoins()) {
            if (!alias.equals(join.getAlias())) {
                continue;
            }

            if (!name.equals(join.getAttribute().getName())) {
                continue;
            }

            if (!JoinType.LEFT.equals(join.getJoinType())) {
                continue;
            }

            return join;
        }

        Join<?, ?> join = root.join(name, JoinType.LEFT);
        join.alias(alias);
        return join;
    }

    private static Join<?, ?> metadataJoin(SortContext<BookEntity> ctx) {
        Root<BookEntity> root = ctx.root();
        return getSortJoin(root, "metadata");
    }

    private static Join<?, ?> progressJoin(SortContext<BookEntity> ctx) {
        Root<BookEntity> root = ctx.root();

        var join = getSortJoin(root, "userBookProgress");

        CriteriaBuilder cb = ctx.cb();
        Path<?> joinUserId = join.get("user").get("id");
        join.on(ctx.userId() != null ? cb.equal(joinUserId, ctx.userId()) : cb.disjunction());

        return join;
    }

    /**
     * The book's first book-format file, by id: the one the book list shows unless the library has
     * a format priority and the book has more than one format.
     */
    private static Join<?, ?> primaryFileJoin(SortContext<BookEntity> ctx) {
        Root<BookEntity> root = ctx.root();
        String alias = "sort_primaryFile";
        for (var join : root.getJoins()) {
            if (alias.equals(join.getAlias())) {
                return join;
            }
        }
        CriteriaBuilder cb = ctx.cb();
        Join<BookEntity, BookFileEntity> files = root.join("bookFiles", JoinType.LEFT);
        files.alias(alias);
        Subquery<Long> first = ctx.query().subquery(Long.class);
        Root<BookFileEntity> file = first.from(BookFileEntity.class);
        first.select(cb.min(file.<Long>get("id")))
                .where(cb.equal(file.get("book"), root), cb.isTrue(file.get("isBookFormat")));
        files.on(cb.equal(files.get("id"), first));
        return files;
    }

    private static Join<?, ?> authorJoin(SortContext<BookEntity> ctx) {
        var authors = (ListJoin<?, ?>) getSortJoin(metadataJoin(ctx), "authors");
        authors.on(ctx.cb().equal(authors.index(), 0));
        return authors;
    }
}
