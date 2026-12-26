package org.booklore.service.metadata.parser;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.request.FetchMetadataRequest;
import org.booklore.model.enums.MetadataProvider;
import org.booklore.service.metadata.BoxSets;
import org.booklore.service.metadata.smashwords.SmashwordsBook;
import org.booklore.service.metadata.smashwords.SmashwordsCatalog;
import org.booklore.util.BookUtils;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Smashwords, the store for self-published ebooks, many of which are sold nowhere else. Looked up
 * in the local copy of its catalogue ({@link SmashwordsCatalog}), never on the site: by ISBN first,
 * then by title and author. Gives title, authors, description, series and number, publisher,
 * original publication date, ISBN-13, language, categories, the store link and the cover.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmashwordsParser implements BookParser {

    static final String BOOK_URL = "https://www.smashwords.com/books/view/";
    /** Where the store itself serves covers from; the dump gives only the path ("bookCovers/..."). */
    static final String COVER_BASE_URL = "https://dwtr67e3ikfml.cloudfront.net/";
    static final int MAX_RESULTS = 10;
    private static final int CANDIDATES = 50;

    private static final Pattern COVER_PATH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]*");
    private static final Pattern TRAILING_PARENTHESES = Pattern.compile("\\s*\\(([^()]*)\\)\\s*$");
    private static final Pattern SERIES_NUMBER = Pattern.compile("\\d{1,4}(?:\\.\\d{1,2})?");
    private static final Pattern NAME_SEPARATORS = Pattern.compile("\\s*(?:[,;&/]|\\band\\b)\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_A_LETTER_OR_DIGIT = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Set<String> TOO_GENERAL = Set.of("general");
    private static final Map<String, String> ISO_639_2_TO_1 = iso639Map();

    private final SmashwordsCatalog catalog;

    @Override
    public List<BookMetadata> fetchMetadata(Book book, FetchMetadataRequest request) {
        if (!catalog.isReady()) {
            log.debug("Smashwords: no catalogue downloaded yet");
            return List.of();
        }
        Map<String, SmashwordsBook> found = new LinkedHashMap<>();
        SmashwordsBook known = catalog.findById(knownId(book));
        if (known != null) {
            found.put(known.id(), known);
        }
        String isbn = isbn13(request.getIsbn());
        if (isbn != null) {
            catalog.findByIsbn(isbn).forEach(b -> found.putIfAbsent(b.id(), b));
        }
        for (SmashwordsBook candidate : ranked(book, request)) {
            if (found.size() >= MAX_RESULTS) {
                break;
            }
            found.putIfAbsent(candidate.id(), candidate);
        }
        return found.values().stream().map(SmashwordsParser::toMetadata).toList();
    }

    /**
     * The book itself or nothing: the book with its Smashwords ID, or else its ISBN, when that book's
     * title is the wanted one (an ID or ISBN copied from another book is ignored), otherwise the
     * best search result with the wanted title and, when an author is given, one of its authors.
     * Smashwords has many short, common titles, so a title alone isn't taken from the search. A
     * series book's number tells it from its siblings: "Ember Coast", book 1, also matches
     * "Ember Coast: Salt Wind", book 3, so a different number rules a book out.
     */
    @Override
    public BookMetadata fetchTopMetadata(Book book, FetchMetadataRequest request) {
        if (!catalog.isReady()) {
            return null;
        }
        String wantedTitle = request.getTitle();
        boolean boxSet = BoxSets.isMarked(book);
        SmashwordsBook known = catalog.findById(knownId(book));
        if (known != null) {
            if (titleMatches(wantedTitle, known, boxSet)) {
                return toMetadata(known);
            }
            log.info("Smashwords: ID {} is \"{}\", not \"{}\"; searching instead", known.id(), known.title(), wantedTitle);
        }
        String isbn = isbn13(request.getIsbn());
        if (isbn != null) {
            for (SmashwordsBook byIsbn : catalog.findByIsbn(isbn)) {
                if (titleMatches(wantedTitle, byIsbn, boxSet)) {
                    return toMetadata(byIsbn);
                }
                log.info("Smashwords: ISBN {} is \"{}\", not \"{}\"; searching instead", isbn, byIsbn.title(), wantedTitle);
            }
        }
        if (wantedTitle == null || wantedTitle.isBlank()) {
            return null;
        }
        Float number = seriesNumber(book);
        for (SmashwordsBook candidate : ranked(book, request)) {
            if (isWantedBook(request, candidate, boxSet) && !numberDiffers(number, candidate)) {
                return toMetadata(candidate);
            }
        }
        return null;
    }

    private static String knownId(Book book) {
        return book == null || book.getMetadata() == null ? null : book.getMetadata().getSmashwordsId();
    }

    /** The catalogue's best matches, with those most likely to be the wanted book first; see {@link #closeness}. */
    private List<SmashwordsBook> ranked(Book book, FetchMetadataRequest request) {
        if (isBlank(request.getTitle()) && isBlank(request.getAuthor())) {
            return List.of();
        }
        Float number = seriesNumber(book);
        boolean boxSet = BoxSets.isMarked(book);
        return catalog.search(request.getTitle(), request.getAuthor(), CANDIDATES).stream()
                .sorted(Comparator.comparingInt((SmashwordsBook b) -> closeness(request, number, boxSet, b)).reversed())
                .toList();
    }

    /** In order: the title matches, an author matches, the series number is the same, the title is exactly the same. */
    private static int closeness(FetchMetadataRequest request, Float number, boolean boxSet, SmashwordsBook book) {
        boolean title = !isBlank(request.getTitle()) && titleMatches(request.getTitle(), book, boxSet);
        boolean author = !isBlank(request.getAuthor()) && authorMatches(request.getAuthor(), book.authorNames());
        Float theirs = seriesNumberOf(book);
        boolean sameNumber = number != null && number.equals(theirs);
        boolean exact = title && sameTitle(request.getTitle(), book);
        return (title ? 8 : 0) + (author ? 4 : 0) + (sameNumber ? 2 : 0) + (exact ? 1 : 0) - (numberDiffers(number, book) ? 8 : 0);
    }

    /** Both have a series number and they differ: a sibling, not the book. */
    static boolean numberDiffers(Float wanted, SmashwordsBook book) {
        Float theirs = seriesNumberOf(book);
        return wanted != null && theirs != null && !wanted.equals(theirs);
    }

    private static Float seriesNumber(Book book) {
        return book != null && book.getMetadata() != null ? book.getMetadata().getSeriesNumber() : null;
    }

    private static Float seriesNumberOf(SmashwordsBook book) {
        return book.series() == null ? null : book.series().stream()
                .filter(s -> s != null && !isBlank(s.name()))
                .findFirst()
                .map(s -> seriesNumber(s.number()))
                .orElse(null);
    }

    private static boolean sameTitle(String wanted, SmashwordsBook book) {
        String w = TitleMatcher.normalize(wanted);
        return w.equals(TitleMatcher.normalize(cleanTitle(book))) || w.equals(TitleMatcher.normalize(book.title()));
    }

    static boolean isWantedBook(FetchMetadataRequest request, SmashwordsBook book, boolean boxSet) {
        return titleMatches(request.getTitle(), book, boxSet)
                && (isBlank(request.getAuthor()) || book.authorNames().isEmpty() || authorMatches(request.getAuthor(), book.authorNames()));
    }

    /**
     * With or without its series note, since the wanted title may have kept it ("Ethics (Wicca
     * 101)"); and for a series book, what's left without the series name must match too, so a
     * sibling with one word different isn't taken.
     */
    private static boolean titleMatches(String wanted, SmashwordsBook book, boolean boxSet) {
        String clean = cleanTitle(book);
        boolean candidateBoxSet = Boolean.TRUE.equals(book.boxSet());
        if (!TitleMatcher.matches(wanted, clean, boxSet, candidateBoxSet) && !TitleMatcher.matches(wanted, book.title(), boxSet, candidateBoxSet)) {
            return false;
        }
        return seriesNames(book).stream().allMatch(series -> TitleMatcher.restMatchesWithout(series, wanted, clean));
    }

    private static List<String> seriesNames(SmashwordsBook book) {
        return book.series() == null ? List.of() : book.series().stream()
                .filter(s -> s != null && !isBlank(s.name())).map(SmashwordsBook.Series::name).toList();
    }

    /**
     * True when one of the book's authors has all their names (initials aside) among the wanted
     * author's, or the other way round: "Mark Coker" matches "Coker, Mark" and "Mark Coker, Lesleyann
     * Coker", and "J.R. Ward" matches "J. R. Ward", but "Jane Coker" doesn't match "Mark Coker".
     */
    static boolean authorMatches(String wanted, List<String> authors) {
        Set<String> wantedWords = nameWords(wanted);
        // One word between commas isn't a name of its own: "Rose, Jenna" is Jenna Rose, not "Jenna".
        String[] parts = NAME_SEPARATORS.split(wanted);
        List<Set<String>> wantedNames = Arrays.stream(parts).map(SmashwordsParser::nameWords)
                .filter(words -> words.size() >= (parts.length == 1 ? 1 : 2)).toList();
        for (String author : authors) {
            Set<String> words = nameWords(author);
            if (words.isEmpty()) {
                continue;
            }
            if (wantedWords.containsAll(words) || wantedNames.stream().anyMatch(words::containsAll)) {
                return true;
            }
        }
        return false;
    }

    /** The name's words without initials, or just the initials when that's all it has ("S.B."). */
    private static Set<String> nameWords(String name) {
        String folded = DIACRITICS.matcher(Normalizer.normalize(name, Normalizer.Form.NFD)).replaceAll("").toLowerCase(Locale.ROOT);
        Set<String> words = Arrays.stream(NOT_A_LETTER_OR_DIGIT.split(folded)).filter(w -> !w.isEmpty()).collect(Collectors.toSet());
        Set<String> withoutInitials = words.stream().filter(w -> w.length() > 1).collect(Collectors.toSet());
        return withoutInitials.isEmpty() ? words : withoutInitials;
    }

    static BookMetadata toMetadata(SmashwordsBook book) {
        SmashwordsBook.Series series = book.series() == null ? null
                : book.series().stream().filter(s -> s != null && !isBlank(s.name())).findFirst().orElse(null);
        String description = !isBlank(book.longDescription()) ? book.longDescription() : book.shortDescription();
        // Only a few books are rated; a rating outside 1 to 5 stars is ignored, and its count with it.
        boolean rated = book.rating() != null && book.rating() > 0 && book.rating() <= 5;
        return BookMetadata.builder()
                .provider(MetadataProvider.Smashwords)
                .title(cleanTitle(book))
                .authors(book.authorNames())
                .description(isBlank(description) ? null : description.replace("\r\n", "\n").strip())
                .publisher(book.publisher() == null || isBlank(book.publisher().displayName()) ? null : book.publisher().displayName().strip())
                .publishedDate(publishedDate(book))
                .isbn13(isbn13(book.isbn13()))
                .language(language(book.language()))
                .categories(categories(book))
                .seriesName(series != null ? series.name().strip() : null)
                .seriesNumber(series != null ? seriesNumber(series.number()) : null)
                .thumbnailUrl(coverUrl(book.coverUrl()))
                .externalUrl(BOOK_URL + book.id())
                .smashwordsId(book.id())
                .smashwordsRating(rated ? book.rating() : null)
                .smashwordsReviewCount(rated && book.ratingCount() != null && book.ratingCount() > 0 ? book.ratingCount() : null)
                .boxSet(isBoxSet(book) ? Boolean.TRUE : null)
                .build();
    }

    /** Smashwords marks it as one, or its title says so: each misses some. */
    static boolean isBoxSet(SmashwordsBook book) {
        return Boolean.TRUE.equals(book.boxSet()) || TitleMatcher.isCollectionTitle(book.title());
    }

    /**
     * The title without a trailing series note that repeats the series: "Origin Scroll (Targa
     * Trilogy #1)" is "Origin Scroll" in the Targa Trilogy. Other brackets stay.
     */
    static String cleanTitle(SmashwordsBook book) {
        String title = book.title() == null ? null : book.title().strip();
        if (isBlank(title) || book.series() == null) {
            return title;
        }
        Matcher note = TRAILING_PARENTHESES.matcher(title);
        if (!note.find() || note.start() == 0) {
            return title;
        }
        String inBrackets = TitleMatcher.normalize(note.group(1));
        boolean namesSeries = book.series().stream()
                .filter(s -> s != null && !isBlank(s.name()))
                .map(s -> TitleMatcher.normalize(s.name()))
                .anyMatch(name -> !name.isEmpty() && inBrackets.contains(name));
        return namesSeries ? title.substring(0, note.start()).strip() : title;
    }

    /** The first publication, wherever it was; Smashwords' own release date when that isn't known. */
    private static LocalDate publishedDate(SmashwordsBook book) {
        Long millis = book.originalPublicationDate() != null && book.originalPublicationDate() > 0
                ? book.originalPublicationDate() : book.publicationDate();
        return millis == null || millis <= 0 ? null : LocalDate.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
    }

    /** Each category with its parents, top first, leaving out the catch-all "General". */
    static Set<String> categories(SmashwordsBook book) {
        Set<String> categories = new LinkedHashSet<>();
        if (book.categories() == null) {
            return categories;
        }
        for (SmashwordsBook.Category category : book.categories()) {
            if (category == null) {
                continue;
            }
            if (category.parents() != null) {
                category.parents().stream().filter(p -> p != null && !isBlank(p.name()))
                        .forEach(p -> categories.add(p.name().strip()));
            }
            if (!isBlank(category.name()) && !TOO_GENERAL.contains(category.name().strip().toLowerCase(Locale.ROOT))) {
                categories.add(category.name().strip());
            }
        }
        return categories;
    }

    static Float seriesNumber(String number) {
        return number != null && SERIES_NUMBER.matcher(number.strip()).matches() ? Float.parseFloat(number.strip()) : null;
    }

    static String coverUrl(String path) {
        if (isBlank(path)) {
            return null;
        }
        String p = path.strip().replaceFirst("^/+", "");
        return COVER_PATH.matcher(p).matches() && !p.contains("..") ? COVER_BASE_URL + p : null;
    }

    /** ISO 639-1 ("en") where there is one, as files carry; the dump has ISO 639-2 ("eng", "ger"). */
    static String language(SmashwordsBook.Language language) {
        if (language == null || isBlank(language.isoCode())) {
            return null;
        }
        String code = language.isoCode().strip().toLowerCase(Locale.ROOT);
        if (code.equals("und") || code.equals("zxx") || code.equals("mul")) {
            return null;
        }
        return ISO_639_2_TO_1.getOrDefault(code, code);
    }

    /** A valid ISBN-13 from an ISBN-13 or ISBN-10, or null. */
    static String isbn13(String isbn) {
        String clean = ParserUtils.cleanIsbn(isbn);
        if (clean == null) {
            return null;
        }
        if (clean.length() == 10) {
            clean = BookUtils.isbn10To13(clean);
        }
        return clean != null && clean.length() == 13 && clean.chars().allMatch(Character::isDigit) && hasIsbn13CheckDigit(clean) ? clean : null;
    }

    private static boolean hasIsbn13CheckDigit(String isbn) {
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (isbn.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return (10 - sum % 10) % 10 == isbn.charAt(12) - '0';
    }

    private static Map<String, String> iso639Map() {
        Map<String, String> map = new HashMap<>();
        for (String iso1 : Locale.getISOLanguages()) {
            try {
                map.putIfAbsent(Locale.of(iso1).getISO3Language(), iso1);
            } catch (MissingResourceException ignored) {
                // no three-letter code
            }
        }
        // ISO 639-2 has a second, bibliographic code for these; Java knows only the terminology one.
        Map.ofEntries(
                Map.entry("alb", "sq"), Map.entry("arm", "hy"), Map.entry("baq", "eu"), Map.entry("bur", "my"),
                Map.entry("chi", "zh"), Map.entry("cze", "cs"), Map.entry("dut", "nl"), Map.entry("fre", "fr"),
                Map.entry("geo", "ka"), Map.entry("ger", "de"), Map.entry("gre", "el"), Map.entry("ice", "is"),
                Map.entry("mac", "mk"), Map.entry("mao", "mi"), Map.entry("may", "ms"), Map.entry("per", "fa"),
                Map.entry("rum", "ro"), Map.entry("slo", "sk"), Map.entry("tib", "bo"), Map.entry("wel", "cy")
        ).forEach(map::put);
        return Map.copyOf(map);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
