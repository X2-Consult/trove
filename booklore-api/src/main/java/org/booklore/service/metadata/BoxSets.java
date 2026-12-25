package org.booklore.service.metadata;

import org.booklore.model.dto.Book;
import org.booklore.model.dto.response.EpubTocItem;
import org.booklore.service.metadata.parser.TitleMatcher;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Books that hold several books: box sets, omnibus editions, bundles. A book's {@code boxSet} is
 * null until decided. Trove only ever turns null into true, when it can tell:
 * <ul>
 *   <li>its title, subtitle or file name says so ("Box Set", "Omnibus", "Books 1-3"; see
 *       {@link TitleMatcher#isCollectionTitle}), checked whenever its metadata is saved; or</li>
 *   <li>it's a series book with no number whose contents list the books it holds: "Book 1 -
 *       ...", "Book 2 - ...", or two or more other books of its series (the Find Box Sets task).</li>
 * </ul>
 * A yes or no set in the metadata editor is never changed. Metadata matching then looks for a box
 * set for a marked book, where it would otherwise refuse one ({@link TitleMatcher#matches(String, String, boolean)}).
 */
public final class BoxSets {

    /** "Book 2 - Salt Wind", "Volume Three: ...", "Book II. ..." */
    private static final Pattern BOOK_HEADING = Pattern.compile(
            "^(?:book|volume|vol\\.?|novel|novella)\\s+(\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|i{1,3}|iv|vi{0,3}|ix|x)\\b\\s*[-–—:.,]?\\s*(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> NUMBERS = Map.ofEntries(
            Map.entry("one", "1"), Map.entry("two", "2"), Map.entry("three", "3"), Map.entry("four", "4"),
            Map.entry("five", "5"), Map.entry("six", "6"), Map.entry("seven", "7"), Map.entry("eight", "8"),
            Map.entry("nine", "9"), Map.entry("ten", "10"), Map.entry("i", "1"), Map.entry("ii", "2"),
            Map.entry("iii", "3"), Map.entry("iv", "4"), Map.entry("v", "5"), Map.entry("vi", "6"),
            Map.entry("vii", "7"), Map.entry("viii", "8"), Map.entry("ix", "9"), Map.entry("x", "10"));
    private static final Pattern EXTENSION = Pattern.compile("\\.[A-Za-z0-9]{2,5}$");

    private BoxSets() {
    }

    /** True when the book is marked as a box set, so matching should look for one. */
    public static boolean isMarked(Book book) {
        return book != null && book.getMetadata() != null && Boolean.TRUE.equals(book.getMetadata().getBoxSet());
    }

    /** True when any of these (titles, subtitles, file names) says it's a box set, omnibus or bundle. */
    public static boolean saysSo(String... texts) {
        for (String text : texts) {
            if (text != null && !text.isBlank() && TitleMatcher.isCollectionTitle(EXTENSION.matcher(text.strip()).replaceFirst(""))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Why a series book with no number is a box set, going by its table of contents, or null when
     * it doesn't look like one. {@code siblingTitles} are the titles of the other books of its series.
     */
    public static String contentsReason(EpubTocItem toc, String ownTitle, String seriesName, Float seriesNumber,
                                        Collection<String> siblingTitles) {
        if (toc == null || seriesName == null || seriesName.isBlank() || seriesNumber != null) {
            return null;
        }
        List<String> labels = new ArrayList<>();
        collectLabels(toc, labels);

        Set<String> numbered = new LinkedHashSet<>();
        Set<String> siblingsListed = new LinkedHashSet<>();
        for (String label : labels) {
            String rest = label;
            Matcher heading = BOOK_HEADING.matcher(label);
            if (heading.matches()) {
                rest = heading.group(2).strip();
                if (!rest.isEmpty()) {
                    numbered.add(NUMBERS.getOrDefault(heading.group(1).toLowerCase(Locale.ROOT), heading.group(1)));
                }
            }
            if (rest.isEmpty() || (ownTitle != null && TitleMatcher.matches(ownTitle, rest) && TitleMatcher.matches(rest, ownTitle))) {
                continue; // its own title page
            }
            for (String sibling : siblingTitles) {
                if (sibling != null && !sibling.isBlank() && TitleMatcher.matches(sibling, rest)
                        && TitleMatcher.restMatchesWithout(seriesName, sibling, rest)) {
                    siblingsListed.add(sibling);
                }
            }
        }
        if (numbered.size() >= 2) {
            return "its contents list Book " + String.join(", Book ", numbered);
        }
        if (siblingsListed.size() >= 2) {
            return "its contents list " + siblingsListed.size() + " other books of " + seriesName.strip();
        }
        return null;
    }

    private static void collectLabels(EpubTocItem item, List<String> labels) {
        if (item.getLabel() != null && !item.getLabel().isBlank()) {
            labels.add(item.getLabel().replaceAll("\\s+", " ").strip());
        }
        if (item.getChildren() != null) {
            item.getChildren().forEach(child -> collectLabels(child, labels));
        }
    }
}
