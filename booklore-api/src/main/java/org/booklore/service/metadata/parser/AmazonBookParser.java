package org.booklore.service.metadata.parser;

import org.booklore.service.metadata.BoxSets;
import org.booklore.model.dto.AuthorSearchResult;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.BookReview;
import org.booklore.model.dto.request.FetchMetadataRequest;
import org.booklore.model.enums.AuthorMetadataSource;
import org.booklore.model.enums.MetadataProvider;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.util.BookUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@AllArgsConstructor
public class AmazonBookParser implements BookParser, DetailedMetadataProvider {

    private static final Pattern TRAILING_BR_TAGS_PATTERN = Pattern.compile("(\\s*<br\\s*/?>\\s*)+$");
    private static final Pattern LEADING_BR_TAGS_PATTERN = Pattern.compile("^(\\s*<br\\s*/?>\\s*)+");
    private static final Pattern MULTIPLE_BR_TAGS_PATTERN = Pattern.compile("(<br\\s*/?>\\s*){3,}");
    private static final Pattern MULTIPLE_BR_CLOSING_TAGS_PATTERN = Pattern.compile("(<br>\\s*){3,}");

    private static class AmazonAntiScrapingException extends RuntimeException {
        public AmazonAntiScrapingException(String message) {
            super(message);
        }
    }

    private static final int COUNT_DETAILED_METADATA_TO_GET = 3;
    private static final int MAX_CANDIDATES_TO_VERIFY = 3;
    private static final String BASE_BOOK_URL_SUFFIX = "/dp/";
    private static final Pattern NON_DIGIT_PATTERN = Pattern.compile("[^\\d]");
    // Matches "352 pages" / "352 Seiten" / "352 páginas" / "352 ページ" / "352 页" etc. in the
    // "Print length" (or format-bound "Hardcover"/"Paperback") line of Amazon's detail bullets.
    private static final Pattern PAGE_COUNT_TEXT_PATTERN = Pattern.compile(
            "(\\d[\\d.,]*)\\s*(?:pages?|seiten|p\\u00e1ginas?|pagine|pagina's|stron[aey]?|\\u30da\\u30fc\\u30b8|\\u9801|\\u9875)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_ASIN_PATTERN = Pattern.compile("/dp/(B[0-9A-Z]{9})");
    private static final Pattern SERIES_FORMAT_PATTERN = Pattern.compile("Book (\\d+(?:\\.\\d+)?) of (\\d+)");
    private static final Pattern PARENTHESES_WITH_WHITESPACE_PATTERN = Pattern.compile("\\s*\\(.*?\\)");
    private static final Pattern NON_ALPHANUMERIC_PATTERN = Pattern.compile("[^\\p{L}\\p{M}0-9]");
    private static final Pattern DP_SEPARATOR_PATTERN = Pattern.compile("/dp/");
    private static final Pattern ASIN_PATTERN = Pattern.compile("[A-Z0-9]{10}");
    private static final Pattern REVIEWED_IN_ON_PATTERN = Pattern.compile("(?i)(?:Reviewed in|Rezension aus|Beoordeeld in|Recensie uit|Commenté en|Recensito in|Revisado en)\\s+(.+?)\\s+(?:on|vom|op|le|il|el)\\s+(.+)");
    private static final Pattern JAPANESE_REVIEW_DATE_PATTERN = Pattern.compile("(\\d{4}年\\d{1,2}月\\d{1,2}日).+");
    private static final String[] TITLE_SELECTORS = {"#productTitle", "#ebooksProductTitle", "h1#title", "span#productTitle"};
    private static final String[] DATE_PATTERNS = {
            "MMMM d, yyyy", "d MMMM yyyy", "d. MMMM yyyy", "MMM d, yyyy",
            "MMM. d, yyyy", "d MMM yyyy", "d MMM. yyyy", "d. MMM yyyy",
            "yyyy/M/d", "yyyy/MM/dd", "yyyy年M月d日"
    };

    private static final Map<String, LocaleInfo> DOMAIN_LOCALE_MAP = Map.ofEntries(
            Map.entry("com", new LocaleInfo("en-US,en;q=0.9", Locale.US)),
            Map.entry("co.uk", new LocaleInfo("en-GB,en;q=0.9", Locale.UK)),
            Map.entry("de", new LocaleInfo("en-GB,en;q=0.9,de;q=0.8", Locale.GERMANY)),
            Map.entry("fr", new LocaleInfo("en-GB,en;q=0.9,fr;q=0.8", Locale.FRANCE)),
            Map.entry("it", new LocaleInfo("en-GB,en;q=0.9,it;q=0.8", Locale.ITALY)),
            Map.entry("es", new LocaleInfo("en-GB,en;q=0.9,es;q=0.8", new Locale.Builder().setLanguage("es").setRegion("ES").build())),
            Map.entry("ca", new LocaleInfo("en-US,en;q=0.9", Locale.CANADA)),
            Map.entry("com.au", new LocaleInfo("en-GB,en;q=0.9", new Locale.Builder().setLanguage("en").setRegion("AU").build())),
            Map.entry("co.jp", new LocaleInfo("en-GB,en;q=0.9,ja;q=0.8", Locale.JAPAN)),
            Map.entry("in", new LocaleInfo("en-GB,en;q=0.9", new Locale.Builder().setLanguage("en").setRegion("IN").build())),
            Map.entry("com.br", new LocaleInfo("en-GB,en;q=0.9,pt;q=0.8", new Locale.Builder().setLanguage("pt").setRegion("BR").build())),
            Map.entry("com.mx", new LocaleInfo("en-US,en;q=0.9,es;q=0.8", new Locale.Builder().setLanguage("es").setRegion("MX").build())),
            Map.entry("nl", new LocaleInfo("en-GB,en;q=0.9,nl;q=0.8", new Locale.Builder().setLanguage("nl").setRegion("NL").build())),
            Map.entry("se", new LocaleInfo("en-GB,en;q=0.9,sv;q=0.8", new Locale.Builder().setLanguage("sv").setRegion("SE").build())),
            Map.entry("pl", new LocaleInfo("en-GB,en;q=0.9,pl;q=0.8", new Locale.Builder().setLanguage("pl").setRegion("PL").build())),
            Map.entry("ae", new LocaleInfo("en-US,en;q=0.9,ar;q=0.8", new Locale.Builder().setLanguage("en").setRegion("AE").build())),
            Map.entry("sa", new LocaleInfo("en-US,en;q=0.9,ar;q=0.8", new Locale.Builder().setLanguage("en").setRegion("SA").build())),
            Map.entry("cn", new LocaleInfo("zh-CN,zh;q=0.9", Locale.CHINA)),
            Map.entry("sg", new LocaleInfo("en-GB,en;q=0.9", new Locale.Builder().setLanguage("en").setRegion("SG").build())),
            Map.entry("tr", new LocaleInfo("en-GB,en;q=0.9,tr;q=0.8", new Locale.Builder().setLanguage("tr").setRegion("TR").build())),
            Map.entry("eg", new LocaleInfo("en-US,en;q=0.9,ar;q=0.8", new Locale.Builder().setLanguage("en").setRegion("EG").build())),
            Map.entry("com.be", new LocaleInfo("en-GB,en;q=0.9,fr;q=0.8,nl;q=0.8", new Locale.Builder().setLanguage("fr").setRegion("BE").build()))
    );

    private static final LocaleInfo DEFAULT_LOCALE_INFO = new LocaleInfo("en-US,en;q=0.9", Locale.US);

    private final AppSettingService appSettingService;
    private final MetadataProviderGuard providerGuard;
    private final BrowserPageFetcher browserPageFetcher;

    private record LocaleInfo(String acceptLanguage, Locale locale) {}
    private record TitleInfo(String title, String subtitle) {}
    private record SeriesInfo(String name, Float number, Integer total, String asin) {}

    private static final Pattern AUTHOR_LINK_ASIN = Pattern.compile("/(?:e|stores/(?:[^/]+/)?author)/(B[0-9A-Z]{9})(?:[/?]|$)");
    private static final Pattern AUTHOR_ASIN = Pattern.compile("B[0-9A-Z]{9}");

    /** An Amazon author found in search results: their author ASIN and name. */
    public record AuthorRef(String asin, String name) {}

    /**
     * Amazon authors whose name matches, found through a book search for the name: each result's
     * byline links to its author's page by author ASIN. Empty when Amazon is blocking requests.
     */
    public List<AuthorRef> searchAuthors(String name, int limit) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        try {
            String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
            String url = "https://www.amazon." + domain + "/s?k=" + cleanSearchTerm(name).replace(" ", "+") + "&i=stripbooks";
            Document doc = fetchDocument(url);
            // A fresh browser session's first request can be sent to the visitor's local store (its
            // results lack author links) or get a page without results; the retry stays put.
            boolean otherStore = !doc.location().isEmpty() && !doc.location().startsWith("https://www.amazon." + domain + "/");
            if (otherStore || doc.selectFirst("[data-component-type=s-search-result], .s-result-item") == null) {
                log.info("Amazon: author search for '{}' landed on '{}' (title '{}'), trying once more", name, doc.location(), doc.title());
                doc = fetchDocument(url);
            }
            List<AuthorRef> refs = extractAuthorRefs(doc, name, limit);
            if (refs.isEmpty()) {
                log.info("Amazon: no author pages for '{}' in the search results (title '{}')", name, doc.title());
            }
            return refs;
        } catch (AmazonAntiScrapingException e) {
            log.info("Amazon: author search for '{}' blocked: {}", name, e.getMessage());
            return List.of();
        } catch (Exception e) {
            log.warn("Amazon: author search failed for '{}': {}", name, e.getMessage());
            return List.of();
        }
    }

    List<AuthorRef> extractAuthorRefs(Document doc, String name, int limit) {
        Map<String, AuthorRef> byAsin = new LinkedHashMap<>();
        for (Element link : doc.select("a[href*=/e/B], a[href*=/author/B]")) {
            Matcher m = AUTHOR_LINK_ASIN.matcher(link.attr("href"));
            String linkName = link.text().trim();
            if (m.find() && !linkName.isEmpty() && authorNamesMatch(linkName, name)) {
                byAsin.putIfAbsent(m.group(1), new AuthorRef(m.group(1), linkName));
            }
            if (byAsin.size() >= limit) {
                break;
            }
        }
        return new ArrayList<>(byAsin.values());
    }

    /** An author's Amazon page ("About the author"): name, biography and photo. Null when it can't be read. */
    public AuthorSearchResult fetchAuthorPage(String authorAsin) {
        if (authorAsin == null || !AUTHOR_ASIN.matcher(authorAsin).matches()) {
            return null;
        }
        try {
            String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
            return extractAuthorPage(fetchDocument("https://www.amazon." + domain + "/stores/author/" + authorAsin + "/about"), authorAsin);
        } catch (AmazonAntiScrapingException e) {
            log.info("Amazon: author page {} blocked: {}", authorAsin, e.getMessage());
            return null;
        } catch (Exception e) {
            log.warn("Amazon: author page {} failed: {}", authorAsin, e.getMessage());
            return null;
        }
    }

    AuthorSearchResult extractAuthorPage(Document doc, String authorAsin) {
        Element title = doc.selectFirst("meta[property=og:title]");
        String name = title != null ? title.attr("content") : null;
        if (name != null && name.contains(":")) {
            name = name.substring(0, name.indexOf(':'));
        }
        name = name == null || name.isBlank() ? null : name.trim();
        if (name == null) {
            return null;
        }
        Element widget = doc.selectFirst("[data-widgettype=AuthorBio]");
        String description = null;
        if (widget != null) {
            Element bio = widget.selectFirst("[class*=author-biography]");
            if (bio != null) {
                String text = bio.select("p").isEmpty() ? bio.text() : String.join("\n\n", bio.select("p").eachText());
                description = text.isBlank() ? null : text.trim();
            }
        }
        // Real author photos live in Amazon's author-media store; an author without one gets a
        // generic silhouette from elsewhere, which isn't worth saving as their picture.
        String imageUrl = null;
        Element image = doc.selectFirst("meta[property=og:image]");
        if (image != null && image.attr("content").contains("author-media")) {
            imageUrl = image.attr("content");
        } else if (widget != null && widget.selectFirst("img[src*=author-media]") != null) {
            imageUrl = widget.selectFirst("img[src*=author-media]").absUrl("src");
        }
        return AuthorSearchResult.builder()
                .source(AuthorMetadataSource.AMAZON)
                .asin(authorAsin)
                .name(name)
                .description(description)
                .imageUrl(imageUrl == null || imageUrl.isBlank() ? null : imageUrl)
                .build();
    }

    /** Same person, allowing for initials, punctuation and a middle name the other side leaves out. */
    static boolean authorNamesMatch(String a, String b) {
        String na = a.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        String nb = b.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return !na.isEmpty() && !nb.isEmpty() && (na.equals(nb) || na.contains(nb) || nb.contains(na));
    }

    @Override
    public BookMetadata fetchTopMetadata(Book book, FetchMetadataRequest fetchMetadataRequest) {
        String wantedTitle = fetchMetadataRequest.getTitle();
        BookMetadata byKnownAsin = fetchByKnownAsin(fetchMetadataRequest.getAsin());
        if (byKnownAsin != null) {
            if (isWantedBook(wantedTitle, byKnownAsin, book)) {
                return byKnownAsin;
            }
            // A wrong ASIN (e.g. a series bundle's) must not keep confirming itself on every refresh.
            log.warn("Amazon: known ASIN {} is \"{}\", not \"{}\"; searching instead",
                    byKnownAsin.getAsin(), TitleMatcher.fullTitle(byKnownAsin.getTitle(), byKnownAsin.getSubtitle()), wantedTitle);
        }
        boolean hasIsbn = ParserUtils.cleanIsbn(fetchMetadataRequest.getIsbn()) != null
                && !ParserUtils.cleanIsbn(fetchMetadataRequest.getIsbn()).isEmpty();
        BookMetadata found = firstMatchingProduct(wantedTitle, book, getAmazonBookIds(book, fetchMetadataRequest, hasIsbn));
        if (found == null && hasIsbn) {
            // The stored ISBN can be another book's too; try the title before giving up.
            found = firstMatchingProduct(wantedTitle, book, getAmazonBookIds(book, fetchMetadataRequest, false));
        }
        return found;
    }

    // Search results put bundles and sibling volumes ahead of the book itself often enough
    // (KU series especially) that the first hit can't be trusted: check product pages in order
    // and take the first whose title is the wanted book, or nothing.
    private BookMetadata firstMatchingProduct(String wantedTitle, Book book, List<String> amazonBookIds) {
        if (amazonBookIds == null) {
            return null;
        }
        int checked = 0;
        for (String id : amazonBookIds) {
            if (id == null || id.isBlank()) continue;
            if (checked++ >= MAX_CANDIDATES_TO_VERIFY) break;
            BookMetadata metadata;
            try {
                metadata = getBookMetadata(id);
            } catch (Exception e) {
                log.warn("Amazon: product page {} failed: {}", id, e.getMessage());
                continue;
            }
            if (metadata == null) {
                // Blocked: checking more candidates won't go better.
                return null;
            }
            if (isWantedBook(wantedTitle, metadata, book)) {
                return metadata;
            }
            log.info("Amazon: skipping {} \"{}\", not \"{}\"", id,
                    TitleMatcher.fullTitle(metadata.getTitle(), metadata.getSubtitle()), wantedTitle);
        }
        return null;
    }

    static boolean isWantedBook(String wantedTitle, BookMetadata candidate, Book book) {
        return TitleMatcher.matchesBook(wantedTitle, TitleMatcher.fullTitle(candidate.getTitle(), candidate.getSubtitle()),
                BoxSets.isMarked(book), candidate.getSeriesName(), book != null && book.getMetadata() != null ? book.getMetadata().getSeriesName() : null);
    }

    @Override
    public List<BookMetadata> fetchMetadata(Book book, FetchMetadataRequest fetchMetadataRequest) {
        LinkedList<String> amazonBookIds = getAmazonBookIds(book, fetchMetadataRequest);
        if (amazonBookIds == null || amazonBookIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<BookMetadata> results = new ArrayList<>();
        for (int i = 0; i < amazonBookIds.size() && results.size() < COUNT_DETAILED_METADATA_TO_GET; i++) {
            try {
                BookMetadata metadata = getBookMetadata(amazonBookIds.get(i));
                if (metadata != null) {
                    results.add(metadata);
                }
            } catch (Exception e) {
                log.error("Error fetching metadata for ASIN: {}", amazonBookIds.get(i), e);
            }
        }
        return results;
    }

    // A book that already has an ASIN goes straight to its product page: one page load instead of
    // search + product page, and no chance of the search picking a different book. Falls back to
    // searching when the ASIN doesn't resolve in this store (e.g. a Kindle ASIN from another region).
    private BookMetadata fetchByKnownAsin(String rawAsin) {
        String asin = rawAsin == null ? null : rawAsin.strip().toUpperCase(Locale.ROOT);
        if (asin == null || !ASIN_PATTERN.matcher(asin).matches()) {
            return null;
        }
        try {
            BookMetadata metadata = getBookMetadata(asin);
            if (metadata != null && metadata.getTitle() != null && !metadata.getTitle().isBlank()) {
                return metadata;
            }
            log.info("Amazon: known ASIN {} has no product page here, falling back to search", asin);
        } catch (Exception e) {
            log.info("Amazon: known ASIN {} lookup failed ({}), falling back to search", asin, e.getMessage());
        }
        return null;
    }

    private List<BookMetadata> extractSearchPreviews(Document doc) {
        Element searchResults = doc.select("span[data-component-type=s-search-results]").first();
        if (searchResults == null) {
            return Collections.emptyList();
        }
        Elements items = searchResults.select("div[role=listitem][data-index]");
        List<BookMetadata> previews = new ArrayList<>();
        for (Element item : items) {
            if (previews.size() >= COUNT_DETAILED_METADATA_TO_GET) break;

            if (item.text().contains("Collects books from")) continue;

            Element titleDiv = item.selectFirst("div[data-cy=title-recipe]");
            if (titleDiv == null) continue;

            String titleText = titleDiv.text().trim();
            if (titleText.isEmpty()) continue;

            String lowerTitle = titleText.toLowerCase();
            if (lowerTitle.contains("books set") || lowerTitle.contains("box set")
                    || lowerTitle.contains("collection set") || lowerTitle.contains("summary & study guide")) {
                continue;
            }

            String asin = extractAmazonBookId(item);
            if (asin == null || asin.isBlank()) continue;

            String thumbnailUrl = null;
            Element img = item.selectFirst("img.s-image");
            if (img != null) {
                thumbnailUrl = img.attr("src");
                if (thumbnailUrl.isBlank()) thumbnailUrl = null;
            }

            previews.add(BookMetadata.builder()
                    .asin(asin)
                    .title(titleText)
                    .thumbnailUrl(thumbnailUrl)
                    .provider(MetadataProvider.Amazon)
                    .build());
        }
        return previews;
    }

    @Override
    public BookMetadata fetchDetailedMetadata(String asin) {
        return getBookMetadata(asin);
    }

    /**
     * The Amazon product an ASIN, ISBN-10 or ISBN-13 belongs to, or null when there is none or
     * Amazon is blocking. ISBN-13s have no product page of their own, so they go through search.
     */
    public BookMetadata lookupIdentifier(String identifier) {
        String id = identifier == null ? null : identifier.strip().toUpperCase(Locale.ROOT);
        if (id == null || id.isEmpty()) {
            return null;
        }
        if (ASIN_PATTERN.matcher(id).matches()) {
            BookMetadata metadata = getBookMetadata(id);
            return metadata != null && metadata.getTitle() != null && !metadata.getTitle().isBlank() ? metadata : null;
        }
        LinkedList<String> ids = getAmazonBookIds(null, FetchMetadataRequest.builder().isbn(id).build(), true);
        return ids == null || ids.isEmpty() ? null : getBookMetadata(ids.getFirst());
    }

    private LinkedList<String> getAmazonBookIds(Book book, FetchMetadataRequest request) {
        return getAmazonBookIds(book, request, true);
    }

    private LinkedList<String> getAmazonBookIds(Book book, FetchMetadataRequest request, boolean useIsbn) {
        String queryUrl = buildQueryUrl(request, book, useIsbn);
        if (queryUrl == null) {
            log.error("Query URL is null, cannot proceed.");
            return null;
        }
        LinkedList<String> bookIds = new LinkedList<>();
        try {
            Document doc = fetchDocument(queryUrl);
            Element searchResults = doc.select("span[data-component-type=s-search-results]").first();
            if (searchResults == null) {
                log.error("No search results found for query: {}", queryUrl);
                return null;
            }
            Elements items = searchResults.select("div[role=listitem][data-index]");
            if (items.isEmpty()) {
                log.error("No items found in the search results.");
            } else {
                for (Element item : items) {
                    if (item.text().contains("Collects books from")) {
                        log.debug("Skipping box set item (collects books): {}", extractAmazonBookId(item));
                        continue;
                    }
                    Element titleDiv = item.selectFirst("div[data-cy=title-recipe]");
                    if (titleDiv == null) {
                        log.debug("Skipping item with missing title div: {}", extractAmazonBookId(item));
                        continue;
                    }

                    String titleText = titleDiv.text().trim();
                    if (titleText.isEmpty()) {
                        log.debug("Skipping item with empty title: {}", extractAmazonBookId(item));
                        continue;
                    }

                    String lowerTitle = titleText.toLowerCase();
                    if (lowerTitle.contains("books set") || lowerTitle.contains("box set") || lowerTitle.contains("collection set") || lowerTitle.contains("summary & study guide")) {
                        log.debug("Skipping box set item (matched filtered phrase) in title: {}", extractAmazonBookId(item));
                        continue;
                    }
                    bookIds.add(extractAmazonBookId(item));
                }
            }
        } catch (AmazonAntiScrapingException e) {
            log.debug("Aborting Amazon search due to anti-scraping block.");
            return null;
        } catch (Exception e) {
            log.error("Failed to get asin: {}", e.getMessage(), e);
        }
        log.info("Amazon: Found {} book ids", bookIds.size());
        return bookIds;
    }

    private String extractAmazonBookId(Element item) {
        String bookLink = null;
        for (String type : new String[]{"Paperback", "Hardcover"}) {
            Element link = item.select("a:containsOwn(" + type + ")").first();
            if (link != null) {
                bookLink = link.attr("href");
                break;
            }
        }
        if (bookLink != null) {
            return extractAsinFromUrl(bookLink);
        } else {
            return item.attr("data-asin");
        }
    }

    private String extractAsinFromUrl(String url) {
        String[] parts = DP_SEPARATOR_PATTERN.split(url);
        if (parts.length > 1) {
            String[] asinParts = parts[1].split("/");
            return asinParts[0];
        }
        return null;
    }

    private BookMetadata getBookMetadata(String amazonBookId) {
        log.info("Amazon: Fetching metadata for: {}", amazonBookId);

        String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
        Document doc;
        try {
            doc = fetchDocument("https://www.amazon." + domain + BASE_BOOK_URL_SUFFIX + amazonBookId);
        } catch (AmazonAntiScrapingException e) {
            log.debug("Aborting metadata fetch for ID {} due to anti-scraping block.", amazonBookId);
            return null;
        }

        List<BookReview> reviews = appSettingService.getAppSettings()
                .getMetadataPublicReviewsSettings()
                .getProviders()
                .stream()
                .filter(cfg -> cfg.getProvider() == MetadataProvider.Amazon && cfg.isEnabled())
                .findFirst()
                .map(cfg -> getReviews(doc, cfg.getMaxReviews()))
                .orElse(Collections.emptyList());

        return buildBookMetadata(doc, amazonBookId, reviews);
    }

    private BookMetadata buildBookMetadata(Document doc, String amazonBookId, List<BookReview> reviews) {
        TitleInfo titleInfo = parseTitleInfo(doc);
        SeriesInfo seriesInfo = parseSeriesInfo(doc);

        return BookMetadata.builder()
                .provider(MetadataProvider.Amazon)
                .title(titleInfo.title())
                .subtitle(titleInfo.subtitle())
                .authors(new ArrayList<>(getAuthors(doc)))
                .categories(new HashSet<>(getBestSellerCategories(doc)))
                .description(cleanDescriptionHtml(getDescription(doc)))
                .seriesName(seriesInfo.name())
                .seriesNumber(seriesInfo.number())
                .seriesTotal(seriesInfo.total())
                .seriesAsin(seriesInfo.asin())
                .isbn13(getIsbn(doc, "isbn13"))
                .isbn10(getIsbn(doc, "isbn10"))
                .asin(amazonBookId)
                .publisher(getPublisher(doc))
                .publishedDate(getPublicationDate(doc))
                .language(getLanguage(doc))
                .pageCount(getPageCount(doc))
                .thumbnailUrl(getThumbnail(doc))
                .amazonRating(getRating(doc))
                .amazonReviewCount(getReviewCount(doc))
                .bookReviews(reviews)
                .build();
    }

    private String buildQueryUrl(FetchMetadataRequest fetchMetadataRequest, Book book, boolean useIsbn) {
        String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
        String isbnCleaned = ParserUtils.cleanIsbn(fetchMetadataRequest.getIsbn());
        if (useIsbn && isbnCleaned != null && !isbnCleaned.isEmpty()) {
            String url = "https://www.amazon." + domain + "/s?k=" + fetchMetadataRequest.getIsbn();
            log.info("Amazon Query URL (ISBN): {}", url);
            return url;
        }

        StringBuilder searchTerm = new StringBuilder(256);

        String title = fetchMetadataRequest.getTitle();
        if (title != null && !title.isEmpty()) {
            searchTerm.append(cleanSearchTerm(title));
        } else if (book.getPrimaryFile() != null && book.getPrimaryFile().getFileName() != null) {
            String filename = BookUtils.cleanAndTruncateSearchTerm(BookUtils.cleanFileName(book.getPrimaryFile().getFileName()));
            if (!filename.isEmpty()) {
                searchTerm.append(cleanSearchTerm(filename));
            }
        }

        String author = fetchMetadataRequest.getAuthor();
        if (author != null && !author.isEmpty()) {
            if (!searchTerm.isEmpty()) {
                searchTerm.append(" ");
            }
            searchTerm.append(cleanSearchTerm(author));
        }

        if (searchTerm.isEmpty()) {
            return null;
        }

        String encodedSearchTerm = searchTerm.toString().replace(" ", "+");
        String url = "https://www.amazon." + domain + "/s?k=" + encodedSearchTerm;
        log.info("Amazon Query URL: {}", url);
        return url;
    }

    private String cleanSearchTerm(String text) {
        return Arrays.stream(text.split(" "))
                .map(word -> NON_ALPHANUMERIC_PATTERN.matcher(word).replaceAll("").trim())
                .filter(word -> !word.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private String getTextBySelectors(Document doc, String... selectors) {
        for (String selector : selectors) {
            try {
                Element element = doc.selectFirst(selector);
                if (element != null && !element.text().isBlank()) {
                    return element.text().trim();
                }
            } catch (Exception e) {
                log.debug("Failed to extract text with selector '{}': {}", selector, e.getMessage());
            }
        }
        return null;
    }

    private TitleInfo parseTitleInfo(Document doc) {
        String fullTitle = getTextBySelectors(doc, TITLE_SELECTORS);
        if (fullTitle == null) {
            log.warn("Failed to parse title: No suitable element found.");
            return new TitleInfo(null, null);
        }
        String[] parts = fullTitle.split(":", 2);
        String title = parts[0].trim();
        String subtitle = parts.length > 1 ? parts[1].trim() : null;
        return new TitleInfo(title, subtitle);
    }

    private List<String> getAuthors(Document doc) {
        List<String> authors = new ArrayList<>();
        try {
            Element bylineDiv = doc.selectFirst("#bylineInfo_feature_div");
            if (bylineDiv != null) {
                authors.addAll(bylineDiv.select(".author a").stream().map(Element::text).toList());
            }

            if (authors.isEmpty()) {
                Element bylineInfo = doc.selectFirst("#bylineInfo");
                if (bylineInfo != null) {
                    authors.addAll(bylineInfo.select(".author a").stream().map(Element::text).toList());
                }
            }

            if (authors.isEmpty()) {
                authors.addAll(doc.select(".author a").stream().map(Element::text).toList());
            }

            if (authors.isEmpty()) {
                log.warn("Failed to parse authors: No author elements found.");
            }
        } catch (Exception e) {
            log.warn("Failed to parse authors: {}", e.getMessage());
        }
        return authors;
    }

    private String getDescription(Document doc) {
        try {
            Elements descriptionElements = doc.select("[data-a-expander-name=book_description_expander] .a-expander-content");
            if (!descriptionElements.isEmpty()) {
                String html = descriptionElements.getFirst().html();
                html = html.replace("\n", "<br>");
                return html;
            }

            Element noscriptDesc = doc.selectFirst("#bookDescription_feature_div noscript");
            if (noscriptDesc != null) {
                return noscriptDesc.html();
            }

            Element simpleDesc = doc.selectFirst("div.product-description");
            if (simpleDesc != null) {
                return simpleDesc.html();
            }

        } catch (Exception e) {
            log.warn("Failed to parse description: {}", e.getMessage());
        }
        return null;
    }

    private String getIsbn(Document doc, String type) {
        String rpiSelector = "#rpi-attribute-book_details-" + type + " .rpi-attribute-value span";
        String bulletKey = type.equals("isbn10") ? "ISBN-10" : "ISBN-13";

        try {
            Element isbnElement = doc.select(rpiSelector).first();
            if (isbnElement != null) {
                return ParserUtils.cleanIsbn(isbnElement.text());
            }
        } catch (Exception e) {
            log.debug("RPI {} extraction failed: {}", type.toUpperCase(), e.getMessage());
        }

        try {
            return extractFromDetailBullets(doc, bulletKey);
        } catch (Exception e) {
            log.warn("DetailBullets {} extraction failed: {}", type.toUpperCase(), e.getMessage());
        }
        return null;
    }

    private String getPublisher(Document doc) {
        try {
            Element featureElement = doc.getElementById("detailBullets_feature_div");
            if (featureElement != null) {
                Elements listItems = featureElement.select("li");
                for (Element listItem : listItems) {
                    Element boldText = listItem.selectFirst("span.a-text-bold");
                    if (boldText != null) {
                        String header = boldText.text().toLowerCase();
                        if (header.contains("publisher") ||
                            header.contains("herausgeber") || 
                            header.contains("éditeur") || 
                            header.contains("editoriale") || 
                            header.contains("editorial") || 
                            header.contains("uitgever") || 
                            header.contains("wydawca") ||
                            header.contains("出版社") ||
                            header.contains("editora")) {
                            
                            Element publisherSpan = boldText.nextElementSibling();
                            if (publisherSpan != null) {
                                String fullPublisher = publisherSpan.text().trim();
                                return PARENTHESES_WITH_WHITESPACE_PATTERN.matcher(fullPublisher.split(";")[0].trim()).replaceAll("").trim();
                            }
                        }
                    }
                }
            } else {
                log.debug("Failed to parse publisher: Element 'detailBullets_feature_div' not found.");
            }
        } catch (Exception e) {
            log.warn("Failed to parse publisher: {}", e.getMessage());
        }
        return null;
    }

    private LocalDate getPublicationDate(Document doc) {
        try {
            Element publicationDateElement = doc.select("#rpi-attribute-book_details-publication_date .rpi-attribute-value span").first();
            if (publicationDateElement != null) {
                String dateText = publicationDateElement.text();
                LocalDate parsedDate = parseDate(dateText);
                if (parsedDate != null) return parsedDate;
            }
        } catch (Exception e) {
            log.debug("RPI Publication Date extraction failed: {}", e.getMessage());
        }

        try {
            Element featureElement = doc.getElementById("detailBullets_feature_div");
            if (featureElement != null) {
                Elements listItems = featureElement.select("li");
                for (Element listItem : listItems) {
                    Element boldText = listItem.selectFirst("span.a-text-bold");
                    Element valueSpan = boldText != null ? boldText.nextElementSibling() : null;
                    
                    if (valueSpan != null) {
                         LocalDate d = parseDate(valueSpan.text());
                         if (d != null) return d;

                         Matcher matcher = Pattern.compile("\\((.*?)\\)").matcher(valueSpan.text());
                         while (matcher.find()) {
                             LocalDate pd = parseDate(matcher.group(1));
                             if (pd != null) return pd;
                         }
                    }
                }
            }
        } catch (Exception e) {
             log.warn("DetailBullets Publication Date extraction failed: {}", e.getMessage());
        }
        
        return null;
    }

    private String extractFromDetailBullets(Document doc, String keyPart) {
        Element featureElement = doc.getElementById("detailBullets_feature_div");
        if (featureElement != null) {
            Elements listItems = featureElement.select("li");
            for (Element listItem : listItems) {
                Element boldText = listItem.selectFirst("span.a-text-bold");
                if (boldText != null && boldText.text().contains(keyPart)) {
                    Element valueSpan = boldText.nextElementSibling();
                    if (valueSpan != null) {
                        return ParserUtils.cleanIsbn(valueSpan.text());
                    }
                }
            }
        }
        return null;
    }

    private SeriesInfo parseSeriesInfo(Document doc) {
        String name = null;
        Float number = null;
        Integer total = null;
        String asin = null;

        try {
            Element seriesNameElement = doc.selectFirst("#rpi-attribute-book_details-series .rpi-attribute-value a span");
            if (seriesNameElement != null) {
                name = seriesNameElement.text();
            }
            // The series name links to the series' own page, /dp/<series ASIN>.
            Element seriesLink = doc.selectFirst("#rpi-attribute-book_details-series .rpi-attribute-value a[href]");
            if (seriesLink != null) {
                Matcher asinMatcher = SERIES_ASIN_PATTERN.matcher(seriesLink.attr("href"));
                if (asinMatcher.find()) {
                    asin = asinMatcher.group(1);
                }
            }

            Element bookDetailsLabel = doc.selectFirst("#rpi-attribute-book_details-series .rpi-attribute-label span");
            if (bookDetailsLabel != null) {
                String bookAndTotal = bookDetailsLabel.text();
                Matcher matcher = SERIES_FORMAT_PATTERN.matcher(bookAndTotal);
                if (matcher.find()) {
                    number = Float.parseFloat(matcher.group(1));
                    total = Integer.parseInt(matcher.group(2));
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse series info: {}", e.getMessage());
        }

        return new SeriesInfo(name, number, total, asin);
    }

    private String getLanguage(Document doc) {
        try {
            Element languageElement = doc.select("#rpi-attribute-language .rpi-attribute-value span").first();
            if (languageElement != null) {
                return languageElement.text();
            }
            log.debug("Failed to parse language: Element not found.");
        } catch (Exception e) {
            log.warn("Failed to parse language: {}", e.getMessage());
        }
        return null;
    }

    private Set<String> getBestSellerCategories(Document doc) {
        try {
            Element bestSellerCategoriesElement = doc.select("#detailBullets_feature_div").first();
            if (bestSellerCategoriesElement != null) {
                return bestSellerCategoriesElement
                        .select(".zg_hrsr .a-list-item a")
                        .stream()
                        .map(Element::text)
                        .map(c -> c.replace("(Books)", "").trim())
                        .collect(Collectors.toSet());
            }
            log.warn("Failed to parse categories: Element not found.");
        } catch (Exception e) {
            log.warn("Failed to parse categories: {}", e.getMessage());
        }
        return Set.of();
    }

    private Double getRating(Document doc) {
        try {
            Element reviewDiv = doc.selectFirst("div#averageCustomerReviews_feature_div");
            if (reviewDiv != null) {
                Element ratingSpan = reviewDiv.selectFirst("span#acrPopover span.a-size-base.a-color-base");
                if (ratingSpan == null) {
                    ratingSpan = reviewDiv.selectFirst("span#acrPopover span.a-size-small.a-color-base");
                }
                if (ratingSpan != null) {
                    String text = ratingSpan.text().trim();
                    if (!text.isEmpty()) {
                        String normalizedText = text.replace(',', '.');
                        return Double.parseDouble(normalizedText);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse amazonRating: {}", e.getMessage());
        }
        return null;
    }

    private List<BookReview> getReviews(Document doc, int maxReviews) {
        List<BookReview> reviews = new ArrayList<>();
        String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
        LocaleInfo localeInfo = getLocaleInfoForDomain(domain);

        try {
            Elements reviewElements = doc.select("li[data-hook=review]");
            int count = 0;
            int index = 0;

            while (count < maxReviews && index < reviewElements.size()) {
                Element reviewElement = reviewElements.get(index);
                index++;

                Elements reviewerNameElements = reviewElement.select(".a-profile-name");
                String reviewerName = !reviewerNameElements.isEmpty() ? reviewerNameElements.first().text() : null;

                String title = null;
                Elements titleElements = reviewElement.select("[data-hook=review-title] span");
                if (!titleElements.isEmpty()) {
                    title = titleElements.last().text();
                    if (title.isEmpty()) title = null;
                }

                Float ratingValue = null;
                Elements ratingElements = reviewElement.select("[data-hook=review-star-rating] .a-icon-alt");
                String ratingText = !ratingElements.isEmpty() ? ratingElements.first().text() : "";
                if (!ratingText.isEmpty()) {
                    try {
                        Pattern ratingPattern = Pattern.compile("^([0-9]+([.,][0-9]+)?)");
                        Matcher ratingMatcher = ratingPattern.matcher(ratingText);
                        if (ratingMatcher.find()) {
                            String ratingStr = ratingMatcher.group(1).replace(',', '.');
                            ratingValue = Float.parseFloat(ratingStr);
                        }
                    } catch (NumberFormatException e) {
                        log.warn("Failed to parse rating '{}': {}", ratingText, e.getMessage());
                    }
                }

                Elements fullDateElements = reviewElement.select("[data-hook=review-date]");
                String fullDateText = !fullDateElements.isEmpty() ? fullDateElements.first().text() : "";
                String country = null;
                Instant dateInstant = null;

                if (!fullDateText.isEmpty()) {
                    try {
                        Matcher matcher = REVIEWED_IN_ON_PATTERN.matcher(fullDateText);
                        String datePart = fullDateText;

                        if (matcher.find() && matcher.groupCount() == 2) {
                            country = matcher.group(1).trim();
                            if (country.toLowerCase().startsWith("the ")) {
                                country = country.substring(4).trim();
                            }
                            datePart = matcher.group(2).trim();
                        } else {
                            Matcher japaneseMatcher = JAPANESE_REVIEW_DATE_PATTERN.matcher(fullDateText);
                            if (japaneseMatcher.find()) {
                                datePart = japaneseMatcher.group(1);
                                country = "日本"; 
                            }
                        }

                        LocalDate localDate = parseDate(datePart, localeInfo);
                        if (localDate != null) {
                            dateInstant = localDate.atStartOfDay(ZoneOffset.UTC).toInstant();
                        }

                    } catch (Exception e) {
                        log.warn("Error parsing date string '{}': {}", fullDateText, e.getMessage());
                    }
                }

                Elements bodyElements = reviewElement.select("[data-hook=review-body]");
                String body = !bodyElements.isEmpty() ? Objects.requireNonNull(bodyElements.first()).text() : null;
                if (body != null && body.isEmpty()) {
                    body = null;
                } else if (body != null) {
                    String toRemove = " Read more";
                    int lastIndex = body.lastIndexOf(toRemove);
                    if (lastIndex != -1) {
                        body = body.substring(0, lastIndex) + body.substring(lastIndex + toRemove.length());
                    }
                }

                if (body == null) {
                    continue;
                }

                reviews.add(BookReview.builder()
                        .metadataProvider(MetadataProvider.Amazon)
                        .reviewerName(reviewerName != null ? reviewerName.trim() : null)
                        .title(title != null ? title.trim() : null)
                        .rating(ratingValue)
                        .country(country != null ? country.trim() : null)
                        .date(dateInstant)
                        .body(body.trim())
                        .build());

                count++;
            }
        } catch (Exception e) {
            log.warn("Failed to parse reviews: {}", e.getMessage());
        }
        return reviews;
    }

    private Integer getReviewCount(Document doc) {
        try {
            Element reviewDiv = doc.select("div#averageCustomerReviews_feature_div").first();
            if (reviewDiv != null) {
                Element reviewCountElement = reviewDiv.getElementById("acrCustomerReviewText");
                if (reviewCountElement != null) {
                    String reviewCountRaw = reviewCountElement.text().split(" ")[0];
                    String reviewCountClean = NON_DIGIT_PATTERN.matcher(reviewCountRaw).replaceAll("");
                    if (!reviewCountClean.isEmpty()) {
                        return Integer.parseInt(reviewCountClean);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse amazonReviewCount: {}", e.getMessage());
        }
        return null;
    }

    private String getThumbnail(Document doc) {
        try {
            Element imageElement = doc.selectFirst("#landingImage");
            if (imageElement != null) {
                String highRes = imageElement.attr("data-old-hires");
                if (!highRes.isBlank()) {
                    return highRes;
                }
                String fallback = imageElement.attr("src");
                if (!fallback.isBlank()) {
                    return fallback;
                }
            }
            log.warn("Failed to parse thumbnail: No suitable image URL found.");
        } catch (Exception e) {
            log.warn("Failed to parse thumbnail: {}", e.getMessage());
        }
        return null;
    }

    private Integer getPageCount(Document doc) {
        // Layout 1: the Rich Product Information carousel. This selector is unambiguous, so
        // accept a bare number ("352") as well as "352 pages".
        Element rpiValue = doc.select("#rpi-attribute-book_details-fiona_pages .rpi-attribute-value span").first();
        if (rpiValue != null && !rpiValue.text().isEmpty()) {
            Integer pages = parsePageCountText(rpiValue.text());
            if (pages == null) {
                try {
                    String digits = NON_DIGIT_PATTERN.matcher(rpiValue.text()).replaceAll("");
                    pages = digits.isEmpty() ? null : Integer.parseInt(digits);
                } catch (NumberFormatException e) {
                    log.warn("Error parsing page count: {}, error: {}", rpiValue.text(), e.getMessage());
                }
            }
            if (pages != null && pages > 0) return pages;
        }

        // Layout 2: the "Product details" bullet list. The page count may sit under an
        // explicit "Print length" label or be bound to the format line ("Hardcover : 352 pages"),
        // and the label is localized, so match on the "<n> pages" value shape instead.
        for (String containerId : new String[]{"detailBullets_feature_div", "detailBulletsWrapper_feature_div"}) {
            Element container = doc.getElementById(containerId);
            if (container == null) continue;
            for (Element listItem : container.select("li")) {
                Integer pages = parsePageCountText(listItem.text());
                if (pages != null) return pages;
            }
        }

        // Layout 3: the older "Product Details" table.
        Element detailsTable = doc.getElementById("productDetailsTable");
        if (detailsTable != null) {
            Integer pages = parsePageCountText(detailsTable.text());
            if (pages != null) return pages;
        }

        return null;
    }

    private Integer parsePageCountText(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Matcher matcher = PAGE_COUNT_TEXT_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        try {
            String digits = NON_DIGIT_PATTERN.matcher(matcher.group(1)).replaceAll("");
            if (digits.isEmpty()) return null;
            int pages = Integer.parseInt(digits);
            return pages > 0 ? pages : null;
        } catch (NumberFormatException e) {
            log.warn("Error parsing page count: {}, error: {}", text, e.getMessage());
            return null;
        }
    }

    private Document fetchDocument(String url) {
        String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
        String amazonCookie = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getCookie();

        if (providerGuard.isBlocked(MetadataProvider.Amazon, amazonCookie)) {
            log.debug("Amazon: skipping request during anti-bot cooldown. URL: {}", url);
            throw new AmazonAntiScrapingException("Amazon anti-bot cooldown");
        }
        providerGuard.awaitTurn(MetadataProvider.Amazon);
        LocaleInfo localeInfo = getLocaleInfoForDomain(domain);

        Optional<BrowserPageFetcher.FetchedPage> browserPage =
                browserPageFetcher.fetch(url, Map.of("Accept-Language", localeInfo.acceptLanguage), html -> !isBotChallenge(html));
        if (browserPage.isPresent()) {
            return checkBrowserPage(browserPage.get(), url, amazonCookie);
        }

        try {
            Connection connection = Jsoup.connect(url)
                    .header("accept", "text/html, application/json")
                    .header("accept-language", localeInfo.acceptLanguage)
                    .header("content-type", "application/json")
                    .header("device-memory", "8")
                    .header("downlink", "10")
                    .header("dpr", "2")
                    .header("ect", "4g")
                    .header("origin", "https://www.amazon." + domain)
                    .header("priority", "u=1, i")
                    .header("rtt", "50")
                    .header("sec-ch-device-memory", "8")
                    .header("sec-ch-dpr", "2")
                    .header("sec-ch-ua", "\"Google Chrome\";v=\"137\", \"Chromium\";v=\"137\", \"Not_A Brand\";v=\"24\"")
                    .header("sec-ch-ua-mobile", "?0")
                    .header("sec-ch-ua-platform", "\"macOS\"")
                    .header("sec-ch-viewport-width", "1170")
                    .header("sec-fetch-dest", "empty")
                    .header("sec-fetch-mode", "cors")
                    .header("sec-fetch-site", "same-origin")
                    .header("user-agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36")
                    .header("viewport-width", "1170")
                    .header("x-amz-amabot-click-attributes", "disable")
                    .header("x-requested-with", "XMLHttpRequest")
                    .method(Connection.Method.GET);

            if (amazonCookie != null && !amazonCookie.isBlank()) {
                connection.header("cookie", amazonCookie);
            }

            Connection.Response response = connection.execute();
            String body = response.body();
            if (isBotChallenge(body)) {
                log.info("Amazon returned a bot-check page instead of content. Please note: this is NOT a Trove bug. Action required: Update cookies or select an alternative metadata source in the Metadata 2 UI. URL: {}", url);
                providerGuard.markBlocked(MetadataProvider.Amazon, amazonCookie);
                throw new AmazonAntiScrapingException("Amazon bot challenge");
            }
            providerGuard.clearBlock(MetadataProvider.Amazon);
            return Jsoup.parse(body, url);
        } catch (HttpStatusException e) {
            if (e.getStatusCode() == 503) {
                log.info("Amazon service unavailable (503). Please note: this is NOT a Trove bug. Likely causes include: rate-limiting or failed captcha. Action required: Update cookies or select an alternative metadata source in the Metadata 2 UI. URL: {}", url);
                providerGuard.markBlocked(MetadataProvider.Amazon, amazonCookie);
                throw new AmazonAntiScrapingException("Amazon 503 Anti-Scraping");
            }
            if (e.getStatusCode() == 500) {
                log.info("Amazon internal server error (500). Please note: this is NOT a Trove bug. Likely causes include: temporary server issues or anti-bot measures. Action required: Retry later or select an alternative metadata source in the Metadata 2 UI. URL: {}", url);
                throw new AmazonAntiScrapingException("Amazon 500 Internal Server Error");
            }
            log.error("HTTP error fetching URL. Status={}, URL=[{}]", e.getStatusCode(), url, e);
            throw new RuntimeException(e);
        } catch (IOException e) {
            log.error("Error parsing url: {}", url, e);
            throw new RuntimeException(e);
        }
    }

    private Document checkBrowserPage(BrowserPageFetcher.FetchedPage page, String url, String amazonCookie) {
        if (!page.ready() || isBotChallenge(page.html()) || page.status() == 503) {
            log.info("Amazon kept serving a bot check (or 503) to the headless browser. Please note: this is NOT a Trove bug. URL: {}", url);
            providerGuard.markBlocked(MetadataProvider.Amazon, amazonCookie);
            throw new AmazonAntiScrapingException("Amazon bot challenge (browser)");
        }
        providerGuard.clearBlock(MetadataProvider.Amazon);
        return Jsoup.parse(page.html(), page.url());
    }

    // Amazon answers suspected bots with HTTP 200 and a challenge page rather than an error:
    // either Akamai's JS proof-of-work interstitial (bm-verify, POSTed to /_sec/verify) or the
    // classic "enter the characters you see" captcha. Parsed as content, both look like "no results".
    static boolean isBotChallenge(String html) {
        return html != null && (html.contains("/_sec/verify")
                || html.contains("bm-verify")
                || html.contains("validateCaptcha")
                || html.contains("opfcaptcha"));
    }

    private static LocaleInfo getLocaleInfoForDomain(String domain) {
        return DOMAIN_LOCALE_MAP.getOrDefault(domain, DEFAULT_LOCALE_INFO);
    }

    private static LocalDate parseDate(String dateString, LocaleInfo localeInfo) {
        if (dateString == null || dateString.trim().isEmpty()) {
            return null;
        }

        String trimmedDate = dateString.trim();

        for (String pattern : DATE_PATTERNS) {
            try {
                return LocalDate.parse(trimmedDate, DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
            } catch (DateTimeParseException ignored) {
            }
        }

        if (!"en".equals(localeInfo.locale().getLanguage())) {
            for (String pattern : DATE_PATTERNS) {
                try {
                    return LocalDate.parse(trimmedDate, DateTimeFormatter.ofPattern(pattern, localeInfo.locale()));
                } catch (DateTimeParseException ignored) {
                }
            }
        }

        log.warn("Failed to parse date '{}' with any known format for locale {}", dateString, localeInfo.locale());
        return null;
    }

    private LocalDate parseDate(String dateString) {
        String domain = appSettingService.getAppSettings().getMetadataProviderSettings().getAmazon().getDomain();
        return parseDate(dateString, getLocaleInfoForDomain(domain));
    }

    private String cleanDescriptionHtml(String html) {
        try {
            Document document = Jsoup.parse(html);
            document.select("span.a-text-bold").tagName("b").removeAttr("class");
            document.select("span.a-text-italic").tagName("i").removeAttr("class");
            for (Element span : document.select("span.a-list-item")) {
                span.unwrap();
            }
            document.select("ol.a-ordered-list.a-vertical").tagName("ol").removeAttr("class");
            document.select("ul.a-unordered-list.a-vertical").tagName("ul").removeAttr("class");
            for (Element span : document.select("span")) {
                span.unwrap();
            }
            document.select("li").forEach(li -> {
                Element prev = li.previousElementSibling();
                if (prev != null && "br".equals(prev.tagName())) {
                    prev.remove();
                }
                Element next = li.nextElementSibling();
                if (next != null && "br".equals(next.tagName())) {
                    next.remove();
                }
            });
            document.select("p").stream()
                    .filter(p -> p.text().trim().isEmpty())
                    .forEach(Element::remove);

            // Remove excessive line breaks (more than 2 consecutive <br> tags)
            Elements brTags = document.select("br");
            for (int i = 0; i < brTags.size(); i++) {
                Element br = brTags.get(i);
                int consecutiveBrCount = 1;
                Element next = br.nextElementSibling();

                // Count consecutive <br> tags
                while (next != null && "br".equals(next.tagName())) {
                    consecutiveBrCount++;
                    Element temp = next;
                    next = next.nextElementSibling();

                    // Remove extra <br> tags beyond the first two
                    if (consecutiveBrCount > 2) {
                        temp.remove();
                    }
                }
            }

            // Clean up any remaining whitespace issues
            String cleanedHtml = document.body().html();

            // Replace multiple consecutive <br> patterns that might still exist
            cleanedHtml = MULTIPLE_BR_CLOSING_TAGS_PATTERN.matcher(cleanedHtml).replaceAll("<br><br>");
            cleanedHtml = MULTIPLE_BR_TAGS_PATTERN.matcher(cleanedHtml).replaceAll("<br><br>");

            // Remove leading/trailing <br> tags
            cleanedHtml = LEADING_BR_TAGS_PATTERN.matcher(cleanedHtml).replaceAll("");
            cleanedHtml = TRAILING_BR_TAGS_PATTERN.matcher(cleanedHtml).replaceAll("");

            return cleanedHtml;
        } catch (Exception e) {
            log.warn("Error cleaning html description, Error: {}", e.getMessage());
        }
        return html;
    }
}
