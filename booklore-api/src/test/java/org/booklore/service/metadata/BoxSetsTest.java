package org.booklore.service.metadata;

import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.response.EpubTocItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BoxSetsTest {

    private static final List<String> LEIA = List.of(
            "Princess Leia Orgasma: A Sexy Star Wars Parody",
            "Princess Leia Orgasma: Sexy Concubine",
            "Princess Leia Orgasma: Forest Slut");

    @ParameterizedTest
    @ValueSource(strings = {"His Obsession: Box Set", "G.I. Ho: Books 1 - 3", "The Complete Omnibus", "Dragon Bundle",
            "Riley Rose - G.I. Ho Books 1-3.epub"})
    void wordingSaysSo(String title) {
        assertThat(BoxSets.saysSo(title)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Princess Leia Orgasma: Galactic Slut", "Shaolin Sluts: Spanking and Squirting", "Book 3", "Boxed In"})
    void ordinaryTitlesDoNot(String title) {
        assertThat(BoxSets.saysSo(title)).isFalse();
    }

    @Test
    void anyOfSeveralTextsCanSaySo() {
        assertThat(BoxSets.saysSo(null, "", "A Title", "Books 1-3")).isTrue();
        assertThat(BoxSets.saysSo((String) null)).isFalse();
    }

    @Test
    void contentsListingBookHeadingsIsABoxSet() {
        EpubTocItem toc = toc("Cover", "Title Page", "Book 1 - Spanking", "Chapter 1", "Book 2 - Squirting", "Book 3 - More", "About the Author");

        assertThat(BoxSets.contentsReason(toc, "Shaolin Sluts: Spanking and Squirting", "Shaolin Sluts", null, List.of()))
                .isEqualTo("its contents list Book 1, Book 2, Book 3");
    }

    @Test
    void numberWordsAndRomanNumeralsCount() {
        EpubTocItem toc = toc("Book One: The Start", "Book Two: The End");
        assertThat(BoxSets.contentsReason(toc, "Saga", "Saga", null, List.of())).isNotNull();
        assertThat(BoxSets.contentsReason(toc("Volume I. Dawn", "Volume II. Dusk"), "Saga", "Saga", null, List.of())).isNotNull();
    }

    @Test
    void contentsListingOtherBooksOfTheSeriesIsABoxSet() {
        EpubTocItem toc = toc("Princess Leia Orgasma: A Sexy Star Wars Parody", "Sexy Concubine", "Chapter 4");

        assertThat(BoxSets.contentsReason(toc, "Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma", null, LEIA))
                .isEqualTo("its contents list 2 other books of Princess Leia Orgasma");
    }

    @Test
    void aSingleBookIsNot() {
        // A single book's own heading, one stray heading left from another book (the real Forest Slut
        // file has "Sexy Concubine" in its contents), chapters: not enough.
        EpubTocItem toc = toc("Princess Leia Orgasma: Forest Slut", "Sexy Concubine", "Chapter 1", "Chapter 2", "Book 1 - only one");

        assertThat(BoxSets.contentsReason(toc, "Princess Leia Orgasma: Forest Slut", "Princess Leia Orgasma", null, LEIA)).isNull();
    }

    @Test
    void onlyUnnumberedSeriesBooksAreChecked() {
        EpubTocItem toc = toc("Book 1 - A", "Book 2 - B");

        assertThat(BoxSets.contentsReason(toc, "Saga", "Saga", 2f, List.of())).isNull();
        assertThat(BoxSets.contentsReason(toc, "Saga", null, null, List.of())).isNull();
        assertThat(BoxSets.contentsReason(null, "Saga", "Saga", null, List.of())).isNull();
    }

    @Test
    void headingsWithoutTitlesAreJustParts() {
        // "Book 1", "Book 2" with nothing after them divide a single novel.
        assertThat(BoxSets.contentsReason(toc("Book 1", "Book 2", "Book 3"), "Saga", "Saga", null, List.of())).isNull();
    }

    @Test
    void nestedEntriesAreRead() {
        EpubTocItem toc = EpubTocItem.builder().label("root").children(List.of(
                EpubTocItem.builder().label("Part").children(List.of(toc("Book 1 - A"), toc("Book 2 - B"))).build())).build();

        assertThat(BoxSets.contentsReason(toc, "Saga", "Saga", null, List.of())).isNotNull();
    }

    @Test
    void markedOnlyWhenTrue() {
        assertThat(BoxSets.isMarked(Book.builder().metadata(BookMetadata.builder().boxSet(true).build()).build())).isTrue();
        assertThat(BoxSets.isMarked(Book.builder().metadata(BookMetadata.builder().boxSet(false).build()).build())).isFalse();
        assertThat(BoxSets.isMarked(Book.builder().metadata(BookMetadata.builder().build()).build())).isFalse();
        assertThat(BoxSets.isMarked(Book.builder().build())).isFalse();
        assertThat(BoxSets.isMarked(null)).isFalse();
    }

    private static EpubTocItem toc(String... labels) {
        if (labels.length == 1) {
            return EpubTocItem.builder().label(labels[0]).build();
        }
        return EpubTocItem.builder().children(Arrays.stream(labels).map(l -> EpubTocItem.builder().label(l).build()).toList()).build();
    }
}
