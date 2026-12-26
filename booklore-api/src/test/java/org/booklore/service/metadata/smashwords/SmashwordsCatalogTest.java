package org.booklore.service.metadata.smashwords;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmashwordsCatalogTest {

    private static final URI DUMP = URI.create("https://dump.example/books.latest.gz");

    @TempDir
    Path root;

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final List<SmashwordsCatalog> opened = new ArrayList<>();
    private HttpClient http;

    @BeforeEach
    void setUp() {
        http = mock(HttpClient.class);
    }

    @AfterEach
    void closeCatalogues() {
        opened.forEach(SmashwordsCatalog::close);
    }

    @Test
    void downloadsTheDumpAndLooksBooksUp() throws Exception {
        respond(ok(gzip(BOOK_TUBE, VOYAGERS, DRAGONS, "not json", "{\"id\":\"9\"}"), "\"v1\"", "Fri, 25 Dec 2026 13:59:23 GMT"));
        SmashwordsCatalog catalog = catalog();

        AtomicLong lastCount = new AtomicLong();
        SmashwordsCatalog.UpdateResult result = catalog.update((fraction, books) -> lastCount.set(books), () -> false);

        assertThat(result.changed()).isTrue();
        assertThat(result.books()).isEqualTo(3); // the unparseable line and the book with no title are skipped
        assertThat(result.sourceDate()).isEqualTo(Instant.parse("2026-12-25T13:59:23Z"));
        assertThat(lastCount).hasValue(3);
        assertThat(catalog.isReady()).isTrue();
        assertThat(catalog.status()).hasValueSatisfying(s -> assertThat(s.books()).isEqualTo(3));

        assertThat(catalog.findByIsbn("9781452300054")).extracting(SmashwordsBook::title).containsExactly("Boob Tube (A Soap Opera Novel)");
        assertThat(catalog.findByIsbn("978145230005")).isEmpty();
        assertThat(catalog.search("boob tube", "Mark Coker", 5)).extracting(SmashwordsBook::id).first().isEqualTo("3");
        assertThat(catalog.search("Dragons Onyx", null, 5)).extracting(SmashwordsBook::id).containsExactly("12");
        assertThat(catalog.search(null, "Philip Shelton", 5)).extracting(SmashwordsBook::id).containsExactly("6");
        assertThat(catalog.search(" ", null, 5)).isEmpty();
        // Only what Trove uses is kept, and the long description wins over the short one.
        SmashwordsBook kept = catalog.findByIsbn("9781452300054").getFirst();
        assertThat(kept.longDescription()).startsWith("Welcome to Boob Tube");
        assertThat(kept.shortDescription()).isNull();
        assertThat(kept.authorNames()).containsExactly("Mark Coker", "Lesleyann Coker");
        assertThat(kept.rating()).isEqualTo(4.5);
        assertThat(kept.ratingCount()).isEqualTo(2);
        assertThat(kept.boxSet()).isTrue();
        assertThat(catalog.findByIsbn("9781934117057").getFirst().boxSet()).isNull();

        assertThat(catalog.findById("3")).extracting(SmashwordsBook::title).isEqualTo("Boob Tube (A Soap Opera Novel)");
        assertThat(catalog.findById(" 12 ")).extracting(SmashwordsBook::id).isEqualTo("12");
        assertThat(catalog.findById("999")).isNull();
        assertThat(catalog.findById("3 OR 6")).isNull();
        assertThat(catalog.findById(null)).isNull();
    }

    @Test
    void asksOnlyForAChangedDumpAndKeepsTheCopyWhenUnchanged() throws Exception {
        HttpResponse<InputStream> first = ok(gzip(BOOK_TUBE, VOYAGERS), "\"v1\"", null);
        HttpResponse<InputStream> unchanged = response(304, new byte[0], Map.of());
        respond(first, unchanged);
        SmashwordsCatalog catalog = catalog();
        catalog.update((f, b) -> { }, () -> false);
        Instant firstChecked = catalog.status().orElseThrow().checkedAt();

        SmashwordsCatalog.UpdateResult result = catalog.update((f, b) -> { }, () -> false);

        assertThat(result.changed()).isFalse();
        assertThat(result.books()).isEqualTo(2);
        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(2)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(requests.getAllValues().getFirst().headers().firstValue("If-None-Match")).isEmpty();
        assertThat(requests.getAllValues().getLast().headers().firstValue("If-None-Match")).hasValue("\"v1\"");
        assertThat(requests.getAllValues().getLast().uri()).isEqualTo(DUMP);
        assertThat(catalog.status().orElseThrow().checkedAt()).isAfterOrEqualTo(firstChecked);
        assertThat(catalog.findByIsbn("9781452300054")).hasSize(1);
    }

    @Test
    void newDumpReplacesTheOldCopy() throws Exception {
        respond(ok(gzip(BOOK_TUBE, VOYAGERS), "\"v1\"", null), ok(gzip(BOOK_TUBE, VOYAGERS, DRAGONS), "\"v2\"", null));
        SmashwordsCatalog catalog = catalog();
        catalog.update((f, b) -> { }, () -> false);
        assertThat(catalog.search("dragons onyx", null, 5)).isEmpty();

        catalog.update((f, b) -> { }, () -> false);

        assertThat(catalog.search("dragons onyx", null, 5)).extracting(SmashwordsBook::id).containsExactly("12");
        assertThat(indexDirs()).hasSize(1);
    }

    @Test
    void failedDownloadKeepsTheCopyInUse() throws Exception {
        byte[] full = gzip(BOOK_TUBE, VOYAGERS, DRAGONS);
        respond(ok(gzip(BOOK_TUBE, VOYAGERS), "\"v1\"", null), ok(Arrays.copyOf(full, full.length / 2), "\"v2\"", null));
        SmashwordsCatalog catalog = catalog();
        catalog.update((f, b) -> { }, () -> false);
        List<Path> before = indexDirs();

        assertThatThrownBy(() -> catalog.update((f, b) -> { }, () -> false)).isInstanceOf(IOException.class);

        assertThat(indexDirs()).isEqualTo(before);
        assertThat(catalog.findByIsbn("9781452300054")).hasSize(1);
        assertThat(catalog.status().orElseThrow().books()).isEqualTo(2);
    }

    @Test
    void dumpWithUnderHalfTheBooksIsRefused() throws Exception {
        respond(ok(gzip(BOOK_TUBE, VOYAGERS, DRAGONS), "\"v1\"", null), ok(gzip(BOOK_TUBE), "\"v2\"", null));
        SmashwordsCatalog catalog = catalog();
        catalog.update((f, b) -> { }, () -> false);

        assertThatThrownBy(() -> catalog.update((f, b) -> { }, () -> false))
                .isInstanceOf(IOException.class).hasMessageContaining("1 books against 3 last time");

        assertThat(catalog.status().orElseThrow().books()).isEqualTo(3);
        assertThat(indexDirs()).hasSize(1);
    }

    @Test
    void cancelledUpdateLeavesNothingBehind() throws Exception {
        String[] many = new String[3000];
        for (int i = 0; i < many.length; i++) {
            many[i] = book(String.valueOf(1000 + i), "Book " + i, null, "Author " + i, null, null);
        }
        respond(ok(gzip(many), "\"v1\"", null));
        SmashwordsCatalog catalog = catalog();

        assertThatThrownBy(() -> catalog.update((f, b) -> { }, () -> true)).isInstanceOf(CancellationException.class);

        assertThat(catalog.isReady()).isFalse();
        assertThat(indexDirs()).isEmpty();
    }

    @Test
    void errorAnswerIsAFailure() throws Exception {
        respond(response(503, new byte[0], Map.of()));
        SmashwordsCatalog catalog = catalog();

        assertThatThrownBy(() -> catalog.update((f, b) -> { }, () -> false)).isInstanceOf(IOException.class).hasMessageContaining("503");
        assertThat(catalog.isReady()).isFalse();
    }

    @Test
    void refusesToStartWithoutRoomForASecondCopy() {
        SmashwordsCatalog catalog = new SmashwordsCatalog(root, http, mapper, DUMP, Long.MAX_VALUE);
        opened.add(catalog);

        assertThatThrownBy(() -> catalog.update((f, b) -> { }, () -> false)).isInstanceOf(IOException.class).hasMessageContaining("MB free");
    }

    @Test
    void catalogueIsThereAfterARestart() throws Exception {
        respond(ok(gzip(BOOK_TUBE, VOYAGERS), "\"v1\"", null));
        catalog().update((f, b) -> { }, () -> false);

        SmashwordsCatalog afterRestart = catalog();

        assertThat(afterRestart.isReady()).isTrue();
        assertThat(afterRestart.isDue(Duration.ofDays(7))).isFalse();
        assertThat(afterRestart.search("world voyagers", null, 5)).extracting(SmashwordsBook::id).containsExactly("6");
    }

    @Test
    void dueWhenThereIsNoCatalogue() {
        SmashwordsCatalog catalog = catalog();

        assertThat(catalog.isReady()).isFalse();
        assertThat(catalog.isDue(Duration.ofDays(7))).isTrue();
        assertThat(catalog.status()).isEmpty();
        assertThat(catalog.search("boob tube", null, 5)).isEmpty();
    }

    @Test
    void foldTakesOffAccentsAndApostrophes() {
        assertThat(SmashwordsCatalog.fold("Dragons' Ónyx")).isEqualTo("dragons onyx");
        assertThat(SmashwordsCatalog.terms(SmashwordsCatalog.F_TITLE, "The Dragons’ Ónyx, the Dragons")).containsExactly("the", "dragons", "onyx");
    }

    // --- dump lines -----------------------------------------------------------------------------

    private static final String BOOK_TUBE = """
            {"adult":true,"id":"3","isbn13":"9781452300054","title":"Boob Tube (A Soap Opera Novel)",\
            "contributors":[{"account":{"display_name":"Lesleyann Coker"},"role":"A01","ord":1},\
            {"account":{"display_name":"Mark Coker"},"role":"A01","ord":0}],\
            "long_description":"Welcome to Boob Tube, a novel.","short_description":"Actress Gina Martin lands a role.",\
            "price":{"type":"FIXED_PRICE"},"published":true,"rating":4.5,"ratingCount":2,"box_set":true}""";
    private static final String VOYAGERS = book("6", "World Voyagers", "9781934117057", "Philip Shelton", null, null);
    private static final String DRAGONS = book("12", "Dragons' Ónyx (Sword of Heavens #6)", null, "Jo Wright", "Sword of Heavens", "6");

    private static String book(String id, String title, String isbn, String author, String series, String number) {
        Map<String, Object> book = new LinkedHashMap<>();
        book.put("id", id);
        book.put("title", title);
        if (isbn != null) book.put("isbn13", isbn);
        book.put("contributors", List.of(Map.of("account", Map.of("display_name", author), "role", "A01", "ord", 0)));
        if (series != null) book.put("series", List.of(Map.of("id", "1", "name", series, "number", number)));
        book.put("published", true);
        return JsonMapper.builder().build().writeValueAsString(book);
    }

    private static byte[] gzip(String... lines) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bytes)) {
            gz.write(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    // --- plumbing -------------------------------------------------------------------------------

    private SmashwordsCatalog catalog() {
        SmashwordsCatalog catalog = new SmashwordsCatalog(root, http, mapper, DUMP, 0);
        opened.add(catalog);
        return catalog;
    }

    private List<Path> indexDirs() throws IOException {
        try (Stream<Path> entries = Files.list(root)) {
            return entries.filter(p -> p.getFileName().toString().startsWith(SmashwordsCatalog.INDEX_PREFIX)).sorted().toList();
        }
    }

    private HttpResponse<InputStream> ok(byte[] body, String etag, String lastModified) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("content-length", List.of(String.valueOf(body.length)));
        headers.put("etag", List.of(etag));
        if (lastModified != null) headers.put("last-modified", List.of(lastModified));
        return response(200, body, headers);
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<InputStream> response(int status, byte[] body, Map<String, List<String>> headers) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        lenient().when(response.body()).thenReturn(new ByteArrayInputStream(body));
        lenient().when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        return response;
    }

    @SafeVarargs
    private void respond(HttpResponse<InputStream> first, HttpResponse<InputStream>... more) throws Exception {
        doReturn(first, (Object[]) more).when(http).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }
}
