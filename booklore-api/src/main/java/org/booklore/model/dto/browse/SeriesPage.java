package org.booklore.model.dto.browse;

import org.booklore.model.dto.Book;

import java.time.Instant;
import java.util.List;

/**
 * A page of the series browser: each series' figures, and the books its cards show (covers and the
 * next unread book) in {@code books}, so the page needs no other request.
 */
public record SeriesPage(List<Summary> content, List<Book> books, PageInfo page) {

    /**
     * One series. {@code key}, {@code name} and {@code displayName} are as in /api/v1/series. Counts and
     * dates are over the books the user can see; {@code seriesStatus} is the user's status for the series.
     */
    public record Summary(String key, String name, String displayName, List<String> authors, int bookCount, int readCount,
                          String seriesStatus, Instant lastReadTime, Instant addedOn, List<Long> coverBookIds,
                          Long nextUnreadId) {
    }

    public record PageInfo(int number, int size, long totalElements, int totalPages) {
    }
}
