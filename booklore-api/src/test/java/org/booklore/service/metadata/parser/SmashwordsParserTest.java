package org.booklore.service.metadata.parser;

import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.request.FetchMetadataRequest;
import org.booklore.model.enums.MetadataProvider;
import org.booklore.service.metadata.smashwords.SmashwordsBook;
import org.booklore.service.metadata.smashwords.SmashwordsCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmashwordsParserTest {

    private SmashwordsCatalog catalog;
    private SmashwordsParser parser;

    @BeforeEach
    void setUp() {
        catalog = mock(SmashwordsCatalog.class);
        when(catalog.isReady()).thenReturn(true);
        parser = new SmashwordsParser(catalog);
    }

    // --- mapping --------------------------------------------------------------------------------

    @Test
    void mapsTheCatalogueRecord() {
        SmashwordsBook record = new SmashwordsBook("1092", "Origin Scroll (Targa Trilogy #1)",
                List.of(contributor("Second Author", "A01", 1), contributor("Ed Itor", "B01", 0), contributor("First Author", "A01", 0)),
                "9781452300054", new SmashwordsBook.Language("ger", "German"),
                "First paragraph.\r\n\r\nSecond paragraph.", "Short.",
                List.of(new SmashwordsBook.Category("General", List.of(category("Fiction"), category("Fantasy"))),
                        new SmashwordsBook.Category("Epic", List.of(category("Fiction"), category("Fantasy")))),
                List.of(new SmashwordsBook.Series("Targa Trilogy", "1")),
                new SmashwordsBook.Publisher("Indie House"), 1771548462000L, 1204876800000L,
                "bookCovers/1a20090d-c24b-4ceb-b31c-edd8a39138a6.jpg", true);

        BookMetadata m = SmashwordsParser.toMetadata(record);

        assertThat(m.getProvider()).isEqualTo(MetadataProvider.Smashwords);
        assertThat(m.getTitle()).isEqualTo("Origin Scroll");
        assertThat(m.getAuthors()).containsExactly("First Author", "Second Author");
        assertThat(m.getDescription()).isEqualTo("First paragraph.\n\nSecond paragraph.");
        assertThat(m.getPublisher()).isEqualTo("Indie House");
        assertThat(m.getPublishedDate()).isEqualTo(LocalDate.of(2008, 3, 7)); // the original publication, not Smashwords'
        assertThat(m.getIsbn13()).isEqualTo("9781452300054");
        assertThat(m.getLanguage()).isEqualTo("de");
        assertThat(m.getCategories()).containsExactly("Fiction", "Fantasy", "Epic");
        assertThat(m.getSeriesName()).isEqualTo("Targa Trilogy");
        assertThat(m.getSeriesNumber()).isEqualTo(1f);
        assertThat(m.getThumbnailUrl()).isEqualTo("https://dwtr67e3ikfml.cloudfront.net/bookCovers/1a20090d-c24b-4ceb-b31c-edd8a39138a6.jpg");
        assertThat(m.getExternalUrl()).isEqualTo("https://www.smashwords.com/books/view/1092");
    }

    @Test
    void editorsStandInForAuthorsAndTheShortDescriptionForALongOne() {
        SmashwordsBook anthology = new SmashwordsBook("5", "Tales", List.of(contributor("The Editor", "B01", 0), contributor("Cover Artist", "A36", 0)),
                null, null, " ", "Short one.", null, null, null, 1204907120000L, 0L, null, true);

        BookMetadata m = SmashwordsParser.toMetadata(anthology);

        assertThat(m.getAuthors()).containsExactly("The Editor");
        assertThat(m.getDescription()).isEqualTo("Short one.");
        assertThat(m.getPublishedDate()).isEqualTo(LocalDate.of(2008, 3, 7));
        assertThat(m.getThumbnailUrl()).isNull();
        assertThat(m.getSeriesName()).isNull();
    }

    @Test
    void seriesNoteIsRemovedOnlyWhenItNamesTheSeries() {
        assertThat(SmashwordsParser.cleanTitle(titled("Dark Quest (Targa Trilogy #2)", "Targa Trilogy", "2"))).isEqualTo("Dark Quest");
        assertThat(SmashwordsParser.cleanTitle(titled("Sentence of Marriage (Promises to Keep: Book 1)", "Promises To Keep", "1"))).isEqualTo("Sentence of Marriage");
        assertThat(SmashwordsParser.cleanTitle(titled("Boob Tube (A Soap Opera Novel)", null, null))).isEqualTo("Boob Tube (A Soap Opera Novel)");
        assertThat(SmashwordsParser.cleanTitle(titled("Boob Tube (A Soap Opera Novel)", "Other Series", "1"))).isEqualTo("Boob Tube (A Soap Opera Novel)");
        assertThat(SmashwordsParser.cleanTitle(titled("(Targa Trilogy #1)", "Targa Trilogy", "1"))).isEqualTo("(Targa Trilogy #1)");
    }

    @Test
    void coverPathsThatCouldLeaveTheCoverHostAreDropped() {
        assertThat(SmashwordsParser.coverUrl("/bookCovers/a.jpg")).isEqualTo("https://dwtr67e3ikfml.cloudfront.net/bookCovers/a.jpg");
        assertThat(SmashwordsParser.coverUrl("bookCovers/../../x.jpg")).isNull();
        assertThat(SmashwordsParser.coverUrl("//evil.example/x.jpg")).isEqualTo("https://dwtr67e3ikfml.cloudfront.net/evil.example/x.jpg");
        assertThat(SmashwordsParser.coverUrl("http://evil.example/x.jpg")).isNull();
        assertThat(SmashwordsParser.coverUrl("bookCovers/a b.jpg")).isNull();
        assertThat(SmashwordsParser.coverUrl(null)).isNull();
    }

    @Test
    void languageCodesBecomeTwoLetterOnes() {
        assertThat(SmashwordsParser.language(new SmashwordsBook.Language("eng", "English"))).isEqualTo("en");
        assertThat(SmashwordsParser.language(new SmashwordsBook.Language("fre", "French"))).isEqualTo("fr");
        assertThat(SmashwordsParser.language(new SmashwordsBook.Language("deu", "German"))).isEqualTo("de");
        assertThat(SmashwordsParser.language(new SmashwordsBook.Language("haw", "Hawaiian"))).isEqualTo("haw");
        assertThat(SmashwordsParser.language(new SmashwordsBook.Language("und", "Unknown"))).isNull();
        assertThat(SmashwordsParser.language(null)).isNull();
    }

    @Test
    void isbnsAreCheckedAndIsbn10sConverted() {
        assertThat(SmashwordsParser.isbn13("978-1-4523-0005-4")).isEqualTo("9781452300054");
        assertThat(SmashwordsParser.isbn13("0-306-40615-2")).isEqualTo("9780306406157");
        assertThat(SmashwordsParser.isbn13("1000000030")).isEqualTo("9781000000030");
        assertThat(SmashwordsParser.isbn13("9781452300055")).isNull();
        assertThat(SmashwordsParser.isbn13("12345")).isNull();
        assertThat(SmashwordsParser.isbn13(null)).isNull();
    }

    @Test
    void seriesNumbersThatArentNumbersAreDropped() {
        assertThat(SmashwordsParser.seriesNumber("2")).isEqualTo(2f);
        assertThat(SmashwordsParser.seriesNumber("2.5")).isEqualTo(2.5f);
        assertThat(SmashwordsParser.seriesNumber("")).isNull();
        assertThat(SmashwordsParser.seriesNumber("Two")).isNull();
    }

    @Test
    void authorsMatchByTheirNamesNotTheirInitials() {
        assertThat(SmashwordsParser.authorMatches("Coker, Mark", List.of("Mark Coker"))).isTrue();
        assertThat(SmashwordsParser.authorMatches("Mark Coker, Lesleyann Coker", List.of("Lesleyann Coker"))).isTrue();
        assertThat(SmashwordsParser.authorMatches("J. R. Ward", List.of("J.R. Ward"))).isTrue();
        assertThat(SmashwordsParser.authorMatches("Coker", List.of("Mark Coker"))).isTrue();
        assertThat(SmashwordsParser.authorMatches("S.B.", List.of("S.B."))).isTrue();
        assertThat(SmashwordsParser.authorMatches("Mark Coker", List.of("Jane Coker"))).isFalse();
        assertThat(SmashwordsParser.authorMatches("Mark Coker", List.of("Someone Else"))).isFalse();
        // "Surname, Given" is one name, not two one-word names
        assertThat(SmashwordsParser.authorMatches("Rose, Jenna", List.of("Jenna Rose"))).isTrue();
        assertThat(SmashwordsParser.authorMatches("Rose, Jenna", List.of("Jenna Masters"))).isFalse();
        assertThat(SmashwordsParser.authorMatches("Chrysalis, Mark Coker", List.of("Chrysalis"))).isTrue();
    }

    // --- picking the book -------------------------------------------------------------------------

    private static final SmashwordsBook LEIA_1 = leia("1692481", "Princess Leia Orgasma: A Sexy Star Wars Parody", "1", "9798227355478");
    private static final SmashwordsBook LEIA_2 = leia("1746944", "Princess Leia Orgasma: Sexy Concubine", "2", "9798230877622");
    private static final SmashwordsBook LEIA_3 = leia("1895122", "Princess Leia Orgasma: Forest Slut", "3", "9798232615475");
    private static final SmashwordsBook LEIA_BOX = leia("1972227", "Princess Leia Orgasma: Galactic Slut - Box Set Books 1-3", "", "9798232880422");

    @Test
    void seriesNumberTellsTheBookFromSiblingsThatStartWithItsTitle() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_3, LEIA_2, LEIA_BOX, LEIA_1));

        BookMetadata found = parser.fetchTopMetadata(seriesBook(1f), request("Princess Leia Orgasma", "Riley Rose", "9798319032256"));

        assertThat(found.getExternalUrl()).endsWith("/1692481");
    }

    @Test
    void siblingWithOneWordDifferentIsNotTaken() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_3, LEIA_BOX, LEIA_2));

        // "Galactic Slut" is the box set's name; the single books share every other word with it.
        assertThat(parser.fetchTopMetadata(seriesBook(null), request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null))).isNull();
        // It's still offered to pick from.
        assertThat(parser.fetchMetadata(seriesBook(null), request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null)))
                .extracting(BookMetadata::getExternalUrl).contains("https://www.smashwords.com/books/view/1972227");
    }

    @Test
    void bookMarkedAsABoxSetTakesTheBoxSet() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_3, LEIA_BOX, LEIA_2));
        Book boxSet = seriesBook(null);
        boxSet.getMetadata().setBoxSet(true);

        BookMetadata found = parser.fetchTopMetadata(boxSet, request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null));

        assertThat(found.getExternalUrl()).endsWith("/1972227");
        assertThat(found.getBoxSet()).isTrue();
        // and it's first in the list to pick from
        assertThat(parser.fetchMetadata(boxSet, request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null)).getFirst()
                .getExternalUrl()).endsWith("/1972227");
    }

    @Test
    void bookMarkedAsABoxSetDoesNotTakeOneOfItsBooks() {
        // A box set titled with just the series name: Book 1's title has every word of it.
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_1, LEIA_2, LEIA_BOX));
        Book unmarked = seriesBook(null);
        Book boxSet = seriesBook(null);
        boxSet.getMetadata().setBoxSet(true);

        assertThat(parser.fetchTopMetadata(unmarked, request("Princess Leia Orgasma", "Riley Rose", null)).getExternalUrl()).endsWith("/1692481");
        assertThat(parser.fetchTopMetadata(boxSet, request("Princess Leia Orgasma", "Riley Rose", null)).getExternalUrl()).endsWith("/1972227");

        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_1, LEIA_2));
        assertThat(parser.fetchTopMetadata(boxSet, request("Princess Leia Orgasma", "Riley Rose", null))).isNull();
    }

    @Test
    void singleBooksAreNotMarked() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_2));

        assertThat(parser.fetchTopMetadata(seriesBook(2f), request("Princess Leia Orgasma: Sexy Concubine", "Riley Rose", null)).getBoxSet()).isNull();
    }

    @Test
    void exactTitleIsTakenOverAPartialOne() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_1, LEIA_2));

        BookMetadata found = parser.fetchTopMetadata(seriesBook(null), request("Princess Leia Orgasma: Sexy Concubine", "Riley Rose", null));

        assertThat(found.getExternalUrl()).endsWith("/1746944");
    }

    @Test
    void anotherAuthorsBookIsNotTaken() {
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_2));

        assertThat(parser.fetchTopMetadata(null, request("Princess Leia Orgasma: Sexy Concubine", "Someone Else", null))).isNull();
        assertThat(parser.fetchTopMetadata(null, request("Princess Leia Orgasma: Sexy Concubine", null, null))).isNotNull();
    }

    @Test
    void isbnOfAnotherBookFallsBackToTheSearch() {
        when(catalog.findByIsbn("9798230877622")).thenReturn(List.of(LEIA_2));
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_3));

        BookMetadata found = parser.fetchTopMetadata(seriesBook(3f), request("Princess Leia Orgasma: Forest Slut", "Riley Rose", "9798230877622"));

        assertThat(found.getExternalUrl()).endsWith("/1895122");
    }

    @Test
    void isbnMatchIsTakenWithoutSearching() {
        when(catalog.findByIsbn("9798230877622")).thenReturn(List.of(LEIA_2));

        BookMetadata found = parser.fetchTopMetadata(seriesBook(2f), request("Princess Leia Orgasma: Sexy Concubine", "Riley Rose", "979-8-2308-7762-2"));

        assertThat(found.getExternalUrl()).endsWith("/1746944");
        verify(catalog, never()).search(any(), any(), anyInt());
    }

    @Test
    void anAuthorAloneIsTooVagueToPickABook() {
        assertThat(parser.fetchTopMetadata(null, request(null, "Riley Rose", null))).isNull();
        verify(catalog, never()).search(any(), any(), anyInt());
    }

    @Test
    void listHasTheIsbnMatchFirstThenTheClosestAndNoRepeats() {
        when(catalog.findByIsbn("9798230877622")).thenReturn(List.of(LEIA_2));
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_1, LEIA_2, LEIA_3));

        List<BookMetadata> found = parser.fetchMetadata(seriesBook(3f), request("Princess Leia Orgasma: Forest Slut", "Riley Rose", "9798230877622"));

        assertThat(found).extracting(BookMetadata::getExternalUrl).containsExactly(
                "https://www.smashwords.com/books/view/1746944",
                "https://www.smashwords.com/books/view/1895122",
                "https://www.smashwords.com/books/view/1692481");
    }

    @Test
    void listIsCappedAtTenResults() {
        List<SmashwordsBook> many = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            many.add(leia(String.valueOf(i), "Princess Leia Orgasma " + i, String.valueOf(i), null));
        }
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(many);

        assertThat(parser.fetchMetadata(null, request("Princess Leia Orgasma", null, null))).hasSize(SmashwordsParser.MAX_RESULTS);
    }

    @Test
    void nothingUntilTheCatalogueIsDownloaded() {
        when(catalog.isReady()).thenReturn(false);

        assertThat(parser.fetchMetadata(null, request("Princess Leia Orgasma", "Riley Rose", "9798230877622"))).isEmpty();
        assertThat(parser.fetchTopMetadata(null, request("Princess Leia Orgasma", "Riley Rose", "9798230877622"))).isNull();
        verify(catalog, never()).findByIsbn(any());
        verify(catalog, never()).search(any(), any(), anyInt());
    }

    // --- helpers --------------------------------------------------------------------------------

    private static SmashwordsBook leia(String id, String title, String number, String isbn) {
        return new SmashwordsBook(id, title, List.of(contributor("Riley Rose", "A01", 0)), isbn, new SmashwordsBook.Language("eng", "English"),
                "Description of " + title, null, null, List.of(new SmashwordsBook.Series("Princess Leia Orgasma", number)),
                new SmashwordsBook.Publisher("Riley Rose"), 1771548462000L, 1771488000000L, "bookCovers/" + id + ".jpg", true);
    }

    private static SmashwordsBook titled(String title, String series, String number) {
        return new SmashwordsBook("1", title, null, null, null, null, null, null,
                series == null ? null : List.of(new SmashwordsBook.Series(series, number)), null, null, null, null, true);
    }

    private static SmashwordsBook.Contributor contributor(String name, String role, int ord) {
        return new SmashwordsBook.Contributor(new SmashwordsBook.Account(name), role, ord);
    }

    private static SmashwordsBook.Category category(String name) {
        return new SmashwordsBook.Category(name, null);
    }

    private static Book seriesBook(Float number) {
        return Book.builder().id(1L).metadata(BookMetadata.builder().seriesName("Princess Leia Orgasma").seriesNumber(number).build()).build();
    }

    private static FetchMetadataRequest request(String title, String author, String isbn) {
        return FetchMetadataRequest.builder().title(title).author(author).isbn(isbn).build();
    }

    @Test
    void savesTheSmashwordsIdRatingAndNumberOfRatings() {
        BookMetadata rated = SmashwordsParser.toMetadata(new SmashwordsBook("1138782", "Rated", null, null, null, null, null, null,
                null, null, null, null, null, true, 4.0, 1, true));
        assertThat(rated.getSmashwordsId()).isEqualTo("1138782");
        assertThat(rated.getSmashwordsRating()).isEqualTo(4.0);
        assertThat(rated.getSmashwordsReviewCount()).isEqualTo(1);

        BookMetadata unrated = SmashwordsParser.toMetadata(LEIA_2);
        assertThat(unrated.getSmashwordsId()).isEqualTo("1746944");
        assertThat(unrated.getSmashwordsRating()).isNull();
        assertThat(unrated.getSmashwordsReviewCount()).isNull();

        BookMetadata nonsense = SmashwordsParser.toMetadata(new SmashwordsBook("1", "Odd", null, null, null, null, null, null,
                null, null, null, null, null, true, 9.0, 3, null));
        assertThat(nonsense.getSmashwordsRating()).isNull();
        assertThat(nonsense.getSmashwordsReviewCount()).isNull();
    }

    @Test
    void smashwordsOwnBoxSetMarkCountsWhenTheTitleDoesNotSaySo() {
        SmashwordsBook remy = new SmashwordsBook("1728987", "Remy and the Sex Monsters", List.of(contributor("Riley Rose", "A01", 0)),
                null, null, null, null, null, null, null, null, null, null, true, null, null, true);
        assertThat(SmashwordsParser.toMetadata(remy).getBoxSet()).isTrue();
        assertThat(SmashwordsParser.toMetadata(LEIA_BOX).getBoxSet()).isTrue();
        assertThat(SmashwordsParser.toMetadata(LEIA_2).getBoxSet()).isNull();

        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(remy));
        Book single = Book.builder().id(2L).metadata(BookMetadata.builder().build()).build();
        Book boxSet = Book.builder().id(3L).metadata(BookMetadata.builder().boxSet(true).build()).build();
        // A book called a little differently is one of its books, unless it's marked as a box set too.
        assertThat(parser.fetchTopMetadata(single, request("Remy and the Monsters", "Riley Rose", null))).isNull();
        assertThat(parser.fetchTopMetadata(boxSet, request("Remy and the Monsters", "Riley Rose", null))).isNotNull();
        // The same title is the same book either way.
        assertThat(parser.fetchTopMetadata(single, request("Remy and the Sex Monsters", "Riley Rose", null))).isNotNull();
    }

    @Test
    void aSavedSmashwordsIdFindsTheBookWithoutSearching() {
        when(catalog.findById("1972227")).thenReturn(LEIA_BOX);
        Book book = seriesBook(null);
        book.getMetadata().setSmashwordsId("1972227");
        book.getMetadata().setBoxSet(true);

        BookMetadata found = parser.fetchTopMetadata(book, request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null));

        assertThat(found.getExternalUrl()).endsWith("/1972227");
        verify(catalog, never()).search(any(), any(), anyInt());
        assertThat(parser.fetchMetadata(book, request("Princess Leia Orgasma: Galactic Slut", "Riley Rose", null)).getFirst()
                .getSmashwordsId()).isEqualTo("1972227");
    }

    @Test
    void aSavedIdOfAnotherBookIsIgnored() {
        when(catalog.findById("1895122")).thenReturn(LEIA_3);
        when(catalog.search(anyString(), any(), anyInt())).thenReturn(List.of(LEIA_3, LEIA_2));
        Book book = seriesBook(2f);
        book.getMetadata().setSmashwordsId("1895122");

        BookMetadata found = parser.fetchTopMetadata(book, request("Princess Leia Orgasma: Sexy Concubine", "Riley Rose", null));

        assertThat(found.getSmashwordsId()).isEqualTo("1746944");
    }
}
