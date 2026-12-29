package org.booklore.service;

import jakarta.persistence.criteria.*;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.GroupRule;
import org.booklore.model.dto.Rule;
import org.booklore.model.dto.RuleField;
import org.booklore.model.dto.RuleOperator;
import org.booklore.model.entity.*;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.ComicCreatorRole;
import org.booklore.model.enums.ReadStatus;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

@Slf4j
@Service
@AllArgsConstructor
public class BookRuleEvaluatorService {

    private final ObjectMapper objectMapper;

    private static final Set<RuleField> COMPOSITE_FIELDS = Set.of(
            RuleField.SERIES_STATUS, RuleField.SERIES_GAPS, RuleField.SERIES_POSITION
    );

    public Specification<BookEntity> toSpecification(GroupRule groupRule, Long userId) {
        return (root, query, cb) -> {
            // JOINs on multi-valued associations (authors, tags, shelves, etc.) can
            // produce duplicate rows — use DISTINCT so pagination counts and page
            // content reflect unique BookEntity results.
            query.distinct(true);

            // The user's own progress, joined on the user: filtering the joined rows by user afterwards
            // would drop every book that only other users have progress on.
            Join<BookEntity, UserBookProgressEntity> progressJoin = progressOf(root, cb, userId);

            return buildPredicate(groupRule, query, cb, root, progressJoin, userId);
        };
    }

    /**
     * The rules as "the book is one of the books the rules match", for queries that sort on other tables,
     * such as the browse API's. Matching through joins needs the DISTINCT above, and Postgres refuses
     * DISTINCT with an ORDER BY on columns the query doesn't select. A subquery needs neither.
     */
    public Specification<BookEntity> toMatchingIdsSpecification(GroupRule groupRule, Long userId) {
        return (root, query, cb) -> {
            Subquery<Long> matching = query.subquery(Long.class);
            Root<BookEntity> book = matching.from(BookEntity.class);
            Join<BookEntity, UserBookProgressEntity> progressJoin = progressOf(book, cb, userId);
            matching.select(book.get("id")).where(buildPredicate(groupRule, query, cb, book, progressJoin, userId));
            return root.get("id").in(matching);
        };
    }

    private static Join<BookEntity, UserBookProgressEntity> progressOf(From<?, BookEntity> book, CriteriaBuilder cb, Long userId) {
        Join<BookEntity, UserBookProgressEntity> progress = book.join("userBookProgress", JoinType.LEFT);
        progress.on(userId == null ? cb.disjunction() : cb.equal(progress.get("user").get("id"), userId));
        return progress;
    }

    private Predicate buildPredicate(GroupRule group, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin, Long userId) {
        if (group.getRules() == null || group.getRules().isEmpty()) {
            return cb.conjunction();
        }

        List<Predicate> predicates = new ArrayList<>();

        for (Object ruleObj : group.getRules()) {
            if (ruleObj == null) continue;

            Map<String, Object> ruleMap = objectMapper.convertValue(ruleObj, new TypeReference<>() {
            });
            String type = (String) ruleMap.get("type");

            if ("group".equals(type)) {
                GroupRule subGroup = objectMapper.convertValue(ruleObj, GroupRule.class);
                predicates.add(buildPredicate(subGroup, query, cb, root, progressJoin, userId));
            } else {
                try {
                    Rule rule = objectMapper.convertValue(ruleObj, Rule.class);
                    Predicate rulePredicate = buildRulePredicate(rule, query, cb, root, progressJoin, userId);
                    if (rulePredicate != null) {
                        predicates.add(rulePredicate);
                    }
                } catch (Exception e) {
                    // A rule that can't be built matches nothing: dropping it would widen the shelf,
                    // in the worst case to the whole library.
                    log.error("Failed to parse rule: {}, error: {}", ruleObj, e.getMessage(), e);
                    predicates.add(cb.disjunction());
                }
            }
        }

        if (predicates.isEmpty()) {
            return cb.conjunction();
        }

        return group.getJoin() == org.booklore.model.dto.JoinType.AND
                ? cb.and(predicates.toArray(new Predicate[0]))
                : cb.or(predicates.toArray(new Predicate[0]));
    }

    private Predicate buildRulePredicate(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin, Long userId) {
        if (rule.getField() == null || rule.getOperator() == null) return null;

        if (rule.getField() == RuleField.METADATA_PRESENCE) {
            return buildMetadataPresencePredicate(rule, query, cb, root, progressJoin);
        }

        if (COMPOSITE_FIELDS.contains(rule.getField())) {
            return buildCompositeFieldPredicate(rule, query, cb, root, progressJoin, userId);
        }

        return switch (rule.getOperator()) {
            case EQUALS -> buildEquals(rule, query, cb, root, progressJoin);
            case NOT_EQUALS -> buildNotEquals(rule, query, cb, root, progressJoin);
            case CONTAINS -> buildContains(rule, query, cb, root, progressJoin);
            case DOES_NOT_CONTAIN -> {
                Predicate notContains = cb.not(buildContains(rule, query, cb, root, progressJoin));
                if (rule.getField() == RuleField.READ_STATUS) {
                    yield cb.or(cb.isNull(progressJoin.get("readStatus")), notContains);
                }
                yield notContains;
            }
            case STARTS_WITH -> buildStartsWith(rule, query, cb, root, progressJoin);
            case ENDS_WITH -> buildEndsWith(rule, query, cb, root, progressJoin);
            case GREATER_THAN -> buildGreaterThan(rule, query, cb, root, progressJoin);
            case GREATER_THAN_EQUAL_TO -> buildGreaterThanEqual(rule, query, cb, root, progressJoin);
            case LESS_THAN -> buildLessThan(rule, query, cb, root, progressJoin);
            case LESS_THAN_EQUAL_TO -> buildLessThanEqual(rule, query, cb, root, progressJoin);
            case IN_BETWEEN -> buildInBetween(rule, query, cb, root, progressJoin);
            case IS_EMPTY -> buildIsEmpty(rule, query, cb, root, progressJoin);
            case IS_NOT_EMPTY -> cb.not(buildIsEmpty(rule, query, cb, root, progressJoin));
            case INCLUDES_ANY -> buildIncludesAny(rule, query, cb, root, progressJoin);
            case EXCLUDES_ALL -> buildExcludesAll(rule, query, cb, root, progressJoin);
            case INCLUDES_ALL -> buildIncludesAll(rule, query, cb, root, progressJoin);
            case WITHIN_LAST -> buildWithinLast(rule, query, cb, root, progressJoin);
            case OLDER_THAN -> buildOlderThan(rule, query, cb, root, progressJoin);
            case THIS_PERIOD -> buildThisPeriod(rule, query, cb, root, progressJoin);
        };
    }

    private Predicate buildWithinLast(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        Instant threshold = computeRelativeDateThreshold(rule);
        if (threshold == null) return cb.disjunction();

        if (rule.getField() == RuleField.PUBLISHED_DATE) {
            LocalDate ld = threshold.atZone(ZoneId.systemDefault()).toLocalDate();
            return cb.greaterThanOrEqualTo(field.as(LocalDate.class), ld);
        }
        return cb.greaterThanOrEqualTo(field.as(Instant.class), threshold);
    }

    private Predicate buildOlderThan(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        Instant threshold = computeRelativeDateThreshold(rule);
        if (threshold == null) return cb.disjunction();

        if (rule.getField() == RuleField.PUBLISHED_DATE) {
            LocalDate ld = threshold.atZone(ZoneId.systemDefault()).toLocalDate();
            return cb.lessThan(field.as(LocalDate.class), ld);
        }
        return cb.lessThan(field.as(Instant.class), threshold);
    }

    private Predicate buildThisPeriod(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        String period = rule.getValue() != null ? rule.getValue().toString().toLowerCase() : "year";
        LocalDate now = LocalDate.now();
        LocalDate start = switch (period) {
            case "week" -> now.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> now.withDayOfMonth(1);
            default -> now.withDayOfYear(1);
        };

        Instant startInstant = start.atStartOfDay(ZoneId.systemDefault()).toInstant();

        if (rule.getField() == RuleField.PUBLISHED_DATE) {
            return cb.greaterThanOrEqualTo(field.as(LocalDate.class), start);
        }
        return cb.greaterThanOrEqualTo(field.as(Instant.class), startInstant);
    }

    private Instant computeRelativeDateThreshold(Rule rule) {
        if (rule.getValue() == null) return null;
        int amount;
        try {
            amount = ((Number) rule.getValue()).intValue();
        } catch (ClassCastException e) {
            try {
                amount = Integer.parseInt(rule.getValue().toString());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        String unit = rule.getValueEnd() != null ? rule.getValueEnd().toString().toLowerCase() : "days";
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime threshold = switch (unit) {
            case "weeks" -> now.minusWeeks(amount);
            case "months" -> now.minusMonths(amount);
            case "years" -> now.minusYears(amount);
            default -> now.minusDays(amount);
        };
        return threshold.atZone(ZoneId.systemDefault()).toInstant();
    }

    private Predicate buildCompositeFieldPredicate(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin, Long userId) {
        boolean negate = rule.getOperator() == RuleOperator.NOT_EQUALS;
        String value = rule.getValue() != null ? rule.getValue().toString().toLowerCase() : "";
        Predicate hasSeries = cb.and(
                cb.isNotNull(root.get("metadata").get("seriesName")),
                cb.notEqual(cb.trim(root.get("metadata").get("seriesName").as(String.class)), "")
        );

        Predicate result = switch (rule.getField()) {
            case SERIES_STATUS -> buildSeriesStatusPredicate(value, query, cb, root, hasSeries, userId);
            case SERIES_GAPS -> buildSeriesGapsPredicate(value, query, cb, root, hasSeries);
            case SERIES_POSITION -> buildSeriesPositionPredicate(value, query, cb, root, progressJoin, hasSeries, userId);
            default -> cb.disjunction();
        };

        // Like the web app, a book that isn't in a series never matches, whichever way the rule is put.
        return negate ? cb.and(hasSeries, cb.not(result)) : result;
    }

    private Predicate buildMetadataPresencePredicate(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        boolean hasOperator = rule.getOperator() == RuleOperator.EQUALS;
        String metadataField = rule.getValue() != null ? rule.getValue().toString() : "";
        Predicate isPresent = buildFieldPresencePredicate(metadataField, query, cb, root, progressJoin);
        return hasOperator ? isPresent : cb.not(isPresent);
    }

    private Predicate buildFieldPresencePredicate(String metadataField, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return switch (metadataField) {
            // Cover image — stored as hash on BookEntity
            case "thumbnailUrl" -> cb.isNotNull(root.get("bookCoverHash"));

            // Personal rating — on progress join
            case "personalRating" -> cb.isNotNull(progressJoin.get("personalRating"));

            // Audiobook duration — on BookFileEntity
            case "audiobookDuration" -> {
                Subquery<Long> sub = query.subquery(Long.class);
                Root<BookFileEntity> subRoot = sub.from(BookFileEntity.class);
                sub.select(cb.literal(1L)).where(
                        cb.equal(subRoot.get("book").get("id"), root.get("id")),
                        cb.isNotNull(subRoot.get("durationSeconds"))
                );
                yield cb.exists(sub);
            }

            // Collection fields on BookMetadataEntity
            case "authors" -> collectionPresence(query, cb, root, "authors");
            case "categories" -> collectionPresence(query, cb, root, "categories");
            case "moods" -> collectionPresence(query, cb, root, "moods");
            case "tags" -> collectionPresence(query, cb, root, "tags");

            // Comic collection fields
            case "comicCharacters" -> comicCollectionPresence(query, cb, root, "characters");
            case "comicTeams" -> comicCollectionPresence(query, cb, root, "teams");
            case "comicLocations" -> comicCollectionPresence(query, cb, root, "locations");

            // Comic creator role fields
            case "comicPencillers" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.PENCILLER);
            case "comicInkers" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.INKER);
            case "comicColorists" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.COLORIST);
            case "comicLetterers" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.LETTERER);
            case "comicCoverArtists" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.COVER_ARTIST);
            case "comicEditors" -> comicCreatorPresence(query, cb, root, ComicCreatorRole.EDITOR);

            // String fields on BookMetadataEntity
            case "title", "subtitle", "description", "publisher", "language", "seriesName",
                 "isbn13", "isbn10", "asin", "contentRating", "narrator",
                 "goodreadsId", "hardcoverId", "googleId", "audibleId",
                 "lubimyczytacId", "ranobedbId", "comicvineId", "applebooksId", "smashwordsId" ->
                    stringPresence(cb, root.get("metadata").get(metadataField));

            // Numeric/date/boolean fields on BookMetadataEntity
            case "pageCount", "seriesNumber", "seriesTotal", "ageRating", "publishedDate", "abridged", "boxSet",
                 "amazonRating", "goodreadsRating", "hardcoverRating", "ranobedbRating", "applebooksRating", "smashwordsRating",
                 "lubimyczytacRating", "audibleRating",
                 "amazonReviewCount", "goodreadsReviewCount", "hardcoverReviewCount", "audibleReviewCount", "applebooksReviewCount", "smashwordsReviewCount" ->
                    cb.isNotNull(root.get("metadata").get(metadataField));

            default -> cb.disjunction();
        };
    }

    private Predicate stringPresence(CriteriaBuilder cb, Expression<?> field) {
        return cb.and(cb.isNotNull(field), cb.notEqual(cb.trim(field.as(String.class)), ""));
    }

    private Predicate collectionPresence(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, String collectionName) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        Join<Object, Object> metadataJoin = subRoot.join("metadata", JoinType.INNER);
        metadataJoin.join(collectionName, JoinType.INNER);
        sub.select(cb.literal(1L)).where(cb.equal(subRoot.get("id"), root.get("id")));
        return cb.exists(sub);
    }

    private Predicate comicCollectionPresence(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, String collectionName) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        Join<Object, Object> metadataJoin = subRoot.join("metadata", JoinType.INNER);
        Join<Object, Object> comicJoin = metadataJoin.join("comicMetadata", JoinType.INNER);
        comicJoin.join(collectionName, JoinType.INNER);
        sub.select(cb.literal(1L)).where(cb.equal(subRoot.get("id"), root.get("id")));
        return cb.exists(sub);
    }

    private Predicate comicCreatorPresence(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, ComicCreatorRole role) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<ComicCreatorMappingEntity> subRoot = sub.from(ComicCreatorMappingEntity.class);
        sub.select(cb.literal(1L)).where(
                cb.equal(subRoot.get("comicMetadata").get("bookId"), root.get("id")),
                cb.equal(subRoot.get("role"), role)
        );
        return cb.exists(sub);
    }

    private Predicate buildSeriesStatusPredicate(String value, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Predicate hasSeries, Long userId) {
        Predicate condition = switch (value) {
            case "reading" -> seriesHasReadStatus(query, cb, root, userId, List.of("READING", "RE_READING"));
            case "not_started" -> cb.not(seriesHasReadStatus(query, cb, root, userId, List.of("READ", "READING", "RE_READING", "PARTIALLY_READ")));
            case "fully_read" -> seriesAllRead(query, cb, root, userId);
            case "completed" -> seriesOwnsLastBook(query, cb, root);
            case "ongoing" -> cb.and(seriesHasTotal(query, cb, root), cb.not(seriesOwnsLastBook(query, cb, root)));
            default -> cb.disjunction();
        };
        return cb.and(hasSeries, condition);
    }

    private Predicate seriesHasReadStatus(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Long userId, List<String> statuses) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        Join<Object, Object> subProgress = subRoot.join("userBookProgress", JoinType.INNER);

        sub.select(cb.literal(1L)).where(
                sameSeries(cb, subRoot, root),
                cb.equal(subProgress.get("user").get("id"), userId),
                subProgress.get("readStatus").as(String.class).in(statuses)
        );
        return cb.exists(sub);
    }

    private Predicate seriesAllRead(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Long userId) {
        // No book of the series that this user hasn't marked READ. The book itself is one of them, so a
        // series with books nobody has opened doesn't count as read.
        Subquery<Long> notReadSub = query.subquery(Long.class);
        Root<BookEntity> nrRoot = notReadSub.from(BookEntity.class);
        Subquery<Long> readSub = notReadSub.subquery(Long.class);
        Root<UserBookProgressEntity> read = readSub.from(UserBookProgressEntity.class);
        readSub.select(cb.literal(1L)).where(
                cb.equal(read.get("book").get("id"), nrRoot.get("id")),
                cb.equal(read.get("user").get("id"), userId),
                cb.equal(read.get("readStatus"), ReadStatus.READ)
        );
        notReadSub.select(cb.literal(1L)).where(
                sameSeries(cb, nrRoot, root),
                cb.not(cb.exists(readSub))
        );
        return cb.not(cb.exists(notReadSub));
    }

    private Predicate seriesOwnsLastBook(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Integer> totalSub = query.subquery(Integer.class);
        Root<BookEntity> totalRoot = totalSub.from(BookEntity.class);
        totalSub.select(cb.max(totalRoot.get("metadata").get("seriesTotal"))).where(
                sameSeries(cb, totalRoot, root),
                cb.isNotNull(totalRoot.get("metadata").get("seriesTotal"))
        );

        Subquery<Long> existsSub = query.subquery(Long.class);
        Root<BookEntity> subRoot = existsSub.from(BookEntity.class);
        existsSub.select(cb.literal(1L)).where(
                sameSeries(cb, subRoot, root),
                cb.equal(
                        cb.function("FLOOR", Integer.class, subRoot.get("metadata").get("seriesNumber")),
                        totalSub
                )
        );
        return cb.exists(existsSub);
    }

    /** Another book of the same series: same series name, not deleted. */
    private static Predicate sameSeries(CriteriaBuilder cb, Root<BookEntity> other, Root<BookEntity> root) {
        return cb.and(
                cb.equal(other.get("metadata").get("seriesName"), root.get("metadata").get("seriesName")),
                cb.or(cb.isNull(other.get("deleted")), cb.isFalse(other.get("deleted")))
        );
    }

    private Predicate seriesHasNumberedBook(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        sub.select(cb.literal(1L)).where(
                sameSeries(cb, subRoot, root),
                cb.isNotNull(subRoot.get("metadata").get("seriesNumber"))
        );
        return cb.exists(sub);
    }

    private Predicate seriesHasTotal(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        sub.select(cb.literal(1L)).where(
                sameSeries(cb, subRoot, root),
                cb.isNotNull(subRoot.get("metadata").get("seriesTotal"))
        );
        return cb.exists(sub);
    }

    private Predicate buildSeriesGapsPredicate(String value, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Predicate hasSeries) {
        Predicate condition = switch (value) {
            case "any_gap" -> seriesHasAnyGap(query, cb, root);
            case "missing_first" -> seriesMissingFirst(query, cb, root);
            case "missing_latest" -> cb.and(seriesHasTotal(query, cb, root), cb.not(seriesOwnsLastBook(query, cb, root)));
            case "duplicate_number" -> seriesHasDuplicateNumber(query, cb, root);
            default -> cb.disjunction();
        };
        return cb.and(hasSeries, seriesHasNumberedBook(query, cb, root), condition);
    }

    private Predicate seriesHasAnyGap(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> countSub = query.subquery(Long.class);
        Root<BookEntity> cRoot = countSub.from(BookEntity.class);
        countSub.select(cb.countDistinct(cb.function("FLOOR", Integer.class, cRoot.get("metadata").get("seriesNumber")))).where(
                sameSeries(cb, cRoot, root),
                cb.isNotNull(cRoot.get("metadata").get("seriesNumber"))
        );

        Subquery<Integer> maxSub = query.subquery(Integer.class);
        Root<BookEntity> mRoot = maxSub.from(BookEntity.class);
        maxSub.select(cb.max(cb.function("FLOOR", Integer.class, mRoot.get("metadata").get("seriesNumber")))).where(
                sameSeries(cb, mRoot, root),
                cb.isNotNull(mRoot.get("metadata").get("seriesNumber"))
        );

        return cb.lt(countSub, maxSub.as(Long.class));
    }

    private Predicate seriesMissingFirst(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<BookEntity> subRoot = sub.from(BookEntity.class);
        sub.select(cb.literal(1L)).where(
                sameSeries(cb, subRoot, root),
                cb.equal(cb.function("FLOOR", Integer.class, subRoot.get("metadata").get("seriesNumber")), 1)
        );
        return cb.not(cb.exists(sub));
    }

    private Predicate seriesHasDuplicateNumber(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> totalSub = query.subquery(Long.class);
        Root<BookEntity> tRoot = totalSub.from(BookEntity.class);
        totalSub.select(cb.count(tRoot)).where(
                sameSeries(cb, tRoot, root),
                cb.isNotNull(tRoot.get("metadata").get("seriesNumber"))
        );

        Subquery<Long> distinctSub = query.subquery(Long.class);
        Root<BookEntity> dRoot = distinctSub.from(BookEntity.class);
        distinctSub.select(cb.countDistinct(dRoot.get("metadata").get("seriesNumber"))).where(
                sameSeries(cb, dRoot, root),
                cb.isNotNull(dRoot.get("metadata").get("seriesNumber"))
        );

        return cb.gt(totalSub, distinctSub);
    }

    private Predicate buildSeriesPositionPredicate(String value, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin, Predicate hasSeries, Long userId) {
        Predicate hasNumber = cb.isNotNull(root.get("metadata").get("seriesNumber"));
        Predicate condition = switch (value) {
            case "next_unread" -> isNextUnread(query, cb, root, progressJoin, userId);
            case "first_in_series" -> isFirstInSeries(query, cb, root);
            case "last_in_series" -> isLastInSeries(query, cb, root);
            default -> cb.disjunction();
        };
        return cb.and(hasSeries, hasNumber, condition);
    }

    private Predicate isFirstInSeries(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Float> minSub = query.subquery(Float.class);
        Root<BookEntity> mRoot = minSub.from(BookEntity.class);
        minSub.select(cb.min(mRoot.get("metadata").get("seriesNumber"))).where(
                sameSeries(cb, mRoot, root),
                cb.isNotNull(mRoot.get("metadata").get("seriesNumber"))
        );
        return cb.equal(root.get("metadata").get("seriesNumber"), minSub);
    }

    private Predicate isLastInSeries(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Float> maxSub = query.subquery(Float.class);
        Root<BookEntity> mRoot = maxSub.from(BookEntity.class);
        maxSub.select(cb.max(mRoot.get("metadata").get("seriesNumber"))).where(
                sameSeries(cb, mRoot, root),
                cb.isNotNull(mRoot.get("metadata").get("seriesNumber"))
        );
        return cb.equal(root.get("metadata").get("seriesNumber"), maxSub);
    }

    private Predicate isNextUnread(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin, Long userId) {
        Predicate notRead = cb.or(
                cb.isNull(progressJoin.get("readStatus")),
                cb.notEqual(progressJoin.get("readStatus").as(String.class), "READ")
        );

        Subquery<Long> lowerUnreadSub = query.subquery(Long.class);
        Root<BookEntity> luRoot = lowerUnreadSub.from(BookEntity.class);
        Join<BookEntity, UserBookProgressEntity> luProgress = progressOf(luRoot, cb, userId);
        lowerUnreadSub.select(cb.literal(1L)).where(
                sameSeries(cb, luRoot, root),
                cb.isNotNull(luRoot.get("metadata").get("seriesNumber")),
                cb.lt(luRoot.get("metadata").get("seriesNumber"), root.get("metadata").get("seriesNumber")),
                cb.or(
                        cb.isNull(luProgress.get("readStatus")),
                        cb.notEqual(luProgress.get("readStatus").as(String.class), "READ")
                )
        );
        Predicate noLowerUnread = cb.not(cb.exists(lowerUnreadSub));

        Subquery<Long> priorReadSub = query.subquery(Long.class);
        Root<BookEntity> prRoot = priorReadSub.from(BookEntity.class);
        Join<Object, Object> prProgress = prRoot.join("userBookProgress", JoinType.INNER);
        priorReadSub.select(cb.literal(1L)).where(
                sameSeries(cb, prRoot, root),
                cb.isNotNull(prRoot.get("metadata").get("seriesNumber")),
                cb.lt(prRoot.get("metadata").get("seriesNumber"), root.get("metadata").get("seriesNumber")),
                cb.equal(prProgress.get("user").get("id"), userId),
                cb.equal(prProgress.get("readStatus").as(String.class), "READ")
        );
        Predicate hasPriorRead = cb.exists(priorReadSub);

        return cb.and(notRead, noLowerUnread, hasPriorRead);
    }

    private Predicate buildEquals(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        List<String> ruleList = toStringList(rule.getValue());

        if (isArrayField(rule.getField())) {
            return buildArrayFieldPredicate(rule.getField(), ruleList, query, cb, root, false);
        }

        if (rule.getField() == RuleField.READ_STATUS) {
            return readStatusIn(cb, progressJoin, ruleList);
        }

        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        Object value = normalizeValue(rule.getValue(), rule.getField());
        if (value == null) return cb.disjunction();

        if (value instanceof Boolean) {
            return cb.equal(field, value);
        } else if (value instanceof LocalDate) {
            return cb.equal(field, value);
        } else if (value instanceof LocalDateTime) {
            return cb.equal(field, value);
        } else if (value instanceof Instant) {
            return cb.equal(field, value);
        } else if (value instanceof Number) {
            return cb.equal(field, value);
        }
        return cb.equal(cb.lower(text(field)), value.toString().toLowerCase());
    }

    /**
     * Read status is one of these. A book is UNSET for this user when there's no progress for it, when
     * the progress has no status, or when it was set back to UNSET, as the book list shows it.
     */
    private Predicate readStatusIn(CriteriaBuilder cb, Join<BookEntity, UserBookProgressEntity> progressJoin, List<String> values) {
        Path<ReadStatus> status = progressJoin.get("readStatus");
        Set<ReadStatus> statuses = EnumSet.noneOf(ReadStatus.class);
        for (String value : values) {
            try {
                statuses.add(ReadStatus.valueOf(value.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // an unknown status matches no book
            }
        }
        if (statuses.isEmpty()) return cb.disjunction();
        // Never unknown, so "not one of these" includes the books without a status.
        Predicate in = status.in(statuses);
        return statuses.contains(ReadStatus.UNSET) ? cb.or(cb.isNull(status), in) : cb.and(cb.isNotNull(status), in);
    }

    /** The field as text; numbers, dates and enums are cast, since lower() and like need text in Postgres. */
    @SuppressWarnings("unchecked")
    private static Expression<String> text(Expression<?> field) {
        return String.class.equals(field.getJavaType()) ? (Expression<String>) field : field.cast(String.class);
    }

    private Predicate buildNotEquals(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        if (rule.getField() == RuleField.READ_STATUS) {
            return cb.not(readStatusIn(cb, progressJoin, toStringList(rule.getValue())));
        }
        return cb.not(buildEquals(rule, query, cb, root, progressJoin));
    }

    private Predicate buildContains(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        String ruleVal = rule.getValue().toString().toLowerCase();
        return buildStringPredicate(rule.getField(), query, root, progressJoin, cb,
                nameField -> cb.like(cb.lower(nameField), "%" + escapeLike(ruleVal) + "%"));
    }

    private Predicate buildStartsWith(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        String ruleVal = rule.getValue().toString().toLowerCase();
        return buildStringPredicate(rule.getField(), query, root, progressJoin, cb,
                nameField -> cb.like(cb.lower(nameField), escapeLike(ruleVal) + "%"));
    }

    private Predicate buildEndsWith(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        String ruleVal = rule.getValue().toString().toLowerCase();
        return buildStringPredicate(rule.getField(), query, root, progressJoin, cb,
                nameField -> cb.like(cb.lower(nameField), "%" + escapeLike(ruleVal)));
    }

    private Predicate buildStringPredicate(RuleField field, CriteriaQuery<?> query, Root<BookEntity> root,
                                           Join<BookEntity, UserBookProgressEntity> progressJoin,
                                           CriteriaBuilder cb,
                                           java.util.function.Function<Expression<String>, Predicate> predicateBuilder) {
        if (isArrayField(field)) {
            Subquery<Long> subquery = query.subquery(Long.class);
            Root<BookEntity> subRoot = subquery.from(BookEntity.class);
            Join<?, ?> arrayJoin = createArrayFieldJoin(field, subRoot, cb);
            Expression<String> nameField = getArrayFieldNameExpression(field, arrayJoin);
            subquery.select(cb.literal(1L)).where(
                    cb.equal(subRoot.get("id"), root.get("id")),
                    predicateBuilder.apply(nameField)
            );
            return cb.exists(subquery);
        }

        Expression<?> fieldExpr = getFieldExpression(field, query, cb, root, progressJoin);
        if (fieldExpr == null) return cb.disjunction();

        return predicateBuilder.apply(text(fieldExpr));
    }

    private Predicate buildGreaterThan(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return buildComparisonPredicate(rule, query, cb, root, progressJoin,
                (field, dateValue) -> cb.greaterThan(field.as(LocalDateTime.class), dateValue),
                (field, localDateValue) -> cb.greaterThan(field.as(LocalDate.class), localDateValue),
                (field, instantValue) -> cb.greaterThan(field.as(Instant.class), instantValue),
                (field, numValue) -> cb.gt(toNumericExpression(field), numValue));
    }

    private Predicate buildGreaterThanEqual(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return buildComparisonPredicate(rule, query, cb, root, progressJoin,
                (field, dateValue) -> cb.greaterThanOrEqualTo(field.as(LocalDateTime.class), dateValue),
                (field, localDateValue) -> cb.greaterThanOrEqualTo(field.as(LocalDate.class), localDateValue),
                (field, instantValue) -> cb.greaterThanOrEqualTo(field.as(Instant.class), instantValue),
                (field, numValue) -> cb.ge(toNumericExpression(field), numValue));
    }

    private Predicate buildLessThan(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return buildComparisonPredicate(rule, query, cb, root, progressJoin,
                (field, dateValue) -> cb.lessThan(field.as(LocalDateTime.class), dateValue),
                (field, localDateValue) -> cb.lessThan(field.as(LocalDate.class), localDateValue),
                (field, instantValue) -> cb.lessThan(field.as(Instant.class), instantValue),
                (field, numValue) -> cb.lt(toNumericExpression(field), numValue));
    }

    private Predicate buildLessThanEqual(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return buildComparisonPredicate(rule, query, cb, root, progressJoin,
                (field, dateValue) -> cb.lessThanOrEqualTo(field.as(LocalDateTime.class), dateValue),
                (field, localDateValue) -> cb.lessThanOrEqualTo(field.as(LocalDate.class), localDateValue),
                (field, instantValue) -> cb.lessThanOrEqualTo(field.as(Instant.class), instantValue),
                (field, numValue) -> cb.le(toNumericExpression(field), numValue));
    }

    private Predicate buildComparisonPredicate(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root,
                                               Join<BookEntity, UserBookProgressEntity> progressJoin,
                                               BiFunction<Expression<?>, LocalDateTime, Predicate> dateTimeComparator,
                                               BiFunction<Expression<?>, LocalDate, Predicate> dateComparator,
                                               BiFunction<Expression<?>, Instant, Predicate> instantComparator,
                                               BiFunction<Expression<?>, Double, Predicate> numberComparator) {
        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        Object value = normalizeValue(rule.getValue(), rule.getField());

        if (value instanceof LocalDate) {
            return dateComparator.apply(field, (LocalDate) value);
        }
        if (value instanceof LocalDateTime) {
            return dateTimeComparator.apply(field, (LocalDateTime) value);
        }
        if (value instanceof Instant) {
            return instantComparator.apply(field, (Instant) value);
        }
        if (!(value instanceof Number)) return cb.disjunction();
        return numberComparator.apply(field, ((Number) value).doubleValue());
    }

    private Predicate buildInBetween(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        Object start = normalizeValue(rule.getValueStart(), rule.getField());
        Object end = normalizeValue(rule.getValueEnd(), rule.getField());

        if (start == null || end == null) return cb.disjunction();

        if (start instanceof LocalDate && end instanceof LocalDate) {
            return cb.between(field.as(LocalDate.class), (LocalDate) start, (LocalDate) end);
        }

        if (start instanceof LocalDateTime && end instanceof LocalDateTime) {
            return cb.between(field.as(LocalDateTime.class), (LocalDateTime) start, (LocalDateTime) end);
        }

        if (start instanceof Instant && end instanceof Instant) {
            return cb.between(field.as(Instant.class), (Instant) start, (Instant) end);
        }

        if (!(start instanceof Number) || !(end instanceof Number)) {
            return cb.disjunction();
        }

        @SuppressWarnings("unchecked")
        Expression<Double> numField = (Expression<Double>) (Expression<?>) field;
        return cb.between(numField, ((Number) start).doubleValue(), ((Number) end).doubleValue());
    }

    private Predicate buildIsEmpty(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        if (isArrayField(rule.getField())) {
            Subquery<Long> subquery = query.subquery(Long.class);
            Root<BookEntity> subRoot = subquery.from(BookEntity.class);

            createArrayFieldJoin(rule.getField(), subRoot, cb);
            subquery.select(cb.literal(1L)).where(cb.equal(subRoot.get("id"), root.get("id")));

            return cb.not(cb.exists(subquery));
        }

        // The web app: read status is empty when there's no progress; a status of UNSET isn't empty.
        if (rule.getField() == RuleField.READ_STATUS) {
            return cb.isNull(progressJoin.get("id"));
        }

        Expression<?> field = getFieldExpression(rule.getField(), query, cb, root, progressJoin);
        if (field == null) return cb.disjunction();

        if (String.class.equals(field.getJavaType())) {
            return cb.or(cb.isNull(field), cb.equal(cb.trim(text(field)), ""));
        }
        return cb.isNull(field);
    }

    private Predicate buildIncludesAny(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        List<String> ruleList = toStringList(rule.getValue());

        if (isArrayField(rule.getField())) {
            return buildArrayFieldPredicate(rule.getField(), ruleList, query, cb, root, false);
        }

        return buildFieldInPredicate(rule.getField(), field -> field, ruleList, query, cb, root, progressJoin);
    }

    private Predicate buildExcludesAll(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        List<String> ruleList = toStringList(rule.getValue());

        if (isArrayField(rule.getField())) {
            return cb.not(buildArrayFieldPredicate(rule.getField(), ruleList, query, cb, root, false));
        }

        if (rule.getField() == RuleField.READ_STATUS) {
            return cb.not(readStatusIn(cb, progressJoin, ruleList));
        }
        return cb.not(buildFieldInPredicate(rule.getField(), field -> field, ruleList, query, cb, root, progressJoin));
    }

    private Predicate buildIncludesAll(Rule rule, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        List<String> ruleList = toStringList(rule.getValue());

        if (isArrayField(rule.getField())) {
            return buildArrayFieldPredicate(rule.getField(), ruleList, query, cb, root, true);
        }

        return buildFieldInPredicate(rule.getField(), field -> field, ruleList, query, cb, root, progressJoin);
    }

    private Predicate buildFieldInPredicate(RuleField ruleField,
                                            java.util.function.Function<Expression<?>, Expression<?>> fieldTransformer,
                                            List<String> ruleList,
                                            CriteriaQuery<?> query,
                                            CriteriaBuilder cb,
                                            Root<BookEntity> root,
                                            Join<BookEntity, UserBookProgressEntity> progressJoin) {
        if (ruleField == RuleField.READ_STATUS) {
            return readStatusIn(cb, progressJoin, ruleList);
        }

        Expression<?> field = fieldTransformer.apply(getFieldExpression(ruleField, query, cb, root, progressJoin));
        if (field == null) return cb.disjunction();
        if (ruleList.isEmpty()) return cb.disjunction();

        List<String> lowerList = ruleList.stream().map(String::toLowerCase).collect(Collectors.toList());
        return cb.lower(text(field)).in(lowerList);
    }

    private Expression<?> getFieldExpression(RuleField field, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, Join<BookEntity, UserBookProgressEntity> progressJoin) {
        return switch (field) {
            case LIBRARY -> root.get("library").get("id");
            case SHELF -> null;
            case READ_STATUS -> progressJoin.get("readStatus");
            case DATE_FINISHED -> progressJoin.get("dateFinished");
            case LAST_READ_TIME -> progressJoin.get("lastReadTime");
            case PERSONAL_RATING -> progressJoin.get("personalRating");
            case FILE_SIZE -> primaryFileSize(query, cb, root);
            case METADATA_SCORE -> root.get("metadataMatchScore");
            case TITLE -> root.get("metadata").get("title");
            case SUBTITLE -> root.get("metadata").get("subtitle");
            case PUBLISHER -> root.get("metadata").get("publisher");
            case PUBLISHED_DATE -> root.get("metadata").get("publishedDate");
            case PAGE_COUNT -> root.get("metadata").get("pageCount");
            case LANGUAGE -> root.get("metadata").get("language");
            case SERIES_NAME -> root.get("metadata").get("seriesName");
            case SERIES_NUMBER -> root.get("metadata").get("seriesNumber");
            case SERIES_TOTAL -> root.get("metadata").get("seriesTotal");
            case ISBN13 -> root.get("metadata").get("isbn13");
            case ISBN10 -> root.get("metadata").get("isbn10");
            case AMAZON_RATING -> root.get("metadata").get("amazonRating");
            case AMAZON_REVIEW_COUNT -> root.get("metadata").get("amazonReviewCount");
            case GOODREADS_RATING -> root.get("metadata").get("goodreadsRating");
            case GOODREADS_REVIEW_COUNT -> root.get("metadata").get("goodreadsReviewCount");
            case HARDCOVER_RATING -> root.get("metadata").get("hardcoverRating");
            case HARDCOVER_REVIEW_COUNT -> root.get("metadata").get("hardcoverReviewCount");
            case RANOBEDB_RATING -> root.get("metadata").get("ranobedbRating");
            case APPLEBOOKS_RATING -> root.get("metadata").get("applebooksRating");
            case SMASHWORDS_RATING -> root.get("metadata").get("smashwordsRating");
            case AGE_RATING -> root.get("metadata").get("ageRating");
            case CONTENT_RATING -> root.get("metadata").get("contentRating");
            case ADDED_ON -> root.get("addedOn");
            case LUBIMYCZYTAC_RATING -> root.get("metadata").get("lubimyczytacRating");
            case DESCRIPTION -> root.get("metadata").get("description");
            case NARRATOR -> root.get("metadata").get("narrator");
            case AUDIBLE_RATING -> root.get("metadata").get("audibleRating");
            case AUDIBLE_REVIEW_COUNT -> root.get("metadata").get("audibleReviewCount");
            case APPLEBOOKS_REVIEW_COUNT -> root.get("metadata").get("applebooksReviewCount");
            case SMASHWORDS_REVIEW_COUNT -> root.get("metadata").get("smashwordsReviewCount");
            case ABRIDGED -> root.get("metadata").get("abridged");
            case BOX_SET -> root.get("metadata").get("boxSet");
            case AUDIOBOOK_DURATION -> root.join("bookFiles", JoinType.LEFT).get("durationSeconds");
            case AUDIOBOOK_CODEC -> root.join("bookFiles", JoinType.LEFT).get("codec");
            case AUDIOBOOK_CHAPTER_COUNT -> root.join("bookFiles", JoinType.LEFT).get("chapterCount");
            case AUDIOBOOK_BITRATE -> root.join("bookFiles", JoinType.LEFT).get("bitrate");
            case IS_PHYSICAL -> root.get("isPhysical");
            case READING_PROGRESS -> {
                Expression<Float> koreader = cb.coalesce(progressJoin.get("koreaderProgressPercent"), 0f);
                Expression<Float> kobo = cb.coalesce(progressJoin.get("koboProgressPercent"), 0f);
                Expression<Float> pdf = cb.coalesce(progressJoin.get("pdfProgressPercent"), 0f);
                Expression<Float> epub = cb.coalesce(progressJoin.get("epubProgressPercent"), 0f);
                Expression<Float> cbx = cb.coalesce(progressJoin.get("cbxProgressPercent"), 0f);
                yield cb.function("GREATEST", Float.class, koreader, kobo, pdf, epub, cbx);
            }
            default -> null;
        };
    }

    /**
     * The size of the book's first book-format file, the file the book list, its size filter and its
     * size sort use. A subquery, so it adds no rows.
     */
    private static Expression<Long> primaryFileSize(CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root) {
        Subquery<Long> size = query.subquery(Long.class);
        Root<BookFileEntity> file = size.from(BookFileEntity.class);
        Subquery<Long> earlier = size.subquery(Long.class);
        Root<BookFileEntity> earlierFile = earlier.from(BookFileEntity.class);
        earlier.select(cb.literal(1L)).where(
                cb.equal(earlierFile.get("book").get("id"), root.get("id")),
                cb.isTrue(earlierFile.get("isBookFormat")),
                cb.lessThan(earlierFile.get("id"), file.get("id")));
        size.select(file.get("fileSizeKb")).where(
                cb.equal(file.get("book").get("id"), root.get("id")),
                cb.isTrue(file.get("isBookFormat")),
                cb.not(cb.exists(earlier)));
        return size;
    }

    /** Fields a book has several of. File type is one: a book matches by any of its book-format files. */
    private boolean isArrayField(RuleField field) {
        return field == RuleField.AUTHORS || field == RuleField.CATEGORIES ||
                field == RuleField.MOODS || field == RuleField.TAGS ||
                field == RuleField.GENRE || field == RuleField.SHELF || field == RuleField.FILE_TYPE;
    }

    private Join<?, ?> createArrayFieldJoin(RuleField field, Root<BookEntity> root, CriteriaBuilder cb) {
        if (field == RuleField.SHELF) {
            return root.join("shelves", JoinType.INNER);
        }
        if (field == RuleField.FILE_TYPE) {
            Join<BookEntity, BookFileEntity> files = root.join("bookFiles", JoinType.INNER);
            files.on(cb.isTrue(files.get("isBookFormat")));
            return files;
        }
        Join<Object, Object> metadataJoin = root.join("metadata", JoinType.INNER);
        return joinArrayField(field, metadataJoin);
    }

    private Expression<String> getArrayFieldNameExpression(RuleField field, Join<?, ?> arrayJoin) {
        if (field == RuleField.SHELF) {
            return arrayJoin.get("id").cast(String.class);
        }
        if (field == RuleField.FILE_TYPE) {
            return arrayJoin.get("bookType").cast(String.class);
        }
        return arrayJoin.get("name");
    }

    /** A file type as the rule gives it (an extension, or a type name), as the book file type it means. */
    private static String fileTypeName(String value) {
        String lower = value.trim().toLowerCase(Locale.ROOT);
        for (BookFileType type : BookFileType.values()) {
            if (type.name().equalsIgnoreCase(lower) || type.getExtensions().contains(lower)) {
                return type.name().toLowerCase(Locale.ROOT);
            }
        }
        return lower;
    }

    private Join<?, ?> joinArrayField(RuleField field, Join<Object, Object> metadataJoin) {
        return switch (field) {
            case AUTHORS -> metadataJoin.join("authors", JoinType.INNER);
            case CATEGORIES -> metadataJoin.join("categories", JoinType.INNER);
            case MOODS -> metadataJoin.join("moods", JoinType.INNER);
            case TAGS -> metadataJoin.join("tags", JoinType.INNER);
            case GENRE -> metadataJoin.join("categories", JoinType.INNER);
            default -> throw new IllegalArgumentException("Not an array field: " + field);
        };
    }

    private Predicate buildArrayFieldPredicate(RuleField field, List<String> ruleValues, CriteriaQuery<?> query, CriteriaBuilder cb, Root<BookEntity> root, boolean includesAll) {
        List<String> values = field == RuleField.FILE_TYPE
                ? ruleValues.stream().map(BookRuleEvaluatorService::fileTypeName).toList()
                : ruleValues;
        if (values.isEmpty()) {
            // As in the web app: "includes all of" nothing is true, "includes any of" nothing is false.
            return includesAll ? cb.conjunction() : cb.disjunction();
        }
        if (includesAll) {
            List<Predicate> predicates = values.stream()
                    .map(value -> {
                        Subquery<Long> subquery = query.subquery(Long.class);
                        Root<BookEntity> subRoot = subquery.from(BookEntity.class);
                        Join<?, ?> arrayJoin = createArrayFieldJoin(field, subRoot, cb);
                        Expression<String> nameField = getArrayFieldNameExpression(field, arrayJoin);
                        subquery.select(cb.literal(1L)).where(
                                cb.equal(subRoot.get("id"), root.get("id")),
                                cb.equal(cb.lower(nameField), value.toLowerCase())
                        );
                        return cb.exists(subquery);
                    })
                    .toList();

            return cb.and(predicates.toArray(new Predicate[0]));
        } else {
            Subquery<Long> subquery = query.subquery(Long.class);
            Root<BookEntity> subRoot = subquery.from(BookEntity.class);
            Join<?, ?> arrayJoin = createArrayFieldJoin(field, subRoot, cb);
            Expression<String> nameField = getArrayFieldNameExpression(field, arrayJoin);

            List<String> lowerValues = values.stream()
                    .map(String::toLowerCase)
                    .collect(Collectors.toList());

            subquery.select(cb.literal(1L)).where(
                    cb.equal(subRoot.get("id"), root.get("id")),
                    cb.lower(nameField).in(lowerValues)
            );
            return cb.exists(subquery);
        }
    }

    private Object normalizeValue(Object value, RuleField field) {
        if (value == null) return null;

        if (field == RuleField.PUBLISHED_DATE) {
            LocalDateTime parsed = parseDate(value);
            return parsed != null ? parsed.toLocalDate() : null;
        }

        if (field == RuleField.DATE_FINISHED || field == RuleField.LAST_READ_TIME || field == RuleField.ADDED_ON) {
            LocalDateTime parsed = parseDate(value);
            if (parsed != null) {
                return parsed.atZone(ZoneId.systemDefault()).toInstant();
            }
            return null;
        }

        if (field == RuleField.READ_STATUS) {
            return value.toString();
        }

        if (field == RuleField.ABRIDGED || field == RuleField.BOX_SET || field == RuleField.IS_PHYSICAL) {
            return Boolean.valueOf(value.toString());
        }

        if (value instanceof Number) {
            return value;
        }

        if (isNumericField(field)) {
            try {
                return Double.parseDouble(value.toString());
            } catch (NumberFormatException ignored) {
            }
        }

        return value.toString().toLowerCase();
    }

    private LocalDateTime parseDate(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime) return (LocalDateTime) value;

        try {
            return LocalDateTime.parse(value.toString(), DateTimeFormatter.ISO_DATE_TIME);
        } catch (Exception e) {
            try {
                return LocalDate.parse(value.toString()).atStartOfDay();
            } catch (Exception ex) {
                return null;
            }
        }
    }

    private List<String> toStringList(Object value) {
        if (value == null) return Collections.emptyList();
        if (value instanceof List) {
            return ((Collection<?>) value).stream()
                    .map(Object::toString)
                    .collect(Collectors.toList());
        }

        return Collections.singletonList(value.toString());
    }

    private static final Set<RuleField> NUMERIC_FIELDS = Set.of(
            RuleField.METADATA_SCORE, RuleField.FILE_SIZE, RuleField.PAGE_COUNT,
            RuleField.SERIES_NUMBER, RuleField.SERIES_TOTAL, RuleField.AGE_RATING,
            RuleField.PERSONAL_RATING, RuleField.READING_PROGRESS, RuleField.AUDIOBOOK_DURATION,
            RuleField.AMAZON_RATING, RuleField.AMAZON_REVIEW_COUNT,
            RuleField.GOODREADS_RATING, RuleField.GOODREADS_REVIEW_COUNT,
            RuleField.HARDCOVER_RATING, RuleField.HARDCOVER_REVIEW_COUNT,
            RuleField.LUBIMYCZYTAC_RATING, RuleField.RANOBEDB_RATING,
            RuleField.AUDIBLE_RATING, RuleField.AUDIBLE_REVIEW_COUNT,
            RuleField.APPLEBOOKS_RATING, RuleField.APPLEBOOKS_REVIEW_COUNT,
            RuleField.SMASHWORDS_RATING, RuleField.SMASHWORDS_REVIEW_COUNT,
            RuleField.AUDIOBOOK_CHAPTER_COUNT, RuleField.AUDIOBOOK_BITRATE
    );

    private static boolean isNumericField(RuleField field) {
        return field != null && NUMERIC_FIELDS.contains(field);
    }

    @SuppressWarnings("unchecked")
    private static Expression<Number> toNumericExpression(Expression<?> expr) {
        return (Expression<Number>) expr;
    }

    private String escapeLike(String value) {
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
