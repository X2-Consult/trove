package org.booklore.service.browse;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.util.BookUtils;
import org.springframework.data.jpa.domain.Specification;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The book list's search box, as the web app has done it in the browser: a "contains" match, ignoring
 * case and accents, of the title, subtitle, series, authors, genres, ISBNs and file name, once the
 * search is at least two characters. Trove adds the ASIN. (Grimmory also matches tags; Trove's web
 * app never has, so this doesn't.)
 *
 * <p>Title, subtitle, series and authors are matched through book_metadata.search_text, which holds
 * them already normalised (BookUtils.buildSearchText) and has a trigram index on Postgres. Each part
 * is its own uncorrelated subquery, which Postgres runs once rather than once a book.
 */
public final class BookSearchSpecification {

    static final int MIN_LENGTH = 2;
    private static final char ESCAPE = '\\';

    private BookSearchSpecification() {
    }

    public static Specification<BookEntity> matching(String query) {
        return (root, criteriaQuery, cb) -> {
            String normalized = normalize(query);
            if (normalized.length() < MIN_LENGTH) {
                return cb.conjunction();
            }
            // Fields without a normalised copy are matched on both forms of the search: as typed, and
            // without accents (so a genre with accents still matches a search typed with them).
            Set<String> terms = new LinkedHashSet<>();
            terms.add(contains(query.trim().toLowerCase(Locale.ROOT)));
            terms.add(contains(normalized));

            Subquery<Long> metadata = criteriaQuery.subquery(Long.class);
            Root<BookMetadataEntity> m = metadata.from(BookMetadataEntity.class);
            metadata.select(m.get("bookId")).where(cb.or(
                    cb.like(m.get("searchText"), contains(normalized), ESCAPE),
                    anyLike(cb, cb.lower(m.get("isbn13")), terms),
                    anyLike(cb, cb.lower(m.get("isbn10")), terms),
                    anyLike(cb, cb.lower(m.get("asin")), terms)));

            Subquery<Long> genres = criteriaQuery.subquery(Long.class);
            Root<BookMetadataEntity> gm = genres.from(BookMetadataEntity.class);
            Join<Object, Object> category = gm.join("categories");
            genres.select(gm.get("bookId")).where(anyLike(cb, cb.lower(category.get("name")), terms));

            Subquery<Long> files = criteriaQuery.subquery(Long.class);
            Root<BookFileEntity> file = files.from(BookFileEntity.class);
            files.select(file.get("book").get("id")).where(anyLike(cb, cb.lower(file.get("fileName")), terms));

            return cb.or(root.get("id").in(metadata), root.get("id").in(genres), root.get("id").in(files));
        };
    }

    /** The search as search_text stores text: accents and some punctuation removed, lower case. */
    static String normalize(String query) {
        if (query == null) {
            return "";
        }
        String normalized = BookUtils.normalizeForSearch(query);
        return normalized == null ? "" : normalized.trim();
    }

    private static Predicate anyLike(CriteriaBuilder cb, Expression<String> field, Set<String> patterns) {
        return cb.or(patterns.stream().map(pattern -> cb.like(field, pattern, ESCAPE)).toArray(Predicate[]::new));
    }

    private static String contains(String term) {
        return "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
