package org.booklore.model.dto.browse;

import java.time.Instant;
import java.util.List;

/**
 * The author browser's figures for one author name, over the books the user can see that list it.
 * {@code name} is the name in lower case, as the author browser matches books to authors; a book
 * counts once for each time it lists the name.
 */
public record AuthorBookStats(String name, List<Long> libraryIds, List<String> libraryNames, List<String> categories,
                              int bookCount, int readCount, int inProgressCount, int seriesCount,
                              Instant latestAddedOn, Instant lastReadTime, long ratingSum, int ratingCount) {
}
