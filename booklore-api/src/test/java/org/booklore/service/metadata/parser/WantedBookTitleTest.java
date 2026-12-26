package org.booklore.service.metadata.parser;

import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Goodreads and Amazon take a candidate only if it is the wanted book, not a sibling or a box set of it. */
class WantedBookTitleTest {

    interface Check {
        boolean wanted(String wantedTitle, BookMetadata candidate, Book book);
    }

    private static final String WANTED = "Princess Leia Orgasma: Galactic Slut";
    private static final String SERIES = "Princess Leia Orgasma";

    private static Book book(String series, Boolean boxSet) {
        return Book.builder().id(1L).metadata(BookMetadata.builder().seriesName(series).boxSet(boxSet).build()).build();
    }

    private static BookMetadata candidate(String title, String subtitle, String series) {
        return BookMetadata.builder().title(title).subtitle(subtitle).seriesName(series).build();
    }

    private static void checks(Check c) {
        // A sibling that shares the series name and differs only after it is another book,
        // whether the candidate or the book knows the series...
        assertThat(c.wanted(WANTED, candidate(SERIES, "Forest Slut", SERIES), book(null, null))).isFalse();
        assertThat(c.wanted(WANTED, candidate("Princess Leia Orgasma: Forest Slut", null, null), book(SERIES, null))).isFalse();
        // ...though the plain title check alone would take it.
        assertThat(TitleMatcher.matches(WANTED, "Princess Leia Orgasma: Forest Slut")).isTrue();
        // The book itself is still found, with or without the series name in its title.
        assertThat(c.wanted(WANTED, candidate(SERIES, "Galactic Slut", SERIES), book(SERIES, null))).isTrue();
        assertThat(c.wanted(WANTED, candidate("Galactic Slut", null, SERIES), book(SERIES, null))).isTrue();
        // A box set is taken only for a book marked as one.
        BookMetadata boxSet = candidate("Princess Leia Orgasma: Galactic Slut - Box Set Books 1-3", null, SERIES);
        assertThat(c.wanted(WANTED, boxSet, book(SERIES, null))).isFalse();
        assertThat(c.wanted(WANTED, boxSet, book(SERIES, true))).isTrue();
        // A book with no series, or no book at all, is matched on its title as before.
        assertThat(c.wanted("World Voyagers", candidate("World Voyagers", null, null), null)).isTrue();
        assertThat(c.wanted("World Voyagers", candidate("Other Voyages", null, null), book(null, null))).isFalse();
    }

    @Test
    void goodreads() {
        checks(GoodReadsParser::isWantedBook);
    }

    @Test
    void amazon() {
        checks(AmazonBookParser::isWantedBook);
    }
}
