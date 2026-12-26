package org.booklore.service.metadata.smashwords;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.codecs.lucene104.Lucene104Codec;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.booklore.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * A local, searchable copy of Smashwords' catalogue. Smashwords doesn't let apps search its store
 * (search needs a login and robots.txt bars it) and asks them to use its daily dump instead: every
 * published book as gzipped JSON Lines, about 700 MB (https://www.smashwords.com/llms.txt). This
 * downloads the dump, streaming it straight into a Lucene index under {@code <data>/smashwords}, and
 * looks books up there by ISBN, or by title and author.
 * <p>
 * A new copy is built beside the one in use and only replaces it once complete, so a failed or
 * cancelled download changes nothing. {@code catalog.json} names the copy in use.
 */
@Slf4j
@Service
public class SmashwordsCatalog {

    static final URI DUMP_URL = URI.create("https://sitemaps.smashwords.com/dev/books.latest.gz");
    static final String USER_AGENT = "Trove/1.0 (self-hosted book library; catalogue download)";
    /** Nearly three times what a built index takes (about 550 MB): the old copy stays until the new one is complete, and merging needs room. */
    static final long MIN_FREE_BYTES = 1_500L * 1024 * 1024;
    static final String STATE_FILE = "catalog.json";
    static final String INDEX_PREFIX = "index-";
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(2);
    private static final double RAM_BUFFER_MB = 48;
    private static final int MAX_QUERY_TERMS = 24;
    private static final DateTimeFormatter INDEX_NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    static final String F_ID = "id";
    static final String F_ISBN = "isbn";
    static final String F_TITLE = "title";
    static final String F_AUTHOR = "author";
    static final String F_RECORD = "record";

    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern APOSTROPHES = Pattern.compile("['’`]");
    private static final Pattern ISBN13 = Pattern.compile("97[89]\\d{10}");
    private static final Pattern SMASHWORDS_ID = Pattern.compile("\\d{1,12}");

    /** Words, lower-cased; accents and apostrophes are taken off first by {@link #fold}. */
    static final Analyzer ANALYZER = new Analyzer() {
        @Override
        protected TokenStreamComponents createComponents(String fieldName) {
            StandardTokenizer source = new StandardTokenizer();
            return new TokenStreamComponents(source, new LowerCaseFilter(source));
        }
    };

    @JsonIgnoreProperties(ignoreUnknown = true)
    record State(String index, long books, Instant checkedAt, Instant sourceDate, String etag) {
    }

    /** What the catalogue holds: how many books, when it was last confirmed current, and the dump's own date. */
    public record Status(long books, Instant checkedAt, Instant sourceDate) {
    }

    public record UpdateResult(boolean changed, long books, Instant sourceDate) {
    }

    @FunctionalInterface
    public interface Progress {
        /** {@code fraction} of the download read so far (0-1, or -1 when its size isn't known), and books indexed. */
        void update(double fraction, long books);
    }

    private record Opened(DirectoryReader reader, IndexSearcher searcher) {
    }

    private final Path root;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final URI dumpUrl;
    private final long minFreeBytes;
    private final ReentrantLock updateLock = new ReentrantLock();
    private final Object openLock = new Object();
    private volatile State state;
    private volatile Opened opened;
    private volatile boolean closed;

    @Autowired
    public SmashwordsCatalog(AppProperties appProperties, HttpClient httpClient, ObjectMapper objectMapper) {
        this(Path.of(appProperties.getPathConfig(), "smashwords"), httpClient, objectMapper, DUMP_URL, MIN_FREE_BYTES);
    }

    SmashwordsCatalog(Path root, HttpClient httpClient, ObjectMapper objectMapper, URI dumpUrl, long minFreeBytes) {
        this.root = root;
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.dumpUrl = dumpUrl;
        this.minFreeBytes = minFreeBytes;
    }

    /** True once a catalogue has been downloaded. */
    public boolean isReady() {
        State s = state();
        return s != null && Files.isDirectory(root.resolve(s.index()));
    }

    public boolean isUpdating() {
        return updateLock.isLocked();
    }

    public Optional<Status> status() {
        State s = state();
        return s == null || !isReady() ? Optional.empty() : Optional.of(new Status(s.books(), s.checkedAt(), s.sourceDate()));
    }

    /** True when there's no catalogue yet, or it was last confirmed current more than {@code maxAge} ago. */
    public boolean isDue(Duration maxAge) {
        State s = state();
        return !isReady() || s.checkedAt() == null || s.checkedAt().isBefore(Instant.now().minus(maxAge));
    }

    public List<SmashwordsBook> findByIsbn(String isbn13) {
        if (isbn13 == null || !ISBN13.matcher(isbn13).matches()) {
            return List.of();
        }
        return run(new TermQuery(new Term(F_ISBN, isbn13)), 5);
    }

    /** The book with this Smashwords ID, or null. */
    public SmashwordsBook findById(String id) {
        if (id == null || !SMASHWORDS_ID.matcher(id.strip()).matches()) {
            return null;
        }
        List<SmashwordsBook> found = run(new TermQuery(new Term(F_ID, id.strip())), 1);
        return found.isEmpty() ? null : found.getFirst();
    }

    /**
     * Books whose title has most of the title's words (all of them for one or two), with the closest
     * titles and those by the author first. With no title, books by any of the author's names.
     */
    public List<SmashwordsBook> search(String title, String author, int limit) {
        List<String> titleTerms = terms(F_TITLE, title);
        List<String> authorTerms = terms(F_AUTHOR, author);
        if (titleTerms.isEmpty() && authorTerms.isEmpty()) {
            return List.of();
        }
        BooleanQuery.Builder query = new BooleanQuery.Builder();
        if (!titleTerms.isEmpty()) {
            int required = titleTerms.size() <= 2 ? titleTerms.size() : (int) Math.ceil(titleTerms.size() * 0.6);
            query.add(anyOf(F_TITLE, titleTerms, required), BooleanClause.Occur.MUST);
            if (titleTerms.size() > 1) {
                query.add(new BoostQuery(new PhraseQuery(2, F_TITLE, titleTerms.toArray(String[]::new)), 2f), BooleanClause.Occur.SHOULD);
            }
        }
        if (!authorTerms.isEmpty()) {
            Query byAuthor = anyOf(F_AUTHOR, authorTerms, 1);
            if (titleTerms.isEmpty()) {
                query.add(byAuthor, BooleanClause.Occur.MUST);
            } else {
                query.add(new BoostQuery(byAuthor, 1.5f), BooleanClause.Occur.SHOULD);
            }
        }
        return run(query.build(), limit);
    }

    private static Query anyOf(String field, List<String> terms, int required) {
        BooleanQuery.Builder any = new BooleanQuery.Builder();
        terms.forEach(t -> any.add(new TermQuery(new Term(field, t)), BooleanClause.Occur.SHOULD));
        any.setMinimumNumberShouldMatch(required);
        return any.build();
    }

    private List<SmashwordsBook> run(Query query, int limit) {
        Opened current = acquire();
        if (current == null) {
            return List.of();
        }
        try {
            ScoreDoc[] hits = current.searcher().search(query, limit).scoreDocs;
            StoredFields stored = current.searcher().storedFields();
            List<SmashwordsBook> books = new ArrayList<>(hits.length);
            for (ScoreDoc hit : hits) {
                String json = stored.document(hit.doc, Set.of(F_RECORD)).get(F_RECORD);
                if (json != null) {
                    books.add(objectMapper.readValue(json, SmashwordsBook.class));
                }
            }
            return books;
        } catch (IOException | JacksonException e) {
            log.warn("Smashwords catalogue search failed: {}", e.getMessage());
            return List.of();
        } finally {
            release(current);
        }
    }

    /**
     * Downloads the dump and replaces the catalogue with it. Asks for it only if it changed since
     * the last download. The copy in use stays until the new one is built; on any failure, or a
     * dump with under half the books of the last one, it stays and the error is thrown.
     */
    public UpdateResult update(Progress progress, BooleanSupplier cancelled) throws IOException, InterruptedException {
        if (!updateLock.tryLock()) {
            throw new IllegalStateException("The Smashwords catalogue is already being updated");
        }
        try {
            Files.createDirectories(root);
            removeUnusedIndexes();
            long free = Files.getFileStore(root).getUsableSpace();
            if (free < minFreeBytes) {
                throw new IOException(String.format("Only %,d MB free in %s; updating the Smashwords catalogue needs %,d MB",
                        free / (1024 * 1024), root, minFreeBytes / (1024 * 1024)));
            }

            State previous = isReady() ? state() : null;
            HttpRequest.Builder request = HttpRequest.newBuilder(dumpUrl)
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", USER_AGENT)
                    .GET();
            if (previous != null && previous.etag() != null) {
                request.header("If-None-Match", previous.etag());
            }
            HttpResponse<InputStream> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() == 304 && previous != null) {
                    writeState(new State(previous.index(), previous.books(), Instant.now(), previous.sourceDate(), previous.etag()));
                    return new UpdateResult(false, previous.books(), previous.sourceDate());
                }
                if (response.statusCode() != 200) {
                    throw new IOException("Smashwords answered " + response.statusCode() + " to the catalogue download");
                }
                long size = response.headers().firstValueAsLong("content-length").orElse(-1);
                String etag = response.headers().firstValue("etag").orElse(null);
                Instant sourceDate = parseHttpDate(response.headers().firstValue("last-modified").orElse(null));

                // Unique even for two updates in the same second, so a build never lands on the copy in use.
                String name = INDEX_PREFIX + INDEX_NAME.format(Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 8);
                Path dir = root.resolve(name);
                long books;
                try {
                    CountingInputStream counted = new CountingInputStream(body);
                    books = build(dir, new GZIPInputStream(counted, 1 << 16), objectMapper,
                            count -> progress.update(size > 0 ? Math.min(1, (double) counted.count() / size) : -1, count), cancelled);
                    if (books == 0 || (previous != null && books * 2 < previous.books())) {
                        throw new IOException(String.format("The download had %,d books%s; keeping the catalogue already here",
                                books, previous != null ? String.format(" against %,d last time", previous.books()) : ""));
                    }
                } catch (IOException | RuntimeException e) {
                    deleteTree(dir);
                    throw e;
                }

                State next = new State(name, books, Instant.now(), sourceDate, etag);
                writeState(next);
                switchTo(next);
                removeUnusedIndexes();
                log.info("Smashwords catalogue updated: {} books", books);
                return new UpdateResult(true, books, sourceDate);
            }
        } finally {
            updateLock.unlock();
        }
    }

    /**
     * Indexes a stream of catalogue JSON lines into a new index at {@code dir}. Lines that don't
     * parse, and books without an ID or title, are skipped. {@code onProgress} gets the count so far.
     */
    static long build(Path dir, InputStream jsonLines, ObjectMapper mapper, LongConsumer onProgress,
                      BooleanSupplier cancelled) throws IOException {
        IndexWriterConfig config = new IndexWriterConfig(ANALYZER)
                .setCodec(new Lucene104Codec(Lucene104Codec.Mode.BEST_COMPRESSION))
                .setOpenMode(IndexWriterConfig.OpenMode.CREATE)
                .setRAMBufferSizeMB(RAM_BUFFER_MB);
        long books = 0;
        long skipped = 0;
        long lines = 0;
        try (Directory directory = FSDirectory.open(dir);
             IndexWriter writer = new IndexWriter(directory, config);
             BufferedReader reader = new BufferedReader(new InputStreamReader(jsonLines, StandardCharsets.UTF_8), 1 << 16)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if ((++lines & 1023) == 0) {
                    if (cancelled.getAsBoolean()) {
                        throw new CancellationException("Cancelled");
                    }
                    onProgress.accept(books);
                }
                if (line.isBlank()) {
                    continue;
                }
                Document doc;
                try {
                    doc = toDocument(mapper.readValue(line, SmashwordsBook.class), mapper);
                } catch (JacksonException e) {
                    doc = null;
                }
                if (doc == null) {
                    skipped++;
                    continue;
                }
                writer.addDocument(doc);
                books++;
            }
            onProgress.accept(books);
            // Searched, never written again: one segment is the smallest and quickest to search.
            writer.forceMerge(1);
            writer.commit();
        }
        if (skipped > 0) {
            log.info("Smashwords catalogue: skipped {} of {} lines that weren't usable books", skipped, lines);
        }
        return books;
    }

    static Document toDocument(SmashwordsBook book, ObjectMapper mapper) {
        if (book == null || isBlank(book.id()) || isBlank(book.title()) || Boolean.FALSE.equals(book.published())) {
            return null;
        }
        Document doc = new Document();
        doc.add(new StringField(F_ID, book.id().strip(), Field.Store.NO));
        if (book.isbn13() != null && ISBN13.matcher(book.isbn13().strip()).matches()) {
            doc.add(new StringField(F_ISBN, book.isbn13().strip(), Field.Store.NO));
        }
        doc.add(new TextField(F_TITLE, fold(book.title()), Field.Store.NO));
        for (String author : book.authorNames()) {
            doc.add(new TextField(F_AUTHOR, fold(author), Field.Store.NO));
        }
        doc.add(new StoredField(F_RECORD, mapper.writeValueAsString(slim(book))));
        return doc;
    }

    /** Only what Trove shows: the short description when there's no long one. */
    private static SmashwordsBook slim(SmashwordsBook b) {
        boolean hasLong = !isBlank(b.longDescription());
        return new SmashwordsBook(b.id(), b.title(), b.contributors(), b.isbn13(), b.language(),
                hasLong ? b.longDescription() : null, hasLong ? null : b.shortDescription(),
                b.categories(), b.series(), b.publisher(), b.publicationDate(), b.originalPublicationDate(), b.coverUrl(), null,
                b.rating(), b.ratingCount(), Boolean.TRUE.equals(b.boxSet()) ? Boolean.TRUE : null);
    }

    /** Lower-cased, accents and apostrophes taken off ("Dragons' Ónyx" reads as "dragons onyx"). */
    static String fold(String s) {
        if (s == null) {
            return "";
        }
        String n = DIACRITICS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("");
        return APOSTROPHES.matcher(n).replaceAll("").toLowerCase(Locale.ROOT);
    }

    static List<String> terms(String field, String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        try (TokenStream tokens = ANALYZER.tokenStream(field, fold(text))) {
            CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
            tokens.reset();
            while (tokens.incrementToken() && terms.size() < MAX_QUERY_TERMS) {
                terms.add(term.toString());
            }
            tokens.end();
        } catch (IOException e) {
            throw new UncheckedIOException(e); // reading a string doesn't fail
        }
        return List.copyOf(terms);
    }

    private Opened acquire() {
        while (!closed) {
            Opened current = opened != null ? opened : open();
            if (current == null) {
                return null;
            }
            if (current.reader().tryIncRef()) {
                return current;
            }
            // Closed by a switch to a newer copy just now; take that one.
        }
        return null;
    }

    private void release(Opened current) {
        try {
            current.reader().decRef();
        } catch (IOException e) {
            log.debug("Closing an old Smashwords catalogue reader failed: {}", e.getMessage());
        }
    }

    private Opened open() {
        synchronized (openLock) {
            if (opened != null || closed) {
                return opened;
            }
            State s = state();
            if (s == null) {
                return null;
            }
            Path dir = root.resolve(s.index());
            if (!Files.isDirectory(dir)) {
                return null;
            }
            try {
                Directory directory = FSDirectory.open(dir);
                DirectoryReader reader = DirectoryReader.open(directory);
                reader.getReaderCacheHelper().addClosedListener(key -> directory.close());
                opened = new Opened(reader, new IndexSearcher(reader));
                return opened;
            } catch (IOException e) {
                log.warn("Could not open the Smashwords catalogue in {}: {}", dir, e.getMessage());
                return null;
            }
        }
    }

    /** Searches from now on use {@code next}; ones still running finish on the old copy, which then closes. */
    private void switchTo(State next) {
        synchronized (openLock) {
            Opened previous = opened;
            state = next;
            opened = null;
            if (previous != null) {
                release(previous);
            }
        }
    }

    @PreDestroy
    void close() {
        synchronized (openLock) {
            closed = true;
            if (opened != null) {
                release(opened);
                opened = null;
            }
        }
    }

    private State state() {
        State s = state;
        if (s == null) {
            s = readState();
            state = s;
        }
        return s;
    }

    private State readState() {
        Path file = root.resolve(STATE_FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            State s = objectMapper.readValue(Files.readString(file), State.class);
            return s == null || isBlank(s.index()) || !s.index().startsWith(INDEX_PREFIX) || s.index().contains("/") ? null : s;
        } catch (IOException | JacksonException e) {
            log.warn("Could not read {}: {}", file, e.getMessage());
            return null;
        }
    }

    private void writeState(State s) throws IOException {
        Path file = root.resolve(STATE_FILE);
        Path temp = root.resolve(STATE_FILE + ".tmp");
        Files.writeString(temp, objectMapper.writeValueAsString(s));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        state = s;
    }

    /** Copies left by an earlier update or one that was interrupted. */
    private void removeUnusedIndexes() {
        State s = state();
        String current = s != null ? s.index() : null;
        try (Stream<Path> entries = Files.list(root)) {
            entries.filter(p -> p.getFileName().toString().startsWith(INDEX_PREFIX))
                    .filter(p -> !p.getFileName().toString().equals(current))
                    .forEach(SmashwordsCatalog::deleteTree);
        } catch (IOException e) {
            log.debug("Could not list {}: {}", root, e.getMessage());
        }
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.debug("Could not delete {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("Could not remove {}: {}", dir, e.getMessage());
        }
    }

    static Instant parseHttpDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static final class CountingInputStream extends FilterInputStream {
        private long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        long count() {
            return count;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            count += skipped;
            return skipped;
        }
    }
}
